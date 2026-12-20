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

        private Attempt(SharedPreferences data, String prefix) {
            time = data.getLong(prefix + "time", 0);
            outcome = Outcome.valueOf(data.getString(prefix + "outcome", ""));
            created = data.getInt(prefix + "created", 0);
            updated = data.getInt(prefix + "updated", 0);
            deleted = data.getInt(prefix + "deleted", 0);
            attachments = data.getInt(prefix + "files", 0);
            repaired = data.getInt(prefix + "repaired", 0);
            review = data.getInt(prefix + "review", 0);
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
        }

        public synchronized boolean hasReview() { return !review.isEmpty(); }

        public synchronized boolean save(Context context, String path, String uid, Outcome outcome) {
            if (path == null || uid == null || uid.isEmpty()) return false;
            try {
                String p = prefix(path, uid);
                if (hasReview() && outcome != Outcome.CANCELLED) outcome = Outcome.PARTIAL;
                synchronized (ATTEMPT_LOCK) {
                    return context.getSharedPreferences(ATTEMPTS, Context.MODE_PRIVATE).edit()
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
        long confirmed;
        long nextInvocation;
        long confirmedInvocation;
        ClockState(long confirmed) { this.confirmed = confirmed; }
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
        if (path == null) return 0L;
        try {
            String project = key(path);
            SharedPreferences preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
            OwnerState owner = owner(preferences);
            synchronized (STATE_LOCK) {
                ClockState clock = owner.clocks.get(project);
                if (clock != null) return clock.confirmed;
            }
            // A writer may install a shield while getLong is reading its mutable cache.
            long value = preferences.getLong(project, 0L);
            synchronized (STATE_LOCK) {
                ClockState clock = owner.clocks.get(project);
                return clock == null ? value : clock.confirmed;
            }
        }
        catch (IOException error) { return 0L; }
    }

    public static boolean markComplete(Context context, String path, long time) {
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
                    synchronized (STATE_LOCK) {
                        clock = owner.clocks.get(project);
                        if (clock == null) {
                            clock = new ClockState(previous);
                            owner.clocks.put(project, clock);
                        }
                    }
                }
                final long invocation;
                synchronized (STATE_LOCK) { invocation = ++clock.nextInvocation; }
                // Install the confirmed view before edit/putLong can call any observer.
                boolean committed = preferences.edit().putLong(project, time).commit();
                if (committed) {
                    synchronized (STATE_LOCK) {
                        // A nested listener may have completed a later successful invocation.
                        if (invocation > clock.confirmedInvocation) {
                            clock.confirmed = time;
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
