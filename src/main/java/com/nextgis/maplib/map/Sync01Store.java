package com.nextgis.maplib.map;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import com.nextgis.maplib.datasource.Feature;
import com.nextgis.maplib.datasource.Field;
import com.nextgis.maplib.util.Constants;
import com.nextgis.maplib.util.LayerUtil;
import com.nextgis.maplib.util.NgwSyncIo;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.TreeMap;

/**
 * One replaceable proof per physical SQLite table, never an upload ACK or history cursor.
 * A row alone has no authority. Recheck its seal, owner, schema epoch, queue and full content.
 * DDL anywhere in this workspace can cost one extra full read, including drop/recreate.
 * No trigger dependency on this optional table for older clients.
 */
final class Sync01Store {
    static final String TABLE = "lisa_sync01_v1";
    private static final String CREATE = "CREATE TABLE IF NOT EXISTS " + TABLE
            + " (layer TEXT PRIMARY KEY NOT NULL, scope TEXT NOT NULL, marker TEXT NOT NULL,"
            + " selected INTEGER NOT NULL, ids TEXT NOT NULL, content TEXT NOT NULL,"
            + " epoch INTEGER NOT NULL, seal TEXT NOT NULL)";
    private final SQLiteDatabase db;
    private final String layer, changes, attachments, scope, projection;
    private final String[] columns;
    private final TreeMap<Long, byte[]> incoming = new TreeMap<>();
    private final MessageDigest row = sha();
    private String before;
    private boolean valid = true;

    Sync01Store(SQLiteDatabase db, NGWVectorLayer owner, String identity) {
        this.db = db;
        layer = owner.getPath().getName();
        changes = owner.getChangeTableName();
        attachments = owner.getAttachmentsTableName();
        scope = hash("sync01/1", identity);
        List<Field> fields = owner.getFields();
        columns = new String[fields.size() + 2];
        columns[0] = Constants.FIELD_ID;
        columns[1] = Constants.FIELD_GEOM;
        int i = 2;
        for (Field f : fields) columns[i++] = LayerUtil.unwrapQuotation(f.getName());
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int n = 0; n < columns.length; n++) {
            if (n > 0) sql.append(',');
            sql.append("t.").append(quote(columns[n]));
        }
        projection = sql + " FROM " + quote(layer) + " AS t ORDER BY t." + quote(columns[0]);
    }

    private static String quote(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static void number(MessageDigest digest, long n) {
        for (int shift = 56; shift >= 0; shift -= 8) digest.update((byte)(n >>> shift));
    }

    private static void bytes(MessageDigest digest, byte[] b) {
        number(digest, b.length);
        digest.update(b);
    }

    private static String hex(MessageDigest digest) {
        char[] result = new char[64];
        int i = 0;
        for (byte b : digest.digest()) {
            result[i++] = Character.forDigit((b & 255) >>> 4, 16);
            result[i++] = Character.forDigit(b & 15, 16);
        }
        return new String(result);
    }

    static String hash(String... parts) {
        MessageDigest digest = sha();
        for (String part : parts) bytes(digest, part.getBytes(StandardCharsets.UTF_8));
        return hex(digest);
    }

    private void real(double value) {
        row.update((byte)Cursor.FIELD_TYPE_FLOAT);
        number(row, Double.doubleToLongBits(value == 0 ? 0 : value));
    }

    // Only fixed-size hashes survive the streamed scan. Compare the actual Android representation,
    // including nulls, exact numbers and the original geometry (not derived zoom caches).
    void accept(Feature feature) {
        if (!valid) return;
        if (incoming.size() >= 50000 || feature == null || !feature.getAttachments().isEmpty()) {
            valid = false;
            return;
        }
        ContentValues values = feature.getContentValues(true);
        if (values.size() != columns.length || values.get(columns[1]) == null) valid = false;
        row.reset();
        for (String column : columns) {
            if (!values.containsKey(column)) valid = false;
            Object v = values.get(column);
            if (v == null) row.update((byte)Cursor.FIELD_TYPE_NULL);
            else if (v instanceof byte[]) {
                row.update((byte)Cursor.FIELD_TYPE_BLOB);
                bytes(row, (byte[])v);
            } else if (v instanceof String) {
                row.update((byte)Cursor.FIELD_TYPE_STRING);
                bytes(row, ((String)v).getBytes(StandardCharsets.UTF_8));
            } else if (v instanceof Double || v instanceof Float) real(((Number)v).doubleValue());
            else if (v instanceof Long || v instanceof Integer) {
                row.update((byte)Cursor.FIELD_TYPE_INTEGER);
                number(row, ((Number)v).longValue());
            } else valid = false;
        }
        if (incoming.put(feature.getId(), row.digest()) != null) valid = false;
    }

    private String local() throws InterruptedIOException {
        MessageDigest digest = sha();
        try (Cursor c = db.rawQuery(projection, null)) {
            while (c.moveToNext()) {
                NgwSyncIo.checkInterrupted();
                row.reset();
                for (int i = 0; i < columns.length; i++) {
                    int type = c.getType(i);
                    if (type == Cursor.FIELD_TYPE_FLOAT) { real(c.getDouble(i)); continue; }
                    row.update((byte)type);
                    switch (type) {
                        case Cursor.FIELD_TYPE_INTEGER: number(row, c.getLong(i)); break;
                        case Cursor.FIELD_TYPE_STRING: bytes(row, c.getString(i).getBytes(StandardCharsets.UTF_8)); break;
                        case Cursor.FIELD_TYPE_BLOB: bytes(row, c.getBlob(i)); break;
                        case Cursor.FIELD_TYPE_NULL: break;
                        default: throw new IllegalStateException("Unexpected SQLite type");
                    }
                }
                digest.update(row.digest());
            }
        }
        return hex(digest);
    }

    // A collision with a legacy table or an incomplete migration must not make ordinary
    // features unreadable. Never alter, drop or reinterpret an unrecognized table.
    private static String schema(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery("SELECT sql FROM sqlite_master WHERE name=? COLLATE NOCASE",
                new String[]{TABLE})) {
            if (!c.moveToFirst()) return "missing";
            return CREATE.replace(" IF NOT EXISTS", "").equals(c.getString(0)) ? "ok" : "incompatible";
        }
    }

    static boolean pending(SQLiteDatabase db, String table) {
        return DatabaseUtils.longForQuery(db, "SELECT EXISTS(SELECT 1 FROM " + quote(table) + ")", null) != 0;
    }

    private long epoch() {
        return DatabaseUtils.longForQuery(db, "PRAGMA schema_version", null);
    }

    private String seal(String marker, long count, String ids, String content, long epoch) {
        return hash(layer, scope, marker, Long.toString(count), ids, content, Long.toString(epoch));
    }

    // An unlocked candidate is diagnostic only. Never replace its pre-download
    // fingerprint on a failed second check: the full apply still needs that guard.
    String inspect(Sync01Shadow.Snapshot global) throws InterruptedIOException {
        before = local();
        return inspect(global, before, false);
    }

    boolean confirmedFull(SQLiteDatabase writer, Sync01Shadow.Snapshot global) throws InterruptedIOException {
        return writer == db && db.inTransaction() && global != null && before != null
                && "candidate".equals(inspect(global, local(), true));
    }

    private String inspect(Sync01Shadow.Snapshot global, String actual, boolean full) {
        if (pending(db, changes)) return "pending";
        if (pending(db, attachments)) return "attachments";
        String status = schema(db);
        if (!"ok".equals(status)) return status;
        try (Cursor c = db.rawQuery("SELECT scope,marker,selected,ids,content,epoch,seal FROM "
                + TABLE + " WHERE layer=?", new String[]{layer})) {
            if (!c.moveToFirst()) return "missing";
            if (!scope.equals(c.getString(0))) return "scope";
            String marker = c.getString(1), ids = c.getString(3), content = c.getString(4);
            long count = c.getLong(2), schema = c.getLong(5);
            if (marker == null || ids == null || content == null || count < 0
                    || !seal(marker, count, ids, content, schema).equals(c.getString(6))) return "corrupt";
            if (epoch() != schema) return "schema";
            if (!before.equals(content) || !actual.equals(content)) return "local";
            if (global == null) return "unavailable";
            if (full && (count != global.rows || !ids.equals(global.idsHash))) return "selection";
            return "sync01_match".equals(global.compare(marker, global.rows, 0, false)) ? "candidate" : "server";
        }
    }

    // The delete plan and backup were prepared outside the writer transaction.
    // Do not reconcile an edit queued meanwhile, even a TEMP, attachment or delete flag.
    void requireUnchanged() throws InterruptedIOException {
        if (!db.inTransaction() || pending(db, changes) || before == null || !before.equals(local()))
            throw new java.util.ConcurrentModificationException("Local snapshot or outbox changed");
    }

    static boolean invalidate(SQLiteDatabase db, String layer) {
        if (!db.inTransaction()) throw new IllegalStateException("Snapshot transaction required");
        return "ok".equals(schema(db)) && db.delete(TABLE, "layer=?", new String[]{layer}) > 0;
    }

    String publish(Sync01Shadow.Snapshot global, Sync01Shadow.Snapshot selection)
            throws InterruptedIOException {
        if (!db.inTransaction()) throw new IllegalStateException("Snapshot transaction required");
        if (!valid || incoming.size() != selection.rows) return "incomplete";
        if (pending(db, changes) || pending(db, attachments)) return "pending";
        MessageDigest expected = sha();
        for (byte[] value : incoming.values()) expected.update(value);
        String actual = local();
        if (!actual.equals(hex(expected))) return "readback";
        if ("incompatible".equals(schema(db))) return "incompatible";
        db.execSQL(CREATE);
        long schema = epoch();
        String marker = global.encode();
        db.execSQL("INSERT INTO " + TABLE + " (layer,scope,marker,selected,ids,content,epoch,seal)"
                + " VALUES(?,?,?,?,?,?,?,?)", new Object[]{layer, scope, marker, selection.rows,
                selection.idsHash, actual, schema, seal(marker, selection.rows, selection.idsHash, actual, schema)});
        return "saved";
    }
}
