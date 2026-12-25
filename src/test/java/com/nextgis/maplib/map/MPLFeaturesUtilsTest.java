package com.nextgis.maplib.map;

import com.nextgis.maplib.display.SimplePolygonStyle;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE, application = android.app.Application.class)
public class MPLFeaturesUtilsTest {
    @Test public void explicitBreakSurvivesFieldAndTemplateWhileEmptySecondLineDisappears() {
        var fields = java.util.Arrays.asList(
                new com.nextgis.maplib.datasource.Field(com.nextgis.maplib.util.GeoConstants.FTString,"cut","cut"),
                new com.nextgis.maplib.datasource.Field(com.nextgis.maplib.util.GeoConstants.FTString,"year_","year"),
                new com.nextgis.maplib.datasource.Field(com.nextgis.maplib.util.GeoConstants.FTString,"externalid","id"));
        var row = new com.nextgis.maplib.datasource.Feature(21, fields);
        assertTrue(row.setFieldValue(0,"спр")); assertTrue(row.setFieldValue(1,"2026"));
        assertTrue(row.setFieldValue(2,"001234"));
        var label = com.nextgis.maplib.display.LabelAttributes.fromStyle(new SimplePolygonStyle());
        label.setLabelTemplate("${cut} - ${year_}\n${externalid}");
        assertEquals("спр - 2026\n001234",MPLFeaturesUtils.resolveSignatureText(row,null,null,label));
        for (String value : new String[]{"", " \u00a0 ", null}) {
            assertTrue(row.setFieldValue(2,value));
            assertEquals("спр - 2026",MPLFeaturesUtils.resolveSignatureText(row,null,null,label));
        }
        assertTrue(row.setFieldValue(2,"  первая\tстрока  \r\n 001234 "));
        assertEquals("первая строка\n001234",MPLFeaturesUtils.resolveSignatureText(row,"externalid",null,null));
        assertEquals("одна строка",MPLFeaturesUtils.getSpaceCorrectedText(" одна\u2009 \tстрока "));
        assertEquals("А\n\nБ",MPLFeaturesUtils.getSpaceCorrectedText("\r\nА\r \nБ\n"));
        assertEquals("",MPLFeaturesUtils.getSpaceCorrectedText(null));
    }

    @Test public void unassignedStyleHasNoSignatureAndLaterLabelsAreNotSuppressed() {
        assertNull(MPLFeaturesUtils.signatureField(null));
        assertNull(MPLFeaturesUtils.labelText(null));
        SimplePolygonStyle style = new SimplePolygonStyle();
        style.setField("");
        assertNull(MPLFeaturesUtils.signatureField(style));
        style.setField("plot");
        style.setText("Visible");
        assertEquals("plot", MPLFeaturesUtils.signatureField(style));
        assertEquals("Visible", MPLFeaturesUtils.labelText(style));
    }
}
