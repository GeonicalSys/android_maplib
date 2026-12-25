package com.nextgis.maplib.util;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** One read under the selected connection. No resource cache crosses accounts or server URLs. */
final class CollectorCatalog {
    interface Fetch { HttpResponse get(String url) throws IOException, JSONException; }
    private static final int PAGE = 100;
    private static final class Unsupported extends IOException { }
    private final String base;
    private final Fetch fetch;

    private static final class Item {
        final long id, parent;
        final String name, cls;
        String path;
        Item(JSONObject row, JSONObject breadcrumbs, long parentHint) throws JSONException {
            JSONObject resource = LisaCatalog.unwrapResource(row);
            id = resource.getLong("id");
            cls = resource.getString("cls");
            name = resource.optString("display_name", "").trim();
            JSONObject owner = resource.optJSONObject("parent");
            parent = owner != null ? owner.getLong("id") : resource.optLong("parent",parentHint);
            if (id < 0 || (id == 0 && !LisaCatalog.RESOURCE_GROUP_CLS.equals(cls)))
                throw new JSONException("Invalid resource ID");
            if (parent == 0) path = "/";
            if (breadcrumbs == null) return;
            JSONArray nodes = breadcrumbs.optJSONArray(String.valueOf(id));
            if (nodes == null || nodes.length() == 0) return;
            StringBuilder folder = new StringBuilder();
            for (int i=0; i<nodes.length(); i++) {
                JSONObject node = nodes.getJSONObject(i);
                long itemId = node.getLong("id");
                if (itemId == id) {
                    if (i != nodes.length()-1) throw new JSONException("Cyclic project breadcrumb");
                } else if (itemId != 0) {
                    folder.append('/').append(node.getString("display_name"));
                }
            }
            if (folder.length() > 0) path = folder.toString();
        }
    }

    private CollectorCatalog(String base, Fetch fetch) { this.base = base; this.fetch = fetch; }

    static List<LisaCatalog.Ref> list(String base, Fetch fetch) throws IOException, JSONException {
        CollectorCatalog read = new CollectorCatalog(base,fetch);
        Map<Long,Item> projects;
        try { projects = read.search(LisaCatalog.COLLECTOR_CLS); }
        catch (Unsupported legacy) { projects = read.walk(); }
        Map<String,Integer> duplicates = new HashMap<>();
        for (Item item : projects.values()) duplicates.merge(item.name.toLowerCase(Locale.ROOT),1,Integer::sum);
        Map<Long,Item> groups = null;
        List<LisaCatalog.Ref> found = new ArrayList<>(projects.size());
        for (Item item : projects.values()) {
            if (item.path == null && duplicates.get(item.name.toLowerCase(Locale.ROOT)) > 1) {
                if (groups == null) {
                    try { groups = read.search(LisaCatalog.RESOURCE_GROUP_CLS); }
                    catch (Unsupported unavailable) { groups = new HashMap<>(); }
                }
                item.path = folder(item.parent,groups);
            }
            found.add(new LisaCatalog.Ref(item.id,item.name,item.cls,item.path));
        }
        LisaCatalog.sortByDisplayName(found);
        return found;
    }

    private static String folder(long parent, Map<Long,Item> groups) {
        Set<Long> seen = new HashSet<>();
        ArrayDeque<String> names = new ArrayDeque<>();
        while (parent != 0) {
            Item folder = groups.get(parent);
            if (folder == null || !seen.add(parent)) { names.addFirst("…"); break; }
            names.addFirst(folder.name);
            parent = folder.parent;
        }
        return "/" + String.join("/",names);
    }

    private Map<Long,Item> search(String type) throws IOException, JSONException {
        String url = base + "search/?cls=" + type;
        try {
            return pages(url,type,-1,true);
        } catch (Unsupported first) {
            return pages(url,type,-1,false);
        }
    }

    /** Old releases without search expose a list of children per readable parent. */
    private Map<Long,Item> walk() throws IOException, JSONException {
        ArrayDeque<Long> pending = new ArrayDeque<>();
        Map<Long,Item> groups = new LinkedHashMap<>(), projects = new LinkedHashMap<>();
        pending.add(0L);
        while (!pending.isEmpty()) {
            long parent = pending.removeFirst();
            Map<Long,Item> children = pages(base+"?parent="+parent,null,parent,false);
            for (Item item : children.values()) {
                if (item.id == 0 || item.parent != parent) continue;
                if (LisaCatalog.RESOURCE_GROUP_CLS.equals(item.cls)) {
                    if (groups.putIfAbsent(item.id,item) == null) pending.addLast(item.id);
                } else if (LisaCatalog.COLLECTOR_CLS.equals(item.cls)) {
                    item.path = folder(parent,groups);
                    projects.put(item.id,item);
                }
            }
        }
        return projects;
    }

    private Map<Long,Item> pages(String url, String type, long parent, boolean paged)
            throws IOException, JSONException {
        Map<Long,Item> rows = new LinkedHashMap<>();
        int offset = 0, total = -1;
        for (;;) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Project list cancelled");
            // The only variable continuation is a validated numeric offset, never a supplied URL.
            String query = !paged && offset == 0 ? url : url + "&limit="+PAGE+"&offset="+offset
                    + (paged && LisaCatalog.COLLECTOR_CLS.equals(type) ? "&breadcrumb=true" : "");
            HttpResponse response = fetch.get(query);
            int code = response == null ? 0 : response.getResponseCode();
            if (parent > 0 && code == 403) return rows;
            if (offset == 0 && type != null && (code == 400 || code == 404 || code == 405 || code == 422 || code == 501))
                throw new Unsupported();
            if (code != 200 || response.getResponseBody() == null) throw new IOException("Project list HTTP "+code);
            Object body = new JSONTokener(response.getResponseBody()).nextValue();
            JSONObject page = body instanceof JSONObject ? (JSONObject) body : null;
            JSONArray items;
            if (page != null) {
                int count = page.getInt("total_count");
                items = page.getJSONArray("items");
                if (page.getInt("offset") != offset || count < 0 || count < offset
                        || (total != -1 && total != count) || items.length() > count - offset
                        || (items.length() == 0 && offset < count))
                    throw new IOException("Incomplete or changing project list");
                total = count;
            } else if (body instanceof JSONArray && offset == 0) {
                // An array cannot prove that paging parameters were honoured. Request the
                // explicit legacy unpaged representation instead of accepting a partial first page.
                if (paged) throw new Unsupported();
                items = (JSONArray)body;
            } else throw new IOException("Unexpected project list response");
            JSONObject breadcrumbs = page == null ? null : page.optJSONObject("breadcrumb");
            for (int index=0;index<items.length();index++) {
                Item item = new Item(items.getJSONObject(index),breadcrumbs,parent);
                if (type != null && !type.equals(item.cls)) {
                    if (offset == 0 && page == null) throw new Unsupported();
                    throw new IOException("Wrong resource type in search page");
                }
                if (rows.putIfAbsent(item.id,item) != null && page != null)
                    throw new IOException("Repeated ID in project list");
            }
            offset += items.length();
            if (page == null || offset == total) return rows;
        }
    }
}
