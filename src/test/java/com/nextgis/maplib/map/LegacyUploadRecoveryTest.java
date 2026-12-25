package com.nextgis.maplib.map;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import com.nextgis.maplib.util.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,manifest=Config.NONE)
public class LegacyUploadRecoveryTest {
    @org.junit.Rule public final org.junit.rules.TemporaryFolder work=new org.junit.rules.TemporaryFolder();

    private UploadOperationJournal.Entry photo(SQLiteDatabase db,java.io.File layer,byte[] bytes) throws Exception {
        java.io.File folder=new java.io.File(layer,"19");assertTrue(folder.mkdirs());
        AttachItem item=new AttachItem("91","image.jpg","image/jpeg","first",bytes.length);
        java.nio.file.Files.write(new java.io.File(folder,"meta.json").toPath(),new JSONArray().put(item.toJSON())
                .toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.write(new java.io.File(folder,"91").toPath(),bytes);
        LegacyUploadStore.capture(db);
        String identity=FeatureChanges.operationId(db,"points_changes",2);
        LegacyUploadStore.bind(db,"points",identity,"server");
        return UploadOperationJournal.begin(db,"points","points_changes",2,19,91,"attachment_create","server",
                ()->UploadAttachmentRemap.snapshot(layer,19,91,true),2);
    }
    private void backup(java.io.File root,java.io.File workspace,String name,byte[] data,long resource) throws Exception {
        JSONObject meta=new JSONObject().put("format","nextgis-mobile-layer-data-backup").put("format_version",2)
                .put("layer_path","points").put("map_path",workspace.getCanonicalPath()).put("remote_id",resource)
                .put("account_name","test");
        try (java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(
                new java.io.FileOutputStream(new java.io.File(root,name+".zip")))) {
            zip.putNextEntry(new java.util.zip.ZipEntry("manifest.json"));
            zip.write(meta.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
            zip.putNextEntry(new java.util.zip.ZipEntry("attachments/19/91"));
            zip.write(data);zip.closeEntry();
        }
    }
    @Test public void missingPhotoUsesOnlyMatchingBackupWithExactHash() throws Exception {
        try (SQLiteDatabase db=oldProject()) {
            java.io.File layer=work.newFolder("points"),root=work.newFolder("LayerBackups");
            byte[] original={2,3,4,5};
            UploadOperationJournal.Entry e=photo(db,layer,original);
            java.nio.file.Files.delete(new java.io.File(layer,"19/91").toPath());
            backup(root,work.getRoot(),"other_resource",original,9);
            backup(root,work.getRoot(),"wrong_bytes",new byte[]{2,3,4,6},7);
            assertThrows(java.io.IOException.class,()->UploadAttachmentRemap.prepareRecoveredFile(db,layer,e,
                    root,work.getRoot(),"test",7));
            assertTrue(FeatureChanges.matchesOperation(db,"points_changes",2,e.id));
            backup(root,work.getRoot(),"safe",original,7);
            UploadAttachmentRemap.prepareRecoveredFile(db,layer,e,root,work.getRoot(),"test",7);
            assertArrayEquals(original,java.nio.file.Files.readAllBytes(UploadAttachmentRemap.payloadFile(layer,e).toPath()));
            assertFalse(new java.io.File(layer,"19/91").exists());
        }
    }
    @Test public void interruptedAcceptRetainsChangedLocalPhotoAndItsOwnNextOperation() throws Exception {
        try (SQLiteDatabase db=oldProject()) {
            java.io.File layer=work.newFolder("points");
            byte[] before={1,2,3}, later={4,5,6};
            UploadOperationJournal.Entry first=photo(db,layer,before);
            UploadAttachmentRemap.payloadFile(layer,first);
            java.nio.file.Files.write(new java.io.File(layer,"19/91").toPath(),later);
            UploadOperationJournal.state(db,first,UploadOperationJournal.ACCEPTED,42,"reply");
            UploadOperationJournal.Entry accepted=UploadOperationJournal.find(db,"points",first.id);
            for (int n=0;n<2;n++) {
                db.beginTransaction();
                try {
                    UploadAttachmentRemap.finish(db,layer,"points_changes","points_attachments",accepted);
                    if(n==1)db.setTransactionSuccessful();
                } finally {db.endTransaction();}
            }
            UploadAttachmentRemap.complete(db,layer,accepted);
            assertArrayEquals(before,java.nio.file.Files.readAllBytes(new java.io.File(layer,"19/42").toPath()));
            assertArrayEquals(later,java.nio.file.Files.readAllBytes(new java.io.File(layer,"19/91").toPath()));
            assertEquals(UploadOperationJournal.CONFIRMED,UploadOperationJournal.find(db,"points",first.id).state);
            try (Cursor c=FeatureChanges.getAttachChanges(db,"points_changes",19,91)) {
                assertEquals(1,c.getCount());assertTrue(c.moveToFirst());
                String id=c.getString(c.getColumnIndexOrThrow(FeatureChanges.OPERATION_UUID));
                assertNotEquals(first.id,id);assertTrue(LegacyUploadStore.contains(db,"points",id));
            }
        }
    }
    private static SQLiteDatabase oldProject() {
        SQLiteDatabase db = SQLiteDatabase.create(null);
        db.execSQL("CREATE TABLE points(_id INTEGER PRIMARY KEY,name TEXT,value INTEGER,_geom BLOB)");
        db.execSQL("INSERT INTO points VALUES(19,'before',NULL,X'0001FF'),(20,'form',0,X'FF')");
        db.execSQL("CREATE TABLE points_changes(_id INTEGER PRIMARY KEY AUTOINCREMENT,feature_id INTEGER,"
                +"operation INTEGER,attach_id INTEGER,attach_operation INTEGER)");
        db.execSQL("INSERT INTO points_changes VALUES(1,19,2,-1,0),(2,19,16,91,2),(3,20,2,-1,0),(4,20,1,-1,0)");
        return db;
    }

    @Test public void preUuidCutoverIsOncePerDatabaseAndExcludesDrafts() {
        try (SQLiteDatabase db = oldProject(); SQLiteDatabase other = oldProject()) {
            LegacyUploadStore.capture(db);
            String id = FeatureChanges.operationId(db,"points_changes",1);
            assertNotNull(id);
            assertTrue(LegacyUploadStore.contains(db,"points",id));
            assertFalse(LegacyUploadStore.contains(db,"other",id));
            assertTrue(LegacyUploadStore.contains(db,"points",FeatureChanges.operationId(db,"points_changes",2)));
            assertNull(FeatureChanges.operationId(db,"points_changes",3));
            assertFalse(FeatureChanges.hasOperationIdentity(other,"points_changes"));
            LegacyUploadStore.capture(other);
            assertNotEquals(id,FeatureChanges.operationId(other,"points_changes",1));
            db.execSQL("UPDATE points SET name='later',value=0,_geom=X'22' WHERE _id=19");
            long later = FeatureChanges.add(db,"points_changes",19,Constants.CHANGE_OPERATION_CHANGED);
            LegacyUploadStore.capture(db);
            assertEquals(id,FeatureChanges.operationId(db,"points_changes",1));
            assertFalse(LegacyUploadStore.contains(db,"points",FeatureChanges.operationId(db,"points_changes",later)));
            try (Cursor original = LegacyUploadStore.original(db,"points",id)) {
                assertTrue(original.moveToFirst());
                assertEquals("before",original.getString(1)); assertTrue(original.isNull(2));
                assertArrayEquals(new byte[]{0,1,-1},original.getBlob(3));
            }
            LegacyUploadStore.bind(db,"points",id,"one");
            assertThrows(SQLiteException.class,() -> LegacyUploadStore.bind(db,"points",id,"two"));
        }
    }

    @Test public void failedMigrationRollsBackAndCanBeRetried() {
        try (SQLiteDatabase db = oldProject()) {
            db.execSQL("CREATE TRIGGER stop BEFORE UPDATE ON points_changes BEGIN SELECT RAISE(ABORT,'disk'); END");
            assertThrows(SQLiteException.class,()->LegacyUploadStore.capture(db));
            assertFalse(FeatureChanges.hasOperationIdentity(db,"points_changes"));
            assertEquals(4, FeatureChanges.getEntriesCount(db,"points_changes"));
            db.execSQL("DROP TRIGGER stop");
            LegacyUploadStore.capture(db);
            assertTrue(LegacyUploadStore.pending(db,"points","points_changes"));
        }
    }

    @Test public void delayedAcknowledgementCannotConsumeAnotherVersionAndBackoffIsDurable() throws Exception {
        try (SQLiteDatabase db = oldProject()) {
            FeatureChanges.ensureOperationIdentity(db,"points_changes");
            UploadOperationJournal.Entry first = UploadOperationJournal.begin(db,"points","points_changes",1,
                    19,-1,"create","server",()->"{\"fields\":{\"name\":\"saved\"}}",2);
            UploadOperationJournal.state(db,first,UploadOperationJournal.UNCERTAIN,-1,"lost");
            LegacyUploadStore.capture(db);
            String id = first.id;
            assertTrue(LegacyUploadStore.contains(db,"points",id));
            assertTrue(LayerDatabaseTransaction.run(db,()->LegacyUploadStore.reserveCopy(db,first,1000)));
            assertFalse(LayerDatabaseTransaction.run(db,()->LegacyUploadStore.reserveCopy(db,first,1050)));
            assertTrue(LayerDatabaseTransaction.run(db,()->LegacyUploadStore.reserveCopy(db,first,11000)));
            long edit = FeatureChanges.add(db,"points_changes",19,Constants.CHANGE_OPERATION_CHANGED);
            String next = FeatureChanges.operationId(db,"points_changes",edit);
            first.acknowledgedChanges.add(next);
            UploadOperationJournal.acknowledge(db,"points_changes",first,19,-1);
            assertTrue(FeatureChanges.matchesOperation(db,"points_changes",edit,next));
            assertEquals("{\"fields\":{\"name\":\"saved\"}}",UploadOperationJournal.find(db,"points",id).payload);
        }
    }

    @Test public void pendingCoalescedEditHasAnIndependentTokenAfterUpgrade() {
        try (SQLiteDatabase db = oldProject()) {
            db.execSQL("UPDATE points_changes SET operation=4 WHERE _id=1");
            LegacyUploadStore.capture(db);
            String before = FeatureChanges.operationId(db,"points_changes",1);
            ContentValues edit = new ContentValues();
            edit.put("feature_id",19); edit.put("operation",4); edit.put("attach_id",-1); edit.put("attach_operation",0);
            FeatureChanges.replace(db,"points_changes",edit);
            assertEquals(5,FeatureChanges.getEntriesCount(db,"points_changes"));
            String later = FeatureChanges.operationId(db,"points_changes",5);
            FeatureChanges.replace(db,"points_changes",edit);
            assertTrue(FeatureChanges.matchesOperation(db,"points_changes",1,before));
            assertNotEquals(later,FeatureChanges.operationId(db,"points_changes",5));
        }
    }

    private static JSONObject schema(String cls) throws Exception {
        return new JSONObject().put("resource",new JSONObject().put("id",7).put("cls",cls))
                .put(cls,new JSONObject().put("srs",new JSONObject().put("id",3857)))
                .put("feature_layer",new JSONObject().put("fields",new JSONArray()
                        .put(new JSONObject().put("keyname","created_by").put("datatype","STRING"))
                        .put(new JSONObject().put("keyname","name").put("datatype","STRING"))));
    }
    @Test public void districtIsIgnoredOnlyForVerifiedBusinessLayersAndOnlyDuringComparison() throws Exception {
        JSONObject source = new JSONObject().put("geom","POINT (2 4)").put("fields",new JSONObject()
                .put("name","field").put("district",7).put("created_by","operator"));
        String frozen = source.toString();
        for (String cls : new String[]{"postgis_layer","vector_layer"}) {
            JSONObject meta = schema(cls);
            meta.getJSONObject("feature_layer").getJSONArray("fields").put(
                    new JSONObject().put("keyname","district").put("datatype","INTEGER"));
            meta.getJSONObject(cls).put("geometry_type","POINT").put("schema","dynamic").put("table","field_points");
            for (String table : new String[]{"field_points","foreign_points"}) {
                meta.getJSONObject(cls).put("table",table);
                LegacyUploadRecovery schema = new LegacyUploadRecovery(meta,7,3857,"test","https://example.invalid");
                LegacyUploadRecovery.Projection p = schema.project(frozen);
                assertEquals(7,p.body.getJSONObject("fields").getInt("district"));
                JSONObject office = new JSONObject(frozen);
                office.getJSONObject("fields").put("district",9);
                boolean known = "postgis_layer".equals(cls) && "field_points".equals(table);
                assertEquals(known,com.nextgis.maplib.util.NgwFeatureData.sameSubmittedData(p.comparable,office));
                office.getJSONObject("fields").put("name","office");
                assertFalse(com.nextgis.maplib.util.NgwFeatureData.sameSubmittedData(p.comparable,office));
                assertEquals(frozen,source.toString());
            }
        }
    }

    @Test public void genericLayerIsNotLisaHistoryAndMissingFieldsAreNeverReportedDelivered() throws Exception {
        JSONObject meta = schema("vector_layer");
        LegacyUploadRecovery recovery = new LegacyUploadRecovery(meta,7,3857,"test","https://example.invalid");
        JSONObject source = new JSONObject().put("geom","POINT (2 4)").put("fields",new JSONObject()
                .put("name",JSONObject.NULL).put("created_by","owner").put("extra",""));
        LegacyUploadRecovery.Projection result = recovery.project(source.toString());
        assertTrue(result.deferred.contains("extra"));
        assertTrue(result.body.getJSONObject("fields").isNull("name"));
        assertEquals("owner",result.body.getJSONObject("fields").getString("created_by"));
        assertTrue(source.getJSONObject("fields").has("extra"));
        assertThrows(JSONException.class,()->new LegacyUploadRecovery(meta,9,3857,"test","https://example.invalid"));
        assertThrows(JSONException.class,()->new LegacyUploadRecovery(meta,7,4326,"test","https://example.invalid"));
    }

    @Test public void multipartRingsAndEmptyValuesAreComparedExactly() throws Exception {
        String wkt = "MULTIPOLYGON (((0 0,6 0,6 6,0 0),(3 1,4 1,4 2,3 1)),((10 0,11 0,11 1,10 0)))";
        JSONObject feature = new JSONObject().put("geom",wkt).put("fields",new JSONObject()
                .put("name","").put("n",JSONObject.NULL).put("zero",0));
        JSONArray rows = new JSONArray();
        rows.put(new JSONObject(feature.toString()).put("id",12));
        rows.put(new JSONObject(feature.toString()).put("id",99).put("geom",wkt.replace("4 2","4 1.9")));
        rows.put(new JSONObject(feature.toString()).put("id",14));
        JSONObject changed = new JSONObject(feature.toString()).put("id",76);
        changed.getJSONObject("fields").put("n",0);
        rows.put(changed);
        assertEquals(12, LegacyUploadRecovery.exact(feature, rows, 4));
        assertEquals(12, LegacyUploadRecovery.exact(feature, new JSONArray()
                .put(rows.getJSONObject(2)).put(rows.getJSONObject(0)), 2));
        assertEquals(LegacyUploadRecovery.REVIEW,LegacyUploadRecovery.exact(feature,rows,5001));
        assertEquals(LegacyUploadRecovery.REVIEW,LegacyUploadRecovery.exact(feature,rows.put(changed),5));
        assertEquals(12, LegacyUploadRecovery.exact(feature,
                new JSONArray().put(rows.getJSONObject(0)).put(changed),2));
        assertEquals(LegacyUploadRecovery.ABSENT, LegacyUploadRecovery.exact(feature,
                new JSONArray().put(changed),1));
    }
}
