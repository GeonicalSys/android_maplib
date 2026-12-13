package com.nextgis.maplib.util;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class CollectorCatalogTest {
    private static final String BASE="https://webgis.example/api/resource/";
    private static JSONObject item(long id, String type, String name, long group) throws JSONException {
        return new JSONObject().put("resource",new JSONObject().put("id",id).put("cls",type)
                .put("parent",new JSONObject().put("id",group)).put("display_name",name));
    }
    private static JSONObject project(long id,String name,long parent) throws JSONException {
        return item(id,LisaCatalog.COLLECTOR_CLS,name,parent);
    }
    private static JSONObject group(long id,String name,long parent) throws JSONException {
        return item(id,LisaCatalog.RESOURCE_GROUP_CLS,name,parent);
    }
    private static HttpResponse response(int code,Object value) {
        HttpResponse response=new HttpResponse(code,"",value.toString()); response.setOk(code==200);
        return response;
    }
    private static JSONObject page(int total,int offset,JSONObject... objects) throws JSONException {
        return new JSONObject().put("items",new JSONArray(Arrays.asList(objects)))
                .put("offset",offset).put("total_count",total).put("limit",objects.length);
    }
    private static JSONObject crumb(int id,String name) throws JSONException {
        return new JSONObject().put("id",id).put("display_name",name);
    }
    private static List<Long> ids(List<LisaCatalog.Ref> rows) {
        List<Long> result=new ArrayList<>();
        for(var row:rows)result.add(row.remoteId);
        return result;
    }

    @Test public void rootNestedAndEqualNamesUseEveryPageAndOnlyTheSelectedAccountsResults() throws Exception {
        List<String> queries=new ArrayList<>();
        var values=CollectorCatalog.list(BASE,url->{
            queries.add(url);
            assertTrue(url.startsWith(BASE+"search/?cls=collector_project&limit=100&offset="));
            if(url.contains("offset=0&"))return response(200,page(3,0,project(12,"План",2),project(8,"A",0))
                    .put("breadcrumb",new JSONObject().put("12", new JSONArray().put(crumb(0,"root"))
                            .put(crumb(2,"ЛИСА")).put(crumb(12,"План")))));
            assertTrue(url.contains("offset=2&"));
            return response(200,page(3,2,project(11,"План",7))
                    .put("breadcrumb",new JSONObject().put("11", new JSONArray().put(crumb(0,"root"))
                            .put(crumb(5,"КЛПХ")).put(crumb(7,"Группа")).put(crumb(11,"План")))));
        });
        assertEquals(2,queries.size());
        assertEquals(List.of(8L,11L,12L),ids(values));
        assertArrayEquals(new String[]{"A","План\n/КЛПХ/Группа  ·  #11","План\n/ЛИСА  ·  #12"},
                LisaCatalog.displayNames(values));
        var other=CollectorCatalog.list(BASE,url->response(200,page(1,0,project(12,"План",2))));
        assertEquals(List.of(12L),ids(other));
        assertArrayEquals(new String[]{"План"},LisaCatalog.displayNames(other));
    }

    @Test public void legacySearchReturnsArraysAndMissingAncestorsDoNotInventPaths() throws Exception {
        var rows=CollectorCatalog.list(BASE,url->{
            if(url.contains("offset="))return response(422,"{}");
            if(url.endsWith("cls=resource_group"))return response(200,new JSONArray().put(group(1,"КЛПХ",0)));
            return response(200,new JSONArray().put(project(15,"Карта",1)).put(project(16,"Карта",99))
                    .put(project(17,"Карта",0)).put(project(15,"Карта",1)));
        });
        assertEquals(3,rows.size());
        String labels=String.join("|",LisaCatalog.displayNames(rows));
        assertTrue(labels.contains("/КЛПХ  ·  #15"));assertTrue(labels.contains("/…  ·  #16"));
        assertTrue(labels.contains("/  ·  #17"));
    }

    @Test public void oldUnpagedResponseDoesNotLoseRowsAndMoveKeepsTheRemoteId() throws Exception {
        var before=CollectorCatalog.list(BASE,url->response(200,url.contains("limit=")
                ? new JSONArray().put(project(6,"A",0))
                : new JSONArray().put(project(6,"A",0)).put(project(7,"B",0))));
        var after=CollectorCatalog.list(BASE,url->response(200,new JSONArray().put(project(7,"B",9))));
        assertEquals(List.of(6L,7L),ids(before));assertEquals(7L,after.get(0).remoteId);
    }

    @Test public void oldServerWithoutSearchCanWalkPastTwoHundredGroupsAndSkipDeniedChildren() throws Exception {
        AtomicInteger inspected=new AtomicInteger();
        var rows=CollectorCatalog.list(BASE,url->{
            if(url.contains("search/"))return response(404,"{}");
            int parent=Integer.parseInt(url.substring(url.indexOf("parent=")+7));
            inspected.incrementAndGet();
            if(parent==500)return response(403,"{}");
            if(parent==0)return response(200,new JSONArray().put(group(1,"First",0))
                    .put(group(500,"Hidden",0)).put(project(777,"Root",0)));
            if(parent<204)return response(200,new JSONArray().put(group(parent+1,"G"+parent,parent)));
            return response(200,new JSONArray().put(project(778,"Last",204)).put(group(1,"First",204)));
        });
        assertEquals(206,inspected.get());
        assertEquals(List.of(778L,777L),ids(rows));
    }

    @Test public void anIncompletePageOrTransportFailureNeverAppearsAsACompleteList() throws JSONException {
        for (HttpResponse invalid:List.of(response(200,page(3,1)),response(200,page(3,0,project(2,"next",0))),
                response(200,page(2,1,project(2,"next",0))),response(200,page(3,1,project(1,"again",0))),
                response(503,"{}"),response(206,"[]"),response(403,"{}"))) {
            AtomicInteger count=new AtomicInteger();
            assertThrows(IOException.class,()->CollectorCatalog.list(BASE,url->{
                assertTrue(count.incrementAndGet()<=2);
                return count.get()==1?response(200,page(3,0,project(1,"first",0))):invalid;
            }));
        }
        assertThrows(IOException.class,()->CollectorCatalog.list(BASE,url->response(401,"[]")));
        assertThrows(IOException.class,()->CollectorCatalog.list(BASE,url->response(503,"[]")));
    }
}
