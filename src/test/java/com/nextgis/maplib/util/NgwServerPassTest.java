package com.nextgis.maplib.util;

import org.junit.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class NgwServerPassTest {
    private static final String PRIMARY = "https://Example.org";
    private static final String LAYER = "https://example.org:443/api/resource/12";

    private static class Request extends HttpURLConnection {
        int calls;
        IOException failure;
        int status = 200;
        Request(String url) throws IOException {
            super(new URL(url));
            NgwSyncIo.configure(this);
        }
        @Override public void connect() throws IOException {
            calls++;
            if (failure != null) throw failure;
        }
        @Override public int getResponseCode() throws IOException { return status; }
        @Override public void disconnect() {}
        @Override public boolean usingProxy() { return false; }
    }

    @Test public void twoFailuresSkipElevenLayersAndDeferredRetryOnlyForThisEndpointAndPass() throws Exception {
        Request down = new Request(LAYER);
        down.failure = new SocketTimeoutException();
        try (NgwServerPass queue = NgwServerPass.begin()) {
            try (NgwServerPass account = NgwServerPass.account(PRIMARY)) {
                assertThrows(SocketTimeoutException.class, () -> NgwServerPass.readStatus(down));
                assertFalse(NgwServerPass.unavailable());
                down.failure = new ConnectException();
                assertThrows(ConnectException.class, () -> NgwServerPass.readStatus(down));
                assertTrue(NgwServerPass.unavailable());
                for (int i = 0; i < 12; i++)
                    assertThrows(IOException.class, () -> NgwServerPass.readStatus(down));
                assertEquals(2, down.calls);
            }
            for (String url : new String[]{"https://second.example.org", "https://example.org:8443",
                    "http://example.org"}) {
                try (NgwServerPass other = NgwServerPass.account(url)) {
                    assertFalse(NgwServerPass.unavailable());
                    Request up = new Request(url);
                    assertEquals(200, NgwServerPass.readStatus(up));
                    assertEquals(1, up.calls);
                }
            }
            try (NgwServerPass nextProject = NgwServerPass.account(PRIMARY + "/another")) {
                assertTrue(NgwServerPass.unavailable());
            }
        }
        try (NgwServerPass retry = NgwServerPass.account(PRIMARY)) {
            down.failure = null;
            assertEquals(200, NgwServerPass.readStatus(down));
            assertEquals(3, down.calls);
        }
    }

    @Test public void httpErrorsAndSlowResponseNeverCountAsConnectFailures() throws Exception {
        try (NgwServerPass pass = NgwServerPass.account(PRIMARY)) {
            for (int status : new int[]{401,403,404,429,503}) {
                Request request = new Request(LAYER);
                request.failure = new UnknownHostException();
                assertThrows(UnknownHostException.class, () -> NgwServerPass.readStatus(request));
                request.failure = null;
                request.status = status;
                assertEquals(status, NgwServerPass.readStatus(request));
            }
            Request slowBody = new Request(LAYER) {
                @Override public int getResponseCode() throws IOException { throw new SocketTimeoutException(); }
            };
            for (int i = 0; i < 3; i++)
                assertThrows(SocketTimeoutException.class, () -> NgwServerPass.readStatus(slowBody));
            assertFalse(NgwServerPass.unavailable());
        }
    }

    @Test(timeout = 5000) public void realHttpRefusalThenRecoveryOnNextPass() throws Exception {
        java.net.InetAddress loopback = java.net.InetAddress.getLoopbackAddress();
        int port;
        try (java.net.ServerSocket reserved = new java.net.ServerSocket(0, 1, loopback)) {
            port = reserved.getLocalPort();
        }
        URL url = new URL("http", loopback.getHostAddress(), port, "/api/resource/12");
        try (NgwServerPass pass = NgwServerPass.account(url.toString())) {
            for (int i = 0; i < 2; i++) {
                HttpURLConnection c = (HttpURLConnection) url.openConnection(java.net.Proxy.NO_PROXY);
                try { assertThrows(ConnectException.class, () -> NgwServerPass.readStatus(c)); }
                finally { c.disconnect(); }
            }
            assertTrue(NgwServerPass.unavailable());
        }
        java.util.concurrent.ExecutorService server = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (java.net.ServerSocket listener = new java.net.ServerSocket(port, 1, loopback);
             NgwServerPass retry = NgwServerPass.account(url.toString())) {
            java.util.concurrent.Future<?> reply = server.submit(() -> {
                try (java.net.Socket socket = listener.accept()) {
                    socket.setSoTimeout(2000);
                    java.io.BufferedReader request = new java.io.BufferedReader(
                            new java.io.InputStreamReader(socket.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
                    assertTrue(request.readLine().startsWith("GET "));
                    while (!request.readLine().isEmpty()) { /* consume headers */ }
                    socket.getOutputStream().write("HTTP/1.1 200 OK\\r\\nContent-Length: 0\\r\\nConnection: close\\r\\n\\r\\n"
                            .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                }
                return null;
            });
            HttpURLConnection c = (HttpURLConnection) url.openConnection(java.net.Proxy.NO_PROXY);
            try { assertEquals(200, NgwServerPass.readStatus(c)); }
            finally { c.disconnect(); }
            reply.get(2, TimeUnit.SECONDS);
        } finally { server.shutdownNow(); }
    }

    @Test public void writesAndUnrelatedHostsStayOutsideConnectionBudget() throws Exception {
        try (NgwServerPass pass = NgwServerPass.account(PRIMARY)) {
            Request write = new Request(LAYER);
            write.setRequestMethod("POST");
            assertEquals(200, NgwServerPass.readStatus(write));
            assertEquals(0, write.calls);
            Request other = new Request("https://other.example.org");
            assertEquals(200, NgwServerPass.readStatus(other));
            assertEquals(0, other.calls);
        }
    }

    @Test(timeout = 5000) public void slowSecondConnectionKeepsTimeoutAndShowsRetryOnlyWhileConnecting() throws Exception {
        NgwSyncProgress.beginSession(null, 1);
        try (NgwServerPass pass = NgwServerPass.account(PRIMARY)) {
            Request first = new Request(LAYER);
            first.failure = new SocketTimeoutException();
            assertThrows(SocketTimeoutException.class, () -> NgwServerPass.readStatus(first));
            Request slow = new Request(LAYER) {
                @Override public void connect() throws IOException {
                    assertTrue(NgwSyncProgress.snapshot().retryingConnection);
                    assertEquals(45000, getConnectTimeout());
                    assertEquals(180000, getReadTimeout());
                    try { Thread.sleep(450); }
                    catch (InterruptedException cancelled) { throw new InterruptedIOException(); }
                    super.connect();
                }
            };
            assertEquals(200, NgwServerPass.readStatus(slow));
            assertEquals(1, slow.calls);
            assertFalse(NgwSyncProgress.snapshot().retryingConnection);
            assertThrows(SocketTimeoutException.class, () -> NgwServerPass.readStatus(first));
            assertFalse(NgwServerPass.unavailable());
        } finally { NgwSyncProgress.resetForTest(); }
    }

    @Test(timeout = 6000) public void cancellationReleasesCallerEvenWhenConnectIgnoresInterrupt() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        Request stuck = new Request(LAYER) {
            @Override public void connect() {
                entered.countDown();
                while (release.getCount() > 0) {
                    try { release.await(); } catch (InterruptedException ignored) { }
                }
            }
        };
        java.util.concurrent.ExecutorService client = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<?> reading = client.submit(() -> {
                try (NgwSyncIo.Session session = NgwSyncIo.beginSession();
                     NgwServerPass pass = NgwServerPass.account(PRIMARY)) {
                    NgwSyncIo.registerReadConnection(stuck);
                    assertThrows(InterruptedIOException.class, () -> NgwServerPass.readStatus(stuck));
                    assertFalse(NgwServerPass.unavailable());
                } finally { NgwSyncIo.unregisterReadConnection(stuck); }
                return null;
            });
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            NgwSyncIo.requestCancellation();
            reading.get(2, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            client.shutdownNow();
        }
    }
}
