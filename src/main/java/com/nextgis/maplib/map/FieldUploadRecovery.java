package com.nextgis.maplib.map;

import android.util.JsonReader;
import android.util.JsonToken;

import com.nextgis.maplib.util.AccountUtil;
import com.nextgis.maplib.util.AttachItem;
import com.nextgis.maplib.util.NGWUtil;
import com.nextgis.maplib.util.NetworkUtil;
import com.nextgis.maplib.util.NgwSyncIo;
import com.nextgis.maplib.util.UploadOperationJournal;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.io.WKTReader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/** Read-only evidence. Current field-point uploads require a complete proof of absence.
 * Operations inventoried at upgrade have a separate, copy-only fallback. */
final class FieldUploadRecovery {
    static final long ABSENT = -1, CONFLICT = -2, INCOMPLETE = -3, COPY = -4;
    private static final int MAX_ROWS = 5000;
    private final AccountUtil.AccountData account;
    private final long resource;

    private static final class LimitedSelection extends IOException {
        LimitedSelection() { super("The server cannot provide a complete selection"); }
    }

    FieldUploadRecovery(AccountUtil.AccountData account, long resource) {
        this.account = account;
        this.resource = resource;
    }

    private String read(String url, int budget) throws IOException {
        NgwSyncIo.checkInterrupted();
        HttpURLConnection connection = NetworkUtil.getHttpConnection("GET", url, account.login, account.password);
        if (connection == null) throw new IOException("Missing recovery connection");
        connection.setInstanceFollowRedirects(false);
        NgwSyncIo.registerReadConnection(connection);
        try {
            int status = connection.getResponseCode();
            if (status == 206 || status == 405 || status == 404 || status == 200 && connection.getHeaderField("Content-Range") != null)
                throw new LimitedSelection();
            if (status != 200)
                throw new IOException("Cannot verify a complete response");
            int length = connection.getContentLength();
            if (length > budget) throw new LimitedSelection();
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            byte[] bytes = new byte[16384];
            try (InputStream input = connection.getInputStream()) {
                int n;
                while ((n = input.read(bytes)) != -1) {
                    NgwSyncIo.checkInterrupted();
                    if (body.size() + n > budget) throw new LimitedSelection();
                    body.write(bytes, 0, n);
                }
            }
            if (length >= 0 && body.size() != length) throw new IOException("Truncated recovery response");
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body.toByteArray())).toString();
            // Android's JSONObject/JSONArray alone accept missing delimiters and trailing data.
            try (JsonReader reader = new JsonReader(new StringReader(json))) {
                validate(reader, 0);
                if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Unexpected JSON suffix");
            }
            return json;
        } finally {
            NgwSyncIo.unregisterReadConnection(connection);
            connection.disconnect();
        }
    }

    private static void validate(JsonReader reader, int depth) throws IOException {
        if (depth > 16) throw new IOException("Unexpected nesting");
        switch (reader.peek()) {
            case BEGIN_ARRAY:
                reader.beginArray();
                while (reader.hasNext()) validate(reader, depth + 1);
                reader.endArray();
                break;
            case BEGIN_OBJECT:
                Set<String> names = new HashSet<>();
                reader.beginObject();
                while (reader.hasNext()) {
                    if (!names.add(reader.nextName())) throw new IOException("Repeated field");
                    validate(reader, depth + 1);
                }
                reader.endObject();
                break;
            default:
                reader.skipValue();
        }
    }

    JSONObject feature(long id, int srs) throws Exception {
        String url = NGWUtil.getFeaturesUrl(account.url, resource) + id
                + "?extensions=attachment&geom_format=wkt&dt_format=iso&srs=" + srs;
        JSONObject row = new JSONObject(read(url, 4 * 1024 * 1024));
        if (UploadOperationJournal.serverId(row) != id) throw new JSONException("Feature identity changed");
        return row;
    }

    long point(JSONObject submitted, int srs, String where, RecoverySelection.Files photos) throws Exception {
        JSONObject count = new JSONObject(read(NGWUtil.getFeatureCountUrl(account.url, resource, where), 4096));
        Object size = count.get(where.isEmpty() ? "total_count" : "filtered_count");
        if (!(size instanceof Long || size instanceof Integer) || ((Number) size).longValue() <= MAX_ROWS) {
            try {
                return selection(submitted, srs, where, photos, count);
            } catch (LimitedSelection limited) {
                // A smaller, independently counted slice can prove a match, never absence.
            }
        }
        verifyPoint(submitted);
        String filter = (where.isEmpty() ? "" : where + "&") + "intersects="
                + java.net.URLEncoder.encode(submitted.getString("geom"), "UTF-8");
        JSONObject nearby = new JSONObject(read(NGWUtil.getFeatureCountUrl(account.url, resource, filter), 4096));
        long id = selection(submitted, srs, filter, photos, nearby);
        if (id < 0) throw new LimitedSelection();
        return id;
    }

    private long selection(JSONObject submitted, int srs, String where, RecoverySelection.Files photos,
                           JSONObject count) throws Exception {
        int expected = count(count, !where.isEmpty());
        String limit = "&limit=" + (expected + 1);
        String url = NGWUtil.getFeaturesUrl(account.url, resource) + "?extensions=&geom_format=wkt&dt_format=iso&srs="
                + srs + limit + (where.isEmpty() ? "" : "&" + where);
        JSONArray rows = new JSONArray(read(url, 4 * 1024 * 1024));
        JSONArray ids = new JSONArray(read(NGWUtil.getFeaturesIdOnlyUrl(account.url, resource, where) + limit, 512 * 1024));
        return matchPoint(submitted, expected, rows, ids, photos);
    }

    /** A timeout/5xx defers the attempt. A working old server may lack count, return a
     * limited view, or have more rows than fit in memory. In that case never use a
     * guessed ID, and never modify any of the returned features. */
    long legacyFeature(JSONObject submitted, int srs, String where) throws Exception {
        try {
            int expected = -1;
            try {
                JSONObject counts = new JSONObject(read(NGWUtil.getFeatureCountUrl(account.url, resource, where), 4096));
                Object n = counts.opt(where.isEmpty() ? "total_count" : "filtered_count");
                if (n instanceof Long || n instanceof Integer) {
                    long total = ((Number) n).longValue();
                    if (total > MAX_ROWS || total < 0) return LegacyUploadRecovery.REVIEW;
                    expected = (int) total;
                }
            } catch (LimitedSelection unsupportedCount) {
                return LegacyUploadRecovery.REVIEW;
            }
            if (expected < 0) return LegacyUploadRecovery.REVIEW;
            String url = NGWUtil.getFeaturesUrl(account.url, resource)
                    + "?extensions=&geom_format=wkt&dt_format=iso&srs=" + srs
                    + "&limit=" + (expected + 1)
                    + (where.isEmpty() ? "" : "&" + where);
            JSONArray rows = new JSONArray(read(url, 4 * 1024 * 1024));
            if (rows.length() != expected) return LegacyUploadRecovery.REVIEW;
            JSONArray ids = new JSONArray(read(NGWUtil.getFeaturesIdOnlyUrl(account.url,resource,where)
                    + "&limit=" + (expected + 1),512 * 1024));
            if (ids.length() != expected) return LegacyUploadRecovery.REVIEW;
            Set<Long> seen = new HashSet<>();
            for (int i = 0; i < expected; i++)
                if (!seen.add(UploadOperationJournal.serverId(ids.getJSONObject(i)))) return LegacyUploadRecovery.REVIEW;
            for (int i = 0; i < expected; i++)
                if (!seen.remove(UploadOperationJournal.serverId(rows.getJSONObject(i)))) return LegacyUploadRecovery.REVIEW;
            return LegacyUploadRecovery.exact(submitted, rows, expected);
        } catch (LimitedSelection partial) {
            return LegacyUploadRecovery.REVIEW;
        }
    }

    long legacyAttachment(long feature, AttachItem submitted, long size, ByteCheck check) throws Exception {
        try {
            return attachment(feature, submitted, check);
        } catch (LimitedSelection partial) {
            return LegacyUploadRecovery.REVIEW;
        }
    }

    static int count(JSONObject response, boolean filtered) throws JSONException {
        Object value = response.get(filtered ? "filtered_count" : "total_count");
        if (!(value instanceof Integer || value instanceof Long)
                || ((Number)value).longValue() < 0 || ((Number)value).longValue() > MAX_ROWS)
            throw new JSONException("Unverified selection size");
        return ((Number)value).intValue();
    }

    private static void verifyPoint(JSONObject row) throws Exception {
        Object value = row.get("geom");
        if (!(value instanceof String)) throw new JSONException("Missing geometry");
        org.locationtech.jts.geom.Geometry geometry = new WKTReader().read((String)value);
        if (!(geometry instanceof Point) || geometry.isEmpty() || !geometry.isValid())
            throw new JSONException("Invalid point");
    }

    static long matchPoint(JSONObject submitted, int expected, JSONArray rows, JSONArray ids) throws Exception {
        return matchPoint(submitted, expected, rows, ids, id -> 0);
    }

    static long matchPoint(JSONObject submitted, int expected, JSONArray rows, JSONArray ids,
                           RecoverySelection.Files photos) throws Exception {
        if (expected < 0 || expected > MAX_ROWS || rows.length() != expected || ids.length() != expected)
            throw new JSONException("Incomplete point selection");
        verifyPoint(submitted);
        JSONObject fields = submitted.getJSONObject("fields");
        Set<Long> remaining = new HashSet<>();
        for (int i = 0; i < ids.length(); i++) remaining.add(UploadOperationJournal.serverId(ids.getJSONObject(i)));
        RecoverySelection selection = new RecoverySelection();
        for (int i = 0; i < rows.length(); i++) {
            NgwSyncIo.checkInterrupted();
            JSONObject row = rows.getJSONObject(i);
            long id = UploadOperationJournal.serverId(row);
            if (!remaining.remove(id)) throw new JSONException("Changed or repeated point identity");
            verifyPoint(row);
            JSONObject remote = row.getJSONObject("fields");
            for (Iterator<String> keys = fields.keys(); keys.hasNext();) {
                String key = keys.next();
                Object sent = fields.get(key), actual = remote.get(key);
                if (sent != JSONObject.NULL && actual != JSONObject.NULL
                        && !(sent instanceof Number && actual instanceof Number)
                        && sent.getClass() != actual.getClass())
                    throw new JSONException("Unexpected business field type");
            }
            selection.consider(submitted, row, id, photos);
        }
        return selection.id();
    }

    interface ByteCheck { boolean matches(long id) throws Exception; }

    long attachment(long feature, AttachItem submitted, ByteCheck check) throws Exception {
        String url = NGWUtil.getFeaturesUrl(account.url, resource) + feature + "?extensions=attachment&geom=no&fields=";
        JSONObject parent = new JSONObject(read(url, 1024 * 1024));
        if (UploadOperationJournal.serverId(parent) != feature) throw new JSONException("Wrong attachment parent");
        JSONObject extensions = parent.getJSONObject("extensions");
        Object items = extensions.get("attachment");
        JSONArray embedded = items == JSONObject.NULL ? new JSONArray() : extensions.getJSONArray("attachment");
        JSONArray listed = new JSONArray(read(NGWUtil.getFeatureAttachmentUrl(account.url, resource, feature), 1024 * 1024));
        return matchAttachment(submitted, embedded, listed, check);
    }

    static long matchAttachment(AttachItem submitted, JSONArray embedded, JSONArray listed, ByteCheck check)
            throws Exception {
        if (embedded.length() != listed.length()) throw new JSONException("Incomplete attachment list");
        java.util.Map<Long,JSONObject> remaining = new java.util.HashMap<>();
        for (int i = 0; i < listed.length(); i++) {
            JSONObject item = listed.getJSONObject(i);
            if (remaining.put(UploadOperationJournal.serverId(item), item) != null)
                throw new JSONException("Repeated attachment identity");
        }
        long match = ABSENT;
        for (int i = 0; i < embedded.length(); i++) {
            JSONObject item = embedded.getJSONObject(i);
            long id = UploadOperationJournal.serverId(item);
            JSONObject other = remaining.remove(id);
            if (other == null || !(item.get("name") instanceof String) || !item.get("name").equals(other.get("name"))
                    || !description(item).equals(description(other))) throw new JSONException("Inconsistent attachment");
            String description = submitted.getDescription();
            if (item.getString("name").equals(submitted.getDisplayName())
                    && description(item).equals(description == null ? "" : description)
                    && check.matches(id) && (match == ABSENT || id < match)) match = id;
        }
        return match;
    }

    private static String description(JSONObject item) throws JSONException {
        Object description = item.get("description");
        if (description == JSONObject.NULL) return "";
        if (!(description instanceof String)) throw new JSONException("Invalid attachment description");
        return (String) description;
    }
}
