package com.nextgis.maplib.util;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

/** A selection is a destination, never an acknowledgement. Keep it across retry and remap. */
public final class UploadRecoveryJournal {
    private UploadRecoveryJournal() { }

    private static final String PINS = "ngm_upload_recovery_destinations";
    private static final String COPIES = "ngm_upload_conflict_copies";
    private static final String HISTORY = "ngm_upload_recovery_versions";

    private static boolean exists(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
                new String[]{PINS})) {
            return c.moveToFirst();
        }
    }

    public static long selected(SQLiteDatabase db, UploadOperationJournal.Entry entry) {
        if (!exists(db)) return -1;
        try (Cursor c = db.rawQuery("SELECT layer,target,source,local_id,remote_id FROM " + PINS
                + " WHERE operation_id=?", new String[]{entry.id})) {
            if (!c.moveToFirst()) return -1;
            if (!entry.layer.equals(c.getString(0)) || !entry.target.equals(c.getString(1))
                    || !UploadTransactionJournal.sha256(entry.payload).equals(c.getString(2))
                    || entry.featureId != c.getLong(3))
                throw new SQLiteException("Recovery source or destination changed");
            return c.getLong(4);
        }
    }

    public static boolean pending(SQLiteDatabase db, String layer, long remote) {
        if (!exists(db)) return false;
        try (Cursor c = db.rawQuery("SELECT 1 FROM " + PINS + " p JOIN ngm_upload_receipts r"
                + " ON r.operation_id=p.operation_id AND r.layer=p.layer WHERE p.layer=? AND p.remote_id=?"
                + " AND r.state<>? LIMIT 1", new String[]{layer, Long.toString(remote), UploadOperationJournal.CONFIRMED})) {
            return c.moveToFirst();
        }
    }

    /** Caller checks live queue, account, flags and payload inside this same SQLite transaction. */
    public static void select(SQLiteDatabase db, UploadOperationJournal.Entry entry, long remote) {
        if (!db.inTransaction() || remote < 0 || !("create".equals(entry.operation) || "update".equals(entry.operation)))
            throw new SQLiteException("Invalid recovery destination");
        db.execSQL("CREATE TABLE IF NOT EXISTS " + PINS + " (operation_id TEXT PRIMARY KEY,layer TEXT NOT NULL,"
                + "target TEXT NOT NULL,source TEXT NOT NULL,local_id INTEGER NOT NULL,remote_id INTEGER NOT NULL)");
        if (office(db,entry) == remote) throw new SQLiteException("Office version is not the field copy");
        long prior = selected(db, entry);
        if (prior >= 0) {
            if (prior != remote) throw new SQLiteException("Cannot switch recovery destination");
            return;
        }
        db.execSQL("INSERT INTO " + PINS + " VALUES (?,?,?,?,?,?)", new Object[]{entry.id, entry.layer, entry.target,
                UploadTransactionJournal.sha256(entry.payload), entry.featureId, remote});
    }

    /** A conflict copy is a separate destination. A previous office object must never
     * win the search for the new copy, including after a lost HTTP response. */
    public static void preserveOffice(SQLiteDatabase db, UploadOperationJournal.Entry entry, long remote, String item) {
        if (!db.inTransaction() || remote < 0 || selected(db,entry) >= 0 || item == null)
            throw new SQLiteException("Cannot change an existing destination");
        db.execSQL("CREATE TABLE IF NOT EXISTS " + COPIES + " (operation_id TEXT PRIMARY KEY,"
                + "layer TEXT NOT NULL,target TEXT NOT NULL,source TEXT NOT NULL,local_id INTEGER NOT NULL,"
                + "office_id INTEGER NOT NULL,original TEXT NOT NULL)");
        db.execSQL("INSERT OR IGNORE INTO " + COPIES + " VALUES (?,?,?,?,?,?,?)", new Object[]{
                entry.id,entry.layer,entry.target,UploadTransactionJournal.sha256(entry.payload),
                entry.featureId,remote,item});
        if (office(db,entry) != remote) throw new SQLiteException("Conflicting original destination");
    }

    public static long office(SQLiteDatabase db, UploadOperationJournal.Entry entry) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
                new String[]{COPIES})) {
            if (!c.moveToFirst()) return -1;
        }
        try (Cursor c = db.rawQuery("SELECT layer,target,source,local_id,office_id FROM " + COPIES
                + " WHERE operation_id=?",new String[]{entry.id})) {
            if (!c.moveToFirst()) return -1;
            if (!entry.layer.equals(c.getString(0)) || !entry.target.equals(c.getString(1))
                    || !UploadTransactionJournal.sha256(entry.payload).equals(c.getString(2))
                    || entry.featureId != c.getLong(3))
                throw new SQLiteException("Conflict operation changed");
            return c.getLong(4);
        }
    }

    /** Retain the complete prior item, including server metadata, before a conditional update. */
    public static void retain(SQLiteDatabase db, UploadOperationJournal.Entry entry, long remote, String item) {
        if (!db.inTransaction() || remote < 0 || selected(db, entry) != remote || item == null)
            throw new SQLiteException("Recovery history has no destination");
        db.execSQL("CREATE TABLE IF NOT EXISTS " + HISTORY + " (operation_id TEXT NOT NULL,"
                + "sha256 TEXT NOT NULL,original TEXT NOT NULL,saved INTEGER NOT NULL,PRIMARY KEY(operation_id,sha256))");
        db.execSQL("INSERT OR IGNORE INTO " + HISTORY + " VALUES (?,?,?,?)",
                new Object[]{entry.id, UploadTransactionJournal.sha256(item), item, System.currentTimeMillis()});
    }
}
