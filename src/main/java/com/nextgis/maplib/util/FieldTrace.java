package com.nextgis.maplib.util;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Diagnostic boundary for participating libraries. Never pass user text, SQL, URLs, headers,
 * exception messages, form values or filenames. Strings must be fixed labels or enum names.
 * Snapshot numbers at the call site. No reads from business storage here.
 */
public final class FieldTrace {
    public interface Sink {
        void record(String label, Object[] fields);
    }
    private static volatile Sink sink;
    private static long tap, editing;
    private static int editingLayer = -1;
    private static volatile Observation observed;
    private static final ThreadLocal<Long> requestOwner = new ThreadLocal<>();
    private static final class Observation {
        final java.lang.ref.WeakReference<Object> layer;
        final long row, op;
        Observation(Object layer, long row, long op) {
            this.layer = new java.lang.ref.WeakReference<>(layer);
            this.row = row; this.op = op;
        }
    }
    private static final AtomicLong ids = new AtomicLong();

    private FieldTrace() {}
    public static synchronized void attach(Sink value) {
        sink = value;
        tap = editing = 0; editingLayer = -1;
        observed = null;
    }
    public static boolean active() { return sink != null; }
    public static long next() { return active() ? ids.incrementAndGet() : 0; }
    public static synchronized long tap() { return tap=next(); }
    public static synchronized long marker() {
        if (tap==0) tap=next();
        return tap;
    }
    public static long beginPoint(String source, int layer) {
        long op;
        synchronized (FieldTrace.class) {
            if (!active()) return 0;
            op=editing = "manual_tap".equals(source) && tap!=0 ? tap : next();
            tap = 0; editingLayer = layer;
        }
        event("geometry.create","op",op,"source",source,"layer",layer);
        return op;
    }
    public static void selectLayer(int layer) {
        long op;
        synchronized (FieldTrace.class) {
            if (!active() || editing==0) return;
            editingLayer=layer; op=editing;
        }
        event("geometry.layer","op",op,"layer",layer);
    }
    public static synchronized long pointOperation() { return editing; }
    public static synchronized void cancelPoint() { editing=0; editingLayer=-1; tap=0; }
    public static synchronized long handoff(int layer,boolean create) {
        if (!active() || !create || editing==0 || editingLayer!=layer) return next();
        long result=editing;
        editing=0; editingLayer=-1;
        return result;
    }
    public static void watch(Object layer,long row,long op) {
        if (active() && layer!=null && row>=0 && op>0) observed=new Observation(layer,row,op);
    }
    public static long watched(Object layer,long row) {
        Observation o=observed;
        return active() && o!=null && o.layer.get()==layer && o.row==row ? o.op : 0;
    }
    public static long observedRow(Object layer) {
        Observation o=observed;
        return active() && o!=null && o.layer.get()==layer ? o.row : -1;
    }
    public static final class Operation implements AutoCloseable {
        private final Long previous=requestOwner.get();
        private Operation(long id) { requestOwner.set(id); }
        @Override public void close() {
            if (previous==null) requestOwner.remove(); else requestOwner.set(previous);
        }
    }
    public static Operation operation(long id) { return new Operation(id); }
    public static long owner() {
        Long op=requestOwner.get();
        return op==null ? 0:op;
    }
    public static void event(String label, Object... fields) {
        Sink target = sink;
        if (target != null) {
            try { target.record(label, fields); }
            catch (RuntimeException ignored) { /* Diagnosis must never affect the operation. */ }
        }
    }
    public static void point(String stage, com.nextgis.maplib.datasource.GeoGeometry geometry) {
        point(stage,geometry,"map.selected_wgs84".equals(stage) ? marker() : pointOperation(),0);
    }
    public static void point(String stage, com.nextgis.maplib.datasource.GeoGeometry geometry,
                             long op,int fallbackCrs) {
        if (!active()) return;
        if (geometry instanceof com.nextgis.maplib.datasource.GeoMultiPoint) {
            com.nextgis.maplib.datasource.GeoMultiPoint multi=(com.nextgis.maplib.datasource.GeoMultiPoint)geometry;
            if (multi.size()==1) {
                if (multi.getCRS()!=0) fallbackCrs=multi.getCRS();
                geometry=multi.get(0);
            }
        }
        if (geometry instanceof com.nextgis.maplib.datasource.GeoPoint) {
            com.nextgis.maplib.datasource.GeoPoint p = (com.nextgis.maplib.datasource.GeoPoint) geometry;
            event(stage, "op",op,"type",p.getType(),"crs",p.getCRS()==0?fallbackCrs:p.getCRS(),
                    "assumedCrs",p.getCRS()==0 && fallbackCrs!=0,"x",p.getX(),"y",p.getY());
        } else {
            event(stage, "op",op,"type",geometry==null ? -1 : geometry.getType());
        }
    }
}
