package com.nextgis.maplib.util;

import org.junit.Test;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class MapRuntimeDiagnosticsTest {
    @Test public void startupSeparatesManyCountsFromOneLongRead() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        MapRuntimeDiagnostics.Trace startup = engine.beginStartup();
        for (int ms : new int[]{4, 150, 6}) {
            try (var ignored = engine.startupStep(MapRuntimeDiagnostics.StartupPhase.SQLITE_ROW_COUNT)) {
                fake.advance(ms);
            }
        }
        try (var ignored = engine.startupStep(MapRuntimeDiagnostics.StartupPhase.SPATIAL_INDEX_READ)) {
            fake.advance(1300);
            var snapshot = startup.snapshot();
            assertEquals("spatial_index_read", snapshot.get("phase"));
            assertEquals(1300L, snapshot.get("current_segment_ms"));
            assertEquals(3, ((Map<?,?>)snapshot.get("stage_entries")).get("sqlite_row_count"));
            assertEquals(150L, ((Map<?,?>)snapshot.get("longest_completed_step_ms")).get("sqlite_row_count"));
            assertEquals(160L, ((Map<?,?>)snapshot.get("stage_ms")).get("sqlite_row_count"));
        }
        startup.finish(0, null);
    }

    @Test public void optionalCheckpointFailureCannotBreakTheMap() {
        try {
            MapRuntimeDiagnostics.setCheckpointObserver(stage -> { throw new SecurityException(); });
            MapRuntimeDiagnostics.checkpoint(MapRuntimeDiagnostics.Checkpoint.RENDER_DETACH);
        } finally { MapRuntimeDiagnostics.setCheckpointObserver(null); }
    }

    @Test public void startupWatcherRecordsNestedPhaseAndRestoresEnclosingOperation() {
        Fake fake = new Fake();
        MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        MapRuntimeDiagnostics.Trace startup = engine.beginStartup();
        startup.phase("gis_application_load");
        try (MapRuntimeDiagnostics.StartupStep parse =
                     engine.startupStep(MapRuntimeDiagnostics.StartupPhase.LAYER_CONFIG_PARSE)) {
            fake.advance(20);
            try (MapRuntimeDiagnostics.StartupStep rows =
                         engine.startupStep(MapRuntimeDiagnostics.StartupPhase.SQLITE_ROW_COUNT)) {
                fake.advance(1200);
                fake.checks.get(0).run();
                Map<?, ?> observed = (Map<?, ?>) fake.saved.get("startup");
                assertEquals("sqlite_row_count", observed.get("phase"));
                Map<?, ?> phases = (Map<?, ?>) observed.get("stage_ms");
                assertEquals(20L, phases.get("layer_config_parse"));
                assertEquals(1200L, phases.get("sqlite_row_count"));
            }
            assertEquals("layer_config_parse", startup.snapshot().get("phase"));
        }
        assertEquals("gis_application_load", startup.snapshot().get("phase"));
        startup.finish(0, null);
        try (MapRuntimeDiagnostics.StartupStep ignored =
                     engine.startupStep(MapRuntimeDiagnostics.StartupPhase.MAPLIBRE_INITIALIZATION)) {
            assertEquals("finished", startup.snapshot().get("phase"));
        }
        assertEquals(1, fake.checks.size());
    }

    @Test public void sqliteInlineAndPfdCountsStayBoundedNumericWithoutMemoryReads() {
        Fake fake=new Fake();MapRuntimeDiagnostics.Engine engine=new MapRuntimeDiagnostics.Engine(fake);
        MapRuntimeDiagnostics.SqliteScope scope=engine.beginSqlite(8,12,"sqlite_native");
        scope.count(MapRuntimeDiagnostics.SqliteCount.INLINE_BLOBS,32);scope.count(MapRuntimeDiagnostics.SqliteCount.PFD_BLOBS,2);
        scope.count(MapRuntimeDiagnostics.SqliteCount.BLOB_BYTES,32768);scope.finish(MapRuntimeDiagnostics.SqliteOutcome.RETURNED_TO_SDK);
        Map<?,?> current=(Map<?,?>)((List<?>)fake.saved.get("source_observations")).get(0);
        Map<?,?> counts=(Map<?,?>)current.get("counts");
        assertEquals(32L,counts.get("inline_blobs"));assertEquals(2L,counts.get("pfd_blobs"));assertEquals(32768L,counts.get("blob_bytes"));
        assertEquals(0,fake.memoryCalls);assertTrue(engine.sqliteActive.isEmpty());
    }
    @Test public void sqlitePhasesSeparateQueueBlobDecodeAndMainWithoutReadingMemory() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        MapRuntimeDiagnostics.SqliteScope scope = engine.beginSqlite(7, 12, "sqlite_native");
        scope.identity(41, 9); fake.advance(20);
        scope.phase(MapRuntimeDiagnostics.SqlitePhase.BLOB_READ); fake.advance(50);
        scope.count(MapRuntimeDiagnostics.SqliteCount.BLOB_BYTES, 8192);
        scope.phase(MapRuntimeDiagnostics.SqlitePhase.GEOMETRY_DECODE); fake.advance(30);
        scope.phase(MapRuntimeDiagnostics.SqlitePhase.MAIN_DISPATCH); fake.advance(1100);
        fake.checks.get(0).run();
        Map<?, ?> current = (Map<?, ?>) ((List<?>) fake.saved.get("source_observations")).get(0);
        assertEquals("main_dispatch", current.get("phase")); assertEquals(false, current.get("finished"));
        assertEquals("active", current.get("outcome")); assertEquals("unverified", current.get("native_content_ready"));
        Map<?, ?> stages = (Map<?, ?>) current.get("stage_ms");
        assertEquals(20.0, (Double) stages.get("io_queue"), 0.001);
        assertEquals(50.0, (Double) stages.get("blob_read"), 0.001);
        assertEquals(30.0, (Double) stages.get("geometry_decode"), 0.001);
        assertEquals(1100.0, (Double) stages.get("main_dispatch"), 0.001);
        assertEquals(8192L, ((Map<?, ?>) current.get("counts")).get("blob_bytes"));
        assertEquals(0, fake.memoryCalls);
        scope.finish(MapRuntimeDiagnostics.SqliteOutcome.RETURNED_TO_SDK);
        fake.advance(10000); fake.checks.get(0).run();
        assertTrue(engine.sqliteActive.isEmpty()); assertEquals(1, fake.cancelled);
        String log = fake.logs.get(fake.logs.size() - 1);
        assertTrue(log.contains("returned_to_sdk")); assertTrue(log.contains("\"native_content_ready\":\"unverified\""));
        for (String forbidden : List.of("latitude", "longitude", "ownerIdentity", "database_path", "error_message", "tile_x", "tile_y"))
            assertFalse(forbidden, log.contains(forbidden));
    }

    @Test public void sqlitePerLayerThrottleRetainsCancelledOutcomeInDelayedFlush() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        engine.beginSqlite(3, 12, "sqlite_native").finish(MapRuntimeDiagnostics.SqliteOutcome.RETURNED_TO_SDK);
        fake.advance(100);
        engine.beginSqlite(3, 12, "sqlite_native").finish(MapRuntimeDiagnostics.SqliteOutcome.CANCELLED);
        assertEquals(1, fake.logs.size());
        fake.advance(10000); fake.checks.get(fake.checks.size() - 1).run();
        assertEquals(2, fake.logs.size());
        String last = fake.logs.get(1);
        assertTrue(last.contains("\"outcome\":\"cancelled\""));
        assertTrue(last.contains("\"returned_to_sdk\":1")); assertTrue(last.contains("\"cancelled\":1"));
        assertTrue(engine.sqliteActive.isEmpty());
    }

    @Test public void sqliteObservationCapacityHasOneWatcherAndExplicitDroppedScopes() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        List<MapRuntimeDiagnostics.SqliteScope> scopes = new ArrayList<>();
        for (int i = 0; i < 17; i++) scopes.add(engine.beginSqlite(4, 12, "sqlite_native"));
        assertEquals(16, engine.sqliteActive.size()); assertEquals(1, fake.checks.size());
        for (MapRuntimeDiagnostics.SqliteScope scope : scopes) scope.finish(MapRuntimeDiagnostics.SqliteOutcome.CANCELLED);
        fake.advance(10000); fake.checks.get(0).run();
        assertTrue(engine.sqliteActive.isEmpty()); assertEquals(1, fake.cancelled);
        String last = fake.logs.get(fake.logs.size() - 1);
        assertTrue(last.contains("\"unobserved_scopes\":1")); assertTrue(last.contains("\"cancelled\":16"));
        int logs = fake.logs.size(); fake.checks.get(0).run(); assertEquals(logs, fake.logs.size());
    }

    @Test public void sqliteLayerLimitReportsOverflowThenReusesOnlyExpiredInactiveSummaries() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        for (int i = 0; i < 32; i++) engine.beginSqlite(i, 12, "sqlite_native")
                .finish(MapRuntimeDiagnostics.SqliteOutcome.PROVIDER_RETURNED);
        engine.beginSqlite(33, 12, "sqlite_native").close();
        fake.advance(1000); fake.checks.get(fake.checks.size() - 1).run();
        assertTrue(fake.logs.get(fake.logs.size() - 1).contains("sqlite_observation_limit"));
        assertTrue(fake.logs.get(fake.logs.size() - 1).contains("\"unobserved_layer_requests\":1"));
        fake.advance(10000);
        MapRuntimeDiagnostics.SqliteScope fresh = engine.beginSqlite(33, 12, "sqlite_native");
        assertNotSame(MapRuntimeDiagnostics.SqliteScope.NONE, fresh);
        fresh.finish(MapRuntimeDiagnostics.SqliteOutcome.RETURNED_TO_SDK);
        assertEquals(32, engine.sqliteLayers.size()); assertTrue(engine.sqliteLayers.containsKey(33));
    }

    @Test public void sqliteClockWriterAndWatcherFailuresReleaseSlotsAndNeverChangeCallerOutcome() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        MapRuntimeDiagnostics.SqliteScope first = engine.beginSqlite(5, 12, "sqlite_native");
        fake.throwClock = true; first.finish(MapRuntimeDiagnostics.SqliteOutcome.CANCELLED);
        assertTrue(engine.sqliteActive.isEmpty()); assertEquals(1, fake.cancelled);
        fake.throwClock = false; fake.throwExecute = true;
        engine.beginSqlite(6, 12, "sqlite_native").finish(MapRuntimeDiagnostics.SqliteOutcome.RETURNED_TO_SDK);
        assertTrue(engine.sqliteActive.isEmpty());
        fake.throwExecute = false; fake.throwWatch = true;
        engine.beginSqlite(7, 12, "sqlite_native").finish(MapRuntimeDiagnostics.SqliteOutcome.RETURNED_TO_SDK);
        assertTrue(engine.sqliteActive.isEmpty()); assertFalse(fake.logs.isEmpty()); assertEquals(0, fake.memoryCalls);
    }
    @Test public void memorySamplesSurviveRestartAndDoNotAttachToAnUnrelatedOldCrash() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        engine.configure("old", 224, "memory-revision");
        Map<String, Object> observed = new LinkedHashMap<>();
        observed.put("classic_sources", 3); observed.put("local_mvt_sources", 2); observed.put("raster_sources", 1);
        observed.put("available_ram_bytes", 4_294_967_296L); observed.put("java_headroom_bytes", 314_572_800L);
        observed.put("system_threshold_bytes", 134_217_728L); observed.put("system_low_memory", false);
        observed.put("free_memory_reserve_bytes", 67_108_864L); observed.put("tile_work_limit", 2);
        observed.put("global_economy", "none");
        // Stale producers/untrusted additions cannot restore the removed used-memory budget.
        observed.put("process_budget_bytes", 805_306_368L);
        observed.put("process_pressure_target_bytes", 805_306_368L);
        observed.put("latitude", 1.23); observed.put("database_path", "/private/technical");
        engine.observeMemory(observed);
        Map<?, ?> memory = (Map<?, ?>) engine.forEvent(fake.wall).get("memory");
        assertEquals(2, memory.get("local_mvt_sources"));
        assertEquals(4_294_967_296L, memory.get("available_ram_bytes"));
        assertEquals(314_572_800L, memory.get("java_headroom_bytes"));
        assertEquals(134_217_728L, memory.get("system_threshold_bytes"));
        assertEquals(false, memory.get("system_low_memory"));
        assertEquals(67_108_864L, memory.get("free_memory_reserve_bytes"));
        assertEquals(2, memory.get("tile_work_limit")); assertEquals("none", memory.get("global_economy"));
        for (String forbidden : List.of("process_budget_bytes", "process_pressure_target_bytes", "latitude", "database_path"))
            assertFalse(forbidden, memory.containsKey(forbidden));
        assertTrue(engine.forEvent(fake.wall - 60000).isEmpty());
        Fake next = new Fake(); next.saved = fake.saved; next.wall = fake.wall + 60000;
        MapRuntimeDiagnostics.Engine restarted = new MapRuntimeDiagnostics.Engine(next);
        restarted.configure("new", 225, "next-revision"); restarted.observeMemory(Map.of("classic_sources", 1));
        assertEquals("memory-revision", restarted.forEvent(fake.wall + 1000).get("source_revision"));
        Map<?, ?> previous = (Map<?, ?>) restarted.forEvent(fake.wall + 1000).get("memory");
        assertEquals(4_294_967_296L, previous.get("available_ram_bytes"));
        assertFalse(previous.containsKey("process_budget_bytes"));
        assertFalse(previous.containsKey("process_pressure_target_bytes"));
    }

    @Test public void sourceCountersKeepOnlyEightObservationsWithoutCoordinatesOrDatabasePaths() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        engine.configure("x", 224, "source-revision");
        for (int i = 0; i < 12; i++) try (MapRuntimeDiagnostics.SourceScope source =
                new MapRuntimeDiagnostics.SourceScope(engine, i, i % 2 == 0 ? "classic" : "local_mvt", "native_source")) {
            source.features(i * 10); source.payload("geometry", 12, 516, 12, 48, 3); fake.advance(30);
        }
        List<?> rows = (List<?>) engine.forEvent(fake.wall).get("source_observations");
        assertEquals(8, rows.size());
        Map<?, ?> latest = (Map<?, ?>) rows.get(rows.size() - 1);
        assertEquals(11, latest.get("layer_id")); assertEquals(110, latest.get("feature_count"));
        assertNotNull(latest.get("memory_before")); assertNotNull(latest.get("memory_after"));
        assertEquals(true, latest.get("finished"));
        assertEquals("geometry", latest.get("payload_role"));
        assertEquals(516L, latest.get("original_property_count"));
        assertEquals(48L, latest.get("native_property_count"));
        assertEquals(3, latest.get("nonempty_label_count"));
        assertTrue(engine.forEvent(fake.wall + 60000).isEmpty());
    }
    static class Fake implements MapRuntimeDiagnostics.Adapter {
        long now = 100, wall = 100000;
        final List<Runnable> checks = new ArrayList<>();
        final List<String> logs = new ArrayList<>();
        Map<String, Object> saved;
        int cancelled;
        int memoryCalls;
        boolean throwClock, throwExecute, throwWatch;
        void advance(long delta) { now += delta; wall += delta; }
        public long now() { if (throwClock) throw new IllegalStateException("clock unavailable"); return now; }
        public long wall() { if (throwClock) throw new IllegalStateException("clock unavailable"); return wall; }
        public int pid() { return 42; }
        public MapRuntimeDiagnostics.Cancel watch(Runnable task) {
            if (throwWatch) throw new IllegalStateException("watch unavailable");
            checks.add(task); return () -> cancelled++;
        }
        public void execute(Runnable task) { if (throwExecute) throw new IllegalStateException("writer unavailable"); task.run(); }
        public void log(String value) { logs.add(value); }
        public void write(Map<String, Object> data) { saved = data; }
        public Map<String, Object> read() { return saved; }
        public Map<String, Object> memory() { memoryCalls++; return Map.of("available_bytes", 1024L); }
    }

    @Test public void fastQueriesHaveNoLogsOrDiskWritesAndCancelTheWatch() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        MapRuntimeDiagnostics.Trace trace = engine.begin("render_query", fake.now);
        fake.advance(30); trace.finish(2, null);
        fake.checks.get(0).run(); // A queued late callback must not report a finished query.
        assertEquals(1, fake.cancelled);
        assertTrue(fake.logs.isEmpty()); assertNull(fake.saved); assertTrue(engine.active.isEmpty());
    }

    @Test public void logThrottlingNeverLeavesAnOlderBlockedOperationOnDisk() {
        for (String kind : List.of("startup", "render_query")) {
            Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
            MapRuntimeDiagnostics.Trace first = engine.begin(kind, fake.now);
            first.phase("first"); fake.advance(1100); first.check(); first.finish(0, null);
            MapRuntimeDiagnostics.Trace next = engine.begin(kind, fake.now);
            next.phase("second"); fake.advance(1100); next.check();
            assertEquals("second", ((Map<?, ?>) fake.saved.get(kind)).get("phase"));
            assertEquals(false, ((Map<?, ?>) fake.saved.get(kind)).get("finished"));
            assertEquals("Repeated text logs stay limited", 2, fake.logs.size());
        }
    }

    @Test public void independentObserverRecordsAQueryThatNeverReturns() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        engine.configure("1.2", 23, "revision");
        engine.lastFrame = fake.now; engine.mapState = "resumed";
        MapRuntimeDiagnostics.Trace tile = engine.begin("tile", fake.now);
        tile.put("layer_id", 5); tile.phase("query_ids");
        MapRuntimeDiagnostics.Trace query = engine.begin("render_query", fake.now);
        query.put("target", "marker-layer"); query.put("mode", 0); query.phase("native_query");
        fake.advance(1200); query.check();
        Map<String, Object> context = engine.forEvent(fake.wall);
        assertEquals("revision", context.get("source_revision"));
        Map<?, ?> state = (Map<?, ?>) context.get("render_query");
        assertEquals("native_query", state.get("phase")); assertEquals(false, state.get("finished"));
        assertEquals(1200L, state.get("elapsed_ms")); assertEquals(1200L, state.get("last_frame_age_ms"));
        assertEquals(1, ((List<?>) state.get("active_tiles")).size());
        assertNotNull(fake.saved); assertFalse(((List<?>) state.get("thread_stack")).isEmpty());
    }

    @Test public void reasonsDoNotSuppressEachOtherAndRepeatedWarningsCountTheSuppressedEvents() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        engine.reject(1, "queue_full", 2, 16, null);
        engine.reject(2, "heap_headroom", 2, 15, null);
        for (int i = 0; i < 4; i++) engine.reject(10 + i, "queue_full", 2, 16, null);
        assertEquals(2, fake.logs.size());
        fake.advance(MapRuntimeDiagnostics.REPEAT_MS);
        engine.reject(20, "queue_full", 2, 16, null);
        assertEquals(3, fake.logs.size());
        assertTrue(fake.logs.get(2).contains("\"suppressed\":4"));
        assertTrue(fake.logs.get(2).contains("\"queued\":16"));
    }

    @Test public void tileStagesSeparateQueueWaitLockWaitReadsAndEncoding() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        MapRuntimeDiagnostics.Trace trace = engine.begin("tile", fake.now - 40);
        trace.put("queue_ms", 40L);
        trace.phase("wait_layer_lock"); fake.advance(200);
        trace.phase("query_ids"); fake.advance(100);
        trace.phase("feature_read_clip"); trace.featureRead(); trace.featureRead(); fake.advance(250);
        trace.phase("mvt_encode"); fake.advance(100); trace.finish(50, null);
        Map<?, ?> tile = (Map<?, ?>) engine.forEvent(fake.wall).get("local_tile");
        Map<?, ?> timings = (Map<?, ?>) tile.get("stage_ms");
        assertEquals(200L, timings.get("wait_layer_lock")); assertEquals(100L, timings.get("query_ids"));
        assertEquals(250L, timings.get("feature_read_clip")); assertEquals(100L, timings.get("mvt_encode"));
        assertEquals(2, tile.get("features_read")); assertEquals(40L, tile.get("queue_ms"));
    }

    @Test public void historicalEventUsesTheSavedProcessAndRejectsUnrelatedTimes() {
        Fake old = new Fake(); MapRuntimeDiagnostics.Engine previous = new MapRuntimeDiagnostics.Engine(old);
        previous.configure("old", 12, "old-revision");
        MapRuntimeDiagnostics.Trace query = previous.begin("render_query", old.now);
        old.advance(1000); query.check();
        Fake fresh = new Fake(); fresh.saved = old.saved; fresh.wall = old.wall + 60000;
        MapRuntimeDiagnostics.Engine restarted = new MapRuntimeDiagnostics.Engine(fresh);
        restarted.configure("new", 13, "new-revision");
        assertEquals("old-revision", restarted.forEvent(old.wall + 2000).get("source_revision"));
        assertTrue(restarted.forEvent(fresh.wall).isEmpty());
        assertTrue(restarted.forEvent(old.wall - 5000).isEmpty());
    }

    @Test public void corruptOrOversizedJournalCannotBreakEventProcessing() throws Exception {
        File file = Files.createTempFile("map-diagnostics-test", ".json").toFile();
        try {
            Files.write(file.toPath(), new byte[MapRuntimeDiagnostics.MAX_JOURNAL_BYTES + 1]);
            assertNull(MapRuntimeDiagnostics.readJournal(file));
            Files.write(file.toPath(), "{broken".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertNull(MapRuntimeDiagnostics.readJournal(file));
        } finally { Files.deleteIfExists(file.toPath()); }
    }

    @Test public void startupObserverKeepsTheBlockedPhaseAndMainThreadStack() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        engine.configure("1.2", 23, "startup-revision");
        MapRuntimeDiagnostics.Trace startup = engine.begin("startup", fake.now);
        startup.phase("gis_application_load"); fake.advance(1200); startup.check();
        Map<String, Object> context = engine.forEvent(fake.wall);
        Map<?, ?> state = (Map<?, ?>) context.get("startup");
        assertEquals("gis_application_load", state.get("phase"));
        assertEquals(false, state.get("finished"));
        assertFalse(((List<?>) state.get("thread_stack")).isEmpty());
        assertEquals("startup-revision", context.get("source_revision"));
        startup.finish(0, null);
        assertTrue(engine.active.isEmpty()); assertEquals(1, fake.cancelled);
    }

    @Test public void currentStartupCannotEraseThePreviousProcessBeforeItsDelayedAnrArrives() {
        Fake old = new Fake(); MapRuntimeDiagnostics.Engine previous = new MapRuntimeDiagnostics.Engine(old);
        previous.configure("old", 12, "old-revision");
        MapRuntimeDiagnostics.Trace blocked = previous.begin("startup", old.now);
        blocked.phase("preferences_and_local_log"); old.advance(1200); blocked.check();
        Fake fresh = new Fake(); fresh.saved = old.saved; fresh.wall = old.wall + 60000;
        MapRuntimeDiagnostics.Engine restarted = new MapRuntimeDiagnostics.Engine(fresh);
        restarted.configure("new", 13, "new-revision");
        MapRuntimeDiagnostics.Trace current = restarted.begin("startup", fresh.now);
        fresh.advance(1200); current.check();
        assertEquals("new-revision", fresh.saved.get("source_revision"));
        assertEquals("old-revision", restarted.forEvent(old.wall + 2000).get("source_revision"));
        assertEquals("preferences_and_local_log", ((Map<?, ?>) restarted.forEvent(old.wall + 2000).get("startup")).get("phase"));
    }

    @Test public void journalDropsTheOldestObservationWhenTheirCombinedSizeExceedsTheDiskBound() {
        Fake fake = new Fake(); MapRuntimeDiagnostics.Engine engine = new MapRuntimeDiagnostics.Engine(fake);
        engine.configure("1.2", 23, "revision");
        MapRuntimeDiagnostics.Trace query = engine.begin("render_query", fake.now);
        query.put("target", "q".repeat(9500)); fake.advance(1200); query.check();
        MapRuntimeDiagnostics.Trace startup = engine.begin("startup", fake.now);
        startup.put("synthetic_detail", "s".repeat(9500)); fake.advance(1200); startup.check();
        assertTrue(fake.saved.containsKey("startup"));
        assertFalse(fake.saved.containsKey("render_query"));
        assertTrue(new org.json.JSONObject(fake.saved).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                <= MapRuntimeDiagnostics.MAX_JOURNAL_BYTES);
    }

    @Test public void boundedJournalRoundTripsAtomicallyAndOversizedReplacementRetainsPreviousData() throws Exception {
        File directory = Files.createTempDirectory("map-diagnostics-test").toFile();
        File file = new File(directory, "journal.json");
        try {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("source_revision", "test"); data.put("render_query", Map.of("thread_stack", List.of("main")));
            MapRuntimeDiagnostics.writeJournal(file, data);
            assertEquals(data, MapRuntimeDiagnostics.readJournal(file));
            MapRuntimeDiagnostics.writeJournal(file, Map.of("large", "x".repeat(MapRuntimeDiagnostics.MAX_JOURNAL_BYTES)));
            assertEquals(data, MapRuntimeDiagnostics.readJournal(file));
            assertFalse(new File(directory, "journal.json.tmp").exists());
        } finally { Files.deleteIfExists(file.toPath()); Files.deleteIfExists(directory.toPath()); }
    }
}
