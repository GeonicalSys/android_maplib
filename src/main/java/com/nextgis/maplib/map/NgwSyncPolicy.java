package com.nextgis.maplib.map;

import com.nextgis.maplib.util.Constants;
import org.json.JSONException;
import org.json.JSONObject;

/** The published mask specifies exactly which parts can be synchronized. */
final class NgwSyncPolicy {
    private NgwSyncPolicy() {}

    static void validate(JSONObject config) throws JSONException {
        if (config.has("sync_type")) {
            int mask = number(config, "sync_type");
            if (mask != Constants.SYNC_NONE && (mask == 0 || (mask & ~Constants.SYNC_ALL) != 0))
                throw new JSONException("Invalid sync mask");
        }
        if (config.has("sync_direction")) {
            int direction = number(config, "sync_direction");
            if (direction < 1 || direction > 3) throw new JSONException("Invalid sync direction");
        }
    }

    private static int number(JSONObject config, String key) throws JSONException {
        Object value = config.get(key);
        if (!(value instanceof Number) || ((Number)value).doubleValue() != config.getInt(key))
            throw new JSONException("Invalid " + key);
        return config.getInt(key);
    }
}
