package com.nextgis.maplib.util;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import com.nextgis.maplib.datasource.Feature;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import static com.nextgis.maplib.util.Constants.*;

/**
 * A server-assigned FID may already belong to an unrelated local row or folder. Only a
 * durable creation acknowledgement can introduce a translation. The ordinary case has
 * no table and uses identical IDs. The workspace, layer and account fingerprint must match.
 */
public final class LegacyUploadLinks {
    private static final String TABLE = "ngm_upload_links_230";
    private final Map<Long,Long> byServer = new HashMap<>();
    private final Map<Long,Long> byLocal = new HashMap<>();
    private LegacyUploadLinks() { }

    private static boolean exists(SQLiteDatabase db) {
        try (Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
                new String[]{TABLE})) { return c.moveToFirst(); }
    }

    public static LegacyUploadLinks load(SQLiteDatabase db, String layer, Supplier<String> target) {
        LegacyUploadLinks result = new LegacyUploadLinks();
        if (!exists(db)) return result;
        try (Cursor rows = db.query(TABLE, new String[]{"local_id","server_id","target"},
                "layer=? AND active=1",new String[]{layer},null,null,null)) {
            String expected = null;
            while (rows.moveToNext()) {
                if (expected == null) expected = target.get();
                if (expected == null || !expected.equals(rows.getString(2)))
                    throw new SQLiteException("A separate upload link belongs to another owner");
                long local=rows.getLong(0), remote=rows.getLong(1);
                if (local < MIN_LOCAL_FEATURE_ID || remote < 0 || local == remote
                        || result.byServer.put(remote,local) != null || result.byLocal.put(local,remote) != null)
                    throw new SQLiteException("Ambiguous upload link");
            }
        }
        return result;
    }

    public boolean empty() { return byLocal.isEmpty(); }
    public boolean displaced(long local) { return byServer.containsKey(local) && !byLocal.containsKey(local); }
    public boolean separate(long local, long server) { return byLocal.getOrDefault(local,-1L) == server && server >= 0; }

    /** Never let the previous occupant update/delete the newly created object. */
    public long server(long local) {
        if (displaced(local)) throw new SQLiteException("Occupied FID is owned by another local feature");
        return byLocal.getOrDefault(local,local);
    }

    public void translate(Feature feature) {
        if (feature == null || empty()) return;
        long remote = feature.getId();
        Long local = byServer.get(remote);
        if (local != null) feature.setId(local);
        else if (byLocal.containsKey(remote))
            throw new SQLiteException("Incoming FID would replace a separate field copy");
    }

    /** Existing, unrelated rows are immutable until their own saved edits are copied.
     * Only enroll their ready operations. Never reclassify drafts or a new edit to the linked copy. */
    public void protectOccupied(SQLiteDatabase db, String layer, String changes, String target) {
        if (empty()) return;
        LayerDatabaseTransaction.run(db, () -> {
            for (long id : byServer.keySet()) {
                if (!displaced(id)) continue;
                boolean parent=false, needsParent=false;
                java.util.List<Long> ready=new java.util.ArrayList<>();
                try (Cursor rows=db.query(changes,new String[]{FIELD_ID,FIELD_OPERATION,FIELD_ATTACH_OPERATION},
                        FIELD_FEATURE_ID+"=? AND "+FeatureChanges.getReadySelectionForSync(changes),
                        new String[]{Long.toString(id)},null,null,null)) {
                    while (rows.moveToNext()) {
                        int flags=rows.getInt(1);
                        if ((flags & CHANGE_OPERATION_ATTACH)==0) parent=true;
                        else if ((rows.getInt(2)&CHANGE_OPERATION_DELETE)==0) needsParent=true;
                        ready.add(rows.getLong(0));
                    }
                }
                if (ready.isEmpty() || FeatureSaveJournal.isUploadHeld(db,layer,id)) continue;
                if (needsParent && !parent) {
                    try (Cursor local = db.query(layer,new String[]{FIELD_ID},FIELD_ID+"=?",
                            new String[]{Long.toString(id)},null,null,null)) {
                        if (local.moveToFirst()) ready.add(FeatureChanges.add(db, changes, id, CHANGE_OPERATION_CHANGED));
                    }
                }
                for (long row : ready) LegacyUploadStore.follow(db,layer,changes,row,target);
            }
            return null;
        });
    }

    /** Reuse the same local slot after a process death between folder move and SQLite commit. */
    public static long reserved(SQLiteDatabase db, UploadOperationJournal.Entry entry) {
        if (!exists(db)) return -1;
        try (Cursor row=db.query(TABLE,new String[]{"local_id","server_id","target"},
                "layer=? AND token=?",new String[]{entry.layer,entry.id},null,null,null)) {
            if (!row.moveToFirst()) return -1;
            if (row.getLong(1)!=entry.remoteId || !entry.target.equals(row.getString(2)))
                throw new SQLiteException("Separate upload identity changed");
            return row.getLong(0);
        }
    }

    public static void reserve(SQLiteDatabase db, UploadOperationJournal.Entry entry, long local) {
        if (!db.inTransaction() || local<MIN_LOCAL_FEATURE_ID || local==entry.remoteId
                || entry.remoteId<0 || !UploadOperationJournal.ACCEPTED.equals(entry.state)
                || !LegacyUploadStore.contains(db,entry.layer,entry.id))
            throw new SQLiteException("A confirmed creation and an upgrade snapshot are required");
        db.execSQL("CREATE TABLE IF NOT EXISTS "+TABLE+" (layer TEXT NOT NULL, token TEXT NOT NULL,"
                +" target TEXT NOT NULL, local_id INTEGER NOT NULL, server_id INTEGER NOT NULL,"
                +" active INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(layer,token),"
                +" UNIQUE(layer,local_id), UNIQUE(layer,server_id))");
        db.execSQL("INSERT INTO "+TABLE+" (layer,token,target,local_id,server_id) VALUES(?,?,?,?,?)",
                new Object[]{entry.layer,entry.id,entry.target,local,entry.remoteId});
    }

    public static void activate(SQLiteDatabase db,UploadOperationJournal.Entry entry,long local) {
        if (!db.inTransaction() || reserved(db,entry)!=local) throw new SQLiteException("Missing local link");
        db.execSQL("UPDATE "+TABLE+" SET active=1 WHERE layer=? AND token=?",new Object[]{entry.layer,entry.id});
        LegacyUploadStore.outcome(db,entry,entry.remoteId,"separate_link");
    }

    public static void forgetLayer(SQLiteDatabase db,String layer) {
        if (exists(db)) db.delete(TABLE,"layer=?",new String[]{layer});
    }
}
