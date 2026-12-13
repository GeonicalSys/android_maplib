package com.nextgis.maplib.util;

import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import com.nextgis.maplib.datasource.Feature;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,manifest=Config.NONE)
public class LegacyUploadLinksTest {
    private static final long LOCAL=10000001;
    private static UploadOperationJournal.Entry confirmed(SQLiteDatabase db) throws Exception {
        db.execSQL("CREATE TABLE fields (_id INTEGER PRIMARY KEY, name TEXT)");
        db.execSQL("INSERT INTO fields VALUES(10000001,'mobile'),(42,'other')");
        FeatureChanges.initialize(db,"fields_changes");
        long op=FeatureChanges.add(db,"fields_changes",LOCAL,Constants.CHANGE_OPERATION_NEW);
        LegacyUploadStore.capture(db);
        var sent=UploadOperationJournal.begin(db,"fields","fields_changes",op,LOCAL,-1,"create",
                "projectAccount",()->"{}",op);
        LegacyUploadStore.bind(db,"fields",sent.id,sent.target);
        UploadOperationJournal.state(db,sent,UploadOperationJournal.ACCEPTED,42,"received");
        return UploadOperationJournal.find(db,"fields",sent.id);
    }

    @Test public void separateSlotRequiresAnOwningTransactionAndAnExactTarget() throws Exception {
        try(SQLiteDatabase db=SQLiteDatabase.create(null)) {
            var ack=confirmed(db);
            assertThrows(SQLiteException.class,()->LegacyUploadLinks.reserve(db,ack,LOCAL));
            LayerDatabaseTransaction.run(db,()->{LegacyUploadLinks.reserve(db,ack,LOCAL);return null;});
            assertEquals(LOCAL,LegacyUploadLinks.reserved(db,ack));
            assertTrue(LegacyUploadLinks.load(db,"fields",()->"projectAccount").empty());
            LayerDatabaseTransaction.run(db,()->{LegacyUploadLinks.activate(db,ack,LOCAL);return null;});
            assertTrue(LegacyUploadLinks.load(db,"other",()->"other").empty());
            assertThrows(SQLiteException.class,()->LegacyUploadLinks.load(db,"fields",()->"other"));
            var links=LegacyUploadLinks.load(db,"fields",()->"projectAccount");
            assertEquals(42,links.server(LOCAL));assertTrue(links.displaced(42));
            assertThrows(SQLiteException.class,()->links.server(42));
            assertEquals(45,links.server(45));
            Feature incoming=new Feature();incoming.setId(42);
            links.translate(incoming);
            assertEquals(LOCAL,incoming.getId());
            assertThrows(SQLiteException.class,()->links.translate(incoming));
            LegacyUploadLinks.forgetLayer(db,"fields");
            assertTrue(LegacyUploadLinks.load(db,"fields",()->"other").empty());
        }
    }

    @Test public void interruptedLocalCompletionDoesNotPublishTheLink() throws Exception {
        try(SQLiteDatabase db=SQLiteDatabase.create(null)) {
            var ack=confirmed(db);
            LayerDatabaseTransaction.run(db,()->{LegacyUploadLinks.reserve(db,ack,LOCAL);return null;});
            assertThrows(SQLiteException.class,()->LayerDatabaseTransaction.run(db,()->{
                LegacyUploadLinks.activate(db,ack,LOCAL);
                throw new SQLiteException("injected failure before commit");
            }));
            assertTrue(LegacyUploadLinks.load(db,"fields",()->"projectAccount").empty());
            assertEquals(LOCAL,LegacyUploadLinks.reserved(db,ack));
            assertEquals(1,FeatureChanges.getChangeCount(db,"fields_changes"));
            assertEquals(42,UploadOperationJournal.find(db,"fields",ack.id).remoteId);
        }
    }

    @Test public void attachmentOnlyEditToOccupantNeedsItsOwnParentAndIsIdempotent() throws Exception {
        try(SQLiteDatabase db=SQLiteDatabase.create(null)) {
            var ack=confirmed(db);
            LayerDatabaseTransaction.run(db,()->{
                LegacyUploadLinks.reserve(db,ack,LOCAL);
                LegacyUploadLinks.activate(db,ack,LOCAL);
                UploadOperationJournal.acknowledge(db,"fields_changes",ack,42,-1);
                return null;
            });
            FeatureChanges.add(db,"fields_changes",42,31,Constants.CHANGE_OPERATION_NEW);
            var links=LegacyUploadLinks.load(db,"fields",()->"projectAccount");
            FeatureSaveJournal.holdUpload(db,"fields",42,"draft");
            links.protectOccupied(db,"fields","fields_changes","projectAccount");
            assertEquals(1,FeatureChanges.getChangeCount(db,"fields_changes"));
            FeatureSaveJournal.releaseUpload(db,"fields","draft");
            for (int i=0;i<2;i++) links.protectOccupied(db,"fields","fields_changes","projectAccount");
            assertEquals(2,FeatureChanges.getChangeCount(db,"fields_changes"));
            assertTrue(FeatureChanges.isChanges(db,"fields_changes",42,Constants.CHANGE_OPERATION_CHANGED));
        }
    }
}
