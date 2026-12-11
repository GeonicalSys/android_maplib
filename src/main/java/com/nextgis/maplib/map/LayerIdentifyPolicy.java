/*
 * Project: NextGIS Mobile
 * Purpose: Shared layer inclusion policy for map feature identification.
 */

package com.nextgis.maplib.map;

/**
 * Allows identification in loaded vector layers independently of rendering visibility.
 */
public final class LayerIdentifyPolicy {
    private LayerIdentifyPolicy() {
    }

    public static boolean shouldInclude(VectorLayer layer) {
        return layer != null;
    }
}
