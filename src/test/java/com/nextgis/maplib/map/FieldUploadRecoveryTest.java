package com.nextgis.maplib.map;

import com.nextgis.maplib.util.AttachItem;
import com.nextgis.maplib.util.LisaHistoryFields;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class FieldUploadRecoveryTest {
    private static JSONObject point(long id, String name, String geometry) throws Exception {
        return new JSONObject().put("id", id).put("geom", geometry).put("fields",
                new JSONObject().put("name", name).put("amount", 0).put("created_by", "server"));
    }

    private static JSONObject submitted() throws Exception {
        JSONObject data = point(9, "A", "POINT (1 2)");
        data.remove("id");
        data.getJSONObject("fields").put("created_by", "legacy");
        return LisaHistoryFields.withoutServerManagedFields(data);
    }

    private static JSONArray ids(long... values) throws JSONException {
        JSONArray rows = new JSONArray();
        for (long id : values) rows.put(new JSONObject().put("id", id));
        return rows;
    }

    @Test public void oneExactMatchUsesAllFieldsAndGeometryEvenBeyondManualLimit() throws Exception {
        JSONArray rows = new JSONArray(), index = new JSONArray();
        for (int i = 0; i < 60; i++) {
            rows.put(point(i, "B", "POINT (1 2)"));
            index.put(new JSONObject().put("id", i));
        }
        rows.put(point(101,"A","POINT (1.0 2.0)"));
        index.put(new JSONObject().put("id",101));
        assertEquals(101, FieldUploadRecovery.matchPoint(submitted(),61,rows,index));
    }

    @Test public void samePointWithAnOfficeEditIsNeverEvidenceOfAbsence() throws Exception {
        JSONArray rows = new JSONArray().put(point(1,"A","POINT (1 3)")).put(point(2,"B","POINT (1 2)"));
        assertEquals(2, FieldUploadRecovery.matchPoint(submitted(),2,rows,ids(2,1)));
        assertEquals(FieldUploadRecovery.ABSENT, FieldUploadRecovery.matchPoint(submitted(),0,new JSONArray(),ids()));
    }

    @Test public void indistinguishableIdsAreResolvedRegardlessOfOrderAndHistory() throws Exception {
        JSONObject older = point(9,"A","POINT (1 2)"), chosen = point(100,"A","POINT (1 2)");
        chosen.getJSONObject("fields").put("created_by","other");
        JSONObject unrelated = point(501,"B","POINT (1 2)");
        JSONArray rows = new JSONArray().put(chosen).put(older).put(unrelated);
        assertEquals(9, FieldUploadRecovery.matchPoint(submitted(),3,rows,ids(9,501,100)));
        assertEquals(9, FieldUploadRecovery.matchPoint(submitted(),2,new JSONArray().put(older).put(chosen),ids(100,9)));
    }

    @Test public void partialDuplicateChangedAndIncompleteFieldsCannotAuthorizeCreation() throws Exception {
        JSONArray rows = new JSONArray().put(point(1,"A","POINT (1 2)")).put(point(2,"B","POINT (1 3)"));
        assertThrows(JSONException.class, () -> FieldUploadRecovery.matchPoint(submitted(),3,rows,ids(1,2)));
        assertThrows(JSONException.class, () -> FieldUploadRecovery.matchPoint(submitted(),2,rows,ids(1,3)));
        assertThrows(JSONException.class, () -> FieldUploadRecovery.matchPoint(submitted(),2,rows,ids(1,1)));
        rows.getJSONObject(1).getJSONObject("fields").put("amount","0");
        assertThrows(JSONException.class, () -> FieldUploadRecovery.matchPoint(submitted(),2,rows,ids(1,2)));
        rows.getJSONObject(1).getJSONObject("fields").remove("amount");
        assertThrows(JSONException.class, () -> FieldUploadRecovery.matchPoint(submitted(),2,rows,ids(1,2)));
        rows.getJSONObject(1).put("geom",JSONObject.NULL);
        assertThrows(JSONException.class, () -> FieldUploadRecovery.matchPoint(submitted(),2,rows,ids(1,2)));
    }

    @Test public void noCoercionOfCountOrFallbackToUnfilteredTotal() throws Exception {
        JSONObject count = new JSONObject().put("total_count",1);
        assertEquals(1,FieldUploadRecovery.count(count,false));
        assertThrows(JSONException.class, () -> FieldUploadRecovery.count(count,true));
        for (Object value : new Object[]{"0", -1, 0.3, 5001, JSONObject.NULL})
            assertThrows(JSONException.class, () -> FieldUploadRecovery.count(count.put("filtered_count",value),true));
    }

    @Test public void attachmentNeedsItsOwnParentListMetadataAndBytes() throws Exception {
        AttachItem sent = new AttachItem("77", "photo.jpg", "image/jpeg", "test");
        JSONObject item = new JSONObject().put("id",42).put("name","photo.jpg").put("description","test");
        JSONArray list = new JSONArray().put(item), empty = new JSONArray();
        assertEquals(42,FieldUploadRecovery.matchAttachment(sent,list,list,id -> id == 42));
        assertEquals(FieldUploadRecovery.ABSENT,FieldUploadRecovery.matchAttachment(sent,empty,empty,id -> false));
        assertThrows(JSONException.class, () -> FieldUploadRecovery.matchAttachment(sent,empty,list,id -> true));
        assertEquals(FieldUploadRecovery.ABSENT,FieldUploadRecovery.matchAttachment(sent,list,list,id -> false));
        list.put(new JSONObject(item.toString()).put("id",43));
        assertEquals(42,FieldUploadRecovery.matchAttachment(sent,list,list,id -> true));
        assertEquals(43,FieldUploadRecovery.matchAttachment(sent,list,list,id -> id == 43));
        item.put("name","other.jpg");
        assertEquals(43,FieldUploadRecovery.matchAttachment(sent,list,list,id -> true));
        item.put("name","photo.jpg").put("description","other");
        assertEquals(43,FieldUploadRecovery.matchAttachment(sent,list,list,id -> true));
        item.put("description","test");
        JSONArray reversed = new JSONArray().put(list.get(1)).put(list.get(0));
        assertEquals(42,FieldUploadRecovery.matchAttachment(sent,reversed,list,id -> true));
        assertThrows(JSONException.class, () -> FieldUploadRecovery.matchAttachment(sent,list,
                new JSONArray().put(item).put(item),id -> true));
    }
}
