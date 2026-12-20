package com.nextgis.maplib.datasource.ngw;

import android.app.Application;
import android.content.SyncResult;
import android.os.Bundle;
import com.nextgis.maplib.util.NgwServerPass;
import com.nextgis.maplib.util.SyncResultUtil;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.URL;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class SyncAdapterServerTest {
    @Test public void optionalChecksCannotHideFailureOrPoisonNextServer() throws Exception {
        try (NgwServerPass pass = NgwServerPass.begin()) {
            Bundle snapshot = new Bundle();
            SyncResult down = new SyncResult();
            SyncResultUtil.beginSync(down);
            try (NgwServerPass account = NgwServerPass.account("https://one.example.org")) {
                for (String path : new String[]{"/version", "/metadata"}) {
                    HttpURLConnection c = new HttpURLConnection(new URL("https://one.example.org" + path)) {
                        @Override public void connect() throws ConnectException { throw new ConnectException(); }
                        @Override public void disconnect() {}
                        @Override public boolean usingProxy() { return false; }
                    };
                    assertThrows(ConnectException.class, () -> NgwServerPass.readStatus(c));
                }
                assertTrue(SyncAdapter.recordUnavailableServer(down));
                assertTrue(SyncAdapter.recordUnavailableServer(down));
                assertEquals(1, down.stats.numIoExceptions);
                SyncResultUtil.exportAccountFailureSnapshot(snapshot, down);
            } finally { SyncResultUtil.endSync(); }
            assertTrue(down.hasError());
            assertEquals(SyncResultUtil.FAILURE_CONNECT, SyncResultUtil.readAccountFailureReasons(snapshot, down));
            try (NgwServerPass second = NgwServerPass.account("https://two.example.org")) {
                SyncResult up = new SyncResult();
                assertFalse(SyncAdapter.recordUnavailableServer(up));
                assertFalse(up.hasError());
            }
        }
    }
}
