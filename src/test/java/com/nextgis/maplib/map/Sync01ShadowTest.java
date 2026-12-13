package com.nextgis.maplib.map;

import android.content.SyncResult;
import com.nextgis.maplib.util.AccountUtil;
import com.nextgis.maplib.util.Constants;
import com.nextgis.maplib.util.GeoConstants;
import com.nextgis.maplib.util.NgwSyncIo;
import com.nextgis.maplib.util.SyncWorkspaceSession;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.stream.Stream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, manifest=Config.NONE,
        application=Sync01ShadowTest.IdentityApplication.class,
        shadows=NGWVectorLayerFullSnapshotResourcesTest.QuietLog.class)
public class Sync01ShadowTest {
    private static final String BINDING = "v1:33:11:22:19";
    public static class IdentityApplication extends NGWVectorLayerFullSnapshotResourcesTest.ModelApplication {
        String login = "first";
        @Override public String getAccountLogin(android.accounts.Account account) { return login; }
    }
    private int requests;
    private int downloads;

    @Test public void realSqlitePullAlwaysReadsEvenOnMatchOrMissingHistory() throws Exception {
        Path root = Files.createTempDirectory("sync01-sqlite-");
        NGWVectorLayerFullSnapshotResourcesTest.ModelApplication app =
                (NGWVectorLayerFullSnapshotResourcesTest.ModelApplication)RuntimeEnvironment.getApplication();
        MapContentProviderHelper map = new MapContentProviderHelper(app, root.resolve("test.ngm").toFile(),
                app.getLayerFactory(), false);
        try {
            String ready = rows("ready", "ready").replace("\"row_count\":\"4\"", "\"row_count\":\"0\"");
            ready = ready.replace("\"ids_hash\":\"" + new String(new char[64]).replace('\0','a'),
                    "\"ids_hash\":\"" + Sync01Shadow.hashIds(Collections.emptyList()));
            final String emptyResponse = ready;
            URL mock = new URL("https://example.invalid/feature/");
            NGWVectorLayer layer = new NGWVectorLayer(app, root.resolve("technical_features").toFile()) {
                { mAccountName = "rel03-technical"; mRemoteId = 11; }
                @Override String readSync01(AccountUtil.AccountData account, long service) {
                    assertEquals(33, service);
                    requests++;
                    if (requests == 5) return emptyResponse.replace("ready", "full");
                    if (requests == 6) return null;
                    return emptyResponse;
                }
                @Override protected HttpURLConnection getConnection(AccountUtil.AccountData data) {
                    downloads++;
                    return new HttpURLConnection(mock) {
                        @Override public int getResponseCode() { return 200; }
                        @Override public int getContentLength() { return 2; }
                        @Override public InputStream getInputStream() {
                            return new ByteArrayInputStream(new byte[]{91, 93});
                        }
                        @Override public void disconnect() {}
                        @Override public boolean usingProxy() { return false; }
                        @Override public void connect() { throw new AssertionError("Network forbidden"); }
                    };
                }
            };
            map.setCollectorProjectMetadata(CollectorProjectMetadata.create("rel03-technical", 88, "pilot", null));
            map.addLayer(layer);
            layer.setSyncType(Constants.SYNC_DATA | Constants.SYNC_ATTACH);
            layer.setSyncDirection(2);
            layer.setCollectorEditable(false);
            layer.beginBulkImport();
            layer.create(GeoConstants.GTPoint, Collections.emptyList());
            Field binding = NGWVectorLayer.class.getDeclaredField("mSync01Hint");
            binding.setAccessible(true);
            Method pull = NGWVectorLayer.class.getDeclaredMethod("getFullSnapshotChangesFromServerStreaming",
                    String.class, SyncResult.class);
            pull.setAccessible(true);
            ArrayList<String> phases = new ArrayList<>();
            for (int n = 0; n < 10; n++) {
                if (n == 2) {
                    // A new layer has null. Reloading config.json reads a missing filter as "".
                    assertNull(layer.getServerWhere());
                    JSONObject saved = layer.toJSON();
                    assertFalse(saved.has("server_where"));
                    layer.setServerWhere(saved.optString("server_where"));
                    assertEquals("", layer.getServerWhere());
                }
                if (n == 5) ((IdentityApplication)app).login = "second";
                if (n == 9) ((IdentityApplication)app).login = "first";
                binding.set(layer, n == 0 ? null : hint(11));
                try (SyncWorkspaceSession run = new SyncWorkspaceSession(map, n == 7 || n == 8 ? "other" : "pilot", NgwSyncIo.captureGeneration(),
                        (l,phase,status,id,attempt,error) -> { if (phase.startsWith("sync01_")) phases.add(phase); });
                     SyncWorkspaceSession.Scope scope = run.enter()) {
                    SyncResult result = new SyncResult();
                    assertTrue((Boolean)pull.invoke(layer, app.getAuthority(), result));
                    assertFalse(result.hasError());
                }
                assertEquals(2 * n - (n >= 3 ? 1 : 0) - (n >= 4 ? 1 : 0), requests);
                assertEquals(n + 1, downloads);
            }
            assertEquals(java.util.Arrays.asList("sync01_baseline", "sync01_match",
                    "sync01_incomplete", "sync01_incomplete", "sync01_baseline", "sync01_match",
                    "sync01_baseline", "sync01_match", "sync01_baseline"), phases);
        } finally {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            map.closeSyncWorkspace();
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) {
                    assertFalse(Files.isSymbolicLink(path));
                    Files.delete(path);
                }
            }
        }
    }

    @Test public void samePayloadAfterCommittedRoundTripDoesNotCertifyIntermediateSnapshot() throws Exception {
        Sync01Shadow.Snapshot first = Sync01Shadow.sample(this, "a", hint(11), id -> rows("ready", "ready"));
        assertNotNull(first);
        assertTrue(first.sameReadWindow(first));
        assertFalse(first.sameReadWindow(null));
        for (String response : new String[]{
                rows("ready","ready").replace("4294967503","4294967505"),
                rows("ready","ready").replace("4294967503","4294967502"),
                rows("ready","ready").replace("2026","2027"),
                rows("ready","ready").replace("000000000001","000000000002"),
                rows("ready","ready").replace("aaaaaaaa","bbbbbbbb"),
                rows("full","ready"), rows("wait","ready")}) {
            assertFalse(first.sameReadWindow(Sync01Shadow.sample(new Object(), "a", hint(11), id -> response)));
        }
    }

    @Test public void omittedOrRepeatedFieldIsNotExplicitNull() throws Exception {
        java.util.List<com.nextgis.maplib.datasource.Field> fields = Collections.singletonList(
                new com.nextgis.maplib.datasource.Field(GeoConstants.FTString, "label", "label"));
        for (String body : new String[]{"\"label\":null", "", "\"label\":null,\"label\":null", "\"other\":1"}) {
            com.nextgis.maplib.util.NGWUtil.SnapshotShape shape =
                    new com.nextgis.maplib.util.NGWUtil.SnapshotShape(fields);
            String json = "{\"id\":1,\"geom\":\"POINT (0 0)\",\"fields\":{" + body + "}}";
            try (android.util.JsonReader reader = new android.util.JsonReader(new java.io.StringReader(json))) {
                com.nextgis.maplib.util.NGWUtil.readNGWFeature(reader, fields, GeoConstants.CRS_WEB_MERCATOR, shape);
            }
            assertEquals("\"label\":null".equals(body), shape.complete());
        }
    }

    private final class Fixture implements AutoCloseable {
        final Path root = Files.createTempDirectory("sync01-proof-");
        final IdentityApplication app = (IdentityApplication)RuntimeEnvironment.getApplication();
        final MapContentProviderHelper map = new MapContentProviderHelper(app,
                root.resolve("test.ngm").toFile(), app.getLayerFactory(), false);
        final android.database.sqlite.SQLiteDatabase db = map.getDatabase(false);
        final Method pull = NGWVectorLayer.class.getDeclaredMethod("getFullSnapshotChangesFromServerStreaming",
                String.class, SyncResult.class);
        final Field binding = NGWVectorLayer.class.getDeclaredField("mSync01Hint");
        final Probe layer, sibling;
        final ArrayList<String> phases = new ArrayList<>();

        Fixture() throws Exception {
            map.setCollectorProjectMetadata(CollectorProjectMetadata.create("rel03-technical", 88, "pilot", null));
            pull.setAccessible(true);
            binding.setAccessible(true);
            layer = new Probe("probe_features", 11);
            sibling = new Probe("other_features", 22);
        }

        class Probe extends NGWVectorLayer {
            int code = 200;
            int observations;
            String fault = "";
            long id = 1;
            final String table;
            Probe(String name, int resource) throws Exception {
                super(Fixture.this.app, Fixture.this.root.resolve(name).toFile());
                table = name;
                mAccountName = "rel03-technical";
                mRemoteId = resource;
                map.addLayer(this);
                setSyncType(Constants.SYNC_DATA | Constants.SYNC_ATTACH);
                setSyncDirection(2);
                setCollectorEditable(false);
                beginBulkImport();
                create(GeoConstants.GTPoint, Collections.emptyList());
                binding.set(this, hint(resource));
            }

            @Override String readSync01(AccountUtil.AccountData account, long service) {
                assertFalse(db.inTransaction());
                boolean closing = ++observations == 2;
                if ("offline".equals(fault) || closing && "late_offline".equals(fault)) return null;
                if (closing && "race".equals(fault)) {
                    java.util.concurrent.FutureTask<Void> write = new java.util.concurrent.FutureTask<>(() -> {
                        db.beginTransaction();
                        try {
                            db.execSQL("UPDATE " + table + " SET _id=77");
                            db.execSQL("INSERT INTO " + getChangeTableName()
                                    + "(feature_id,operation,attach_id,attach_operation) VALUES(77,2,-1,0)");
                            db.setTransactionSuccessful();
                        } finally { db.endTransaction(); }
                        return null;
                    });
                    new Thread(write).start();
                    try { write.get(5, java.util.concurrent.TimeUnit.SECONDS); }
                    catch (Exception e) { throw new AssertionError(e); }
                }
                try {
                    JSONArray payload = new JSONArray(rows("ready", "ready"));
                    for (int i = 0; i < 2; i++) {
                        JSONObject f = payload.getJSONObject(i).getJSONObject("fields");
                        f.put("row_count","1").put("ids_hash",Sync01Shadow.hashIds(Collections.singletonList(id)));
                        if (closing && "aba".equals(fault)) f.put("boundary_tx","4294967505");
                    }
                    return payload.toString();
                } catch (Exception e) { throw new AssertionError(e); }
            }

            @Override protected HttpURLConnection getConnection(AccountUtil.AccountData data) throws java.io.IOException {
                assertFalse(db.inTransaction());
                byte[] body = ("[{\"id\":" + id + ",\"geom\":\"POINT (0 0)\",\"fields\":{}}]")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                return new HttpURLConnection(new URL("https://example.invalid/feature/")) {
                    @Override public int getResponseCode() { return code; }
                    @Override public String getResponseMessage() { return "fixture"; }
                    @Override public int getContentLength() { return body.length; }
                    @Override public InputStream getInputStream() {
                        return new ByteArrayInputStream(body, 0, "truncated".equals(fault) ? 7 : body.length);
                    }
                    @Override public void disconnect() {}
                    @Override public boolean usingProxy() { return false; }
                    @Override public void connect() { throw new AssertionError("Network forbidden"); }
                };
            }

            @Override protected boolean createNewFeature(com.nextgis.maplib.datasource.Feature feature, String authority) {
                boolean applied = super.createNewFeature(feature, authority);
                if ("full".equals(fault)) {
                    assertTrue(applied && db.inTransaction());
                    throw new android.database.sqlite.SQLiteFullException("Injected after insert");
                }
                if ("silently_lost".equals(fault)) db.delete(table, null, null);
                return applied;
            }

            boolean run(String mode) throws Exception {
                fault = mode;
                observations = 0;
                phases.clear();
                try (SyncWorkspaceSession owner = new SyncWorkspaceSession(map, "pilot", NgwSyncIo.captureGeneration(),
                        (l,phase,status,request,attempt,e) -> { if (phase.startsWith("sync01_")) phases.add(phase); });
                     SyncWorkspaceSession.Scope ignored = owner.enter()) {
                    // Other Robolectric classes may already have initialized the shared URI matcher.
                    return (Boolean)pull.invoke(this, VectorLayer.mAuthority, new SyncResult());
                }
            }

            String seal() {
                try (android.database.Cursor cursor = db.rawQuery(
                        "SELECT seal FROM lisa_sync01_v1 WHERE layer=?", new String[]{table})) {
                    return cursor.moveToFirst() ? cursor.getString(0) : null;
                }
            }

            long value() { return android.database.DatabaseUtils.longForQuery(db,
                    "SELECT coalesce(max(_id),-1) FROM " + table, null); }
        }

        @Override public void close() throws Exception {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            map.closeSyncWorkspace();
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) {
                    assertFalse(Files.isSymbolicLink(p));
                    Files.delete(p);
                }
            }
        }
    }

    @Test public void decisionRechecksSealContentsAndOutboxInsideWriter() throws Exception {
        try (Fixture f = new Fixture()) {
            assertTrue(f.layer.run(""));
            Sync01Shadow.Snapshot sample = Sync01Shadow.sample(new Object(), "fresh", hint(11),
                    id -> f.layer.readSync01(null, id));
            Method identity = NGWVectorLayer.class.getDeclaredMethod("sync01Identity",
                    SyncWorkspaceSession.class, AccountUtil.AccountData.class, Sync01Shadow.Hint.class);
            identity.setAccessible(true);
            try (SyncWorkspaceSession run = new SyncWorkspaceSession(f.map, "pilot");
                 SyncWorkspaceSession.Scope ignored = run.enter()) {
                String key = (String)identity.invoke(f.layer, run,
                        AccountUtil.getAccountData(f.app, "rel03-technical"), f.binding.get(f.layer));
                Sync01Store check = new Sync01Store(f.db, f.layer, key);
                assertEquals("candidate", check.inspect(sample));
                assertFalse(check.confirmedFull(f.db, sample));
                for (String sql : new String[]{
                        "UPDATE lisa_sync01_v1 SET seal='damaged'",
                        "UPDATE probe_features SET _id=88",
                        "INSERT INTO " + f.layer.getChangeTableName()
                                + "(feature_id,operation,attach_id,attach_operation) VALUES(1,16,77,2)",
                        "CREATE TABLE epoch_changed (id INTEGER)"}) {
                    f.db.beginTransaction();
                    try {
                        assertTrue(check.confirmedFull(f.db, sample));
                        f.db.execSQL(sql);
                        assertFalse(sql, check.confirmedFull(f.db, sample));
                    } finally { f.db.endTransaction(); }
                }
            }
        }
    }

    @Test public void errorsPreservePreviousPairAndIndependentSibling() throws Exception {
        try (Fixture f = new Fixture()) {
            assertTrue(f.layer.run(""));
            String seal = f.layer.seal();
            assertNotNull(seal);
            f.layer.id = 2;
            for (String fault : new String[]{"truncated", "full", "403", "206"}) {
                f.layer.code = Character.isDigit(fault.charAt(0)) ? Integer.parseInt(fault) : 200;
                assertFalse(fault, f.layer.run(fault));
                assertEquals(1, f.layer.value());
                assertEquals(seal, f.layer.seal());
                assertTrue(f.sibling.run(""));
                assertNotNull(f.sibling.seal());
                assertEquals(seal, f.layer.seal());
            }
            f.layer.code = 200;
            assertTrue(f.layer.run(""));
            assertEquals(2, f.layer.value());
            assertNotEquals(seal, f.layer.seal());
            assertTrue(f.layer.run(""));
            assertEquals(Collections.singletonList("sync01_match"), f.phases);
        }
    }

    @Test public void unprovenOrPartiallyAppliedReadCannotPublish() throws Exception {
        try (Fixture f = new Fixture()) {
            for (String fault : new String[]{"offline", "late_offline", "aba", "silently_lost"}) {
                assertTrue(f.layer.run(""));
                assertNotNull(f.layer.seal());
                f.layer.id++;
                assertTrue(f.layer.run(fault));
                assertNull(fault, f.layer.seal());
                assertEquals(Collections.singletonList("sync01_incomplete"), f.phases);
                assertEquals("silently_lost".equals(fault) ? -1 : f.layer.id, f.layer.value());
                assertTrue(f.layer.run(""));
                assertEquals(Collections.singletonList("sync01_baseline"), f.phases);
                assertEquals(f.layer.id, f.layer.value());
            }
        }
    }

    @Test public void recreatedTableAndDamagedProofRequireNewBaseline() throws Exception {
        try (Fixture f = new Fixture()) {
            assertTrue(f.layer.run(""));
            assertNotNull(f.layer.seal());
            f.db.execSQL("UPDATE lisa_sync01_v1 SET selected=0");
            assertTrue(f.layer.run(""));
            assertEquals(Collections.singletonList("sync01_baseline"), f.phases);
            f.db.execSQL("ALTER TABLE probe_features RENAME TO previous_features");
            f.db.execSQL("CREATE TABLE probe_features AS SELECT * FROM previous_features");
            assertTrue(f.layer.run(""));
            assertEquals(Collections.singletonList("sync01_baseline"), f.phases);
            assertTrue(f.layer.run(""));
            assertEquals(Collections.singletonList("sync01_match"), f.phases);
            f.db.execSQL("DROP TABLE lisa_sync01_v1");
            f.db.execSQL("CREATE TABLE lisa_sync01_v1 (unrelated TEXT)");
            f.layer.id = 2;
            assertTrue(f.layer.run(""));
            assertEquals(2, f.layer.value());
            assertEquals(Collections.singletonList("sync01_incomplete"), f.phases);
            assertEquals(0, android.database.DatabaseUtils.queryNumEntries(f.db, "lisa_sync01_v1"));
        }
    }

    @Test public void concurrentEditorCommitsDuringNetworkAndStaleDeletePlanIsRefused() throws Exception {
        try (Fixture f = new Fixture()) {
            assertTrue(f.layer.run(""));
            String seal = f.layer.seal();
            f.layer.id = 2;
            assertFalse(f.layer.run("race"));
            assertEquals(77, f.layer.value());
            assertEquals(seal, f.layer.seal());
            assertFalse(f.layer.run(""));
            assertEquals(77, f.layer.value());
            assertEquals(1, android.database.DatabaseUtils.queryNumEntries(f.db, f.layer.getChangeTableName()));
            assertTrue(f.sibling.run(""));
            assertNotNull(f.sibling.seal());
        }
    }

    private JSONObject meta(int id, String binding) throws Exception {
        String key = id == 11 ? "lh_mery_recent" : "vertexfeature_recent";
        return new JSONObject()
                .put("resource", new JSONObject().put("cls", "postgis_layer").put("keyname", key).put("id", id))
                .put("postgis_layer", new JSONObject().put("schema", "lh_mera")
                        .put("table", id == 11 ? key : key + "_poly").put("column_id", "id")
                        .put("column_geom", "geom").put("connection", new JSONObject().put("id", 19)))
                .put("resmeta", new JSONObject().put("items", new JSONObject().put(Sync01Shadow.KEY, binding)));
    }

    private Sync01Shadow.Hint hint(int id) throws Exception {
        return Sync01Shadow.hint(meta(id, BINDING), id);
    }

    private String rows(String first, String second) throws Exception {
        JSONArray result = new JSONArray();
        String hash = new String(new char[64]).replace('\0','a');
        for (int i = 2; i > 0; i--) {
            JSONObject f = new JSONObject().put("layer_key", i == 1 ? "lh_mery_recent" : "vertexfeature_recent")
                    .put("status", i == 1 ? first : second).put("protocol", 1)
                    .put("generation", "00000000-0000-0000-0000-000000000001")
                    .put("source_scope", hash).put("calendar_year", 2026).put("boundary_tx", "4294967503")
                    .put("row_count", "4").put("ids_hash", hash).put("data_hash", hash);
            result.put(new JSONObject().put("id", i).put("fields", f));
        }
        return result.toString();
    }

    @Test public void legacyAndUnrelatedLayersIssueNoRequests() throws Exception {
        JSONObject office = meta(11, BINDING);
        office.getJSONObject("postgis_layer").put("schema", "basic").put("table", "office");
        for (JSONObject obj : new JSONObject[]{null, new JSONObject(), office, meta(11, null),
                meta(11,"https://elsewhere"), meta(11,"v1:33:11:22:20"), meta(22,BINDING)}) {
            Sync01Shadow.Hint h = Sync01Shadow.hint(obj, 11);
            assertNull(h);
            assertNull(Sync01Shadow.sample(this, "a", h, id -> { requests++; return null; }));
        }
        assertEquals(0, requests);
    }

    @Test public void districtRequiresExactIdSetAndCompleteCandidateList() throws Exception {
        Sync01Shadow.Snapshot global = Sync01Shadow.sample(this, "a", hint(11), id -> rows("ready","ready"));
        JSONArray list = new JSONArray();
        for (String key : new String[]{"east, west", "west_2", "west"})
            list.put(new JSONObject().put("id", list.length()+1).put("fields", new JSONObject().put("district",key)));
        java.util.List<Long> selected = java.util.Arrays.asList(1L,3L);
        Sync01Shadow.Snapshot subset = global.selection("west",3,list.toString(),selected);
        assertEquals(2, subset.rows);
        assertEquals(4, global.rows);
        assertEquals("sync01_match",subset.compare(subset.encode(),2,0,false));
        assertNull(global.selection("west",4,list.toString(),selected));
        assertNull(global.selection("west",3,list.toString(),java.util.Arrays.asList(1L,2L)));
        list.getJSONObject(1).put("id",1);
        assertNull(global.selection("west",3,list.toString(),selected));
        assertEquals(0,global.selection("west",0,"[]",Collections.emptyList()).rows);
        assertTrue(Sync01Shadow.eligible(false,true,false,true,"fld_district__like=%25west%25",false));
    }

    @Test public void onlyDownloadOnlyWithoutCustomFilters() {
        assertTrue(Sync01Shadow.eligible(false,true,false,false,null,false));
        assertFalse(Sync01Shadow.eligible(true,true,false,false,null,false));
        assertFalse(Sync01Shadow.eligible(false,false,false,false,null,false));
        assertFalse(Sync01Shadow.eligible(false,true,true,false,null,false));
        assertFalse(Sync01Shadow.eligible(false,true,false,true,null,false));
        assertFalse(Sync01Shadow.eligible(false,true,false,false,"district=7",false));
        assertFalse(Sync01Shadow.eligible(false,true,false,false,null,true));
    }

    @Test public void mixedHistorySharesOneReadOnlyWithinAccountAndRun() throws Exception {
        Sync01Shadow.Fetch read = id -> { assertEquals(33, id); requests++; return rows("ready", "full"); };
        assertNull(Sync01Shadow.sample(this, "a", hint(22), read));
        assertNotNull(Sync01Shadow.sample(this, "a", hint(11), read));
        assertEquals(1, requests);
        assertNotNull(Sync01Shadow.sample(this, "b", hint(11), read));
        assertNotNull(Sync01Shadow.sample(new Object(), "a", hint(11), read));
        assertEquals(3, requests);
    }

    @Test public void deniedPartialUnknownAndPendingAreNotMarkers() throws Exception {
        String good = rows("ready","ready");
        for (String response : new String[]{null, "[]", "bad", good.substring(0, good.length()-2),
                rows("wait","wait"), rows("full","full"), rows("unknown","ready"),
                good.replaceFirst("4294967503","4294967504"), good.replace("lh_mery_recent","office")}) {
            assertNull(Sync01Shadow.sample(new Object(), "a", hint(11), id -> response));
        }
        Sync01Shadow.Fetch denied = id -> { requests++; throw new java.io.IOException(); };
        assertNull(Sync01Shadow.sample(this, "a", hint(11), denied));
        assertNull(Sync01Shadow.sample(this, "a", hint(22), denied));
        assertEquals(1, requests);
    }

    @Test public void predictionsRequireMatchingCompleteSnapshots() throws Exception {
        Sync01Shadow.Snapshot s = Sync01Shadow.sample(this, "a", hint(11), id -> rows("ready","ready"));
        assertNotNull(s);
        assertEquals("sync01_baseline", s.compare(null,4,0,true));
        assertEquals("sync01_match", s.compare(s.encode(),4,0,false));
        assertEquals("sync01_mismatch", s.compare(s.encode(),4,0,true));
        assertEquals("sync01_incomplete", s.compare(s.encode(),3,0,false));
        assertEquals("sync01_incomplete", s.compare(s.encode(),4,1,false));
        assertEquals("sync01_refresh", s.compare(s.encode().replace("2026","2025"),4,0,false));
        assertEquals("sync01_refresh", s.compare(s.encode().replace("4294967503","4294967504"),4,0,false));
    }
}
