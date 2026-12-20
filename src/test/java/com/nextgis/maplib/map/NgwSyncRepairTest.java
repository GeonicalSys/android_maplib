package com.nextgis.maplib.map;

import android.content.Context;
import com.nextgis.maplib.datasource.Field;
import com.nextgis.maplib.datasource.ngw.Connection;
import com.nextgis.maplib.reliability.TestGISApplication;
import com.nextgis.maplib.util.Constants;
import com.nextgis.maplib.util.GeoConstants;
import com.nextgis.maplib.util.LayerConfigUtil;
import java.io.File;
import java.nio.file.Files;
import java.util.Collections;
import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, manifest=Config.NONE, application=TestGISApplication.class)
public class NgwSyncRepairTest {
    private static class Workspace extends MapContentProviderHelper {
        Workspace(Context context, File file) { super(context,file,null,true); }
        void dispose() { mInstance=null; closeSyncWorkspace(); }
    }

    private static void descriptions(Object value, JSONArray result) throws Exception {
        if (value instanceof JSONObject) {
            JSONObject object=(JSONObject)value;
            Iterator<String> keys=object.keys();
            while (keys.hasNext()) {
                String key=keys.next();
                Object child=object.get(key);
                if ("description".equals(key) && child instanceof String && child.toString().contains("sync_type"))
                    result.put(LayerConfigUtil.parseLayerConfigObject(child.toString()));
                else descriptions(child,result);
            }
        } else if (value instanceof JSONArray) {
            JSONArray items=(JSONArray)value;
            for (int i=0;i<items.length();i++) descriptions(items.get(i),result);
        }
    }

    @Test public void missingRuntimeKeysAndStaleBackupCannotOverridePolicy() throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        File root=Files.createTempDirectory("s319").toFile();
        Workspace map=new Workspace(context,new File(root,"map.ngm"));
        try {
            JSONArray configs=new JSONArray();
            String index=System.getenv("LISA_SYNC319_FIXTURE");
            if (index!=null) {
                descriptions(new JSONObject(new String(Files.readAllBytes(new File(index).toPath()),
                        java.nio.charset.StandardCharsets.UTF_8)),configs);
                assertEquals(11,configs.length());
            }
            for (int i=0;i<Math.max(1,configs.length());i++) {
                NGWVectorLayer layer=new NGWVectorLayer(context,new File(root,"audit_"+i));
                map.addLayer(layer);
                layer.setName("synthetic");
                layer.setAccountName("test");
                layer.setRemoteId(10+i);
                layer.mNGWLayerType=Connection.NGWResourceTypePostgisLayer;
                layer.beginBulkImport();
                layer.create(GeoConstants.GTPoint,Collections.singletonList(
                        new Field(GeoConstants.FTString,"name","Name")));
                layer.endBulkImport();
                assertTrue(layer.save());
                JSONObject published=index==null?layer.toJSON().put("sync_type",14)
                        .put("sync_direction",3):configs.getJSONObject(i);
                if (index==null) { published.remove("account");published.remove("id"); }
                assertFalse(published.has("account")); assertFalse(published.has("id"));
                assertEquals(1,layer.getSyncType());
                layer.applyMobileConfigPreservingAuthoritativeSchema(published);
                assertEquals(14,layer.getSyncType());
                assertTrue(layer.saveVerifiedSyncConfig());
                JSONObject meta=new JSONObject().put("resource",new JSONObject().put("id",10+i));
                for (boolean manual : new boolean[]{true,false}) {
                    layer.setLayerOriginMetadata(manual?LayerOriginMetadata.manualNgwLayer(0)
                            :LayerOriginMetadata.collectorLayer("project",i,0));
                    layer.fromJSON(layer.toJSON().put("sync_type",1).put("webgis_sync_required",false));
                    assertTrue(layer.save()); assertTrue(layer.load());
                    layer.applyPublishedSync(published,meta);
                    assertTrue(layer.load());
                    layer.setSyncType(Constants.SYNC_NONE); layer.setSyncDirection(2);
                    assertEquals(14,layer.getSyncType()); assertEquals(3,layer.getSyncDirection());
                    assertEquals(10+i,layer.getRemoteId());
                    assertEquals("test",layer.getAccountName());
                    assertEquals(!manual,layer.getLayerOriginMetadata().isManagedByProject());
                }
                layer.applyWritePermission(false);
                layer.applyPublishedSync(published,meta);
                assertFalse(layer.isRemoteSendAllowed());
                layer.applyPublishedSync(new JSONObject().put("sync_type",6).put("sync_direction",2),meta);
                assertEquals(6,layer.getSyncType());assertFalse(layer.isRemoteSendAllowed());
                layer.applyPublishedSync(new JSONObject().put("sync_type",1),meta);
                assertEquals(1,layer.getSyncType());
            }
            System.out.println("Verified published descriptions="+configs.length()+" for both origins");
        } finally { map.dispose(); }
    }

    @Test public void invalidMasksCannotAuthorizeUploads() throws Exception {
        for (Object mask:new Object[]{0,15,-1,16,14.5,"14",JSONObject.NULL}) {
            try {
                NgwSyncPolicy.validate(new JSONObject().put("sync_type",mask));
                fail("invalid mask");
            } catch (org.json.JSONException expected) { }
        }
    }
}
