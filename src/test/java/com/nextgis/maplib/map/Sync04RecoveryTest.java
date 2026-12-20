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
   @Override protected HttpResponse changeFeatureOnServer(long id,String payload,AccountUtil.AccountData a)throws IOException{
     try {
       assertEquals(1001L,id);
       JSONObject patch=new JSONObject(payload);
       assertEquals(1,patch.length());
       JSONObject fields=patch.getJSONObject("fields");
       assertEquals(1,fields.length());
       server.get(id).getJSONObject("fields").put("note",fields.get("note"));
       updates++;
       if(loseReply)throw new IOException("reply lost after write");
       HttpResponse reply=new HttpResponse(200);reply.setOk(true);return reply;
     } catch(JSONException e){throw new IOException(e);}
   }
   Layer(Context c,File f){super(c,f);}
   protected HttpResponse readFeatureForReview(long id, AccountUtil.AccountData a){
     if(!server.containsKey(id))throw new AssertionError("bad parent "+id);
     HttpResponse r=new HttpResponse(200,"OK",server.get(id).toString());r.setOk(true);return r;
   }
   protected HttpResponse addFeatureOnServer(String payload,AccountUtil.AccountData a)throws IOException{
     try {
       long id=1001+server.size();
       server.put(id,new JSONObject(payload).put("id",id));
       HttpResponse r=new HttpResponse(201,"Created",new JSONObject().put("id",id).toString());r.setOk(true);return r;
     } catch(JSONException e){throw new IOException(e);}
   }
 }
 @org.junit.Rule public final org.junit.rules.TemporaryFolder temp=new org.junit.rules.TemporaryFolder();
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
      if(mode.equals("omit"))assertFalse(body.getJSONObject("fields").has("note"));
      if(mode.equals("explicit")||mode.equals("late"))body.getJSONObject("fields").put("note",JSONObject.NULL);
      if(mode.equals("number"))assertEquals(0,body.getJSONObject("fields").getInt("computed"));
      UploadOperationJournal.Entry op=UploadOperationJournal.begin(db,"plots",ch,record,local,-1,"create",target,()->body.toString(),record);
      long remote=1000+i;
      JSONObject data=new JSONObject(sent).put("id",remote);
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
       assertEquals("pass "+pass,pass==1 || (!conflict && !(l.loseReply && pass==2)),ok);
       if(!ok && conflict) {
         assertEquals(1,result.stats.numConflictDetectedExceptions);
         assertEquals("upgrade_version_conflict",UploadOperationJournal.find(db,"plots",token).reason);
       }
      }
      try(Cursor c=FeatureChanges.getChanges(db,ch)){
        assertEquals(pass==1 || conflict || l.loseReply && pass==2 ? queued : 0,c.getCount());
        System.out.println("pass="+pass+" input="+batch.size()+" pending="+c.getCount()+" server="+l.server.size());
      }
    }
    assertEquals(10,l.server.size());
    assertEquals(conflict?0:queued,l.updates);
    JSONObject first=l.server.get(1001L).getJSONObject("fields");
    if(compute)assertEquals(77,first.getInt("computed"));
    if(conflict)assertEquals("office",first.getString("note"));
    if(mode.equals("late")||l.loseReply)assertEquals("new",first.getString("note"));
    if(mode.equals("clear"))assertSame(JSONObject.NULL,first.get("note"));
    for (long id=1001;id<=1010;id++) {
      assertTrue(l.server.containsKey(id));
      try(Cursor c=db.rawQuery("SELECT title,note FROM plots WHERE _id="+id,null)){
        assertTrue(c.moveToFirst());
        assertEquals("Plot"+(id-1000),c.getString(0));
        if(id==1001 && (mode.equals("late")||conflict||l.loseReply))assertEquals("new",c.getString(1));
        if(id==1001 && mode.equals("clear"))assertTrue(c.isNull(1));
      }
    }
  } finally {w.done();}
 }
}
