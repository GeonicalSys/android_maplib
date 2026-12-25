package com.nextgis.maplib.map;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import com.nextgis.maplib.util.LayerDatabaseTransaction;
import com.nextgis.maplib.util.UploadOperationJournal;
import com.nextgis.maplib.util.UploadRecoveryJournal;
import java.io.File;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, manifest=Config.NONE)
public class AutomaticRecoveryTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test public void completeFileEvidenceBeatsLowerIdAndIncompleteResponsesNeverSelect() throws Exception {
        JSONObject submitted = new JSONObject().put("geom","POINT (1 2)").put("fields",new JSONObject().put("n",0));
        JSONArray rows = new JSONArray(), ids = new JSONArray();
        for (int id : new int[]{75,1,29}) {
            rows.put(new JSONObject(submitted.toString()).put("id", id));
            ids.put(new JSONObject().put("id", id));
        }
        assertEquals(29, FieldUploadRecovery.matchPoint(submitted,3,rows,ids,id -> id == 29 ? 2 : 1));
        assertEquals(1, FieldUploadRecovery.matchPoint(submitted,3,rows,ids));
        rows.put(2, rows.get(0));
        assertThrows(org.json.JSONException.class, () -> FieldUploadRecovery.matchPoint(submitted,3,rows,ids));
    }

    @Test public void matchingPhotoOutweighsAFieldEditedInTheOffice() throws Exception {
        JSONObject submitted = new JSONObject().put("geom","POINT (1 2)").put("fields",
                new JSONObject().put("number",2).put("label","A"));
        JSONObject first = new JSONObject(submitted.toString()).put("id",10);
        JSONObject second = new JSONObject(submitted.toString()).put("id",20);
        second.getJSONObject("fields").put("label","office");
        JSONArray rows = new JSONArray().put(first).put(second);
        assertEquals(20, FieldUploadRecovery.matchPoint(submitted,2,rows,rows,id -> id == 20 ? 1 : 0));
        first.put("geom","POINT (10 20)");
        JSONArray moved = new JSONArray().put(first);
        // A complete search at the original coordinates may recreate a point moved in the office.
        assertEquals(FieldUploadRecovery.ABSENT, FieldUploadRecovery.matchPoint(submitted,1,moved,moved));
        assertThrows(org.json.JSONException.class, () -> FieldUploadRecovery.matchPoint(submitted,2,moved,moved));
    }

    @Test public void barePointIsValidButOrphanedPhotoIsNotAnEmptySet() throws Exception {
        File layer = temp.newFolder("layer");
        assertTrue(com.nextgis.maplib.util.UploadAttachmentRemap.localFiles(layer,10).isEmpty());
        File dir = new File(layer,"10");
        assertTrue(dir.mkdir());
        assertTrue(new File(dir,"27").createNewFile());
        assertThrows(java.io.IOException.class, () -> com.nextgis.maplib.util.UploadAttachmentRemap.localFiles(layer,10));
    }

    @Test public void originalCanNeverBeSelectedAsItsOwnConflictCopy() throws Exception {
        File file = new File(temp.getRoot(),"conflict.sqlite");
        String id;
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file,null)) {
            db.execSQL("CREATE TABLE points_changes(_id INTEGER PRIMARY KEY,feature_id INTEGER,"
                    + "operation INTEGER,attach_id INTEGER,attach_operation INTEGER)");
            db.execSQL("INSERT INTO points_changes VALUES(1,19,2,-1,0)");
            UploadOperationJournal.Entry e = UploadOperationJournal.begin(db, "points", "points_changes",
                    1,19,-1,"create","server",() -> "frozen",1);
            id = e.id;
            LayerDatabaseTransaction.run(db,() -> {
                UploadRecoveryJournal.preserveOffice(db,e,42,"original");
                return null;
            });
        }
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file,null)) {
            UploadOperationJournal.Entry e = UploadOperationJournal.find(db,"points",id);
            assertEquals(42,UploadRecoveryJournal.office(db,e));
            assertThrows(SQLiteException.class, () -> LayerDatabaseTransaction.run(db, () -> {
                UploadRecoveryJournal.select(db,e,42);
                return null;
            }));
            LayerDatabaseTransaction.run(db, () -> {
                UploadRecoveryJournal.select(db,e,43);
                return null;
            });
            assertEquals(43,UploadRecoveryJournal.selected(db,e));
        }
    }

    @Test public void pinSurvivesReopenAndCannotBeChangedOrAcknowledgedByPull() throws Exception {
        File file = new File(temp.getRoot(),"project.sqlite");
        String id;
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
            db.execSQL("CREATE TABLE points_changes(_id INTEGER PRIMARY KEY,feature_id INTEGER,"
                    + "operation INTEGER,attach_id INTEGER,attach_operation INTEGER)");
            db.execSQL("INSERT INTO points_changes VALUES(1,19,2,-1,0)");
            UploadOperationJournal.Entry e = UploadOperationJournal.begin(db, "points", "points_changes",
                    1, 19, -1, "create", "server", () -> "frozen", 1);
            id = e.id;
            assertThrows(SQLiteException.class, () -> UploadRecoveryJournal.select(db,e,42));
            LayerDatabaseTransaction.run(db, () -> {
                UploadRecoveryJournal.select(db,e,42);
                UploadRecoveryJournal.retain(db,e,42,"office");
                return null;
            });
        }
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file,null)) {
            UploadOperationJournal.Entry e = UploadOperationJournal.find(db,"points",id);
            assertEquals(42, UploadRecoveryJournal.selected(db,e));
            assertTrue(UploadRecoveryJournal.pending(db,"points",42));
            assertFalse(UploadRecoveryJournal.pending(db,"points",99));
            assertThrows(SQLiteException.class, () -> LayerDatabaseTransaction.run(db, () -> {
                UploadRecoveryJournal.select(db,e,99);
                return null;
            }));
            assertEquals(42, UploadRecoveryJournal.selected(db,e));
            try (Cursor c = db.rawQuery("SELECT original FROM ngm_upload_recovery_versions",null)) {
                assertTrue(c.moveToFirst());
                assertEquals("office",c.getString(0));
            }
            db.execSQL("UPDATE ngm_upload_receipts SET target='other'");
            assertThrows(SQLiteException.class, () -> UploadRecoveryJournal.selected(db,
                    UploadOperationJournal.find(db,"points",id)));
        }
    }
}
