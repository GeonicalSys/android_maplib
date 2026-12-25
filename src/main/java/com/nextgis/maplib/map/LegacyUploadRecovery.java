package com.nextgis.maplib.map;

import com.nextgis.maplib.util.LisaHistoryFields;
import com.nextgis.maplib.util.NgwFeatureData;
import com.nextgis.maplib.util.NgwSyncIo;
import com.nextgis.maplib.util.UploadOperationJournal;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/** A complete search can find candidates, never establish ownership of a creation. */
final class LegacyUploadRecovery {
    static final long ABSENT = -1, REVIEW = -2;
    private final Set<String> writable = new HashSet<>();
    private final boolean managedHistory;
    final int srs;
    final String transactionTypes;

    LegacyUploadRecovery(JSONObject metadata, long resourceId, int layerSrs,
                         String account, String url) throws JSONException {
        if (metadata == null) throw new JSONException("Resource metadata unavailable");
        JSONObject resource = metadata.getJSONObject("resource");
        Object cls = resource.opt("cls");
        if (UploadOperationJournal.serverId(resource) != resourceId
                || !("vector_layer".equals(cls) || "postgis_layer".equals(cls)))
            throw new JSONException("Resource identity changed");
        srs = NgwFeatureData.resourceSrs(metadata);
        if (srs <= 0 || srs != layerSrs) throw new JSONException("Resource CRS changed");
        JSONArray fields = metadata.getJSONObject("feature_layer").getJSONArray("fields");
        JSONObject types = new JSONObject();
        for (int i = 0; i < fields.length(); i++) {
            JSONObject field = fields.getJSONObject(i);
            Object name = field.get("keyname");
            if (!(name instanceof String) || ((String) name).isEmpty() || !writable.add((String) name))
                throw new JSONException("Invalid resource schema");
            Object type = field.opt("datatype");
            if (type instanceof String && !((String)type).isEmpty()) types.put((String)name, type);
        }
        transactionTypes = types.length() == fields.length() ? types.toString() : null;
        managedHistory = LisaHistoryFields.fromResourceMetadata(metadata, account, url, resourceId) != null;
    }

    /** The original stays in the journal. Only proven LISA metadata may suppress history
     * names. Missing business fields prevent final acknowledgement even after a copy. */
    static final class Projection {
        final JSONObject body, comparable;
        final Set<String> deferred;
        Projection(JSONObject body, JSONObject comparable, Set<String> deferred) {
            this.comparable = comparable;
            this.body = body;
            this.deferred = deferred;
        }
    }

    Projection project(String original) throws JSONException {
        JSONObject body = new JSONObject(original);
        if (managedHistory) body = LisaHistoryFields.withoutServerManagedFields(body);
        JSONObject fields = body.optJSONObject("fields");
        Set<String> deferred = new HashSet<>();
        if (fields != null) {
            for (Iterator<String> keys = fields.keys(); keys.hasNext();) {
                String key = keys.next();
                if (!writable.contains(key)) deferred.add(key);
            }
            for (String key : deferred) fields.remove(key);
        }
        if (body.has("id") || body.has("extensions") || (!body.has("geom") && (fields == null || fields.length() == 0)))
            throw new JSONException("Unsafe copy payload");
        return new Projection(body, managedHistory ? LisaHistoryFields.forComparison(body) : body, deferred);
    }

    /** Geometry is compared structurally, including every ring and part. Never link an
     * attachment from a partial projection or from a match on coordinates alone. */
    static long exact(JSONObject submitted, JSONArray rows, int expected) throws Exception {
        if (expected < 0 || expected != rows.length() || !(submitted.opt("geom") instanceof String)
                || submitted.optJSONObject("fields") == null || submitted.getJSONObject("fields").length() == 0)
            return REVIEW;
        Set<Long> seen = new HashSet<>();
        long result = ABSENT;
        for (int i = 0; i < rows.length(); i++) {
            NgwSyncIo.checkInterrupted();
            JSONObject row = rows.getJSONObject(i);
            long id = UploadOperationJournal.serverId(row);
            if (!seen.add(id) || !(row.opt("geom") instanceof String)
                    || row.optJSONObject("fields") == null) return REVIEW;
            if (NgwFeatureData.sameSubmittedData(submitted, row)) {
                // Equivalent objects stay on the server. Pick a stable identity
                // independently of page order, only after checking the complete list.
                if (result < 0 || id < result) result = id;
            }
        }
        return result;
    }
}
