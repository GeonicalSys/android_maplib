package com.nextgis.maplib.util;

import android.content.SharedPreferences;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={26,36})
public class TrackSendSettingsTest {
    private SharedPreferences preferences() {
        return RuntimeEnvironment.getApplication().getSharedPreferences("track-intent-test", 0);
    }
    @Test public void newInstallUploadsByDefaultBeforeSettingsAreOpened() {
        assertTrue(TrackSendSettings.isEnabled(preferences()));
    }
    @Test public void legacyRegistrationDisabledFlagIsEnabledOnce() {
        SharedPreferences p = preferences();
        p.edit().putBoolean(SettingsConstants.KEY_PREF_TRACK_SEND, false).commit();
        TrackSendSettings.migrateDefault(p);
        assertTrue(TrackSendSettings.isEnabled(p));
        assertTrue(p.getBoolean(TrackSendSettings.DEFAULT_MIGRATED, false));
    }
    @Test public void migrationPublishesBothFlagsOnceWithoutWaitingForTheDiskOnStartup() {
        SharedPreferences backing = preferences();
        backing.edit().putBoolean(SettingsConstants.KEY_PREF_TRACK_SEND, false).commit();
        int[] writes = {0};
        ClassLoader loader = getClass().getClassLoader();
        SharedPreferences observed = (SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(
                loader, new Class<?>[]{SharedPreferences.class}, (preferences, method, args) -> {
                    if (!"edit".equals(method.getName())) return method.invoke(backing, args);
                    SharedPreferences.Editor delegate = backing.edit();
                    return java.lang.reflect.Proxy.newProxyInstance(loader,
                            new Class<?>[]{SharedPreferences.Editor.class}, (editor, action, values) -> {
                                assertNotEquals("The UI cannot wait on the preference writer", "commit", action.getName());
                                if ("apply".equals(action.getName())) writes[0]++;
                                Object result = action.invoke(delegate, values);
                                return result == delegate ? editor : result;
                            });
                });
        TrackSendSettings.migrateDefault(observed);
        assertTrue(TrackSendSettings.isEnabled(backing));
        assertTrue(backing.getBoolean(TrackSendSettings.DEFAULT_MIGRATED, false));
        backing.edit().putBoolean(SettingsConstants.KEY_PREF_TRACK_SEND, false).apply();
        TrackSendSettings.migrateDefault(observed);
        assertFalse(TrackSendSettings.isEnabled(backing));
        assertEquals(1, writes[0]);
    }
    @Test public void explicitOptOutSurvivesSubsequentStartup() {
        SharedPreferences p = preferences();
        TrackSendSettings.migrateDefault(p);
        p.edit().putBoolean(SettingsConstants.KEY_PREF_TRACK_SEND, false).commit();
        TrackSendSettings.migrateDefault(p);
        assertFalse(TrackSendSettings.isEnabled(p));
    }
}
