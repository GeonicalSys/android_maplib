package com.nextgis.maplib.util;

import java.io.IOException;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Owned by one serial project queue. Never share availability with another run or a UI request. */
public final class NgwServerPass implements AutoCloseable {
    private static final ThreadLocal<NgwServerPass> CURRENT = new ThreadLocal<>();
    private final NgwServerPass previous;
    private final Map<String, Integer> failures;
    private final String endpoint;

    private NgwServerPass(String endpoint) {
        previous = CURRENT.get();
        failures = previous == null ? new HashMap<>() : previous.failures;
        this.endpoint = endpoint;
        CURRENT.set(this);
    }

    public static NgwServerPass begin() {
        return new NgwServerPass(null);
    }

    public static NgwServerPass account(String server) {
        String key = null;
        if (server != null && !server.isEmpty()) {
            try {
                key = key(new URL(server.contains("://") ? server : "http://" + server));
            } catch (MalformedURLException ignored) {
                // Preserve the existing invalid-account handling.
            }
        }
        return new NgwServerPass(key);
    }

    private static String key(URL url) {
        int port = url.getPort() < 0 ? url.getDefaultPort() : url.getPort();
        return url.getProtocol() + "://" + url.getHost().toLowerCase(Locale.ROOT) + ":" + port;
    }

    public static boolean unavailable() {
        NgwServerPass pass = CURRENT.get();
        return pass != null && pass.endpoint != null && pass.failures.getOrDefault(pass.endpoint, 0) >= 2;
    }

    public static void checkAvailable() throws IOException {
        if (unavailable()) throw new IOException("Web GIS unreachable for this sync pass");
    }

    /** Count only failures during connection establishment. HTTP codes and slow bodies are independent. */
    public static int readStatus(HttpURLConnection connection) throws IOException {
        NgwServerPass pass = CURRENT.get();
        if (pass == null || pass.endpoint == null || !"GET".equals(connection.getRequestMethod())
                || !pass.endpoint.equals(key(connection.getURL()))) return connection.getResponseCode();
        NgwSyncIo.checkInterrupted();
        checkAvailable();
        int previousFailures = pass.failures.getOrDefault(pass.endpoint, 0);
        if (previousFailures == 1) NgwSyncProgress.retryingConnection(true);
        try {
            NgwSyncIo.connectRead(connection);
        } catch (ConnectException | NoRouteToHostException | UnknownHostException | SocketTimeoutException error) {
            NgwSyncIo.checkInterrupted();
            pass.failures.put(pass.endpoint, previousFailures + 1);
            throw error;
        } catch (IOException error) {
            pass.failures.remove(pass.endpoint);
            throw error;
        } finally {
            if (previousFailures == 1) NgwSyncProgress.retryingConnection(false);
        }
        pass.failures.remove(pass.endpoint);
        NgwSyncIo.checkInterrupted();
        return connection.getResponseCode();
    }

    @Override public void close() {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }
}
