package com.nextgis.maplib.util;

import com.hypertrack.hyperlog.HyperLog;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URLConnection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Shared limits for snapshot connections, including connections opened after redirects. */
public final class NgwSyncIo {
    private static final AtomicLong CANCELLATION_GENERATION = new AtomicLong();
    private static final AtomicLong LAST_CANCELLATION_NANOS = new AtomicLong();
    private static final ThreadLocal<Long> SESSION_GENERATION = new ThreadLocal<>();
    private static final Map<HttpURLConnection, Long> ACTIVE_READ_CONNECTIONS =
            new ConcurrentHashMap<>();
    private static final AtomicInteger ACTIVE_OUTBOUND_WRITES = new AtomicInteger();

    private NgwSyncIo() { }

    // Some Android transports ignore disconnect while connecting. Never keep the project
    // lease waiting for the socket timeout after cancellation. Only a GET may enter here.
    private static final ThreadPoolExecutor CONNECTORS = new ThreadPoolExecutor(
            0, 4, 15, TimeUnit.SECONDS, new SynchronousQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "NGW-read-connect");
                thread.setDaemon(true);
                return thread;
            });

    static void connectRead(HttpURLConnection connection) throws IOException {
        checkInterrupted();
        Future<Void> connecting;
        try {
            connecting = CONNECTORS.submit(() -> {
                connection.connect();
                if (Thread.currentThread().isInterrupted()) connection.disconnect();
                return null;
            });
        } catch (RejectedExecutionException busy) {
            throw new IOException("Previous NGW connections still closing", busy);
        }
        try {
            while (true) {
                checkInterrupted();
                try {
                    connecting.get(150, TimeUnit.MILLISECONDS);
                    return;
                } catch (TimeoutException waiting) {
                    // Poll cancellation only. The connection retains its full timeout.
                }
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Sync cancelled");
        } catch (ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IOException(cause);
        } finally {
            connecting.cancel(true);
        }
    }

    /**
     * Captures the current cancellation generation for one adapter pass.
     * A later cancellation affects existing passes but not a pass started afterwards.
     */
    public static Session beginSession() {
        Long previous = SESSION_GENERATION.get();
        long generation = previous != null ? previous : CANCELLATION_GENERATION.get();
        SESSION_GENERATION.set(generation);
        return new Session(previous, generation);
    }

    public static long captureGeneration() { return CANCELLATION_GENERATION.get(); }

    /** Propagate the original cancellation generation to an explicitly owned async child. */
    public static Session inheritSession(long generation) {
        Long previous=SESSION_GENERATION.get();
        SESSION_GENERATION.set(generation);
        return new Session(previous,generation);
    }

    /**
     * Cancels all current passes and closes only read-only HTTP connections.
     * Mutation requests are not registered: their result must be resolved before
     * the local change record can be removed safely.
     */
    public static void requestCancellation() {
        LAST_CANCELLATION_NANOS.set(System.nanoTime());
        long newGeneration = CANCELLATION_GENERATION.incrementAndGet();
        for (Map.Entry<HttpURLConnection, Long> entry : ACTIVE_READ_CONNECTIONS.entrySet()) {
            if (entry.getValue() < newGeneration) {
                try {
                    entry.getKey().disconnect();
                } catch (RuntimeException ignored) {
                    // The worker also observes the generation change at its next checkpoint.
                }
            }
        }
    }

    public static void configure(URLConnection connection) {
        connection.setConnectTimeout(NetworkUtil.TIMEOUT_CONNECTION);
        connection.setReadTimeout(NetworkUtil.TIMEOUT_SOCKET);
        connection.setUseCaches(false);
    }

    public static void checkInterrupted() throws InterruptedIOException {
        if (isCancellationRequested()) {
            // Do not clear the flag: the account adapter must stop before the next layer.
            throw new InterruptedIOException("Sync cancelled");
        }
    }

    public static boolean isCancellationRequested() {
        Long sessionGeneration = SESSION_GENERATION.get();
        return Thread.currentThread().isInterrupted()
                || sessionGeneration != null
                && sessionGeneration.longValue() != CANCELLATION_GENERATION.get();
    }

    public static <T extends HttpURLConnection> T registerReadConnection(T connection)
            throws InterruptedIOException {
        checkInterrupted();
        Long sessionGeneration = SESSION_GENERATION.get();
        if (sessionGeneration == null) {
            return connection;
        }
        ACTIVE_READ_CONNECTIONS.put(connection, sessionGeneration);
        try {
            checkInterrupted();
            return connection;
        } catch (InterruptedIOException canceled) {
            ACTIVE_READ_CONNECTIONS.remove(connection);
            connection.disconnect();
            throw canceled;
        }
    }

    public static void unregisterReadConnection(HttpURLConnection connection) {
        if (connection != null) {
            ACTIVE_READ_CONNECTIONS.remove(connection);
        }
    }

    public static OutboundWrite beginOutboundWrite() {
        ACTIVE_OUTBOUND_WRITES.incrementAndGet();
        return new OutboundWrite();
    }

    public static boolean isOutboundWriteInProgress() {
        return ACTIVE_OUTBOUND_WRITES.get() > 0;
    }

    public static final class Session implements AutoCloseable {
        private final Long previousGeneration;
        private final long generation;
        private boolean closed;

        private Session(Long previousGeneration, long generation) {
            this.previousGeneration = previousGeneration;
            this.generation = generation;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (previousGeneration == null) {
                SESSION_GENERATION.remove();
            } else {
                SESSION_GENERATION.set(previousGeneration);
            }
            if (generation != CANCELLATION_GENERATION.get()) {
                long requestedAt = LAST_CANCELLATION_NANOS.get();
                long elapsedMs = requestedAt == 0L
                        ? -1L
                        : Math.max(0L, (System.nanoTime() - requestedAt) / 1_000_000L);
                try {
                    HyperLog.v(Constants.TAG,
                            "NGW sync cancellation completed elapsedMs=" + elapsedMs);
                } catch (RuntimeException ignored) {
                    // Android logging is unavailable in local JVM tests and must not break cleanup.
                }
            }
        }
    }

    public static final class OutboundWrite implements AutoCloseable {
        private boolean closed;

        private OutboundWrite() {
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                ACTIVE_OUTBOUND_WRITES.decrementAndGet();
            }
        }
    }
}
