package com.nextgis.maplib.map;
import android.accounts.Account;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.nextgis.maplib.datasource.*;
import com.nextgis.maplib.datasource.ngw.Connection;
import com.nextgis.maplib.reliability.TestGISApplication;
import com.nextgis.maplib.util.*;
import java.io.*;

import java.util.*;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,manifest=Config.NONE,application=Sync04RecoveryTest.App.class)
public class Sync04RecoveryTest {
 public static class App extends TestGISApplication {
   public Account getAccount(String n){return new Account("test","fixture");}
   public String getAccountUrl(Account a){return "http://127.0.0.1:1";}
   public String getAccountLogin(Account a){return "tester";}
   public String getAccountPassword(Account a){return "";}
 }
 static class Work extends MapContentProviderHelper {
   Work(Context c,File f){super(c,f,null,true);}
   void done(){mInstance=null;closeSyncWorkspace();}
 }
 static class Layer extends NGWVectorLayer {
   Map<Long,JSONObject> server=new LinkedHashMap<>();
   int updates;
   boolean loseReply;
        @Override long lookupLegacyFeature(FieldUploadRecovery lookup,JSONObject submitted,int srs,
                                          String selection) throws Exception {
            assertEquals(3857,srs);
            assertEquals("",selection);
            return LegacyUploadRecovery.exact(submitted,new JSONArray(server.values()),server.size());
        }
  @Override JSONObject readLegacyDestination(FieldUploadRecovery lookup, long id, int srs) throws Exception {
    assertEquals(3857, srs);
    assertTrue(server.containsKey(id));
    return new JSONObject(server.get(id).toString());
  }
        int direct, reads;
        boolean directAllowed;
        @Override protected HttpResponse changeFeatureOnServer(long id,String payload,AccountUtil.AccountData a) throws IOException {
            assertTrue("A recovered operation cannot overwrite an office version",directAllowed);
            assertEquals("A fresh edit must go out before reading the object",0,reads);
            assertEquals(1,++direct);
            try { server.put(id,new JSONObject(payload).put("id",id)); }
            catch(JSONException e){throw new IOException(e);}
            if (loseReply) throw new IOException("first update accepted but reply lost");
            return success();
        }
        private HttpResponse success(){
            HttpResponse r=new HttpResponse(200,"OK","{}"); r.setOk(true); return r;
        }
        @Override protected Feature getFeatureFromServer(long id,AccountUtil.AccountData a){
            assertTrue("No server read before the first send",direct>0);
            return null;
        }
   JSONObject metadata;
        @Override protected JSONObject readResourceMetadataForHistory(AccountUtil.AccountData a){ return metadata; }
        @Override protected HttpResponse deleteFeatureOnServer(long id) {
            assertTrue(directAllowed);
            assertEquals(0,reads);
            assertEquals(1,++direct);
            assertNotNull(server.remove(id));
            return success();
        }
        Layer(Context c,File f){super(c,f);
            mNet=new NetworkUtil(c){ @Override public boolean isNetworkAvailable(){return true;} };
        }
   protected HttpResponse readFeatureForReview(long id, AccountUtil.AccountData a){
            reads++;
     if(!server.containsKey(id))throw new AssertionError("bad parent "+id);
     HttpResponse r=new HttpResponse(200,"OK",server.get(id).toString());r.setOk(true);return r;
   }
   protected HttpResponse addFeatureOnServer(String payload,AccountUtil.AccountData a)throws IOException{
     try {
       long id=1001+server.size();
       server.put(id,new JSONObject(payload).put("id",id));
                updates++;
                if(loseReply)throw new IOException("reply lost after field copy");
       HttpResponse r=new HttpResponse(201,"Created",new JSONObject().put("id",id).toString());r.setOk(true);return r;
     } catch(JSONException e){throw new IOException(e);}
   }
 }
 @org.junit.Rule public final org.junit.rules.TemporaryFolder temp=new org.junit.rules.TemporaryFolder();
    @Test public void newEditIsSentDirectly() throws Exception { fresh(false,false,false); }
    @Test public void newDeleteIsSentDirectly() throws Exception { fresh(true,false,false); }
    @Test public void lostFirstUpdateIsReadBackWithoutAnotherWrite() throws Exception { fresh(false,true,false); }
    @Test public void lostFirstUpdateWithLaterOfficeChangeKeepsBothVersions() throws Exception { fresh(false,true,true); }

    private void fresh(boolean remove,boolean lost,boolean office) throws Exception {
        Context ctx=RuntimeEnvironment.getApplication();
        File dir=temp.newFolder("fresh");
        Work work=new Work(ctx,new File(dir,"map.ngm"));
        try {
            Layer layer=new Layer(ctx,new File(dir,"plots"));
            work.addLayer(layer);
            layer.setName("plots"); layer.setAccountName("test"); layer.setRemoteId(7);
            layer.mNGWLayerType=Connection.NGWResourceTypePostgisLayer;
            layer.beginBulkImport();
            layer.create(GeoConstants.GTMultiPolygon,Arrays.asList(new Field(GeoConstants.FTString,"title","Title")));
            layer.endBulkImport(); layer.setSyncType(14); layer.setSyncDirection(3);
            layer.metadata=new JSONObject().put("resource",new JSONObject().put("id",7).put("cls","postgis_layer"))
                    .put("postgis_layer",new JSONObject().put("srs",new JSONObject().put("id",3857)))
                    .put("feature_layer",new JSONObject().put("fields",new JSONArray().put(
                            new JSONObject().put("keyname","title").put("datatype","STRING"))));
            SQLiteDatabase db=work.getDatabase(false);
            String changes=layer.getChangeTableName();
            ContentValues initial=new ContentValues();
            initial.put("_id",1001); initial.put("title","before");
            initial.put("_geom",GeoGeometryFactory.fromWKT("MULTIPOLYGON (((0 0, 5 0, 5 5, 0 5, 0 0)))",3857).toBlob());
            db.insertOrThrow("plots",null,initial);
            JSONObject server;
            try(Cursor c=db.rawQuery("SELECT * FROM plots WHERE _id=1001",null)){
                assertTrue(c.moveToFirst());
                server=new JSONObject(layer.cursorToJson(c)).put("id",1001);
            }
            layer.server.put(1001L,server);
            if(remove) {
                assertEquals(1, LayerDatabaseTransaction.run(db,()->layer.deleteAddChangesInTransaction(1001)).intValue());
            } else {
                ContentValues field=new ContentValues();field.put("title","field");
                assertEquals(1,layer.updateAddChanges(field,1001));
            }
            long row=FeatureChanges.getLastChangeRecordId(db,changes);
            String token=FeatureChanges.operationId(db,changes,row);
            layer.directAllowed=true;
            layer.loseReply=lost;
            assertEquals(!lost,layer.sendLocalChanges(new SyncResult()));
            assertEquals(1,layer.direct);
            assertEquals(0,layer.reads);
            layer.directAllowed=false;
            layer.loseReply=false;
            if (office) layer.server.get(1001L).getJSONObject("fields").put("title","office");
            assertTrue(layer.sendLocalChanges(new SyncResult()));
            assertTrue(layer.sendLocalChanges(new SyncResult()));
            assertEquals(0,FeatureChanges.getChangeCount(db,changes));
            UploadOperationJournal.Entry receipt=UploadOperationJournal.find(db,"plots",token);
            assertEquals(UploadOperationJournal.CONFIRMED,receipt.state);
            assertEquals(1,layer.direct);
            assertEquals(lost,layer.reads>0);
            assertEquals(office ? 1 : 0,layer.updates);
            assertEquals(remove ? 0 : office ? 2 : 1,layer.server.size());
            if (office) assertEquals("office",layer.server.get(1001L).getJSONObject("fields").getString("title"));
            if (!remove) assertEquals("field",layer.server.get(office?1002L:1001L).getJSONObject("fields").getString("title"));
        } finally {work.done();}
    }
 @Test public void omittedAndComputed() throws Exception { run("omit",true,0); }
 @Test public void explicitAndComputed() throws Exception { run("explicit",true,0); }
 @Test public void omittedOnly() throws Exception { run("omit",false,0); }
 @Test public void lateEdit() throws Exception { run("late",false,1); }
 @Test public void lostUpdateResponse() throws Exception { run("lost",true,1); }
 @Test public void competingEdit() throws Exception { run("conflict",true,1); }
 @Test public void clearText() throws Exception { run("clear",false,1); }
 @Test public void numericNull() throws Exception { run("number",false,0); }
 @Test public void emptyText() throws Exception { run("empty",true,0); }
 void run(String mode,boolean compute,int queued) throws Exception {
  System.out.println("case="+mode+" compute="+compute);
  Context ctx=RuntimeEnvironment.getApplication();
  File dir=temp.newFolder("workspace");
  Work w=new Work(ctx,new File(dir,"map.ngm"));
  try{
    Layer l=new Layer(ctx,new File(dir,"plots"));w.addLayer(l);l.setName("test");l.setAccountName("test");
    l.setRemoteId(7);l.mNGWLayerType=Connection.NGWResourceTypePostgisLayer;
    l.beginBulkImport();
    l.create(GeoConstants.GTMultiPolygon,Arrays.asList(new Field(GeoConstants.FTString,"title","Title"),
     new Field(GeoConstants.FTString,"note","Note"),new Field(GeoConstants.FTInteger,"computed","Computed")));
    l.endBulkImport();l.setSyncType(14);l.setSyncDirection(3);
    SQLiteDatabase db=w.getDatabase(false);String ch=l.getChangeTableName();
    AccountUtil.AccountData a=AccountUtil.getAccountData(ctx,"test");
    String target=UploadOperationJournal.target(w.getPath(),"plots","test",a.url,a.login,7);
    JSONArray fields=new JSONArray();
    for(String k:new String[]{"title","note","computed"})fields.put(new JSONObject().put("keyname",k));
    JSONObject meta=new JSONObject().put("resource",new JSONObject().put("id",7).put("cls","postgis_layer"))
     .put("postgis_layer",new JSONObject().put("srs",new JSONObject().put("id",3857)))
     .put("feature_layer",new JSONObject().put("fields",fields));
    LegacyUploadRecovery schema=new LegacyUploadRecovery(meta,7,3857,"test",a.url);
    java.lang.reflect.Method method=NGWVectorLayer.class.getDeclaredMethod("recoverLegacy",SQLiteDatabase.class,
     AccountUtil.AccountData.class,SyncResult.class,String.class,long.class,long.class,long.class,String.class,LegacyUploadRecovery.class);
    method.setAccessible(true);
    for(int i=1;i<=10;i++){
      long local=1000000000L+i;
      ContentValues v=new ContentValues();v.put("_id",local);v.put("title","Plot"+i);v.putNull("note");v.put("computed",0);
      v.put("_geom",GeoGeometryFactory.fromWKT("MULTIPOLYGON (((0 0, 5 0, 5 5, 0 5, 0 0)))",3857).toBlob());
      if(mode.equals("clear"))v.put("note","value"); if(mode.equals("number"))v.putNull("computed"); if(mode.equals("empty"))v.put("note","");
      db.insertOrThrow("plots",null,v);
      long record=FeatureChanges.add(db,ch,local,2);
      String sent;
      try(Cursor c=db.rawQuery("select * from plots where _id="+local,null)){assertTrue(c.moveToFirst());sent=l.cursorToJson(c);}
      JSONObject body=new JSONObject(sent);
      // Freeze the pre-232 request independently of the current outbound serializer.
      // Older clients omitted cleared text and encoded a missing number as zero.
      JSONObject payload=body.getJSONObject("fields");
      if(!mode.equals("clear")&&!mode.equals("empty"))assertSame(JSONObject.NULL,payload.get("note"));
      if(mode.equals("omit")||mode.equals("number"))payload.remove("note");
      if(mode.equals("number")){
          assertSame(JSONObject.NULL,payload.get("computed"));
          payload.put("computed",0);
      }
      UploadOperationJournal.Entry op=UploadOperationJournal.begin(db,"plots",ch,record,local,-1,"create",target,()->body.toString(),record);
      long remote=1000+i;
      JSONObject data=new JSONObject(body.toString()).put("id",remote);
      if(compute)data.getJSONObject("fields").put("computed",77);
      if(!data.getJSONObject("fields").has("note"))data.getJSONObject("fields").put("note",JSONObject.NULL);
      l.server.put(remote,data);
      UploadOperationJournal.state(db,op,UploadOperationJournal.ACCEPTED,remote,"accepted_before_restart");
    }
    // Model the first opening by the upgrading app. Only this newly created test database is used.
    assertEquals(0,android.database.DatabaseUtils.queryNumEntries(db,"ngm_upload_upgrade_230"));
    db.execSQL("ALTER TABLE ngm_upload_upgrade_230 RENAME TO empty_fixture");
    LegacyUploadStore.capture(db);
    boolean conflict=mode.equals("conflict");
    l.loseReply=mode.equals("lost");
    if(conflict)l.server.get(1001L).getJSONObject("fields").put("note","office");
    if(mode.equals("late") || conflict || l.loseReply)
      db.execSQL("UPDATE plots SET note='new' WHERE _id=1000000001");
    if(mode.equals("clear"))db.execSQL("UPDATE plots SET note=NULL WHERE _id=1000000001");
    for(int pass=1;pass<=3;pass++){
      ArrayList<long[]> batch=new ArrayList<>();
      try(Cursor c=FeatureChanges.getChanges(db,ch)){
       while(c.moveToNext())batch.add(new long[]{c.getLong(c.getColumnIndexOrThrow("_id")),c.getLong(c.getColumnIndexOrThrow("feature_id")),c.getInt(c.getColumnIndexOrThrow("operation"))});
      }
      for(long[] row:batch){
       String token=FeatureChanges.operationId(db,ch,row[0]); SyncResult result=new SyncResult();
       boolean ok=(Boolean)method.invoke(l,db,a,result,token,row[0],row[1],-1L,row[2]==2?"create":"update",schema);
                assertEquals("pass "+pass+" mode "+mode+" receipt "+UploadOperationJournal.find(db,"plots",token).reason,
                        !(l.loseReply && pass==2),ok);
      }
      try(Cursor c=FeatureChanges.getChanges(db,ch)){
                assertEquals(pass==1 || l.loseReply && pass==2 ? queued : 0,c.getCount());
        System.out.println("pass="+pass+" input="+batch.size()+" pending="+c.getCount()+" server="+l.server.size());
      }
    }
        assertEquals(10+queued,l.server.size());
        assertEquals(queued,l.updates);
        JSONObject first=l.server.get(1001L).getJSONObject("fields");
        if(compute)assertEquals(77,first.getInt("computed"));
        if(conflict)assertEquals("office",first.getString("note"));
        else if(mode.equals("clear"))assertEquals("value",first.getString("note"));
        else if(queued>0)assertTrue(first.isNull("note"));
        if(queued>0) {
            JSONObject copy=l.server.get(1011L).getJSONObject("fields");
            if(mode.equals("clear"))assertSame(JSONObject.NULL,copy.get("note"));
            else assertEquals("new",copy.getString("note"));
        }
        for (long id=1001;id<=1010;id++) {
            assertTrue(l.server.containsKey(id));
            long local=(id==1001 && queued>0)?1011:id;
            try(Cursor c=db.rawQuery("SELECT title,note FROM plots WHERE _id="+local,null)){
                assertTrue(c.moveToFirst());
                assertEquals("Plot"+(id-1000),c.getString(0));
                if(id==1001 && (mode.equals("late")||conflict||l.loseReply))assertEquals("new",c.getString(1));
                if(id==1001 && mode.equals("clear"))assertTrue(c.isNull(1));
      }
    }
  } finally {w.done();}
 }
}
