package com.nextgis.maplib.map;

import org.json.JSONArray;
import org.json.JSONObject;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** An observation only. No result here can authorize skipping a normal download. */
final class Sync01Shadow {
    static final String KEY = "lisa_sync01_shadow";
    private static final String[] KEYS = {"lh_mery_recent", "vertexfeature_recent"};
    private static final String[] TABLES = {"lh_mery_recent", "vertexfeature_recent_poly"};
    private static final Map<Object, Map<String, Snapshot[]>> RUNS = new WeakHashMap<>();

    private Sync01Shadow() {}

    interface Fetch { String read(long id) throws Exception; }

    static boolean eligible(boolean tracked, boolean download, boolean upload,
                            boolean district, String where, boolean disabled) {
        return download && !upload && !tracked && !disabled
                && (district ? where != null && where.startsWith("fld_district__like=")
                             : where == null || where.isEmpty());
    }

    static final class Hint {
        final String binding;
        final String config;
        final long service;
        final int index;
        Hint(String binding, long service, int index, String config) {
            this.config = config;
            this.binding = binding;
            this.service = service;
            this.index = index;
        }
    }

    static Hint hint(JSONObject meta, long localResource) {
        if (meta == null) return null;
        JSONObject extra = meta.optJSONObject("resmeta");
        JSONObject items = extra == null ? null : extra.optJSONObject("items");
        if (items == null || !(items.opt(KEY) instanceof String)) return null;
        try {
            String binding = items.getString(KEY);
            if (!binding.matches("v1(:[1-9][0-9]{0,9}){4}")) return null;
            String[] parts = binding.split(":");
            int service = Integer.parseInt(parts[1]);
            int cuts = Integer.parseInt(parts[2]);
            int angles = Integer.parseInt(parts[3]);
            int connection = Integer.parseInt(parts[4]);
            if (cuts == angles || service == cuts || service == angles) return null;
            int i = cuts == localResource ? 0 : angles == localResource ? 1 : -1;
            JSONObject resource = meta.getJSONObject("resource");
            JSONObject layer = meta.getJSONObject("postgis_layer");
            if (i < 0 || resource.getLong("id") != localResource
                    || !"postgis_layer".equals(resource.getString("cls"))
                    || !KEYS[i].equals(resource.getString("keyname"))
                    || !"lh_mera".equals(layer.getString("schema"))
                    || !TABLES[i].equals(layer.getString("table"))
                    || !"id".equals(layer.getString("column_id"))
                    || !"geom".equals(layer.getString("column_geom"))
                    || layer.getJSONObject("connection").getInt("id") != connection) return null;
            return new Hint(binding, service, i, Sync01Store.hash(layer.toString(),
                    meta.optString("feature_layer", ""), resource.optString("description", ""),
                    resource.optString("display_name", ""), resource.optString("creation_date", "")));
        } catch (Exception invalid) {
            return null;
        }
    }

    static final class Snapshot {
        final String signature;
        final BigInteger boundary;
        final long rows;

        final String idsHash;

        Snapshot(String signature, BigInteger boundary, long rows, String idsHash) {
            this.idsHash = idsHash;
            this.signature = signature;
            this.boundary = boundary;
            this.rows = rows;
        }

        boolean matchesGlobalIds(java.util.Collection<Long> orderedIds) {
            try {
                return rows == orderedIds.size() && idsHash.equals(hashIds(orderedIds));
            } catch (java.security.NoSuchAlgorithmException unavailable) {
                return false;
            }
        }

        // Called only after a full read. The global signature remains in the comparison,
        // even if a change in a different district leaves the selected ID set unchanged.
        Snapshot selection(String district, long candidates, String body,
                           java.util.Collection<Long> downloaded) throws Exception {
            if (district == null || district.trim().isEmpty() || candidates < 0 || candidates > rows
                    || candidates > 50000 || body == null || body.length() > 4194304) return null;
            JSONArray list = new JSONArray(body);
            if (list.length() != candidates) return null;
            java.util.Set<Long> seen = new java.util.HashSet<>();
            java.util.Set<Long> selected = new java.util.TreeSet<>();
            for (int i = 0; i < list.length(); ++i) {
                JSONObject feature = list.getJSONObject(i);
                Object id = feature.get("id");
                if (!(id instanceof Integer || id instanceof Long)) return null;
                long fid = ((Number)id).longValue();
                if (fid < 0 || !seen.add(fid)) return null;
                String field = text(feature.getJSONObject("fields"), "district", "(?s).+");
                if (!field.contains(district)) return null;
                if (com.nextgis.maplib.util.DistrictFilterUtil.containsDistrict(field, district))
                    selected.add(fid);
            }
            if (selected.size() != downloaded.size() || !selected.containsAll(downloaded)) return null;
            String hash = hashIds(selected);
            return new Snapshot(signature + "/subset/" + hash, boundary, selected.size(), hash);
        }

        String encode() { return boundary + "/" + signature; }

        // Both observations must be ready (xmin == xmax) on the same primary.
        // A committed A -> B -> A still advances xmax. Never use this as a delta cursor.
        boolean sameReadWindow(Snapshot after) {
            return after != null && boundary.equals(after.boundary) && signature.equals(after.signature);
        }

        String compare(String previous, long downloaded, long invalid, boolean changed) {
            if (invalid != 0 || downloaded != rows) return "sync01_incomplete";
            if (previous == null) return "sync01_baseline";
            int slash = previous.indexOf('/');
            if (slash < 1 || !previous.substring(0, slash).matches("[0-9]{1,20}")
                    || new BigInteger(previous.substring(0, slash)).compareTo(boundary) > 0
                    || !previous.substring(slash + 1).equals(signature)) return "sync01_refresh";
            return changed ? "sync01_mismatch" : "sync01_match";
        }
    }

    static String hashIds(Iterable<Long> ordered) throws java.security.NoSuchAlgorithmException {
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        boolean first = true;
        for (long id : ordered) {
            if (!first) digest.update((byte)',');
            digest.update(Long.toString(id).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            first = false;
        }
        return String.format(java.util.Locale.ROOT, "%064x", new BigInteger(1, digest.digest()));
    }

    private static String text(JSONObject obj, String key, String pattern) throws Exception {
        Object value = obj.get(key);
        if (!(value instanceof String) || !((String)value).matches(pattern))
            throw new IllegalArgumentException(key);
        return (String)value;
    }

    private static Snapshot[] parse(String body) throws Exception {
        if (body == null || body.length() > 16384) return null;
        JSONArray a = new JSONArray(body);
        if (a.length() != 2) return null;
        Snapshot[] result = new Snapshot[2];
        String common = null;
        boolean[] seen = new boolean[2];
        for (int n = 0; n < 2; n++) {
            JSONObject row = a.getJSONObject(n);
            if (!(row.get("id") instanceof Integer)) return null;
            int i = row.getInt("id") - 1;
            if (i < 0 || i > 1 || seen[i]) return null;
            seen[i] = true;
            JSONObject f = row.getJSONObject("fields");
            if (!Integer.valueOf(1).equals(f.get("protocol")) || !KEYS[i].equals(f.get("layer_key"))
                    || !(f.get("calendar_year") instanceof Integer)
                    || f.getInt("calendar_year") < 2000 || f.getInt("calendar_year") > 9999) return null;
            String generation = text(f, "generation", "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
            if ("00000000-0000-0000-0000-000000000000".equals(generation)) return null;
            String scope = generation + "/" + text(f,"source_scope","[0-9a-f]{64}") + "/" + f.getInt("calendar_year");
            BigInteger cut = new BigInteger(text(f,"boundary_tx","[1-9][0-9]{0,19}"));
            if (cut.bitLength() > 64) return null;
            String identity = scope + "/" + cut;
            if (common != null && !common.equals(identity)) return null;
            common = identity;
            String status = text(f,"status","ready|wait|full");
            if (!"ready".equals(status)) continue;
            long count = Long.parseLong(text(f,"row_count","0|[1-9][0-9]{0,18}"));
            String hash = text(f,"ids_hash","[0-9a-f]{64}");
            result[i] = new Snapshot(scope + "/" + count + "/" + hash
                    + "/" + text(f,"data_hash","[0-9a-f]{64}"), cut, count, hash);
        }
        return result;
    }

    /** A failed optional read also stays local to this account and this sync run. */
    static Snapshot sample(Object run, String accountScope, Hint hint, Fetch fetch) {
        if (run == null || hint == null || accountScope == null || accountScope.isEmpty()) return null;
        String key = accountScope + "/" + hint.binding;
        Map<String, Snapshot[]> cache;
        synchronized (RUNS) {
            cache = RUNS.get(run);
            if (cache == null) {
                cache = new HashMap<>();
                RUNS.put(run, cache);
            }
        }
        synchronized (cache) {
            if (!cache.containsKey(key)) {
                Snapshot[] pair = null;
                try {
                    pair = parse(fetch.read(hint.service));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (Exception unavailable) {
                    // The metadata and normal snapshot requests own sync error handling.
                }
                cache.put(key, pair);
            }
            Snapshot[] pair = cache.get(key);
            return pair == null ? null : pair[hint.index];
        }
    }
}
