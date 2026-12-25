package com.nextgis.maplib.map;

import com.nextgis.maplib.util.NgwFeatureData;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.Iterator;

/** Rank points within one verified resource, in the same CRS. Never acknowledge from a score. */
final class RecoverySelection {
    interface Files {
        int matching(long id) throws Exception;
        default boolean eligible(long id, boolean equalFields) { return true; }
        default void considered(long id, int fields, int files) { }
    }

    private long chosen = FieldUploadRecovery.ABSENT;
    private int bestFields = -1;
    private int bestFiles = -1;

    void consider(JSONObject local, JSONObject remote, long id, Files photos) throws Exception {
        if (!NgwFeatureData.sameGeometry(local.getString("geom"), remote.getString("geom"))) return;
        JSONObject fields = local.getJSONObject("fields");
        JSONObject actual = remote.getJSONObject("fields");
        int equal = 0;
        for (Iterator<String> it = fields.keys(); it.hasNext();) {
            String key = it.next();
            Object sent = fields.get(key), value = actual.get(key);
            if (sent != JSONObject.NULL && value != JSONObject.NULL && !(sent instanceof Number && value instanceof Number)
                    && sent.getClass() != value.getClass()) throw new JSONException("Incompatible business fields");
            if (NgwFeatureData.sameSubmittedData(new JSONObject().put(key, sent), actual)) equal++;
        }
        int files = photos.matching(id);
        photos.considered(id, equal, files);
        if (!photos.eligible(id, equal == fields.length())) return;
        if (files > bestFiles || files == bestFiles && (equal > bestFields || equal == bestFields && id < chosen)) {
            bestFields = equal;
            bestFiles = files;
            chosen = id;
        }
    }

    long id() { return chosen; }
}
