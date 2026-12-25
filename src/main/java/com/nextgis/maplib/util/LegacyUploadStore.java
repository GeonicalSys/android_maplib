package com.nextgis.maplib.util;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.nextgis.maplib.util.Constants.*;

/**
 * One cutover per physical project database. Never infer the cohort from app preferences,
 * row numbers, wall clock time or a user's setting for future conflicts. The raw table
 * copies keep SQLite NULLs, original geometry blobs and fields unknown to an older server.
 */
public final class LegacyUploadStore {
    private static final String TABLE = "ngm_upload_upgrade_230";
    private static final String SNAPSHOT = "ngm_upload_original_230_";
    private LegacyUploadStore() {}

    private static String quote(String name) { return "\"" + name.replace("\"", "\"\"") + "\""; }
    private static boolean exists(SQLiteDatabase db, String name) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", new String[]{name})) {
            return c.moveToFirst();
        }
    }

    public static void capture(SQLiteDatabase db) {
        if (db.isReadOnly() || exists(db, TABLE)) return;
        LayerDatabaseTransaction.run(db, () -> {
            if (exists(db, TABLE)) return null;
            List<String> layers = new ArrayList<>();
            try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name GLOB ?",
                    new String[]{"*" + CHANGES_NAME_POSTFIX})) {
                while (c.moveToNext()) {
                    String name = c.getString(0);
                    layers.add(name.substring(0, name.length() - CHANGES_NAME_POSTFIX.length()));
                }
            }
            db.execSQL("CREATE TABLE " + TABLE + " (layer TEXT NOT NULL, token TEXT NOT NULL,"
                    + " change_id INTEGER NOT NULL, original_feature INTEGER NOT NULL, original_attachment INTEGER NOT NULL,"
                    + " flags INTEGER NOT NULL, attachment_flags INTEGER NOT NULL, target TEXT,"
                    + " prior_state TEXT, prior_reason TEXT, prior_payload TEXT, prior_remote INTEGER,"
                    + " attempts INTEGER NOT NULL DEFAULT 0, last_start INTEGER NOT NULL DEFAULT 0,"
                    + " accepted INTEGER NOT NULL DEFAULT -1, outcome TEXT NOT NULL DEFAULT 'pending',"
                    + " PRIMARY KEY(layer,token))");
            for (String layer : layers) captureLayer(db, layer);
            return null;
        });
    }

    /** Called only at the database boundary, before a new operation can reuse a row. */
    static void captureLayer(SQLiteDatabase db, String layer) {
        String table = layer + CHANGES_NAME_POSTFIX;
        Set<String> columns = new HashSet<>();
        try (Cursor c = db.rawQuery("PRAGMA table_info(" + quote(table) + ")", null)) {
            while (c.moveToNext()) columns.add(c.getString(1));
        }
        if (!columns.containsAll(Arrays.asList(FIELD_ID, FIELD_FEATURE_ID, FIELD_ATTACH_ID,
                FIELD_OPERATION, FIELD_ATTACH_OPERATION))) return;
        String where = FeatureChanges.getReadySelectionForSync(table);
        List<Long> rows = new ArrayList<>();
        try (Cursor c = db.query(table, new String[]{FIELD_ID, FIELD_FEATURE_ID}, where,
                null, null, null, FIELD_ID)) {
            while (c.moveToNext()) {
                if (!FeatureSaveJournal.isUploadHeld(db, layer, c.getLong(1))) rows.add(c.getLong(0));
            }
        }
        if (rows.isEmpty()) return;
        FeatureChanges.ensureOperationIdentity(db, table);
        boolean receipts = exists(db, "ngm_upload_receipts");
        for (long record : rows) {
            String id = FeatureChanges.bindOperationId(db, table, record);
            String prior = receipts ? "r.target,r.state,r.reason,r.payload,r.remote_id" : "NULL,NULL,NULL,NULL,NULL";
            String join = receipts ? " LEFT JOIN ngm_upload_receipts r ON r.layer=? AND r.operation_id=q."
                    + FeatureChanges.OPERATION_UUID : "";
            db.execSQL("INSERT INTO " + TABLE + "(layer,token,change_id,original_feature,original_attachment,"
                            + "flags,attachment_flags,target,prior_state,prior_reason,prior_payload,prior_remote)"
                            + " SELECT ?,q." + FeatureChanges.OPERATION_UUID + ",q." + FIELD_ID + ",q." + FIELD_FEATURE_ID
                            + ",coalesce(q." + FIELD_ATTACH_ID + ",-1),q." + FIELD_OPERATION + ",coalesce(q."
                            + FIELD_ATTACH_OPERATION + ",0)," + prior + " FROM " + quote(table) + " q" + join
                            + " WHERE q." + FIELD_ID + "=? AND q." + FeatureChanges.OPERATION_UUID + "=?",
                    receipts ? new Object[]{layer, layer, record, id} : new Object[]{layer, record, id});
        }
        if (exists(db, layer)) {
            db.execSQL("CREATE TABLE " + quote(SNAPSHOT + layer) + " AS SELECT * FROM " + quote(layer)
                    + " WHERE " + FIELD_ID + " IN (SELECT original_feature FROM " + TABLE + " WHERE layer=?)",
                    new Object[]{layer});
        }
    }

    /** Rebind only the exact old target. All layers are staged in one transaction
     * while the archive is still held. A process restart can repeat this step. */
    public static void adoptArchive(SQLiteDatabase db, String layer, String oldTarget, String target) {
        if (!db.inTransaction() || oldTarget.isEmpty() || target.isEmpty())
            throw new SQLiteException("Invalid archived upload target");
        capture(db);
        String changes = layer + CHANGES_NAME_POSTFIX;
        FeatureChanges.ensureOperationIdentity(db, changes);
        ContentValues binding = new ContentValues();
        binding.put("target", target);
        // Never rewrite frozen history or reinterpret a different server as this one.
        for (String table : Arrays.asList(TABLE, "ngm_upload_receipts", "ngm_upload_transactions",
                "ngm_upload_links_230", "ngm_upload_recovery_destinations", "ngm_upload_conflict_copies")) {
            if (exists(db, table)) db.update(table, binding, "layer=? AND target=?",
                    new String[]{layer, oldTarget});
        }
        List<Long> ready = new ArrayList<>();
        try (Cursor rows = db.query(changes, new String[]{FIELD_ID, FIELD_FEATURE_ID},
                FeatureChanges.getReadySelectionForSync(changes), null, null, null, FIELD_ID)) {
            while (rows.moveToNext()) {
                if (FeatureSaveJournal.isUploadHeld(db, layer, rows.getLong(1)))
                    throw new SQLiteException("Restored operation is owned by an incomplete form");
                ready.add(rows.getLong(0));
            }
        }
        for (long record : ready) {
            String token = FeatureChanges.bindOperationId(db, changes, record);
            UploadOperationJournal.Entry prior = UploadOperationJournal.metadata(db, layer, token);
            if (prior != null && !target.equals(prior.target))
                throw new SQLiteException("Restored receipt changed destination");
            // Even an unsent row in a snapshot may have been delivered since the backup.
            follow(db, layer, changes, record, target);
            bind(db, layer, token, target);
        }
    }

    public static boolean contains(SQLiteDatabase db, String layer, String token) {
        if (token == null || !exists(db, TABLE)) return false;
        try (Cursor c = db.query(TABLE, new String[]{"token"}, "layer=? AND token=?",
                new String[]{layer, token}, null, null, null)) {
            return c.moveToFirst();
        }
    }

    public static boolean pending(SQLiteDatabase db, String layer, String changes) {
        if (!exists(db, TABLE) || !FeatureChanges.hasOperationIdentity(db, changes)) return false;
        try (Cursor c = db.rawQuery("SELECT 1 FROM " + TABLE + " u JOIN " + quote(changes)
                + " q ON q." + FeatureChanges.OPERATION_UUID + "=u.token WHERE u.layer=? LIMIT 1", new String[]{layer})) {
            return c.moveToFirst();
        }
    }

    public static Cursor original(SQLiteDatabase db, String layer, String id) {
        if (!exists(db, SNAPSHOT + layer)) return null;
        return db.query(quote(SNAPSHOT + layer), null, FIELD_ID + "=(SELECT original_feature FROM "
                + TABLE + " WHERE layer=? AND token=? AND prior_state IS NOT 'follow_up')", new String[]{layer,id}, null,null,null);
    }

    public static void bind(SQLiteDatabase db, String layer, String token, String target) {
        ContentValues row = new ContentValues();
        row.put("target", target);
        if (db.update(TABLE, row, "layer=? AND token=? AND (target IS NULL OR target=?)",
                new String[]{layer,token,target}) != 1) throw new SQLiteException("Upgrade destination changed");
    }

    /** Reserve a copy durably before HTTP. A lost reply is always looked up on the next
     * pass, even during backoff. Backoff only limits a new non-idempotent request. */
    public static boolean reserveCopy(SQLiteDatabase db, UploadOperationJournal.Entry entry, long now) {
        if (!db.inTransaction()) throw new SQLiteException("Missing copy transaction");
        try (Cursor c = db.query(TABLE, new String[]{"attempts","last_start","accepted"},
                "layer=? AND token=? AND target=?", new String[]{entry.layer,entry.id,entry.target}, null,null,null)) {
            if (!c.moveToFirst()) throw new SQLiteException("Unbound recovery attempt");
            int attempts = c.getInt(0);
            long age = now - c.getLong(1);
            if (c.getLong(2) >= 0 || attempts > 0 && age >= 0 && age < (10000L << Math.min(attempts - 1,6)))
                return false;
            ContentValues row = new ContentValues();
            row.put("last_start",now);
            row.put("attempts",attempts + 1);
            row.put("outcome","copy_started");
            change(db, entry, row);
            return true;
        }
    }

    private static void change(SQLiteDatabase db, UploadOperationJournal.Entry entry, ContentValues row) {
        if (db.update(TABLE,row,"layer=? AND token=? AND target=?",
                new String[]{entry.layer,entry.id,entry.target}) != 1) throw new SQLiteException("Recovery row changed");
    }

    public static void outcome(SQLiteDatabase db, UploadOperationJournal.Entry entry, long accepted, String reason) {
        ContentValues row = new ContentValues();
        row.put("outcome",reason);
        row.put("accepted",accepted);
        change(db,entry,row);
    }

    public static boolean attempted(SQLiteDatabase db, UploadOperationJournal.Entry entry) {
        try (Cursor c = db.query(TABLE,new String[]{"attempts"},"layer=? AND token=?",
                new String[]{entry.layer,entry.id},null,null,null)) {
            return c.moveToFirst() && c.getLong(0) > 0;
        }
    }

    public static boolean waitingForSchema(SQLiteDatabase db, UploadOperationJournal.Entry entry) {
        try (Cursor c = db.query(TABLE,new String[]{"outcome"},"layer=? AND token=?",
                new String[]{entry.layer,entry.id},null,null,null)) {
            return c.moveToFirst() && "waiting_for_schema".equals(c.getString(0));
        }
    }

    public static void deferFields(SQLiteDatabase db, UploadOperationJournal.Entry accepted, String changes) {
        long record = FeatureChanges.add(db,changes,accepted.featureId,CHANGE_OPERATION_CHANGED);
        follow(db,accepted.layer,changes,record,accepted.target);
        UploadOperationJournal.Entry remainder = UploadOperationJournal.prepareReview(db,accepted.layer,changes,
                record,accepted.featureId,-1,"update",accepted.target,() -> accepted.payload,record);
        UploadOperationJournal.state(db,remainder,UploadOperationJournal.RETRY_PENDING,-1,"upgrade_schema_pending");
        outcome(db,remainder,-1,"waiting_for_schema");
    }

    public static long originalFeature(SQLiteDatabase db, UploadOperationJournal.Entry entry) {
        try (Cursor c = db.query(TABLE,new String[]{"original_feature"},"layer=? AND token=? AND target=?",
                new String[]{entry.layer,entry.id,entry.target},null,null,null)) {
            if (!c.moveToFirst()) throw new SQLiteException("Missing recovery binding");
            return c.getLong(0);
        }
    }

    /** Include later saved edits which depend on this particular copy. They don't share
     * the original's ACK, nor the raw data snapshot of a different operation. */
    public static void follow(SQLiteDatabase db, String layer, String changes, long record, String target) {
        if (!db.inTransaction()) throw new SQLiteException("Missing follow-up transaction");
        String token = FeatureChanges.bindOperationId(db, changes, record);
        if (contains(db, layer, token)) return;
        db.execSQL("INSERT INTO " + TABLE + "(layer,token,change_id,original_feature,original_attachment,"
                        + "flags,attachment_flags,target,prior_state,outcome)"
                        + " SELECT ?,?,q." + FIELD_ID + ",q." + FIELD_FEATURE_ID + ",q." + FIELD_ATTACH_ID
                        + ",q." + FIELD_OPERATION + ",q." + FIELD_ATTACH_OPERATION + ",?,'follow_up','later_version' FROM "
                        + quote(changes) + " q WHERE q." + FIELD_ID + "=? AND q." + FeatureChanges.OPERATION_UUID + "=?",
                new Object[]{layer,token,target,record,token});
    }

    /** Bind a later edit to a proven local baseline before the parent ID is remapped. */
    public static void rememberBaseline(SQLiteDatabase db, String layer, String changes,
                                        long record, String target, String payload) {
        if (!db.inTransaction()) throw new SQLiteException("Missing follow-up transaction");
        String token = FeatureChanges.operationId(db,changes,record);
        ContentValues values = new ContentValues();
        values.put("prior_payload",payload);
        db.update(TABLE,values,"layer=? AND token=? AND target=? AND prior_state='follow_up' AND prior_payload IS NULL",
                new String[]{layer,token,target});
    }

    public static String baseline(SQLiteDatabase db, UploadOperationJournal.Entry entry) {
        try (Cursor c = db.query(TABLE,new String[]{"prior_payload"},
                "layer=? AND token=? AND target=? AND prior_state='follow_up'",
                new String[]{entry.layer,entry.id,entry.target},null,null,null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    public static void remap(SQLiteDatabase db, UploadOperationJournal.Entry entry, long local) {
        if (!contains(db, entry.layer, entry.id) || local == entry.featureId) return;
        // The receipt for the feature stays bound to its initial local ID. Only still
        // queued dependent receipts in this same database/layer may follow the move.
        ContentValues values = new ContentValues();
        values.put("feature_id", local);
        db.update("ngm_upload_receipts",values,"layer=? AND target=? AND feature_id=? AND operation_id<>? "
                + "AND operation_id IN (SELECT " + FeatureChanges.OPERATION_UUID + " FROM "
                + quote(entry.layer + CHANGES_NAME_POSTFIX) + " WHERE " + FIELD_FEATURE_ID + "=?)",
                new String[]{entry.layer,entry.target,Long.toString(entry.featureId),entry.id,Long.toString(local)});
    }
}
