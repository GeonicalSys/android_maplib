package com.nextgis.maplib.util;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.IOException;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** The latest attempt and the full-project clock have independent storage and lifetimes. */
public final class ProjectSyncState {
    private static final String PREFERENCES = "full-project-sync-state";
    private static final Object STATE_LOCK = new Object();
    private static final ReferenceQueue<SharedPreferences> COLLECTED_OWNERS = new ReferenceQueue<>();
    private static final Map<PreferenceOwner, OwnerState> OWNERS = new HashMap<>();
    private ProjectSyncState() { }

    public enum Outcome { COMPLETE, PARTIAL, CANCELLED, UPLOADED, LAYER }

    public static final class Attempt {
        public final Outcome outcome;
        public final long time;
        public final int created, updated, deleted, attachments, repaired, review;
        public final long plannedObjects, plannedFiles;
        public final String problem;

        private Attempt(SharedPreferences data, String prefix) {
            time = data.getLong(prefix + "time", 0);
            outcome = Outcome.valueOf(data.getString(prefix + "outcome", ""));
            created = data.getInt(prefix + "created", 0);
            updated = data.getInt(prefix + "updated", 0);
            deleted = data.getInt(prefix + "deleted", 0);
            attachments = data.getInt(prefix + "files", 0);
            repaired = data.getInt(prefix + "repaired", 0);
            review = data.getInt(prefix + "review", 0);
            // Older receipts have no snapshot. Never reconstruct one from today's queue.
            plannedObjects = data.getLong(prefix + "planned_objects", -1);
            plannedFiles = data.getLong(prefix + "planned_files", -1);
            problem = data.getString(prefix + "problem", "");
        }
    }

    private static final String ATTEMPTS = "project-sync-attempts";
    private static final Object ATTEMPT_LOCK = new Object();

    private static String prefix(String path, String uid) throws IOException {
        return key(path) + "/" + uid + "/";
    }

    public static Attempt lastAttempt(Context context, String path, String uid) {
        if (path == null || uid == null || uid.isEmpty()) return null;
        try {
            String prefix = prefix(path, uid);
            SharedPreferences data = context.getSharedPreferences(ATTEMPTS, Context.MODE_PRIVATE);
            synchronized (ATTEMPT_LOCK) {
                return data.contains(prefix + "outcome") ? new Attempt(data, prefix) : null;
            }
        } catch (IOException | IllegalArgumentException | ClassCastException invalid) {
            return null;
        }
    }

    /** Each sender owns one tally per workspace. Only aggregate numbers survive the attempt. */
    public static class Tally implements SyncWorkspaceSession.Observer {
        private final java.util.Set<String> acknowledged = new java.util.HashSet<>();
        private final java.util.Set<String> repaired = new java.util.HashSet<>();
        private final java.util.Set<String> review = new java.util.HashSet<>();
        private int created, updated, deleted, attachments;
        private final java.util.Set<String> plannedLayers = new java.util.HashSet<>();
        private long plannedObjects, plannedFiles;
        private boolean planFailed;
        private String problem = "";

        @Override public synchronized void plan(com.nextgis.maplib.api.ILayer layer,
                android.database.sqlite.SQLiteDatabase db, String table) {
            plan(layer.getPath().getAbsolutePath(), db, table);
        }

        synchronized void plan(String layer, android.database.sqlite.SQLiteDatabase db, String table) {
            if (!plannedLayers.add(layer)) return;
            String attachment = "(" + Constants.FIELD_OPERATION + " & " + Constants.CHANGE_OPERATION_ATTACH + ")";
            String upload = "(" + Constants.FIELD_ATTACH_OPERATION + " & " + Constants.CHANGE_OPERATION_NEW + ")!=0";
            String sql = "SELECT count(DISTINCT CASE WHEN " + attachment + "=0 THEN "
                    + Constants.FIELD_FEATURE_ID + " END),count(DISTINCT CASE WHEN " + attachment
                    + "!=0 AND " + upload + " THEN " + Constants.FIELD_FEATURE_ID + "||'/'||"
                    + Constants.FIELD_ATTACH_ID + " END) FROM \"" + table.replace("\"", "\"\"") + "\" WHERE "
                    + FeatureChanges.getReadySelectionForSync(table);
            try (android.database.Cursor cursor = db.rawQuery(sql, null)) {
                if (!cursor.moveToFirst()) { planFailed = true; return; }
                plannedObjects += cursor.getLong(0);
                plannedFiles += cursor.getLong(1);
            } catch (RuntimeException unavailable) {
                planFailed = true;
            }
        }

        public synchronized void failure(int reasons) {
            if ("access".equals(problem)) return;
            if ((reasons & SyncResultUtil.FAILURE_OFFLINE) != 0) problem = "offline";
            else if ((reasons & SyncResultUtil.FAILURE_SERVER) != 0) problem = "server";
            else if ((reasons & SyncResultUtil.FAILURE_CONNECT) != 0 && problem.isEmpty()) problem = "connection";
        }

        @Override public synchronized void confirmed(com.nextgis.maplib.api.ILayer layer, String kind, long feature, long attachment) {
            count(layer.getPath().getAbsolutePath(), kind, feature, attachment);
        }

        synchronized void count(String layer, String kind, long feature, long attachment) {
            // Repeated requests and consecutive edits of one object share the same key.
            // A file belongs to its parent. Metadata edits and removals are not uploads.
            boolean file = "attachment_create".equals(kind);
            if (kind.startsWith("attachment_") && !file) return;
            if (!acknowledged.add(layer + "/" + feature + (file ? "/photo/" + attachment : "/feature"))) return;
            switch (kind) {
                case "create": created++; break;
                case "update": updated++; break;
                case "delete": deleted++; break;
                case "attachment_create": attachments++; break;
            }
        }

        @Override public synchronized void observe(com.nextgis.maplib.api.ILayer layer, String phase,
                int status, String request, int attempt, Throwable error) {
            if ("policy_repaired".equals(phase)) repaired.add(layer.getPath().getAbsolutePath());
            if ("review_required".equals(phase)) review.add(layer.getPath().getAbsolutePath());
            if (status == 401 || status == 403) problem = "access";
            else if (status >= 500 && status <= 599) failure(SyncResultUtil.FAILURE_SERVER);
            else if (error instanceof IOException || status == 0) failure(SyncResultUtil.FAILURE_CONNECT);
        }

        public synchronized boolean hasReview() { return !review.isEmpty(); }

        public synchronized boolean save(Context context, String path, String uid, Outcome outcome) {
            if (path == null || uid == null || uid.isEmpty()) return false;
            try {
                String p = prefix(path, uid);
                if (hasReview() && outcome != Outcome.CANCELLED) outcome = Outcome.PARTIAL;
                // A newly admitted operation can exceed the original plan. Do not invent a denominator.
                boolean known = !planFailed && !plannedLayers.isEmpty()
                        && (long)created + updated + deleted <= plannedObjects && attachments <= plannedFiles;
                synchronized (ATTEMPT_LOCK) {
                    SharedPreferences attempts = context.getSharedPreferences(ATTEMPTS, Context.MODE_PRIVATE);
                    // An already queued sender can wake up after another one drained the queue.
                    // Keep the acknowledged result, but publish a new error, repair or full pass.
                    if (outcome == Outcome.UPLOADED && !planFailed && plannedObjects == 0 && plannedFiles == 0
                            && acknowledged.isEmpty() && repaired.isEmpty() && problem.isEmpty()
                            && Outcome.UPLOADED.name().equals(attempts.getString(p + "outcome", ""))) {
                        return true;
                    }
                    return attempts.edit()
                            .putLong(p + "planned_objects", known ? plannedObjects : -1)
                            .putLong(p + "planned_files", known ? plannedFiles : -1)
                            .putString(p + "problem", outcome == Outcome.PARTIAL ? problem : "")
                            .putLong(p + "time", System.currentTimeMillis()).putString(p + "outcome", outcome.name())
                            .putInt(p + "created", created).putInt(p + "updated", updated)
                            .putInt(p + "deleted", deleted).putInt(p + "files", attachments)
                            .putInt(p + "repaired", repaired.size()).putInt(p + "review", review.size()).commit();
                }
            } catch (IOException invalid) {
                return false;
            }
        }
    }

    private static final class PreferenceOwner extends WeakReference<SharedPreferences> {
        private final int hash;
        PreferenceOwner(SharedPreferences preferences, ReferenceQueue<SharedPreferences> queue) {
            super(preferences, queue);
            hash = System.identityHashCode(preferences);
        }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof PreferenceOwner)) return false;
            SharedPreferences preferences = get();
            return preferences != null && preferences == ((PreferenceOwner) other).get();
        }
    }

    private static final class OwnerState {
        // SharedPreferences commits the whole file. Readers never acquire this monitor.
        final Object writer = new Object();
        final Map<String, ClockState> clocks = new HashMap<>();
    }

    private static final class ClockState {
        long confirmed, since;
        long nextInvocation;
        long confirmedInvocation;
        ClockState(long confirmed, long since) { this.confirmed = confirmed; this.since = since; }
    }

    private static OwnerState owner(SharedPreferences preferences) {
        synchronized (STATE_LOCK) {
            PreferenceOwner collected;
            while ((collected = (PreferenceOwner) COLLECTED_OWNERS.poll()) != null) {
                OWNERS.remove(collected);
            }
            PreferenceOwner lookup = new PreferenceOwner(preferences, null);
            OwnerState state = OWNERS.get(lookup);
            if (state == null) {
                state = new OwnerState();
                OWNERS.put(new PreferenceOwner(preferences, COLLECTED_OWNERS), state);
            }
            return state;
        }
    }

    private static String key(String path) throws IOException {
        return UUID.nameUUIDFromBytes(new File(path).getCanonicalPath()
                .getBytes(StandardCharsets.UTF_8)).toString();
    }

    public static long lastComplete(Context context, String path) {
        return readClock(context, path, false);
    }

    /** Replay from before the first read. Old installations have no safe lower bound. */
    public static long changesSince(Context context, String path) {
        return readClock(context, path, true);
    }

    private static long readClock(Context context, String path, boolean since) {
        if (path == null) return 0L;
        try {
            String project = key(path);
            SharedPreferences preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
            OwnerState owner = owner(preferences);
            synchronized (STATE_LOCK) {
                ClockState clock = owner.clocks.get(project);
                if (clock != null) return since ? clock.since : clock.confirmed;
            }
            // A writer may install a shield while getLong is reading its mutable cache.
            long value = preferences.getLong(since ? project + ".since" : project, 0L);
            synchronized (STATE_LOCK) {
                ClockState clock = owner.clocks.get(project);
                return clock == null ? value : since ? clock.since : clock.confirmed;
            }
        }
        catch (IOException error) { return 0L; }
    }

    public static boolean markComplete(Context context, String path, long time) {
        return markComplete(context, path, time, 0L);
    }

    public static boolean markComplete(Context context, String path, long time, long started) {
        if (started < 0 || started > time) return false;
        FieldTrace.event("sync.completion_requested","at",time);
        if (path == null || time <= 0) return false;
        try {
            String project = key(path);
            SharedPreferences preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
            OwnerState owner = owner(preferences);
            synchronized (owner.writer) {
                ClockState clock;
                synchronized (STATE_LOCK) { clock = owner.clocks.get(project); }
                if (clock == null) {
                    long previous = preferences.getLong(project, 0L);
                    long previousSince = preferences.getLong(project + ".since", 0L);
                    synchronized (STATE_LOCK) {
                        clock = owner.clocks.get(project);
                        if (clock == null) {
                            clock = new ClockState(previous, previousSince);
                            owner.clocks.put(project, clock);
                        }
                    }
                }
                final long invocation;
                synchronized (STATE_LOCK) { invocation = ++clock.nextInvocation; }
                // Install the confirmed view before edit/putLong can call any observer.
                SharedPreferences.Editor editor = preferences.edit().putLong(project, time);
                if (started > 0) editor.putLong(project + ".since", started);
                else if (preferences.contains(project + ".since")) editor.remove(project + ".since");
                boolean committed = editor.commit();
                if (committed) {
                    synchronized (STATE_LOCK) {
                        // A nested listener may have completed a later successful invocation.
                        if (invocation > clock.confirmedInvocation) {
                            clock.confirmed = time;
                            clock.since = started;
                            clock.confirmedInvocation = invocation;
                        }
                    }
                }
                // Keep the view even after success: old raw readers may still be in flight.
                // A false commit can leave the framework cache (and disk) changed; no repair write.
                return committed;
            }
        }
        catch (IOException error) { return false; }
    }
}
