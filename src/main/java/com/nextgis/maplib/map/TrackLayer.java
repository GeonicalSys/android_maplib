/*
 * Project:  NextGIS Mobile
 * Purpose:  Mobile GIS for Android.
 * Author:   Dmitry Baryshnikov (aka Bishop), bishop.dev@gmail.com
 * Author:   NikitaFeodonit, nfeodonit@yandex.com
 * Author:   Stanislav Petriakov, becomeglory@gmail.com
 * *****************************************************************************
 * Copyright (c) 2015-2016, 2018-2019 NextGIS, info@nextgis.com
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser Public License for more details.
 *
 * You should have received a copy of the GNU Lesser Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.nextgis.maplib.map;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.SQLException;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.net.Uri;
import android.text.TextUtils;
import com.nextgis.maplib.R;
import com.nextgis.maplib.api.IGISApplication;
import com.nextgis.maplib.datasource.GeoLineString;
import com.nextgis.maplib.datasource.GeoMultiLineString;
import com.nextgis.maplib.datasource.GeoPoint;
import com.nextgis.maplib.display.TrackRenderer;
import com.nextgis.maplib.util.Constants;
import com.nextgis.maplib.util.GeoConstants;
import com.nextgis.maplib.util.MapUtil;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import static com.nextgis.maplib.util.Constants.NOT_FOUND;


public class TrackLayer
        extends Layer
{
    public static final String TABLE_TRACKS      = "tracks";
    public static final String TABLE_TRACKPOINTS = "trackpoints";

    public static final String FIELD_ID      = "_id";
    public static final String FIELD_NAME    = "name";
    public static final String FIELD_START   = "start";
    public static final String FIELD_END     = "end";
    public static final String FIELD_COLOR   = "color";
    public static final String FIELD_VISIBLE = "visible";

    public static final String FIELD_LON       = "lon";
    public static final String FIELD_LAT       = "lat";
    public static final String FIELD_ELE       = "ele";
    public static final String FIELD_FIX       = "fix";
    public static final String FIELD_SAT       = "sat";
    public static final String FIELD_TIMESTAMP = "time";
    public static final String FIELD_SESSION   = "session";
    public static final String FIELD_SENT      = "sent";
    public static final String FIELD_SPEED     = "speed";
    public static final String FIELD_ACCURACY  = "accuracy";
    public static final String FIELD_SEGMENT = "segment";
    public static final String POINT_ORDER = "rowid ASC";
    public static final String FIELD_BEARING  = "bearing";


    static final String DB_CREATE_TRACKS      =
            "CREATE TABLE IF NOT EXISTS " + TABLE_TRACKS + " (" +
            FIELD_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, " +
            FIELD_NAME + " TEXT NOT NULL, " +
            FIELD_START + " INTEGER NOT NULL, " +
            FIELD_END + " INTEGER, " +
            FIELD_COLOR + " TEXT, " +
            FIELD_VISIBLE + " INTEGER NOT NULL);";
    static final String DB_CREATE_TRACKPOINTS =
            "CREATE TABLE IF NOT EXISTS " + TABLE_TRACKPOINTS + " (" +
            FIELD_LON + " REAL NOT NULL, " +
            FIELD_LAT + " REAL NOT NULL, " +
            FIELD_ELE + " REAL, " +
            FIELD_FIX + " TEXT, " +
            FIELD_SAT + " INTEGER, " +
            FIELD_SPEED + " REAL, " +
            FIELD_ACCURACY + " REAL, " +
            FIELD_BEARING + " REAL, " +
            FIELD_SEGMENT + " INTEGER NOT NULL DEFAULT 0, " +
            FIELD_TIMESTAMP + " INTEGER NOT NULL, " +
            FIELD_SENT + " INTEGER NOT NULL, " +
            FIELD_SESSION + " INTEGER NOT NULL, FOREIGN KEY(" + FIELD_SESSION + ") REFERENCES " +
            TABLE_TRACKS + "(" + FIELD_ID + "));";

    private static final int TYPE_TRACKS       = 1;
    private static final int TYPE_TRACKPOINTS  = 2;
    private static final int TYPE_SINGLE_TRACK = 3;

    private static final int UPDATE = 1;
    private static final int INSERT = 2;
    private static final int DELETE = 3;

    private static String CONTENT_TYPE, CONTENT_TYPE_TRACKPOINTS, CONTENT_ITEM_TYPE;

    protected static int    mColor = Color.LTGRAY;
    protected Cursor mCursor;
    String         mAuthority;
    SQLiteDatabase mSQLiteDatabase;
    private UriMatcher mUriMatcher;
    private Uri        mContentUriTracks, mContentUriTrackpoints;
    private MapContentProviderHelper    mMap;
    private Map<Integer, GeoMultiLineString> mTracks;
    private final SharedTrackStore mStore;
    private long mLoadedRevision = -1;


    public TrackLayer(
            Context context,
            File path)
    {
        super(context, path);

        if (!(getContext() instanceof IGISApplication)) {
            throw new IllegalArgumentException(
                    "The context should be the instance of IGISApplication");
        }

        IGISApplication app = (IGISApplication) getContext();
        mMap = (MapContentProviderHelper) MapBase.getInstance();
        mAuthority = app.getAuthority();
        mStore = SharedTrackStore.get(context);

        if (mMap == null) {
            throw new IllegalArgumentException(
                    "Cannot get access to DB (context's MapBase is null)");
        }

        mContentUriTracks = Uri.parse("content://" + mAuthority + "/" + TABLE_TRACKS);
        mContentUriTrackpoints = Uri.parse("content://" + mAuthority + "/" + TABLE_TRACKPOINTS);

        mUriMatcher = new UriMatcher(UriMatcher.NO_MATCH);
        mUriMatcher.addURI(mAuthority, TABLE_TRACKS, TYPE_TRACKS);
        mUriMatcher.addURI(mAuthority, TABLE_TRACKS + "/#", TYPE_SINGLE_TRACK);
        mUriMatcher.addURI(mAuthority, TABLE_TRACKPOINTS, TYPE_TRACKPOINTS);

        if (null == CONTENT_TYPE) {
            CONTENT_TYPE = "vnd.android.cursor.dir/vnd." + mAuthority + "." + TABLE_TRACKS;
        }
        if (null == CONTENT_TYPE_TRACKPOINTS) {
            CONTENT_TYPE_TRACKPOINTS =
                    "vnd.android.cursor.dir/vnd." + mAuthority + "." + TABLE_TRACKPOINTS;
        }
        if (null == CONTENT_ITEM_TYPE) {
            CONTENT_ITEM_TYPE = "vnd.android.cursor.item/vnd." + mAuthority + "." + TABLE_TRACKS;
        }

        try (var ignored = com.nextgis.maplib.util.MapRuntimeDiagnostics.startupStep(
                com.nextgis.maplib.util.MapRuntimeDiagnostics.StartupPhase.TRACK_STORAGE)) {
            initDB();
        }

        mLayerType = Constants.LAYERTYPE_TRACKS;
        mRenderer = new TrackRenderer(this);
        mTracks = new HashMap<>();
    }

    public SQLiteDatabase getDatabase(boolean readOnly) { return mStore.getDatabase(readOnly); }

    @Override public boolean isVisible() { return mStore.isVisible(); }

    @Override public void setVisible(boolean visible) {
        mStore.setVisible(visible);
        super.setVisible(visible);
    }

    @Override public void fromJSON(org.json.JSONObject json) throws org.json.JSONException {
        super.fromJSON(json);
        mStore.initializeVisibility(mIsVisible);
    }


    @Override
    public String getName()
    {
        return mContext.getString(R.string.tracks);
    }


    public Map<Integer, GeoMultiLineString> getTracks()
    {
        if (mLoadedRevision != mStore.getRevision()) {
            reloadTracks(UPDATE);
        }

        return mTracks;
    }


    public void reloadTracks(int mode)
    {
        com.nextgis.maplib.util.MapRuntimeDiagnostics.checkpoint(
                com.nextgis.maplib.util.MapRuntimeDiagnostics.Checkpoint.TRACK_READ);
        String[] proj = new String[] {FIELD_ID};
        String selection =
                FIELD_VISIBLE + " = 1 AND " + FIELD_END + " IS NOT NULL AND " + FIELD_END +
                " != ''";

        List<Integer> trackIds = new ArrayList<>();
        try (Cursor cursor = getDatabase(true).query(TABLE_TRACKS, proj,
                selection, null, null, null, null)) {
            while (cursor.moveToNext()) trackIds.add(cursor.getInt(0));
        }

        switch (mode) {
            case UPDATE:
                Iterator itUpdate = mTracks.keySet().iterator();
                while (itUpdate.hasNext()) {
                    Integer entry = (Integer) itUpdate.next();
                    if (trackIds.contains(entry)) {
                        loadTrack(entry);
                    } else {
                        itUpdate.remove();
                    }
                }

                for (int key : trackIds) {
                    if (!mTracks.keySet().contains(key)) {
                        loadTrack(key);
                    }
                }
                break;
            case INSERT:
                for (int key : trackIds) {
                    if (!mTracks.keySet().contains(key)) {
                        loadTrack(key);
                    }
                }
                break;
            case DELETE:
                Iterator itDelete = mTracks.keySet().iterator();
                while (itDelete.hasNext()) {
                    Integer entry = (Integer) itDelete.next();
                    if (!trackIds.contains(entry)) {
                        itDelete.remove();
                    }
                }
                break;
        }
        mLoadedRevision = mStore.getRevision();
    }


    private void loadTrack(int trackId)
    {
        Cursor track = getTrack(trackId);

        if (track == null) {
            return;
        }

        try {
            if (!track.moveToFirst()) {
                return;
            }

            GeoMultiLineString segments = new GeoMultiLineString();
            segments.setCRS(GeoConstants.CRS_WEB_MERCATOR);
            int previousSegment = Integer.MIN_VALUE;
            GeoLineString line = null;
            do {
                int segment = track.getInt(track.getColumnIndexOrThrow(FIELD_SEGMENT));
                if (line == null || segment != previousSegment) {
                    line = new GeoLineString();
                    line.setCRS(GeoConstants.CRS_WEB_MERCATOR);
                    segments.add(line);
                    previousSegment = segment;
                }
                line.add(new GeoPoint(track.getDouble(track.getColumnIndexOrThrow(FIELD_LON)),
                        track.getDouble(track.getColumnIndexOrThrow(FIELD_LAT))));
            } while (track.moveToNext());
            mTracks.put(trackId, segments);
        } finally {
            track.close();
        }
    }


    private Cursor getTrack(int id)
    {
        String[] proj = new String[] {FIELD_LON, FIELD_LAT, FIELD_SEGMENT};
        return getDatabase(true).query(TABLE_TRACKPOINTS, proj,
                FIELD_SESSION + " = ?", new String[]{Integer.toString(id)},
                null, null, POINT_ORDER);
    }


    public static String getSelection(int size) {
        return TrackLayer.FIELD_ID + " IN (" + MapUtil.makePlaceholders(size) + ")";
    }

    public int getColor(long id) {
        return getColor(mContext, mContentUriTracks, id);
    }

    /** One metadata query per render snapshot, rather than one provider query per segment. */
    public Map<Integer, TrackInfo> getTrackInfo() {
        Map<Integer, TrackInfo> result = new HashMap<>();
        try (Cursor cursor = getDatabase(true).query(TABLE_TRACKS,
                new String[]{FIELD_ID, FIELD_NAME, FIELD_COLOR, FIELD_VISIBLE, FIELD_END},
                null, null, null, null, null)) {
            while (cursor.moveToNext()) {
                TrackInfo info = TrackInfo.fromCursor(cursor);
                result.put(info.id, info);
            }
        }
        return result;
    }

    public static final class TrackInfo {
        public final int id, color;
        public final String name;
        public final boolean visible, finished;

        private TrackInfo(int id, String name, int color, boolean visible, boolean finished) {
            this.id = id;
            this.name = name;
            this.color = color;
            this.visible = visible;
            this.finished = finished;
        }

        public static TrackInfo fromCursor(Cursor cursor) {
            return new TrackInfo(cursor.getInt(0), cursor.getString(1),
                    cursor.isNull(2) ? mColor : cursor.getInt(2), cursor.getInt(3) != 0,
                    !cursor.isNull(4) && !TextUtils.isEmpty(cursor.getString(4)));
        }
    }

    public static int getColor(Context context, Uri tracksUri, long id)
    {
        String selection = FIELD_ID + " = ?";
        Cursor cursor = context.getContentResolver().query(tracksUri, new String[] {FIELD_COLOR}, selection, new String[]{id + ""}, null);

        if (null == cursor) {
            return mColor;
        }

        try {
            int color = mColor;
            if (cursor.moveToFirst()) {
                if (!cursor.isNull(0))
                    color = cursor.getInt(0);
            }

            return color;
        } finally {
            cursor.close();
        }
    }


//    @Override
//    protected void notifyLayerChanged()
//    {
//        super.notifyLayerChanged();
//        mMap.onLayerChanged(this);
//    }


    private void initDB()
    {
        try { mStore.migrateWorkspace(mMap.getPath()); }
        catch (java.io.IOException | RuntimeException error) {
            // Startup reports the failed source; the map remains usable and recorder/upload retry
            // require SharedTrackProjects.prepare to succeed before consuming the incomplete store.
            android.util.Log.w(Constants.TAG, "Legacy track migration deferred; source retained", error);
        }
        mSQLiteDatabase = getDatabase(false);
    }


    public Cursor query(
            Uri uri,
            String[] projection,
            String selection,
            String[] selectionArgs,
            String sortOrder,
            String limit) throws SQLException, IllegalArgumentException
    {
        SQLiteDatabase mSQLiteDatabase = getDatabase(true);
        Cursor cursor;

        switch (mUriMatcher.match(uri)) {
            case TYPE_TRACKS:
                cursor = mSQLiteDatabase.query(
                        TABLE_TRACKS, projection, selection, selectionArgs, null, null, sortOrder, limit);
                cursor.setNotificationUri(getContext().getContentResolver(), mContentUriTracks);
                return cursor;
            case TYPE_TRACKPOINTS:
                cursor = mSQLiteDatabase.query(
                        TABLE_TRACKPOINTS, projection, selection, selectionArgs, null, null,
                        sortOrder, limit);

                cursor.setNotificationUri(
                        getContext().getContentResolver(), mContentUriTrackpoints);
                return cursor;
            case TYPE_SINGLE_TRACK:
                String id = uri.getLastPathSegment();

                if (TextUtils.isEmpty(selection)) {
                    selection = FIELD_SESSION + " = " + id;
                } else {
                    selection = selection + " AND " + FIELD_SESSION + " = " + id;
                }

                cursor = mSQLiteDatabase.query(
                        TABLE_TRACKPOINTS, projection, selection, selectionArgs, null, null,
                        sortOrder, limit);
                return cursor;
            default:
                throw new IllegalArgumentException("Wrong tracks URI: " + uri);
        }
    }


    public Uri insert(
            Uri uri,
            ContentValues values)
    {
        SQLiteDatabase mSQLiteDatabase = getDatabase(false);
        long id;
        Uri inserted;

        switch (mUriMatcher.match(uri)) {
            case TYPE_SINGLE_TRACK:
                values.remove(FIELD_ID);
            case TYPE_TRACKS:
                if (!values.containsKey(FIELD_COLOR) || values.getAsInteger(FIELD_COLOR) == null) {
                    int previous = mColor;
                    try (Cursor last = mSQLiteDatabase.query(TABLE_TRACKS, new String[]{FIELD_COLOR},
                            null, null, null, null, FIELD_ID + " DESC", "1")) {
                        if (last.moveToFirst() && !last.isNull(0)) previous = last.getInt(0);
                    }
                    values.put(FIELD_COLOR, TrackColorPalette.nextColor(new java.util.Random(), previous));
                }
                id = mSQLiteDatabase.insertOrThrow(TABLE_TRACKS, null, values);
                com.nextgis.maplib.util.FieldTrace.event("track.created","ok",id>=0);
                inserted = ContentUris.withAppendedId(mContentUriTracks, id);
                break;
            case TYPE_TRACKPOINTS:
                id = com.nextgis.maplib.util.LayerDatabaseTransaction.run(mSQLiteDatabase, () -> {
                    String operation = uri.getQueryParameter(
                            com.nextgis.maplib.util.FeatureSaveJournal.URI_PARAMETER);
                    long saved = com.nextgis.maplib.util.FeatureSaveJournal.find(
                            mSQLiteDatabase, TABLE_TRACKPOINTS, operation);
                    if (saved != NOT_FOUND) return saved;
                    try (Cursor session = mSQLiteDatabase.query(TABLE_TRACKS,
                            new String[]{FIELD_ID}, FIELD_ID + " = ?",
                            new String[]{values.getAsString(FIELD_SESSION)}, null, null, null)) {
                        if (!session.moveToFirst())
                            throw new android.database.sqlite.SQLiteException("Track session is missing");
                    }
                    long row = mSQLiteDatabase.insertOrThrow(TABLE_TRACKPOINTS, null, values);
                    com.nextgis.maplib.util.FeatureSaveJournal.record(
                            mSQLiteDatabase, TABLE_TRACKPOINTS, operation, row);
                    return row;
                });
                inserted = ContentUris.withAppendedId(mContentUriTrackpoints, id);
                break;
            default:
                throw new IllegalArgumentException("Wrong tracks URI: " + uri);
        }

        if (id != NOT_FOUND) {
//            notifyLayerChanged();
            publishCommittedChange(mSQLiteDatabase, inserted, INSERT,
                    mUriMatcher.match(uri) != TYPE_TRACKPOINTS);
        }

        return inserted;
    }


    public int delete(
            Uri uri,
            String selection,
            String[] selectionArgs)
    {
        SQLiteDatabase mSQLiteDatabase = getDatabase(false);
        if (mUriMatcher.match(uri) != TYPE_TRACKS)
            throw new IllegalArgumentException("Only multiple tracks deletion implemented");
        int deleted = com.nextgis.maplib.util.LayerDatabaseTransaction.run(mSQLiteDatabase, () -> {
            String pointSelection = FIELD_SESSION + " IN (SELECT " + FIELD_ID + " FROM " + TABLE_TRACKS
                    + (TextUtils.isEmpty(selection) ? "" : " WHERE " + selection) + ")";
            mSQLiteDatabase.delete(TABLE_TRACKPOINTS, pointSelection, selectionArgs);
            return mSQLiteDatabase.delete(TABLE_TRACKS, selection, selectionArgs);
        });

        if (deleted > 0) {
//            notifyLayerChanged();
            publishCommittedChange(mSQLiteDatabase, uri, DELETE, true);
        }

        return deleted;
    }


    public int update(
            Uri uri,
            ContentValues values,
            String selection,
            String[] selectionArgs)
    {
        SQLiteDatabase mSQLiteDatabase = getDatabase(false);
        int updated;
        String table = TABLE_TRACKS;

        switch (mUriMatcher.match(uri)) {
            case TYPE_SINGLE_TRACK:
                String id = uri.getLastPathSegment();

                if (TextUtils.isEmpty(selection)) {
                    selection = FIELD_ID + " = " + id;
                } else {
                    selection = selection + " AND " + FIELD_ID + " = " + id;
                }
            case TYPE_TRACKS:
//                notifyLayerChanged();
                break;
            case TYPE_TRACKPOINTS:
                table = TABLE_TRACKPOINTS;
                break;
//                throw new IllegalArgumentException("Trackpoints can't be updated");
            default:
                throw new IllegalArgumentException("Wrong tracks URI: " + uri);
        }

        updated = mSQLiteDatabase.update(table, values, selection, selectionArgs);

        if (updated > 0) {
            publishCommittedChange(mSQLiteDatabase, uri, UPDATE,
                    mUriMatcher.match(uri) != TYPE_TRACKPOINTS);
        }

        return updated;
    }

    private void publishCommittedChange(SQLiteDatabase db, Uri uri, int mode, boolean refresh) {
        com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(db, () -> {
            mStore.changed();
            Runnable notification = () -> {
                try {
                    if (refresh) {
                        reloadTracks(mode);
                        mMap.onLayerChanged(this);
                    }
                    getContext().getContentResolver().notifyChange(uri, null);
                } catch (RuntimeException error) {
                    android.util.Log.w(Constants.TAG, "Track notification failed after commit", error);
                }
            };
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) notification.run();
            else new android.os.Handler(android.os.Looper.getMainLooper()).post(notification);
        });
    }


    public String getType(Uri uri)
    {
        switch (mUriMatcher.match(uri)) {
            case TYPE_TRACKS:
                return CONTENT_TYPE;
            case TYPE_SINGLE_TRACK:
                return CONTENT_ITEM_TYPE;
            case TYPE_TRACKPOINTS:
                return CONTENT_TYPE_TRACKPOINTS;
        }

        return null;
    }

    public void sync() {

    }
}
