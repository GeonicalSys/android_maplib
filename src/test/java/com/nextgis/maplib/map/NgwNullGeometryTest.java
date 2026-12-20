package com.nextgis.maplib.map;

import android.app.Application;
import android.util.JsonReader;
import com.nextgis.maplib.datasource.Feature;
import com.nextgis.maplib.datasource.Field;
import com.nextgis.maplib.util.GeoConstants;
import com.nextgis.maplib.util.NGWUtil;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.StringReader;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class NgwNullGeometryTest {
    private static final List<Field> FIELDS = Collections.singletonList(
            new Field(GeoConstants.FTString, "name", "Name"));

    @Test public void nullAtAnyPositionPreservesIdentityAndDoesNotCertifySnapshot() throws Exception {
        for (int missing = 1; missing <= 3; missing++) {
            checkStream(missing, new NGWUtil.SnapshotShape(FIELDS));
        }
    }

    @Test public void ordinaryImportAndTrackedReaderResumeAtNextObject() throws Exception {
        checkStream(2, null);
    }

    private void checkStream(int missing, NGWUtil.SnapshotShape shape) throws Exception {
        StringBuilder json = new StringBuilder("[");
        for (int id = 1; id <= 3; id++) {
            if (id != 1) json.append(',');
            json.append("{\"geom\":").append(id == missing ? "null" : "\"POINT (10 20)\"")
                    .append(",\"extensions\":null,\"fields\":{\"name\":\"row").append(id)
                    .append("\"},\"id\":").append(id).append('}');
        }
        Set<Long> ids = new HashSet<>();
        try (JsonReader in = new JsonReader(new StringReader(json.append(']').toString()))) {
            in.beginArray();
            for (int id = 1; id <= 3; id++) {
                Feature row = NGWUtil.readNGWFeature(in, FIELDS, GeoConstants.CRS_WEB_MERCATOR, shape);
                assertEquals(id, row.getId());
                assertEquals("row" + id, row.getFieldValue("name"));
                assertEquals(id != missing, NGWVectorLayer.trackFullSnapshotFeatureAndCheckGeometry(row, ids));
                if (id == missing) assertNull(row.getGeometry());
                if (shape != null) assertEquals(id < missing, shape.complete());
            }
            in.endArray();
        }
        assertEquals(3, ids.size());
        assertTrue(ids.contains((long) missing));
    }
}
