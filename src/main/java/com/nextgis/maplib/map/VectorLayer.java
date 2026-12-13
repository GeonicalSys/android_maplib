/*
 * Project:  NextGIS Mobile
 * Purpose:  Mobile GIS for Android.
 * Author:   Dmitry Baryshnikov (aka Bishop), bishop.dev@gmail.com
 * Author:   NikitaFeodonit, nfeodonit@yandex.com
 * Author:   Stanislav Petriakov, becomeglory@gmail.com
 * *****************************************************************************
 * Copyright (c) 2012-2019 NextGIS, info@nextgis.com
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
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.SyncResult;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDoneException;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteFullException;
import android.database.sqlite.SQLiteStatement;
import android.graphics.Color;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.Log;
import android.util.Pair;
import android.widget.Toast;

import com.nextgis.maplib.R;
import com.nextgis.maplib.api.IGISApplication;
import com.nextgis.maplib.api.IGeometryCache;
import com.nextgis.maplib.api.IGeometryCacheItem;
import com.nextgis.maplib.api.IJSONStore;
import com.nextgis.maplib.api.IProgressor;
import com.nextgis.maplib.api.IStyleRule;
import com.nextgis.maplib.datasource.Feature;
import com.nextgis.maplib.datasource.Field;
import com.nextgis.maplib.datasource.GeoEnvelope;
import com.nextgis.maplib.datasource.GeoGeometry;
import com.nextgis.maplib.datasource.GeoGeometryFactory;
import com.nextgis.maplib.datasource.GeoMultiPoint;
import com.nextgis.maplib.datasource.GeoMultiPolygon;
import com.nextgis.maplib.datasource.GeoPoint;
import com.nextgis.maplib.datasource.GeoPolygon;
import com.nextgis.maplib.datasource.GeometryRTree;
import com.nextgis.maplib.datasource.ngw.Connection;
import com.nextgis.maplib.display.FieldStyleRule;
import com.nextgis.maplib.display.RuleFeatureRenderer;
import com.nextgis.maplib.display.SimpleFeatureRenderer;
import com.nextgis.maplib.display.SimpleLineStyle;
import com.nextgis.maplib.display.SimpleMarkerStyle;
import com.nextgis.maplib.display.SimplePolygonStyle;
import com.nextgis.maplib.display.Style;
import com.nextgis.maplib.util.AttachItem;
import com.hypertrack.hyperlog.HyperLog;
import com.nextgis.maplib.util.Constants;
import com.nextgis.maplib.util.MapRuntimeDiagnostics;
import com.nextgis.maplib.util.DatabaseContext;
import com.nextgis.maplib.util.FeatureAttachments;
import com.nextgis.maplib.util.FeatureChanges;
import com.nextgis.maplib.util.FeatureLabelUtil;
import com.nextgis.maplib.util.FileUtil;
import com.nextgis.maplib.util.GeoConstants;
import com.nextgis.maplib.util.GeoJSONUtil;
import com.nextgis.maplib.util.LayerUtil;
import com.nextgis.maplib.util.NgwLayerConfigAdapter;
import com.nextgis.maplib.util.MapUtil;
import com.nextgis.maplib.util.NGException;
import com.nextgis.maplib.util.NGWUtil;
import com.nextgis.maplib.util.NetworkUtil;
import com.nextgis.maplib.util.SettingsConstants;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.nextgis.maplib.util.Constants.CHANGE_OPERATION_CHANGED;
import static com.nextgis.maplib.util.Constants.CHANGE_OPERATION_DELETE;
import static com.nextgis.maplib.util.Constants.CHANGE_OPERATION_NEW;
import static com.nextgis.maplib.util.Constants.DEBUG_MODE;
import static com.nextgis.maplib.util.Constants.FIELD_GEOM;
import static com.nextgis.maplib.util.Constants.FIELD_ID;
import static com.nextgis.maplib.util.Constants.JSON_NAME_KEY;
import static com.nextgis.maplib.util.Constants.JSON_RENDERERPROPS_KEY;
import static com.nextgis.maplib.util.Constants.JSON_STYLE_RULE_KEY;
import static com.nextgis.maplib.util.Constants.LAYERTYPE_LOCAL_VECTOR;
import static com.nextgis.maplib.util.Constants.MAX_CONTENT_LENGTH;
import static com.nextgis.maplib.util.Constants.MIN_LOCAL_FEATURE_ID;
import static com.nextgis.maplib.util.Constants.NOT_FOUND;
import static com.nextgis.maplib.util.Constants.TAG;
import static com.nextgis.maplib.util.Constants.URI_ATTACH;
import static com.nextgis.maplib.util.Constants.URI_PARAMETER_ATTACH_NOFILE;
import static com.nextgis.maplib.util.Constants.URI_PARAMETER_NOT_SYNC;
import static com.nextgis.maplib.util.Constants.URI_PARAMETER_TEMP;
import static com.nextgis.maplib.util.GeoConstants.FTDate;
import static com.nextgis.maplib.util.GeoConstants.FTDateTime;
import static com.nextgis.maplib.util.GeoConstants.FTInteger;
import static com.nextgis.maplib.util.GeoConstants.FTLong;
import static com.nextgis.maplib.util.GeoConstants.FTReal;
import static com.nextgis.maplib.util.GeoConstants.FTString;
import static com.nextgis.maplib.util.GeoConstants.FTTime;
import static com.nextgis.maplib.util.GeoConstants.GTLineString;
import static com.nextgis.maplib.util.GeoConstants.GTMultiLineString;
import static com.nextgis.maplib.util.GeoConstants.GTMultiPoint;
import static com.nextgis.maplib.util.GeoConstants.GTMultiPolygon;
import static com.nextgis.maplib.util.GeoConstants.GTNone;
import static com.nextgis.maplib.util.GeoConstants.GTPoint;
import static com.nextgis.maplib.util.GeoConstants.GTPolygon;
import static com.nextgis.maplib.util.GeoConstants.GT_RASTER_WA;
import static com.nextgis.maplib.util.NGWUtil.escapeIdentifier;


/**
 * The vector layer class. It stores geometry and attributes.
 * <p/>
 * Here some examples of code to work with this layer.
 * <p/>
 * <b>To put image to the feature</b> <code> Uri newUri = ... content://com.nextgis.mobile.provider/layer_xxxxxxxxx/1/attach
 * Uri uri = getContentResolver().insert(newUri, null); try { OutputStream outStream =
 * getContentResolver().openOutputStream(uri); sourceBitmap.compress(Bitmap.CompressFormat.JPEG, 50,
 * outStream); outStream.close(); } catch (Exception e) { Log.e(TAG, "exception while writing
 * image", e); } </code>
 * <p/>
 * <b>To get bitmap from uri</b> <code> private Bitmap getBitmapFromUri(Uri uri) throws IOException
 * { ParcelFileDescriptor parcelFileDescriptor = getContentResolver().openFileDescriptor(uri, "r");
 * FileDescriptor fileDescriptor = parcelFileDescriptor.getFileDescriptor(); Bitmap image =
 * BitmapFactory.decodeFileDescriptor(fileDescriptor); parcelFileDescriptor.close(); return image; }
 * </code>
 * <p/>
 * <b>To get image using uri</b> <code> Uri featureUri = content://com.nextgis.mobile.provider/layer_xxxxxxxxx/1
 * Uri thisAttachUri = ContentUris.withAppendedId(featureUri, attachId); InputStream inStream =
 * null; try { inStream = resolver.openInputStream(thisAttachUri); // what to do with the stream is
 * up to you // I simply create a bitmap to display it Bitmap bm = BitmapFactory.decodeStream(inStream);
 * FrameLayout frame = (FrameLayout)findViewById(R.id.picture_frame); ImageView view = new
 * ImageView(getApplicationContext()); view.setImageBitmap(bm); frame.addView(view); } catch
 * (FileNotFoundException e) { Log.e(TAG, "file not found " + thisAttachUri, e); } finally { if
 * (inStream != null) { try { inStream.close(); } catch (IOException e) { Log.e(TAG, "could not
 * close stream", e); } } </code>
 * <p/>
 * <b>Also it can be used</b> <code> Uri newUri = ... content://com.nextgis.mobile.provider/layer_xxxxxxxxx/1/attach
 * Cursor cursor = resolver.query(newUri, {MediaStore.MediaColumns.DATA}, null....) File bitmapFile
 * = new File(cursor.getString(ATTACH_DATA)) and open using real path </code>
 *
 * @author Dmitry Baryshnikov <dmitry.baryshnikov@nextgis.com>
 */

public class VectorLayer
        extends Layer
{
    protected static final String JSON_GEOMETRY_TYPE_KEY = "geometry_type";
    protected static final String JSON_FIELDS_KEY        = "fields";
    public static final String JSON_FEATURE_LABEL_FIELD_KEY = "feature_label_field";
    protected static final String JSON_EDITABLE_KEY           = "is_editable";
    /** Collector project item policy (NGW «Редактируемый»); not the mobile edit-mode toggle. */
    protected static final String JSON_COLLECTOR_EDITABLE_KEY = "collector_editable";

    protected static final String CONTENT_ATTACH_TYPE = "vnd.android.cursor.dir/*";
    protected static final String NO_SYNC             = "no_sync";

    protected static final int TYPE_TABLE     = 1;
    protected static final int TYPE_FEATURE   = 2;
    protected static final int TYPE_ATTACH    = 3;
    protected static final int TYPE_ATTACH_ID = 4;

    protected static final String META  = "meta.json";
    protected static final String RTREE = "rtree";

    public static final String ATTACH_DISPLAY_NAME = MediaStore.MediaColumns.DISPLAY_NAME;
    public static final String ATTACH_SIZE         = MediaStore.MediaColumns.SIZE;
    public static final String ATTACH_ID           = MediaStore.MediaColumns._ID;
    public static final String ATTACH_MIME_TYPE    = MediaStore.MediaColumns.MIME_TYPE;
    public static final String ATTACH_DATA         = MediaStore.MediaColumns.DATA;
    public static final String ATTACH_DATE_ADDED   = MediaStore.MediaColumns.DATE_ADDED;
    public static final String ATTACH_DESCRIPTION  = MediaStore.Images.ImageColumns.DESCRIPTION;

    public static final int COLUMN_TYPE_UNKNOWN = 0;
    public static final int COLUMN_TYPE_STRING  = 1;
    public static final int COLUMN_TYPE_LONG    = 2;

    protected static String CONTENT_TYPE;
    protected static String CONTENT_ITEM_TYPE;

    protected static String     mAuthority;
    protected static UriMatcher mUriMatcher;

    protected LinkedHashMap<String, Field> mFields;

    protected volatile boolean mCacheLoaded, mIsCacheRebuilding;
    private transient boolean mDeferredConfigSaveAfterLoad;
    /** When true, bulk inserts skip insert broadcast and notifyInsert skips save/cache refresh (NGW/GeoJSON import). */
    protected volatile boolean mBulkImportMode;
    private final Object mSpatialCacheLock = new Object();
    private transient java.lang.ref.WeakReference<Object> mNativeValidatedSpatialCache;
    private transient long mNativeValidatedDataGeneration = Long.MIN_VALUE;
    private transient int mNativeValidatedSpatialSize = -1;
    protected int     mGeometryType;
    protected long    mUniqId;
    protected boolean mIsLocked;

    protected boolean mIsEditable = true;
    /** When false, layer is display-only per collector project (not overridable via {@link #JSON_EDITABLE_KEY}). */
    protected boolean mCollectorEditable = true;

    static final boolean useNewLargeDataload = true;
    private final java.util.concurrent.atomic.AtomicLong renderContentVersion = new java.util.concurrent.atomic.AtomicLong();
    long renderContentVersion() { return renderContentVersion.get(); }

    @Override public void notifyLayerChanged() {
        if (renderContentVersion != null) renderContentVersion.incrementAndGet();
        super.notifyLayerChanged();
    }
    /**
     * The geometry cache for fast querying and drawing
     */
    protected IGeometryCache mCache;
    protected List<Long>     mIgnoreFeatures;
    final IGISApplication application;
    private final java.util.concurrent.atomic.AtomicLong mDataGeneration =
            new java.util.concurrent.atomic.AtomicLong();

    public long getDataGeneration() { return mDataGeneration.get(); }

    private void dataCommitted(SQLiteDatabase db) {
        com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(db,
                mDataGeneration::incrementAndGet);
    }

    public VectorLayer(
            Context context,
            File path)
    {
        super(context, path);

        if (!(context instanceof IGISApplication)) {
            throw new IllegalArgumentException(
                    "The context should be the instance of IGISApplication");
        }

        mCacheLoaded = false;
        mGeometryType = GTNone;

        application = (IGISApplication) context;

        if (null == mAuthority) {
            mAuthority = application.getAuthority();
        }

        if (null == CONTENT_TYPE) {
            CONTENT_TYPE = "vnd.android.cursor.dir/vnd." + mAuthority;
        }
        if (null == CONTENT_ITEM_TYPE) {
            CONTENT_ITEM_TYPE = "vnd.android.cursor.item/vnd." + mAuthority;
        }

        if (null == mUriMatcher) {
            mUriMatcher = new UriMatcher(UriMatcher.NO_MATCH);

            mUriMatcher.addURI(mAuthority, "*", TYPE_TABLE);          //get all rows
            mUriMatcher.addURI(mAuthority, "*/#", TYPE_FEATURE); //get single row
            mUriMatcher.addURI(mAuthority, "*/#/" + URI_ATTACH, TYPE_ATTACH);      //get attaches for row
            mUriMatcher.addURI(mAuthority, "*/#/" + URI_ATTACH + "/#", TYPE_ATTACH_ID); //get attach by id
        }

        mCache = createNewCache();
        mIgnoreFeatures = new LinkedList<>();

        mLayerType = LAYERTYPE_LOCAL_VECTOR;

        mUniqId = Constants.NOT_FOUND;
    }


    /**
     * Start bulk feature import: suppress per-row notifications and defer writing R-tree in {@link #toJSON()}
     * until {@link #endBulkImport()} and a final {@link #save()}.
     */
    public void beginBulkImport()
    {
        synchronized (mSpatialCacheLock) {
            mBulkImportMode = true;
            mIsCacheRebuilding = true;
        }
    }


    /** End bulk import; call before final {@link #save()} so extents and R-tree are persisted. */
    public void endBulkImport()
    {
        synchronized (mSpatialCacheLock) {
            mBulkImportMode = false;
            mIsCacheRebuilding = false;
        }
    }


    protected void sendWorkspaceNotification(Intent intent) {
        MapContentProviderHelper owner = DatabaseContext.getMapForLayer(this);
        com.nextgis.maplib.util.SyncWorkspaceSession.bindNotification(this, intent);
        if (owner != MapBase.getActiveInstance()
                || com.nextgis.maplib.util.SyncWorkspaceSession.current() != null) {
            // Apply spatial/cache updates before closing a headless map. A fire-and-forget broadcast
            // could otherwise arrive after its database had been closed or after a project switch.
            owner.dispatchWorkspaceNotification(intent);
        } else getContext().sendBroadcast(intent);
    }

    protected Uri getContentUri()
    {
        return com.nextgis.maplib.util.SyncWorkspaceSession.bindUri(this,
                Uri.parse("content://" + mAuthority + "/" + mPath.getName()));
    }


    public void create(
            int geometryType,
            final List<Field> fields)
            throws SQLiteException
    {
        mGeometryType = geometryType;
        Log.d(TAG, "init layer " + getName());

        if (null == mFields) {
            mFields = new LinkedHashMap<>(fields.size());
        } else {
            mFields.clear();
        }

        //filter out forbidden fields
        for (int i = 0; i < fields.size(); i++) {
            Field field = fields.get(i);
            String fieldName = field.getName();
            if (!LayerUtil.isFieldNameValid(fieldName)) {
                fields.remove(i);
                i--;

                String warning = getContext().getString(R.string.warning_remove_field);
                reportError(String.format(warning, fieldName));
                continue;
            } else {
                field.setName(LayerUtil.normalizeFieldName(fieldName));
            }

            mFields.put(field.getName(), field);
        }

        String tableCreate = "CREATE TABLE IF NOT EXISTS " + mPath.getName() + " ( " +
                //table name is the same as the folder of the layer
                Constants.FIELD_ID + " INTEGER PRIMARY KEY, ";
        for (int i = 2; i <= GeoConstants.DEFAULT_CACHE_MAX_ZOOM; i += 2) {
            tableCreate += Constants.FIELD_GEOM_ + i + " BLOB, ";
        }
        tableCreate += Constants.FIELD_GEOM + " BLOB";
        for (Field field : mFields.values()) {
            tableCreate += ", '" + field.getName() + "'";
//            tableCreate += ", \"" + field.getName().replace("\"", "\"\"") + "\""; // no need
            switch (field.getType()) {
                case FTString:
                    tableCreate += " TEXT";
                    break;
                case FTInteger:
                case FTLong:
                    tableCreate += " INTEGER";
                    break;
                case FTReal:
                    tableCreate += " REAL";
                    break;
                case FTDateTime:
                case FTDate:
                case FTTime:
                    tableCreate += " TIMESTAMP";
                    break;
            }
        }
        tableCreate += " );";

        Log.d(TAG, "create layer table: " + tableCreate);

        //1. create table and populate with values
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        db.execSQL(tableCreate);
        setDefaultRenderer();
        markEmptySpatialCacheLoaded();

        save();
    }

    /** An empty table and empty live index form a complete starting point for a new batch. */
    private void markEmptySpatialCacheLoaded() {
        IGeometryCache cache;
        long generation;
        synchronized (mSpatialCacheLock) {
            if (mCacheLoaded || mCache.size() != 0
                    || (mIsCacheRebuilding && !mBulkImportMode)) {
                return;
            }
            cache = mCache;
            generation = getDataGeneration();
        }
        // Like native validation, do not wait for SQLite while holding the spatial writer lock.
        if (getSqliteTableRowCount() != 0) {
            return;
        }
        synchronized (mSpatialCacheLock) {
            if (cache == mCache && generation == getDataGeneration() && mCache.size() == 0
                    && (!mIsCacheRebuilding || mBulkImportMode)) {
                mCacheLoaded = true;
            }
        }
    }


    public void createFromGeoJson(
            Uri uri,
            IProgressor progressor)
            throws IOException, JSONException, NGException, SQLiteException
    {
        InputStream inputStream, is;
        String url = uri.toString();
        if (NetworkUtil.isValidUri(url)) {
            inputStream = new URL(url).openStream();
            is = new URL(url).openStream();
        } else {
            inputStream = mContext.getContentResolver().openInputStream(uri);
            is = mContext.getContentResolver().openInputStream(uri);
        }

        if (inputStream == null) {
            throw new NGException(mContext.getString(R.string.error_download_data));
        }

        if (null != progressor) {
            progressor.setMessage(mContext.getString(R.string.message_opening));
            progressor.setIndeterminate(true);
        }

        boolean isWGS84 = GeoJSONUtil.readGeoJSONCRS(is, getContext());
        GeoJSONUtil.createLayerFromGeoJSONStream(this, inputStream, progressor, isWGS84);
    }


    public void fillFromGeoJson(
            Uri uri,
            int srs,
            IProgressor progressor)
            throws IOException, JSONException, NGException, SQLiteException
    {
        InputStream inputStream = mContext.getContentResolver().openInputStream(uri);
        if (inputStream == null) {
            throw new NGException(mContext.getString(R.string.error_download_data));
        }

        if (null != progressor) {
            progressor.setMessage(mContext.getString(R.string.create_features));
        }
        GeoJSONUtil.fillLayerFromGeoJSONStream(this, inputStream, srs, progressor);
    }


    public void createFromGeoJson(
            File path,
            IProgressor progressor)
            throws IOException, JSONException, NGException
    {
        if (null != progressor) {
            progressor.setMessage(mContext.getString(R.string.message_opening));
            progressor.setIndeterminate(true);
        }

        FileInputStream inputStream = new FileInputStream(path);
        FileInputStream is = new FileInputStream(path);
        boolean isWGS84 = GeoJSONUtil.readGeoJSONCRS(is, getContext());
        GeoJSONUtil.createLayerFromGeoJSONStream(this, inputStream, progressor, isWGS84);
    }


    public void fillFromGeoJson(
            File path,
            int srs,
            IProgressor progressor)
            throws IOException, JSONException, NGException
    {
        if (null != progressor) {
            progressor.setMessage(mContext.getString(R.string.create_features));
        }

        FileInputStream inputStream = new FileInputStream(path);
        GeoJSONUtil.fillLayerFromGeoJSONStream(this, inputStream, srs, progressor);
    }


    protected boolean checkGeometryType(Feature feature)
    {
        // check if geometry type is appropriate layer geometry type
        return feature.getGeometry().getType() == mGeometryType;
    }


    protected ContentValues getFeatureContentValues(Feature feature)
    {
        final ContentValues values = feature.getContentValues(true);
        try {
            prepareGeometry(values);
        } catch (IOException | ClassNotFoundException e) {
            e.printStackTrace();
        }
        return values;
    }


    public long createFeature(Feature feature)
            throws SQLiteException
    {
        if (null == feature.getGeometry() || !checkGeometryType(feature)) {
            return NOT_FOUND;
        }

        if (!mCacheLoaded) {
            reloadCache();
        }

        // check if such id already used
        // maybe was added previous session
        if (mCache.getItem(feature.getId()) != null) {
            return NOT_FOUND;
        }

        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);

        final ContentValues values = getFeatureContentValues(feature);

        if (Constants.DEBUG_MODE) {
            Log.d(TAG, "Inserting " + values);
        }
        long rowId = db.insert(mPath.getName(), "", values);
        if (rowId != Constants.NOT_FOUND) {
            //update bbox
            cacheGeometryEnvelope(rowId, feature.getGeometry());
            save();
        }

        return rowId;
    }

    // useExtraLargeStartId - for export fropm geojson start id from 10000000
    // to be ensure correct sync be done after export layer to NGW (if user do export)
    // import from NGW - usual record from 1

    public void createFeatureBatch(
            final Feature feature,
            final SQLiteDatabase db,
            boolean useExtraLargeStartId)
            throws SQLiteException
    {
        if (null == feature.getGeometry() || !checkGeometryType(feature)) {
            return;
        }

        final ContentValues values = getFeatureContentValues(feature);
        long rowId = -1;

        if (useExtraLargeStartId ){
            long id = getUniqId();
            if (MIN_LOCAL_FEATURE_ID > id) {
                id = MIN_LOCAL_FEATURE_ID;
            }
            values.put(FIELD_ID, id);
            rowId = insertInternal(values, db);
        } else
            rowId = insertInternal(values, db);

        if (rowId == Constants.NOT_FOUND) {
            // A batch cannot be considered valid after even one failed SQL insert. Let the
            // surrounding transaction/fill task roll back and delete the incomplete layer instead
            // of logging the same schema mismatch once for every remaining server feature.
            throw new SQLiteException("Bulk feature insert failed for layer \""
                    + getName() + "\" table=" + getPath().getName());
        }

        //update bbox
        cacheGeometryEnvelope(rowId, feature.getGeometry());
        // add attach info

        if (this instanceof NGWVectorLayer && !feature.getAttachments().isEmpty()) {
            String attachmentsTable = ((NGWVectorLayer) this).getAttachmentsTableName();
            for (AttachItem item : feature.getAttachments().values()) {
                String displayName = normalizeServerAttachmentDisplayName(item.getDisplayName());
                FeatureAttachments.add(
                        db,
                        attachmentsTable,
                        feature.getId(),
                        Long.parseLong(item.getAttachId()),
                        item.getDescription(),
                        displayName,
                        item.getMimetype());
            }
        }
    }

    private static String normalizeServerAttachmentDisplayName(String displayName) {
        String normalized = displayName == null ? "attachment" : displayName;
        if (normalized.contains("%3A")) {
            normalized = normalized.substring(normalized.indexOf("%3A") + 3);
        }
        if (!normalized.contains(".")) {
            normalized += ".jpg";
        }
        return normalized;
    }

    protected void putOneAttachment(AttachItem item, Feature feature) {
        Context context = getContext();
            Uri uri = Uri.parse("content://" + application.getAuthority() + "/" +
                    getPath().getName() + "/" +  feature.getId() + "/" + Constants.URI_ATTACH);
        uri = uri.buildUpon()
                .appendQueryParameter(URI_PARAMETER_ATTACH_NOFILE, Boolean.TRUE.toString())
                .build();
            // path is  /storage/emulated/0/DCIM/NextGIS/1732860361181.jpg
            String comment = item.getDescription();
                //String[] segments = path.split("/");
                //String name = segments.length > 0 ? segments[segments.length - 1] : "image.jpg";
                String name = item.getDisplayName();
                if (name.contains("%3A"))
                    name = name.split("%3A")[1];
                if (!name.contains("."))
                    name = name + ".jpg";

                ContentValues values = new ContentValues();

                values.put(VectorLayer.ATTACH_DISPLAY_NAME, name);
                if (comment != null && !comment.isEmpty())
                    values.put(VectorLayer.ATTACH_DESCRIPTION, comment);
                values.put(VectorLayer.ATTACH_MIME_TYPE, item.getMimetype() ); //"image/jpeg");
                values.put(VectorLayer.ATTACH_ID, item.getAttachId() );


                //Log.e(TAG, "insert " + uri.toString() + " values: " + values.toString());

                Uri result = context.getContentResolver().insert(uri, values);  //uri content://com.nextgis.mobile.provider.debug/layer_20241129144701242/1/attach
                Log.e(TAG, result == null ? "resul isNULL" : "result " + result.toString());

//                if (result == null) {
//                    Toast.makeText(this, getText(com.keenfin.easypicker.R.string.photo_fail_attach), Toast.LENGTH_SHORT).show();
//                    Log.d(TAG, "attach insert failed");
//                } else {
//                    if (copyToStream(result, path))
//                        total++;
//                    Log.d(TAG, "attach insert success: " + result.toString());
//                }


    }


    public void createField(Field field)
            throws SQLiteException
    {
        if (null == mFields || mFields.isEmpty()) //the db table is not yet created
        {
            return;
        }
        if (mFields.containsKey(field.getName())) {
            return;
        }

        if (!LayerUtil.isFieldNameValid(field.getName())) {
            return;
        } else {
            field.setName(LayerUtil.normalizeFieldName(field.getName()));
        }

        mFields.put(field.getName(), field);

        String fieldCreate = "ALTER TABLE " + mPath.getName() + " ADD COLUMN '" + field.getName() + "'";

        switch (field.getType()) {
            case FTString:
                fieldCreate += " TEXT";
                break;
            case FTLong:
            case FTInteger:
                fieldCreate += " INTEGER";
                break;
            case FTReal:
                fieldCreate += " REAL";
                break;
            case FTDateTime:
            case FTDate:
            case FTTime:
                fieldCreate += " TIMESTAMP";
                break;
        }

        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        db.execSQL(fieldCreate);
    }


    protected void cacheGeometryEnvelope(
            final long rowId,
            final GeoGeometry geoGeometry)
    {
        GeoEnvelope envelope;
        if (geoGeometry.getType() == GeoConstants.GTPoint) {
            GeoPoint pt = (GeoPoint) geoGeometry;
            double delta = 0.5; // as this is 3857 - the 0.5 is meters
            envelope = new GeoEnvelope(pt.getX() - delta, pt.getX() + delta, pt.getY() - delta,
                    pt.getY() + delta);
        } else {
            envelope = geoGeometry.getEnvelope();
        }
        synchronized (mSpatialCacheLock) {
            mExtents.merge(envelope);
//            Log.e("CCACHH","addItem");
            mCache.addItem(rowId, envelope);
        }
    }


    protected boolean checkPointOverlaps(
            GeoPoint pt,
            double tolerance)
    {
        double halfTolerance = tolerance * 0.3; // 0.85?
        GeoEnvelope envelope = new GeoEnvelope(pt.getX() - halfTolerance, pt.getX() + halfTolerance,
                pt.getY() - halfTolerance, pt.getY() + halfTolerance);
        return !mCache.search(envelope).isEmpty();
    }


    protected void prepareGeometry(final ContentValues values)
            throws IOException, ClassNotFoundException
    {
        GeoGeometry geometry = GeoGeometryFactory.fromBlob(values.getAsByteArray(FIELD_GEOM));
        if (null == geometry) {
            return;
        }

        if (geometry.getType() == GeoConstants.GTPoint) {
            for (int zoom = GeoConstants.DEFAULT_CACHE_MAX_ZOOM;
                 zoom > GeoConstants.DEFAULT_MIN_ZOOM;
                 zoom -= 2) {
                if (!checkPointOverlaps((GeoPoint) geometry,
                        MapUtil.getPixelSize(zoom) * Constants.SAMPLE_DISTANCE_PX)) {
                    values.put(Constants.FIELD_GEOM_ + zoom, geometry.toBlob());
                }
            }
        } else if (geometry.getType() == GeoConstants.GTMultiPoint) {
            for (int zoom = GeoConstants.DEFAULT_CACHE_MAX_ZOOM;
                 zoom > GeoConstants.DEFAULT_MIN_ZOOM;
                 zoom -= 2) {
                GeoGeometry newGeometry = geometry.simplify(
                        MapUtil.getPixelSize(zoom) * Constants.SAMPLE_DISTANCE_PX); // 4 pixels;
                GeoMultiPoint multiPoint = (GeoMultiPoint) newGeometry;
                if (multiPoint.size() == 0) {
                    break;
                } else if (multiPoint.size() == 1) {
                    if (!checkPointOverlaps(multiPoint.get(0),
                            MapUtil.getPixelSize(zoom) * Constants.SAMPLE_DISTANCE_PX)) {
                        values.put(Constants.FIELD_GEOM_ + zoom, newGeometry.toBlob());
                    } else {
                        break;
                    }
                } else {
                    values.put(Constants.FIELD_GEOM_ + zoom, newGeometry.toBlob());
                }
                geometry = newGeometry;
            }
        } else {
            if (geometry.getType() == GeoConstants.GTPolygon) {
                ((GeoPolygon) geometry).closeRings();
            } else if (geometry.getType() == GeoConstants.GTMultiPolygon) {
                ((GeoMultiPolygon) geometry).closeRings();
            }

            for (int zoom = GeoConstants.DEFAULT_CACHE_MAX_ZOOM;
                 zoom > GeoConstants.DEFAULT_MIN_ZOOM;
                 zoom -= 2) {
                GeoGeometry newGeometry = geometry.simplify(
                        MapUtil.getPixelSize(zoom) * Constants.SAMPLE_DISTANCE_PX); // 4 pixels;
                if (null == newGeometry) {
                    break;
                }
                values.put(Constants.FIELD_GEOM_ + zoom, newGeometry.toBlob());
                geometry = newGeometry;
            }
        }
    }


    public Style getDefaultStyleNoExcept() {
        try {
            var renderer = getRenderer();
            return renderer instanceof SimpleFeatureRenderer ? ((SimpleFeatureRenderer)renderer).getStyle() : null;
        }catch (Exception ex){
            Log.e("style fail", ex.getMessage());
            return null;
        }
    }

    public Style getDefaultStyle()
            throws Exception
    {
        switch (mGeometryType) {

            case GTPoint:
            case GTMultiPoint:
                return new SimpleMarkerStyle(
                        Color.RED, Color.BLACK, 6, SimpleMarkerStyle.MarkerStyleCircle);

            case GTLineString:
            case GTMultiLineString:
                return new SimpleLineStyle(Color.GREEN, Color.BLUE, SimpleLineStyle.LineStyleSolid);

            case GTPolygon:
            case GTMultiPolygon:
            case GT_RASTER_WA:
                return new SimplePolygonStyle(Color.MAGENTA, Color.MAGENTA);

            default:
                throw new Exception("Unknown geometry type: " + mGeometryType);
        }

    }


    protected void setDefaultRenderer()
    {
        if (null != mRenderer) {
            return;
        }
        try {
            mRenderer = new SimpleFeatureRenderer(this, getDefaultStyle());
        } catch (Exception e) {
            Log.d(TAG, e.getLocalizedMessage());
            mRenderer = null;
        }
    }


    public void setRenderer(JSONObject jsonObject)
            throws JSONException
    {
        NgwLayerConfigAdapter.adaptRenderer(jsonObject);
        String renderName = "";
        if (jsonObject.has(JSON_NAME_KEY)) {
            renderName = jsonObject.getString(JSON_NAME_KEY);
        }
        switch (renderName) {
            case "RuleFeatureRenderer":
                mRenderer = new RuleFeatureRenderer(this);
                break;
            default:
            case "SimpleFeatureRenderer":
                mRenderer = new SimpleFeatureRenderer(this);
                break;
        }

        IJSONStore jsonStore = (IJSONStore) mRenderer;
        jsonStore.fromJSON(jsonObject);

        if (mRenderer instanceof RuleFeatureRenderer) {
            IStyleRule rule = null;
            if (jsonObject.has(JSON_STYLE_RULE_KEY)) {
                JSONObject ruleJson = jsonObject.getJSONObject(JSON_STYLE_RULE_KEY);
                FieldStyleRule fieldRule = new FieldStyleRule(this);
                fieldRule.fromJSON(ruleJson);
                rule = fieldRule;
            }
            if (rule == null) {
                rule = getStyleRule();
            }
            if (rule != null) {
                ((RuleFeatureRenderer) mRenderer).setStyleRule(rule);
            }
        }
        VectorLayerRenderCache.invalidateOnStyleChange(this);
    }


    protected IStyleRule getStyleRule()
    {
        try {
            JSONObject jsonObject = new JSONObject(FileUtil.readFromFile(getFileName()));
            jsonObject = jsonObject.getJSONObject(JSON_RENDERERPROPS_KEY);
            jsonObject = jsonObject.getJSONObject(JSON_STYLE_RULE_KEY);
            FieldStyleRule rule = new FieldStyleRule(this);
            rule.fromJSON(jsonObject);
            return rule;
        } catch (JSONException | IOException e) {
            e.printStackTrace();
        }

        return null;
    }


    protected void reportError(String error)
    {
        Log.w(TAG, error);
    }


    @Override
    public JSONObject toJSON()
            throws JSONException
    {
        JSONObject rootConfig = super.toJSON();
        rootConfig.put(JSON_GEOMETRY_TYPE_KEY, mGeometryType);
        rootConfig.put(JSON_EDITABLE_KEY, mIsEditable);
        rootConfig.put(JSON_COLLECTOR_EDITABLE_KEY, mCollectorEditable);
        rootConfig.put(JSON_FEATURE_LABEL_FIELD_KEY, getFeatureLabelField());

        if (null != mFields) {
            JSONArray fields = new JSONArray();
            for (Field field : mFields.values()) {
                JSONObject fieldJsonObject = field.toJSON();
                fields.put(fieldJsonObject);
            }
            rootConfig.put(JSON_FIELDS_KEY, fields);
        }

        if (null != mRenderer && mRenderer instanceof IJSONStore) {
            IJSONStore jsonStore = (IJSONStore) mRenderer;
            rootConfig.put(Constants.JSON_RENDERERPROPS_KEY, jsonStore.toJSON());
        }

        if (mExtents.isInit()) {
            rootConfig.put(Constants.JSON_BBOX_MAXX_KEY, mExtents.getMaxX());
            rootConfig.put(Constants.JSON_BBOX_MINX_KEY, mExtents.getMinX());
            rootConfig.put(Constants.JSON_BBOX_MAXY_KEY, mExtents.getMaxY());
            rootConfig.put(Constants.JSON_BBOX_MINY_KEY, mExtents.getMinY());
        }

        if (!mIsCacheRebuilding && mCacheLoaded) {
//            Log.e("CCACHH","mCache.save");

            mCache.save(new File(mPath, RTREE));
//            if (DEBUG_MODE)
//                Log.d(Constants.TAG, "mCache: saving toJSON");
        }

        return rootConfig;
    }


    @Override
    public void fromJSON(JSONObject jsonObject)
            throws JSONException, SQLiteException
    {
        NgwLayerConfigAdapter.adaptLayerConfig(jsonObject);
        super.fromJSON(jsonObject);
        mGeometryType = jsonObject.getInt(JSON_GEOMETRY_TYPE_KEY);
        mIsEditable = jsonObject.optBoolean(JSON_EDITABLE_KEY, true);
        mCollectorEditable = jsonObject.optBoolean(JSON_COLLECTOR_EDITABLE_KEY, true);

        if (jsonObject.has(JSON_FIELDS_KEY)) {
            mFields = new LinkedHashMap<>();
            JSONArray fields = jsonObject.getJSONArray(JSON_FIELDS_KEY);
            for (int i = 0; i < fields.length(); i++) {
                Field field = new Field();
                field.fromJSON(fields.getJSONObject(i));
                mFields.put(field.getName(), field);
            }
        }

        if (jsonObject.has(JSON_FEATURE_LABEL_FIELD_KEY)) {
            String fieldName = FeatureLabelUtil.normalizeFieldName(
                    jsonObject.optString(JSON_FEATURE_LABEL_FIELD_KEY, FIELD_ID),
                    getFields());
            getPreferences().edit()
                    .putString(SettingsConstants.KEY_PREF_LAYER_LABEL, fieldName)
                    .apply();
        } else if (getPreferences().contains(SettingsConstants.KEY_PREF_LAYER_LABEL)) {
            // Migrate the old preference after the complete (possibly NGW-subclass) load returns.
            mDeferredConfigSaveAfterLoad = true;
        }

        if (jsonObject.has(Constants.JSON_BBOX_MAXX_KEY)) {
            mExtents.setMaxX(jsonObject.getDouble(Constants.JSON_BBOX_MAXX_KEY));
        }
        if (jsonObject.has(Constants.JSON_BBOX_MAXY_KEY)) {
            mExtents.setMaxY(jsonObject.getDouble(Constants.JSON_BBOX_MAXY_KEY));
        }
        if (jsonObject.has(Constants.JSON_BBOX_MINX_KEY)) {
            mExtents.setMinX(jsonObject.getDouble(Constants.JSON_BBOX_MINX_KEY));
        }
        if (jsonObject.has(Constants.JSON_BBOX_MINY_KEY)) {
            mExtents.setMinY(jsonObject.getDouble(Constants.JSON_BBOX_MINY_KEY));
        }

        // fromJSON() is also called by NGWVectorLayer before the subclass restores account,
        // remote id, sync flags and ownership metadata. A cache mismatch may rebuild the R-tree,
        // but it must not save the partially initialized layer config at this point.
        reloadCache(false);

        if (jsonObject.has(Constants.JSON_RENDERERPROPS_KEY)) {
            try {
                setRenderer(jsonObject.getJSONObject(Constants.JSON_RENDERERPROPS_KEY));
            } catch (Throwable rendererEx) {
                // A malformed / foreign / partially-unsupported renderer or style must not fail the
                // whole layer load (which would silently drop the layer from the map). Fall back to the
                // default renderer so old or unexpected configs stay visible, and log which layer failed.
                HyperLog.w(Constants.TAG, "VectorLayer.fromJSON: renderer parse failed for layer=\""
                        + getName() + "\" - using default renderer", rendererEx);
                mRenderer = null;
                setDefaultRenderer();
            }
        } else {
            setDefaultRenderer();
        }
    }

    @Override
    public boolean load()
    {
        mDeferredConfigSaveAfterLoad = false;
        boolean loaded = super.load();
        if (loaded && mDeferredConfigSaveAfterLoad) {
            mDeferredConfigSaveAfterLoad = false;
            if (!save()) {
                HyperLog.w(Constants.TAG, "VectorLayer: failed to persist complete config after"
                        + " spatial cache rebuild layer=\"" + getName() + "\"");
            }
        }
        return loaded;
    }


    protected synchronized void reloadCache()
            throws SQLiteException
    {
        reloadCache(true);
    }


    private synchronized void reloadCache(boolean persistLayerConfigAfterRebuild)
            throws SQLiteException
    {
        //load vector cache
        mCacheLoaded = false;

        try (MapRuntimeDiagnostics.StartupStep ignored =
                     MapRuntimeDiagnostics.startupStep(MapRuntimeDiagnostics.StartupPhase.SPATIAL_INDEX_READ)) {
            mCache.load(new File(mPath, RTREE));
        }

        int dbRows = getSqliteTableRowCount();
        int cacheRows = mCache.size();
        if (dbRows >= 0 && cacheRows != dbRows) {
            HyperLog.w(Constants.TAG, "VectorLayer: " + getName()
                    + " spatial cache count mismatch cache=" + cacheRows
                    + " db=" + dbRows + " - rebuilding");
            try (MapRuntimeDiagnostics.StartupStep ignored =
                         MapRuntimeDiagnostics.startupStep(MapRuntimeDiagnostics.StartupPhase.SPATIAL_INDEX_REBUILD)) {
                rebuildCache(null, persistLayerConfigAfterRebuild);
            }
            return;
        }

        mCacheLoaded = true;
    }


    @Override
    public boolean delete(boolean keepTrack)
            throws SQLiteException
    {
        if (isReservedForWalk()) return false;
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        // Files cannot be rolled back with an outer caller's transaction.
        if (db.inTransaction()) throw new SQLiteException("Layer deletion requires its own transaction");
        com.nextgis.maplib.util.LayerDatabaseTransaction.run(db, () -> {
            dropLayerTables(db);
            com.nextgis.maplib.util.FeatureSaveJournal.deleteLayerEntries(db, mPath.getName());
            return null;
        });
        return super.delete(keepTrack);
    }

    protected void dropLayerTables(SQLiteDatabase db) {
        db.execSQL("DROP TABLE IF EXISTS " + mPath.getName());
    }


    @Override
    public boolean isValid()
    {
        return mExtents.isInit();
    }


    /**
     * In a selection are allowed bbox question:
     * <pre>{@code
     * selection = "_id = 3 AND bbox=[123, 233, 3432, 23444] OR _id = 5";}</pre>
     * Are allowed:
     * <pre>{@code
     * "bbox=[-1,-2.3,34.2,56]" or "bbox =  [  -1 , -2.3, 34.2 ,56 ]"
     * in bbox --  "bbox=[..]", "bbox==[..]"
     * out bbox -- "bbox!=[..]", "bbox<>[..]"}</pre>
     */
    public Cursor query(
            String[] projection,
            String selection,
            String[] selectionArgs,
            String sortOrder,
            String limit)
    {
        MapContentProviderHelper map = DatabaseContext.getMapForLayer(this);
        if (null == map) {
            Log.d(TAG, "The map should extends MapContentProviderHelper or inherited");
            throw new IllegalArgumentException(
                    "The map should extends MapContentProviderHelper or inherited");
        }

        SQLiteDatabase db = map.getDatabase(true);

        // work for bbox selection
        if (null != selection) {
            String bboxRegex = "(bbox\\s*((=)|(==)|(!=)|(<>))\\s*\\[" +
                    "\\s*\\-?\\d+(\\.\\d+)?\\s*," +
                    "\\s*\\-?\\d+(\\.\\d+)?\\s*," +
                    "\\s*\\-?\\d+(\\.\\d+)?\\s*," +
                    "\\s*\\-?\\d+(\\.\\d+)?\\s*\\])";

            Matcher selMatcher = Pattern.compile(bboxRegex).matcher(selection);

            if (selMatcher.find()) {

                String bboxStr = selMatcher.group();
                Matcher bboxMatcher = Pattern.compile("\\-?\\d+(\\.\\d+)?").matcher(bboxStr);

                Double minX = bboxMatcher.find() ? Double.parseDouble(bboxMatcher.group()) : null;
                Double minY = bboxMatcher.find() ? Double.parseDouble(bboxMatcher.group()) : null;
                Double maxX = bboxMatcher.find() ? Double.parseDouble(bboxMatcher.group()) : null;
                Double maxY = bboxMatcher.find() ? Double.parseDouble(bboxMatcher.group()) : null;

                GeoEnvelope envelope = new GeoEnvelope();

                if (minX != null && minY != null) {
                    envelope.setMin(minX, minY);
                }

                if (maxX != null && maxY != null) {
                    envelope.setMax(maxX, maxY);
                }

                if (!envelope.isInit()) {
                    throw new SQLiteException("bbox has bad format, " + bboxStr);
                }

                Matcher eqMatcher = Pattern.compile("((=)|(==)|(!=)|(<>))").matcher(bboxStr);
                boolean isNotIn = false;
                if (eqMatcher.find() && eqMatcher.group().matches("((!=)|(<>))")) {
                    isNotIn = true;
                }

                List<Long> ids = query(envelope);
                StringBuilder sb = new StringBuilder(1024);

                for (Long fid : ids) {
                    if (sb.length() == 0) {
                        sb.append(FIELD_ID);
                        if (isNotIn) {
                            sb.append(" NOT IN (");
                        } else {
                            sb.append(" IN (");
                        }
                    } else {
                        sb.append(",");
                    }
                    sb.append(fid);
                }

                if (sb.length() > 0) {
                    sb.append(")");
                    selection = selMatcher.replaceAll(sb.toString());
                } else {
                    selection = selMatcher.replaceAll(FIELD_ID + " == -98765"); // always is false
                }
            }
        }


        try {
            return db.query(mPath.getName(), projection, selection, selectionArgs, null, null,
                    sortOrder, limit);
        } catch (SQLiteException e) {
            Log.d(TAG, e.getLocalizedMessage());
            return null;
        }
    }


    final public Cursor query(
            Uri uri,
            String[] projection,
            String selection,
            String[] selectionArgs,
            String sortOrder,
            String limit)
    {
        int uriType = mUriMatcher.match(uri);
        return queryInternal(uri, uriType, projection, selection, selectionArgs, sortOrder, limit);
    }


    protected Cursor queryInternal(
            Uri uri,
            int uriType,
            String[] projection,
            String selection,
            String[] selectionArgs,
            String sortOrder,
            String limit)
    {
        Cursor cursor;
        MatrixCursor matrixCursor;
        String featureId;
        String attachId;
        List<String> pathSegments;

        switch (uriType) {

            case TYPE_TABLE:
                if (TextUtils.isEmpty(sortOrder)) {
                    sortOrder = FIELD_ID + " ASC";
                }
                cursor = query(projection, selection, selectionArgs, sortOrder, limit);
                if (null != cursor) {
                    cursor.setNotificationUri(getContext().getContentResolver(), getContentUri());
                }
                return cursor;

            case TYPE_FEATURE:
                featureId = uri.getLastPathSegment();

                String changeSel = FIELD_ID + " = " + featureId;

                if (TextUtils.isEmpty(selection)) {
                    selection = changeSel;
                } else {
                    selection += " AND " + changeSel;
                }

                cursor = query(projection, selection, selectionArgs, sortOrder, limit);
                if (null != cursor) {
                    cursor.setNotificationUri(getContext().getContentResolver(), getContentUri());
                }
                return cursor;

            case TYPE_ATTACH:
                pathSegments = uri.getPathSegments();
                featureId = pathSegments.get(pathSegments.size() - 2);

                if (projection == null) {
                    projection = new String[] {
                            ATTACH_DISPLAY_NAME, ATTACH_SIZE, ATTACH_ID, ATTACH_MIME_TYPE};
                }

                matrixCursor = new MatrixCursor(projection);
                Map<String, AttachItem> attach = getAttachMap(featureId);

                if (null != attach) {
                    //the attach store in id folder in layer folder
                    File attachFolder = new File(mPath, featureId);
                    ArrayList<Object[]> rowArray = new ArrayList<>(attach.size());

                    for (AttachItem item : attach.values()) {
                        File attachFile = new File(attachFolder, item.getAttachId());
                        Object[] row = new Object[projection.length];

                        for (int i = 0; i < projection.length; i++) {

                            if (projection[i].compareToIgnoreCase(ATTACH_DISPLAY_NAME) == 0) {
                                row[i] = item.getDisplayName();
                            } else if (projection[i].compareToIgnoreCase(ATTACH_SIZE) == 0) {
                                row[i] = attachFile.length();
                            } else if (projection[i].compareToIgnoreCase(ATTACH_DATA) == 0) {
                                row[i] = attachFile.getPath();
                            } else if (projection[i].compareToIgnoreCase(ATTACH_MIME_TYPE) == 0) {
                                row[i] = item.getMimetype();
                            } else if (projection[i].compareToIgnoreCase(ATTACH_DATE_ADDED) == 0) {
                                row[i] = attachFile.lastModified();
                            } else if (projection[i].compareToIgnoreCase(ATTACH_ID) == 0) {
                                row[i] = item.getAttachId();
                            } else if (projection[i].compareToIgnoreCase(ATTACH_DESCRIPTION) == 0) {
                                row[i] = item.getDescription();
                            }
                        }

                        rowArray.add(row);
                    }

                    // sorting rowArray
                    if (!TextUtils.isEmpty(sortOrder)) {
                        int sortIndex = -1;

                        for (int i = 0; i < projection.length; i++) {
                            if (projection[i].compareToIgnoreCase(sortOrder) == 0) {
                                sortIndex = i;
                                break;
                            }
                        }

                        if (-1 < sortIndex) {
                            int columnType = COLUMN_TYPE_UNKNOWN;

                            if (projection[sortIndex].compareToIgnoreCase(ATTACH_DISPLAY_NAME) == 0
                                    ||
                                    projection[sortIndex].compareToIgnoreCase(ATTACH_DATA) == 0 ||
                                    projection[sortIndex].compareToIgnoreCase(ATTACH_MIME_TYPE) == 0
                                    ||
                                    projection[sortIndex].compareToIgnoreCase(ATTACH_ID) == 0 ||
                                    projection[sortIndex].compareToIgnoreCase(ATTACH_DESCRIPTION)
                                            == 0) {

                                columnType = COLUMN_TYPE_STRING;

                            } else if (projection[sortIndex].compareToIgnoreCase(ATTACH_SIZE) == 0
                                    || projection[sortIndex].compareToIgnoreCase(ATTACH_DATE_ADDED)
                                    == 0) {

                                columnType = COLUMN_TYPE_LONG;
                            }

                            final int columnTypeF = columnType;
                            final int sortIndexF = sortIndex;

                            Collections.sort(rowArray, new Comparator<Object[]>()
                            {
                                @Override
                                public int compare(
                                        Object[] lhs,
                                        Object[] rhs)
                                {
                                    switch (columnTypeF) {
                                        case COLUMN_TYPE_STRING:
                                            return ((String) lhs[sortIndexF]).compareTo(
                                                    (String) rhs[sortIndexF]);

                                        case COLUMN_TYPE_LONG:
                                            return ((Long) lhs[sortIndexF]).compareTo(
                                                    (Long) rhs[sortIndexF]);

                                        case COLUMN_TYPE_UNKNOWN:
                                        default:
                                            return 0;
                                    }
                                }
                            });
                        }
                    }

                    for (Object[] row : rowArray) {
                        matrixCursor.addRow(row);
                    }

                    rowArray.clear();
                }

                return matrixCursor;

            case TYPE_ATTACH_ID:
                pathSegments = uri.getPathSegments();
                featureId = pathSegments.get(pathSegments.size() - 3);
                attachId = uri.getLastPathSegment();
                if (projection == null) {
                    projection = new String[] {
                            ATTACH_DISPLAY_NAME, ATTACH_SIZE, ATTACH_ID, ATTACH_MIME_TYPE};
                }
                matrixCursor = new MatrixCursor(projection);
                //get attach path
                AttachItem item = getAttach(featureId, attachId);
                if (null != item) {
                    File attachFile = new File(mPath, featureId + File.separator +
                            item.getAttachId()); //the attaches store in id folder in layer folder
                    Object[] row = new Object[projection.length];
                    for (int i = 0; i < projection.length; i++) {
                        if (projection[i].compareToIgnoreCase(ATTACH_DISPLAY_NAME) == 0) {
                            row[i] = item.getDisplayName();
                        } else if (projection[i].compareToIgnoreCase(ATTACH_SIZE) == 0) {
                            row[i] = attachFile.length();
                        } else if (projection[i].compareToIgnoreCase(ATTACH_DATA) == 0) {
                            row[i] = attachFile.getPath();
                        } else if (projection[i].compareToIgnoreCase(ATTACH_MIME_TYPE) == 0) {
                            row[i] = item.getMimetype();
                        } else if (projection[i].compareToIgnoreCase(ATTACH_DATE_ADDED) == 0) {
                            row[i] = attachFile.lastModified();
                        } else if (projection[i].compareToIgnoreCase(ATTACH_ID) == 0) {
                            row[i] = item.getAttachId();
                        } else if (projection[i].compareToIgnoreCase(ATTACH_DESCRIPTION) == 0) {
                            row[i] = item.getDescription();
                        }
                    }
                    matrixCursor.addRow(row);
                }
                return matrixCursor;

            default:
                throw new IllegalArgumentException("Wrong URI: " + uri);
        }
    }


    public String getType(Uri uri)
    {
        int uriType = mUriMatcher.match(uri);
        switch (uriType) {
            case TYPE_TABLE:
                return CONTENT_TYPE;
            case TYPE_FEATURE:
                return CONTENT_ITEM_TYPE;
            case TYPE_ATTACH:
                return CONTENT_ATTACH_TYPE;
            case TYPE_ATTACH_ID:
                List<String> pathSegments = uri.getPathSegments();
                String featureId = pathSegments.get(pathSegments.size() - 3);
                String attachId = uri.getLastPathSegment();
                AttachItem item = getAttach(featureId, attachId);
                if (null != item) {
                    return item.getMimetype();
                }
        }
        return null;
    }


    public String[] getStreamTypes(
            Uri uri,
            String mimeTypeFilter)
    {
        int uriType = mUriMatcher.match(uri);
        switch (uriType) {
            case TYPE_ATTACH_ID:
                List<String> pathSegments = uri.getPathSegments();
                String featureId = pathSegments.get(pathSegments.size() - 3);
                String attachId = uri.getLastPathSegment();
                AttachItem item = getAttach(featureId, attachId);
                if (null != item) {
                    return new String[] {item.getMimetype()};
                }
        }
        return null;
    }


    /**
     * Insert new values and add information to changes table for sync purposes
     *
     * @param contentValues
     *         Values to add
     *
     * @return New row identifiactor or -1
     */
    public long insertAddChanges(ContentValues contentValues)
    {
        return com.nextgis.maplib.util.LayerDatabaseTransaction.run(
                DatabaseContext.getDatabaseForLayer(this, false), () -> {
                    long rowId = insert(contentValues);
                    if (rowId != NOT_FOUND) addChange(rowId, CHANGE_OPERATION_NEW);
                    return rowId;
                });
    }


    protected void updateUniqId(long id)
    {
        if (mUniqId <= id) {
            mUniqId = id + 1;
        }
    }


    protected long insert(ContentValues contentValues)
    {
        if (!contentValues.containsKey(Constants.FIELD_GEOM)) {
            logFeatureInsertFailure("missing geom", contentValues, null);
            return NOT_FOUND;
        }

        return insertInternal(contentValues);
    }


    protected long insertInternal(ContentValues contentValues)
    {
        return insertInternal(
                contentValues, DatabaseContext.getDatabaseForLayer(this, false));
    }


    protected long insertInternal(ContentValues contentValues, SQLiteDatabase db)
    {
        if (contentValues.containsKey(Constants.FIELD_GEOM)) {
            try {
                prepareGeometry(contentValues);
            } catch (IOException | ClassNotFoundException e) {
                logFeatureInsertFailure("prepareGeometry failed", contentValues, e);
                return Constants.NOT_FOUND;
            }
        }

        //long rowId = db.insert(mPath.getName(), null, contentValues);
        long rowId;
        try {
            rowId = insertViaSql(db, contentValues, mPath.getName());
            if (com.nextgis.maplib.util.FieldTrace.active()) com.nextgis.maplib.util.FieldTrace.event("sample.db_insert","layer",getId(),"columns",contentValues.size(),"inserted",rowId!=-1);
        } catch (RuntimeException e) {
            logFeatureInsertFailure("SQL insert failed", contentValues, e);
            return Constants.NOT_FOUND;
        }
        dataCommitted(db);

        if (rowId == Constants.NOT_FOUND) {
            logFeatureInsertFailure("SQL insert returned NOT_FOUND", contentValues, null);
            return Constants.NOT_FOUND;
        }

        if (rowId != Constants.NOT_FOUND && !mBulkImportMode) {
            Intent notify = new Intent(Constants.NOTIFY_INSERT);
            notify.putExtra(FIELD_ID, rowId);
            notify.putExtra(Constants.NOTIFY_LAYER_NAME, mPath.getName()); // if we need mAuthority?
            notify.setPackage(getContext().getPackageName());
            com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(db,
                    () -> sendWorkspaceNotification(notify));
        }

        updateUniqId(rowId);

        return rowId;
    }

    public long insertViaSql(SQLiteDatabase db, ContentValues contentValues, String table){
        StringBuilder cols = new StringBuilder();
        StringBuilder vals = new StringBuilder();
        List<Object> args = new ArrayList<>();

        for (Map.Entry<String, Object> e : contentValues.valueSet()) {
            if (cols.length() > 0) {
                cols.append(", ");
                vals.append(", ");
            }
            cols.append("\"").append(e.getKey().replace("\"", "\"\"")).append("\"");
            vals.append("?");
            args.add(e.getValue());
        }

        String sql = "INSERT INTO "  + escapeIdentifier (table) +
                " (" + cols + ") VALUES (" + vals + ")";

        Log.d("SSQL", sql);
        Log.d("SSQL", "args " + summarizeBindArgs(args));

        try (android.database.sqlite.SQLiteStatement statement = db.compileStatement(sql)) {
            for (int i = 0; i < args.size(); i++) {
                Object arg = args.get(i);
                int index = i + 1;
                if (arg == null) statement.bindNull(index);
                else if (arg instanceof byte[]) statement.bindBlob(index, (byte[]) arg);
                else if (arg instanceof Float || arg instanceof Double)
                    statement.bindDouble(index, ((Number) arg).doubleValue());
                else if (arg instanceof Number) statement.bindLong(index, ((Number) arg).longValue());
                else if (arg instanceof Boolean) statement.bindLong(index, (Boolean) arg ? 1 : 0);
                else statement.bindString(index, arg.toString());
            }
            return statement.executeInsert();
        }
    }

    private void logFeatureInsertFailure(String reason, ContentValues contentValues, Exception error) {
        String message = "FeatureInsert " + reason
                + " layer=\"" + getName() + "\" path=" + getPath().getName()
                + " id=" + getId()
                + " geomType=" + getGeometryType()
                + " values=" + summarizeContentValues(contentValues);
        if (error == null) {
            Log.w(Constants.TAG, message);
            HyperLog.w(Constants.TAG, message);
        } else {
            Log.e(Constants.TAG, message, error);
            HyperLog.w(Constants.TAG, message + " error=" + error.getClass().getSimpleName()
                    + ": " + error.getMessage(), error);
        }
    }

    private static String summarizeContentValues(ContentValues values) {
        if (values == null) {
            return "<null>";
        }
        StringBuilder sb = new StringBuilder("{size=").append(values.size()).append(", keys=[");
        boolean first = true;
        for (Map.Entry<String, Object> entry : values.valueSet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            Object value = entry.getValue();
            sb.append(entry.getKey()).append(":");
            if (value instanceof byte[]) {
                sb.append("byte[").append(((byte[]) value).length).append("]");
            } else {
                sb.append(value == null ? "null" : value.getClass().getSimpleName());
            }
        }
        return sb.append("]}").toString();
    }

    private static String summarizeBindArgs(List<Object> args) {
        if (args == null) {
            return "<null>";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            Object arg = args.get(i);
            if (arg instanceof byte[]) {
                sb.append("byte[").append(((byte[]) arg).length).append("]");
            } else {
                sb.append(arg == null ? "null" : arg.getClass().getSimpleName());
            }
        }
        return sb.append("]").toString();
    }

    public static int updateViaSql(SQLiteDatabase db,
                                 String table,
                                 ContentValues values,
                                 String whereClause,
                                 String[] whereArgs) {

        if (values == null || values.size() == 0) {
            return 0;
        }

        StringBuilder sql = new StringBuilder();
        List<Object> bindArgs = new ArrayList<>();

        sql.append("UPDATE ").append(escapeIdentifier(table)).append(" SET ");

        boolean first = true;

        for (Map.Entry<String, Object> e : values.valueSet()) {
            if (!first) {
                sql.append(", ");
            }
            first = false;
            sql.append(escapeIdentifier(e.getKey())).append(" = ?");
            bindArgs.add(e.getValue());
        }

        if (whereClause != null && !whereClause.trim().isEmpty()) {
            sql.append(" WHERE ").append(whereClause);

            if (whereArgs != null) {
                Collections.addAll(bindArgs, whereArgs);
            }
        }

        try (SQLiteStatement stmt = db.compileStatement(sql.toString())) {

        // bind args
        for (int i = 0; i < bindArgs.size(); i++) {
            Object arg = bindArgs.get(i);
            int index = i + 1;

            if (arg == null) {
                stmt.bindNull(index);
            } else if (arg instanceof byte[]) {
                stmt.bindBlob(index, (byte[]) arg);
            } else if (arg instanceof Float || arg instanceof Double) {
                stmt.bindDouble(index, ((Number) arg).doubleValue());
            } else if (arg instanceof Boolean) {
                stmt.bindLong(index, (Boolean) arg ? 1 : 0);
            } else if (arg instanceof Number) {
                stmt.bindLong(index, ((Number) arg).longValue());
            } else {
                stmt.bindString(index, arg.toString());
            }
        }

        return stmt.executeUpdateDelete();
        }
    }


    protected long insertAttach(
            String featureId,
            ContentValues contentValues) {
        if (contentValues.containsKey(ATTACH_DISPLAY_NAME) && contentValues.containsKey(
                ATTACH_MIME_TYPE)) {
            //get attach path
            File attachFolder = new File(mPath, featureId);
            //we start files from MIN_LOCAL_FEATURE_ID to not overlap with NGW files id's
            long maxId = MIN_LOCAL_FEATURE_ID;
            if (attachFolder.isDirectory()) {
                for (File attachFile : attachFolder.listFiles()) {
                    if (attachFile.getName().equals(META)) {
                        continue;
                    }
                    long val;
                    try { val = Long.parseLong(attachFile.getName()); }
                    catch (NumberFormatException ignored) { continue; } // AtomicFile sidecars.
                    if (val >= maxId) {
                        maxId = val + 1;
                    }
                }
            } else {
                try {
                    FileUtil.createDir(attachFolder);
                } catch (RuntimeException e) {
                    e.printStackTrace();
                }
            }

            File attachFile = new File(attachFolder, "" + maxId);
            try {
                if (attachFile.createNewFile()) {
                    //create new record in attaches - description, mime_type, ext
                    String displayName = contentValues.getAsString(ATTACH_DISPLAY_NAME);
                    String mimeType = contentValues.getAsString(ATTACH_MIME_TYPE);
                    String description = "";

                    if (contentValues.containsKey(ATTACH_DESCRIPTION)) {
                        description = contentValues.getAsString(ATTACH_DESCRIPTION);
                    }

                    AttachItem item = new AttachItem("" + maxId, displayName, mimeType, description);

                    if (contentValues.containsKey(ATTACH_SIZE)) {
                        int size = contentValues.getAsInteger(ATTACH_SIZE);
                        item.setSize(size);
                    }

                    addAttach(featureId, item);
                    return maxId;
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        return NOT_FOUND;
    }


    private void notifyCommitted(Uri uri, boolean syncToNetwork) {
        if (DatabaseContext.getMapForLayer(this) != MapBase.getActiveInstance()) return;
        com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(
                DatabaseContext.getDatabaseForLayer(this, false),
                () -> getContext().getContentResolver().notifyChange(uri, null, syncToNetwork));
    }

    public Uri insert(Uri uri, ContentValues contentValues) {
        int type = mUriMatcher.match(uri);
        boolean syncAttachment = this instanceof NGWVectorLayer && (type == TYPE_ATTACH || type == TYPE_ATTACH_ID);
        if (type != TYPE_TABLE && !syncAttachment && uri.getQueryParameter(
                com.nextgis.maplib.util.FeatureSaveJournal.URI_PARAMETER) == null)
            return insertInTransaction(uri, contentValues);
        return com.nextgis.maplib.util.LayerDatabaseTransaction.run(
                DatabaseContext.getDatabaseForLayer(this, false),
                () -> insertInTransaction(uri, contentValues));
    }

    public Uri insertInTransaction(
            Uri uri,
            ContentValues contentValues)
    {
        // http://stackoverflow.com/a/24055457
        String tempParam = uri.getQueryParameter(URI_PARAMETER_TEMP);
        String notSyncParam = uri.getQueryParameter(URI_PARAMETER_NOT_SYNC);
        String attachFromWeb = uri.getQueryParameter(URI_PARAMETER_ATTACH_NOFILE);

        Boolean tempFlag = null == tempParam ? null : Boolean.parseBoolean(tempParam);
        Boolean notSyncFlag = null == notSyncParam ? null : Boolean.parseBoolean(notSyncParam);
        Boolean attachFromWebB = null != attachFromWeb && Boolean.parseBoolean(attachFromWeb);

        boolean hasNotFlags =
                (null == tempFlag || !tempFlag) && (null == notSyncFlag || !notSyncFlag);

        int uriType = mUriMatcher.match(uri);

        switch (uriType) {

            case TYPE_TABLE:
                SQLiteDatabase saveDb = DatabaseContext.getDatabaseForLayer(this, false);
                String saveOperation = uri.getQueryParameter(
                        com.nextgis.maplib.util.FeatureSaveJournal.URI_PARAMETER);
                long alreadySaved = com.nextgis.maplib.util.FeatureSaveJournal.find(
                        saveDb, mPath.getName(), saveOperation);
                if (alreadySaved != NOT_FOUND) {
                    try (Cursor saved = saveDb.query(mPath.getName(), new String[]{FIELD_ID},
                            FIELD_ID + "=?", new String[]{Long.toString(alreadySaved)},
                            null, null, null)) {
                        if (!saved.moveToFirst()) throw new android.database.sqlite.SQLiteException(
                                "Previously saved feature is missing");
                    }
                    return ContentUris.withAppendedId(getContentUri(), alreadySaved);
                }
                long rowID = hasNotFlags ? insert(contentValues) : insertInternal(contentValues);

                if (rowID != Constants.NOT_FOUND) {
                    com.nextgis.maplib.util.FeatureSaveJournal.record(
                            saveDb, mPath.getName(), saveOperation, rowID);
                    Uri resultUri = ContentUris.withAppendedId(getContentUri(), rowID);
                    String fragment = uri.getFragment();
                    boolean bFromNetwork = null != fragment && fragment.equals(NO_SYNC);
                    if (bFromNetwork) {
                        notifyCommitted(resultUri, false);

                    } else {
                        if (null != tempFlag) {
                            setFeatureTempFlag(rowID, tempFlag);
                        }

                        if (null != notSyncFlag) {
                            setFeatureNotSyncFlag(rowID, notSyncFlag);
                        }

                        if (hasNotFlags) {
                            addChange(rowID, CHANGE_OPERATION_NEW);
                        }

                        notifyCommitted(resultUri, false);
                    }
                    return resultUri;
                }
                return null;

            case TYPE_ATTACH:
                if (attachFromWebB){
                    List<String> pathSegments = uri.getPathSegments();
                    String featureId = pathSegments.get(pathSegments.size() - 2);
                    long featureIdL = Long.parseLong(featureId);

                    String displayName = contentValues.getAsString(ATTACH_DISPLAY_NAME);
                    String mimeType = contentValues.getAsString(ATTACH_MIME_TYPE);
                    String description = contentValues.getAsString(ATTACH_DESCRIPTION);
                    String mAttachId = contentValues.getAsString(ATTACH_ID);
                    long attachIdL = Long.parseLong(mAttachId);

                    NGWVectorLayer layer = (NGWVectorLayer) MapDrawable.getInstance().getLayerByPathName(getPath().getName());
                    FeatureAttachments.add(layer.getAttachmentsTableName(), featureIdL, attachIdL,
                            description, displayName,mimeType);
                } else {
                    List<String> pathSegments = uri.getPathSegments();
                    String featureId = pathSegments.get(pathSegments.size() - 2);
                    SQLiteDatabase attachDb = DatabaseContext.getDatabaseForLayer(this, false);
                    String attachOperation = uri.getQueryParameter(
                            com.nextgis.maplib.util.FeatureSaveJournal.URI_PARAMETER);
                    String attachJournalLayer = mPath.getName() + "/" + featureId + "/attach";
                    long savedAttach = com.nextgis.maplib.util.FeatureSaveJournal.find(
                            attachDb, attachJournalLayer, attachOperation);
                    if (savedAttach != NOT_FOUND) return ContentUris.withAppendedId(uri, savedAttach);
                    long attachIdL = insertAttach(featureId, contentValues);
                    if (attachIdL != NOT_FOUND) {
                        com.nextgis.maplib.util.FeatureSaveJournal.record(
                                attachDb, attachJournalLayer, attachOperation, attachIdL);
                        Uri resultUri = ContentUris.withAppendedId(uri, attachIdL);
                        String fragment = uri.getFragment();
                        boolean bFromNetwork = null != fragment && fragment.equals(NO_SYNC);
                        if (bFromNetwork) {
                            notifyCommitted(resultUri, false);
                        } else {
                            long featureIdL = Long.parseLong(featureId);
                            if (null != tempFlag) {
                                setAttachTempFlag(featureIdL, attachIdL, tempFlag);
                            }
                            if (null != notSyncFlag) {
                                setAttachNotSyncFlag(featureIdL, attachIdL, notSyncFlag);
                            }
                            if (hasNotFlags) {
                                addChange(featureIdL, attachIdL, CHANGE_OPERATION_NEW);
                            }
                            notifyCommitted(resultUri, false);
                        }
                        return resultUri;
                    }
                }
                return null;

            case TYPE_FEATURE:
            case TYPE_ATTACH_ID:
            default:
                throw new IllegalArgumentException("Wrong URI: " + uri);
        }
    }


    /**
     * Delete feature and add information to changes table for sync purposes
     *
     * @param id
     *         Feature identificator to delete
     *
     * @return Count of deleted features
     */
    public int deleteAddChanges(long id) {
        return com.nextgis.maplib.util.LayerDatabaseTransaction.run(
                DatabaseContext.getDatabaseForLayer(this, false),
                () -> deleteAddChangesInTransaction(id));
    }

    public int deleteAddChangesInTransaction(long id)
    {
        int result;
        if (id == Constants.NOT_FOUND) {
            result = delete(id, null, null);
        } else {
            result = delete(id, FIELD_ID + " = " + id, null);
        }

        if (result > 0) {
            addChange(id, CHANGE_OPERATION_DELETE);
        }

        return result;
    }


    protected int delete(
            long rowId,
            String selection,
            String[] selectionArgs)
    {
        MapContentProviderHelper map = DatabaseContext.getMapForLayer(this);
        if (null == map) {
            throw new IllegalArgumentException(
                    "The map should extends MapContentProviderHelper or inherited");
        }

        SQLiteDatabase db = map.getDatabase(false);
        int result = db.delete(mPath.getName(), selection, selectionArgs);
        if (result > 0) {
            dataCommitted(db);
            if (rowId != Constants.NOT_FOUND) {
                File attachFolder = new File(mPath, String.valueOf(rowId));
                com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(db,
                        () -> FileUtil.deleteRecursive(attachFolder));
            }

            if (!mBulkImportMode) {
                /* fill from notify if (rowId == Constants.NOT_FOUND) {
                    mCache.clear();
                } else {
                    mCache.removeItem(rowId);
                }*/
                Intent notify;
                if (rowId == Constants.NOT_FOUND) {
                    notify = new Intent(Constants.NOTIFY_DELETE_ALL);
                } else {
                    notify = new Intent(Constants.NOTIFY_DELETE);
                    notify.putExtra(FIELD_ID, rowId);
                }
                notify.putExtra(Constants.NOTIFY_LAYER_NAME, mPath.getName()); // if we need mAuthority?
                notify.setPackage(getContext().getPackageName());
                Intent committedNotify = notify;
                com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(db,
                        () -> sendWorkspaceNotification(committedNotify));
            }
        }
        return result;
    }


    final public int delete(
            Uri uri,
            String selection,
            String[] selectionArgs)
    {
        int uriType = mUriMatcher.match(uri);
        boolean syncAttachment = this instanceof NGWVectorLayer
                && (uriType == TYPE_ATTACH || uriType == TYPE_ATTACH_ID);
        if (uriType != TYPE_TABLE && uriType != TYPE_FEATURE && !syncAttachment)
            return deleteInternal(uri, uriType, selection, selectionArgs);
        return com.nextgis.maplib.util.LayerDatabaseTransaction.run(
                DatabaseContext.getDatabaseForLayer(this, false),
                () -> deleteInternal(uri, uriType, selection, selectionArgs));
    }


    protected int deleteInternal(
            Uri uri,
            int uriType,
            String selection,
            String[] selectionArgs)
    {
        String featureId;
        long featureIdL;
        String attachId;
        List<String> pathSegments;
        int result;

        // http://stackoverflow.com/a/24055457
        String tempParam = uri.getQueryParameter(URI_PARAMETER_TEMP);
        String notSyncParam = uri.getQueryParameter(URI_PARAMETER_NOT_SYNC);

        Boolean tempFlag = null == tempParam ? null : Boolean.parseBoolean(tempParam);
        Boolean notSyncFlag = null == notSyncParam ? null : Boolean.parseBoolean(notSyncParam);
        boolean hasNotFlags = null == tempFlag && null == notSyncFlag;

        switch (uriType) {
            case TYPE_TABLE:
                result = delete(NOT_FOUND, selection, selectionArgs);
                if (result > 0) {
                    String fragment = uri.getFragment();
                    boolean bFromNetwork = null != fragment && fragment.equals(NO_SYNC);
                    if (bFromNetwork) {
                        notifyCommitted(uri, false);
                    } else {
                        if (null != tempFlag) {
                            // setFeatureTempFlag(featureIdL, false); // TODO for table
                        }

                        if (null != notSyncFlag) {
                            // setFeatureNotSyncFlag(featureIdL, false); // TODO for table
                        }

                        if (hasNotFlags) {
                            addChange(NOT_FOUND, CHANGE_OPERATION_DELETE);
                        }
                        notifyCommitted(uri, false);
                    }
                }
                return result;
            case TYPE_FEATURE:
                featureId = uri.getLastPathSegment();
                featureIdL = Long.parseLong(featureId);

                String changeSel = FIELD_ID + " = " + featureId;

                if (TextUtils.isEmpty(selection)) {
                    selection = changeSel;
                } else {
                    selection += " AND " + changeSel;
                }

                result = delete(featureIdL, selection, selectionArgs);

                if (result > 0) {
                    String fragment = uri.getFragment();
                    boolean bFromNetwork = null != fragment && fragment.equals(NO_SYNC);
                    if (bFromNetwork) {
                        notifyCommitted(uri, false);
                    } else {
                        if (null != tempFlag) {
                            setFeatureTempFlag(featureIdL, false);
                        }

                        if (null != notSyncFlag) {
                            setFeatureNotSyncFlag(featureIdL, false);
                        }

                        if (hasNotFlags) {
                            addChange(featureIdL, CHANGE_OPERATION_DELETE);
                        }

                        notifyCommitted(uri, false);
                    }
                }
                return result;
            case TYPE_ATTACH:
                pathSegments = uri.getPathSegments();
                featureId = pathSegments.get(pathSegments.size() - 2);
                result = 0;

                //get attach path
                File attachFolder =
                        new File(mPath, featureId); //the attach store in id folder in layer folder
                if (attachFolder.exists()) {
                    File[] files = attachFolder.listFiles();
                    if (files == null) throw new IllegalStateException("Cannot read attachment folder");
                    if (this instanceof NGWVectorLayer) {
                        // An outbox failure must leave both the photos and their JSON metadata.
                        result = files.length;
                    } else {
                        for (File attachFile : files) {
                            if (attachFile.delete()) result++;
                        }
                    }
                }

                if (result > 0) {

                    if (this instanceof NGWVectorLayer) {
                        String committedFeatureId = featureId;
                        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
                        com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(db,
                                () -> deleteAttaches(committedFeatureId));
                        dataCommitted(db);
                    } else {
                        deleteAttaches(featureId);
                    }

                    String fragment = uri.getFragment();
                    boolean bFromNetwork = null != fragment && fragment.equals(NO_SYNC);
                    if (bFromNetwork) {
                        notifyCommitted(uri, false);
                    } else {
                        featureIdL = Long.parseLong(featureId);
                        if (null != tempFlag) {
                            setAttachesTempFlag(featureIdL, false);
                        }

                        if (null != notSyncFlag) {
                            setAttachesNotSyncFlag(featureIdL, false);
                        }

                        if (hasNotFlags) {
                            addChange(featureIdL, NOT_FOUND, CHANGE_OPERATION_DELETE);
                        }

                        notifyCommitted(uri, true);
                    }
                }
                return result;
            case TYPE_ATTACH_ID:
                pathSegments = uri.getPathSegments();
                featureId = pathSegments.get(pathSegments.size() - 3);
                featureIdL = Long.parseLong(featureId);
                attachId = uri.getLastPathSegment();
                long attachIdL = Long.parseLong(attachId);

                //get attach path
                File attachFile = new File(mPath, featureId + File.separator + attachId);
                if (this instanceof NGWVectorLayer) {
                    String committedFeatureId = featureId;
                    String committedAttachId = attachId;
                    SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
                    com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(db, () -> {
                        if (attachFile.exists() && !attachFile.delete()) {
                            Log.w(Constants.TAG, "Cannot remove committed attachment file");
                            return; // Keep metadata so the retained file is still recoverable.
                        }
                        deleteAttach(committedFeatureId, committedAttachId);
                    });
                    dataCommitted(db);
                } else {
                    if (attachFile.exists() && !attachFile.delete()) return 0;
                    deleteAttach(featureId, attachId);
                }

                String fragment = uri.getFragment();
                boolean bFromNetwork = null != fragment && fragment.equals(NO_SYNC);
                if (bFromNetwork) {
                    notifyCommitted(uri, false);
                } else {

                    if (null != tempFlag) {
                        setAttachTempFlag(featureIdL, attachIdL, false);
                    }

                    if (null != notSyncFlag) {
                        setAttachNotSyncFlag(featureIdL, attachIdL, false);
                    }

                    if (hasNotFlags) {
                        addChange(featureIdL, attachIdL, CHANGE_OPERATION_DELETE);
                    }
                    notifyCommitted(uri, true);
                }
                return 1;
            default:
                throw new IllegalArgumentException("Wrong URI: " + uri);
        }
    }


    /**
     * Change feature and add information to changes table for sync purposes
     *
     * @param values
     *         New values to set
     * @param id
     *         Feature identificator
     *
     * @return Count of changed features
     */
    public int updateAddChanges(ContentValues values, long id) {
        return com.nextgis.maplib.util.LayerDatabaseTransaction.run(
                DatabaseContext.getDatabaseForLayer(this, false),
                () -> updateAddChangesInTransaction(values, id));
    }

    public int updateAddChangesInTransaction(
            ContentValues values,
            long id)
    {
        int result = update(id, values, Constants.FIELD_ID + " = " + id, null);
        if (result > 0) {
            addChange(id, CHANGE_OPERATION_CHANGED);
        }
        return result;
    }


    protected int update(
            long rowId,
            ContentValues values,
            String selection,
            String[] selectionArgs)
    {
        if (null == values || values.size() < 1) {
            return 0;
        }

        MapContentProviderHelper map = DatabaseContext.getMapForLayer(this);
        if (null == map) {
            throw new IllegalArgumentException(
                    "The map should extends MapContentProviderHelper or inherited");
        }

        if (values.containsKey(Constants.FIELD_GEOM)) {
            try {
                // remove current cache item to not intersect with itself
//                mCache.removeItem(rowId);
                prepareGeometry(values);
            } catch (IOException | ClassNotFoundException e) {
                logFeatureInsertFailure("update geometry preparation failed", values, e);
                return 0;
            }
        }

        SQLiteDatabase db = map.getDatabase(false);
        //int result = db.update(mPath.getName(), values, selection, selectionArgs);
        int result = updateViaSql(db, mPath.getName(), values, selection, selectionArgs);
        if (result > 0) {
            dataCommitted(db);
            if (values.containsKey(Constants.FIELD_ID)) {
                com.nextgis.maplib.util.FeatureSaveJournal.changeFeatureId(
                        db, mPath.getName(), rowId, values.getAsLong(Constants.FIELD_ID));
                updateUniqId(values.getAsLong(Constants.FIELD_ID));
            }
            if (!mBulkImportMode) {
                Intent notify;
                if (rowId == Constants.NOT_FOUND) {
                    if (values.containsKey(Constants.FIELD_GEOM)) {
                        notify = new Intent(Constants.NOTIFY_UPDATE_ALL);
                        notify.putExtra(
                                Constants.NOTIFY_LAYER_NAME, mPath.getName()); // if we need mAuthority?
                        notify.setPackage(getContext().getPackageName());
                        Intent committedNotify = notify;
                com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(db,
                        () -> sendWorkspaceNotification(committedNotify));
                    }
                } else if (values.containsKey(Constants.FIELD_GEOM) || values.containsKey(
                        Constants.FIELD_ID)) {
                    notify = new Intent(Constants.NOTIFY_UPDATE);
                    boolean bNotify = false;
                    if (values.containsKey(Constants.FIELD_GEOM)) {
                        notify.putExtra(Constants.FIELD_ID, rowId);
                        bNotify = true;
                    }

                    if (values.containsKey(Constants.FIELD_ID)) {
                        notify.putExtra(Constants.FIELD_OLD_ID, rowId);
                        notify.putExtra(Constants.FIELD_ID, values.getAsLong(Constants.FIELD_ID));
                        bNotify = true;
                    }

                    if (bNotify) {
                        notify.putExtra(Constants.ATTRIBUTES_ONLY, false);
                        notify.putExtra(
                                Constants.NOTIFY_LAYER_NAME, mPath.getName()); // if we need mAuthority?
                        notify.setPackage(getContext().getPackageName());
                        Intent committedNotify = notify;
                com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(db,
                        () -> sendWorkspaceNotification(committedNotify));
                    }

                } else {
                    notify = new Intent(Constants.NOTIFY_UPDATE_FIELDS);
                    notify.putExtra(Constants.FIELD_ID, rowId);
                    notify.putExtra(Constants.ATTRIBUTES_ONLY, true);
                    notify.putExtra(
                            Constants.NOTIFY_LAYER_NAME, mPath.getName()); // if we need mAuthority?
                    notify.setPackage(getContext().getPackageName());
                    Intent committedNotify = notify;
                com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(db,
                        () -> sendWorkspaceNotification(committedNotify));
                }
            }
        }
        return result;
    }


    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        if (com.nextgis.maplib.util.FieldTrace.active()) com.nextgis.maplib.util.FieldTrace.event("db.update","layer",getId(),"geometry",values!=null&&values.containsKey(FIELD_GEOM));
        int type = mUriMatcher.match(uri);
        boolean syncAttachment = this instanceof NGWVectorLayer && (type == TYPE_ATTACH || type == TYPE_ATTACH_ID);
        if (type != TYPE_TABLE && type != TYPE_FEATURE && !syncAttachment)
            return updateInTransaction(uri, values, selection, selectionArgs);
        return com.nextgis.maplib.util.LayerDatabaseTransaction.run(
                DatabaseContext.getDatabaseForLayer(this, false),
                () -> updateInTransaction(uri, values, selection, selectionArgs));
    }

    public int updateInTransaction(
            Uri uri,
            ContentValues values,
            String selection,
            String[] selectionArgs)
    {
        String featureId;
        long featureIdL;
        String attachId;
        long attachIdL;
        List<String> pathSegments;

        int result;

        // http://stackoverflow.com/a/24055457
        String tempParam = uri.getQueryParameter(URI_PARAMETER_TEMP);
        String notSyncParam = uri.getQueryParameter(URI_PARAMETER_NOT_SYNC);

        Boolean tempFlag = null == tempParam ? null : Boolean.parseBoolean(tempParam);
        Boolean notSyncFlag = null == notSyncParam ? null : Boolean.parseBoolean(notSyncParam);
        boolean hasNotFlags = null == tempFlag && null == notSyncFlag;

        boolean resetFlags = null != tempFlag && !tempFlag && null != notSyncFlag && !notSyncFlag
                || null != tempFlag && !tempFlag && null == notSyncFlag
                || null == tempFlag && null != notSyncFlag && !notSyncFlag;

        int uriType = mUriMatcher.match(uri);

        switch (uriType) {

            case TYPE_TABLE:
                result = update(Constants.NOT_FOUND, values, selection, selectionArgs);

                if (result > 0) {
                    String fragment = uri.getFragment();
                    boolean bFromNetwork = null != fragment && fragment.equals(NO_SYNC);
                    if (bFromNetwork) {
                        notifyCommitted(uri, false);

                    } else {

                        // if (null != tempFlag) {
                        // setFeatureTempFlag(featureIdL, tempFlag); // TODO for table
                        // }

                        // if (null != notSyncFlag) {
                        // setFeatureNotSyncFlag(featureIdL, notSyncFlag); // TODO for table
                        // }

                        // if (resetFlags && !hasFeatureChanges(featureIdL)) {
                        // addChange(featureIdL, CHANGE_OPERATION_NEW); // TODO for table
                        // }

                        if (hasNotFlags) {
                            addChange(Constants.NOT_FOUND, CHANGE_OPERATION_CHANGED);
                        }

                        notifyCommitted(uri, true);
                    }
                }

                return result;

            case TYPE_FEATURE:
                featureId = uri.getLastPathSegment();
                featureIdL = Long.parseLong(featureId);
                String changeSel = FIELD_ID + " = " + featureId;
                if (TextUtils.isEmpty(selection)) {
                    selection = changeSel;
                } else {
                    selection = selection + " AND " + changeSel;
                }

                result = update(featureIdL, values, selection, selectionArgs);

                if (result > 0) {
                    String fragment = uri.getFragment();
                    boolean bFromNetwork = null != fragment && fragment.equals(NO_SYNC);
                    if (bFromNetwork) {
                        notifyCommitted(uri, false);

                    } else {
                        if (null != tempFlag) {
                            setFeatureTempFlag(featureIdL, tempFlag);
                        }

                        if (null != notSyncFlag) {
                            setFeatureNotSyncFlag(featureIdL, notSyncFlag);
                        }

                        if (resetFlags && !hasFeatureChanges(featureIdL)) {
                            addChange(featureIdL, CHANGE_OPERATION_NEW);
                        }

                        if (hasNotFlags) {
                            addChange(featureIdL, CHANGE_OPERATION_CHANGED);
                        }

                        notifyCommitted(uri, true);
                    }
                }
                return result;

            case TYPE_ATTACH:
                if (values.containsKey(ATTACH_DESCRIPTION)) {
                    //set the same description to all items
                    pathSegments = uri.getPathSegments();
                    featureId = pathSegments.get(pathSegments.size() - 2);
                    featureIdL = Long.parseLong(featureId);
                    Map<String, AttachItem> attaches = getAttachMap(featureId);
                    int changed = 0;
                    if (null != attaches) {
                        for (AttachItem item : attaches.values()) {
                            item.setDescription(values.getAsString(ATTACH_DESCRIPTION));
                            attachIdL = Long.parseLong(item.getAttachId());

                            if (null != tempFlag) {
                                setAttachTempFlag(featureIdL, attachIdL, tempFlag);
                            }

                            if (null != notSyncFlag) {
                                setAttachNotSyncFlag(featureIdL, attachIdL, notSyncFlag);
                            }

                            if (resetFlags && !hasAttachChanges(featureIdL, attachIdL)) {
                                addChange(featureIdL, CHANGE_OPERATION_NEW);
                            }

                            if (hasNotFlags) {
                                addChange(featureIdL, attachIdL, CHANGE_OPERATION_CHANGED);
                            }

                            ++changed;
                        }
                    }
                    return changed;
                }

            case TYPE_ATTACH_ID:
                if (values.containsKey(ATTACH_ID) || values.containsKey(ATTACH_DESCRIPTION) ||
                        values.containsKey(ATTACH_DISPLAY_NAME) ||
                        values.containsKey(ATTACH_MIME_TYPE)) {
                    pathSegments = uri.getPathSegments();
                    featureId = pathSegments.get(pathSegments.size() - 3);
                    featureIdL = Long.parseLong(featureId);
                    attachId = uri.getLastPathSegment();
                    attachIdL = Long.parseLong(attachId);


                    Map<String, AttachItem> attaches = getAttachMap(featureId);
                    if (null == attaches) {
                        return 0;
                    }
                    AttachItem item = attaches.get(attachId);
                    if (null == item) {
                        return 0;
                    }

                    boolean isItemChanged = false;
                    if (values.containsKey(ATTACH_DESCRIPTION)) {
                        item.setDescription(values.getAsString(ATTACH_DESCRIPTION));
                        isItemChanged = true;
                    }
                    if (values.containsKey(ATTACH_DISPLAY_NAME)) {
                        item.setDisplayName(values.getAsString(ATTACH_DISPLAY_NAME));
                        isItemChanged = true;
                    }
                    if (values.containsKey(ATTACH_MIME_TYPE)) {
                        item.setMimetype(values.getAsString(ATTACH_MIME_TYPE));
                        isItemChanged = true;
                    }
                    if (values.containsKey(ATTACH_SIZE)) {
                        item.setSize(values.getAsInteger(ATTACH_SIZE));
                        isItemChanged = true;
                    }
                    if (isItemChanged) {
                        // saveAttach() MUST be before setNewAttachId()
                        saveAttach(featureId, attaches);
                    }


                    if (values.containsKey(ATTACH_ID)) {
                        setNewAttachId(featureId, item, values.getAsString(ATTACH_ID));
                    }


                    String fragment = uri.getFragment();
                    boolean bFromNetwork = null != fragment && fragment.equals(NO_SYNC);
                    if (bFromNetwork) {
                        notifyCommitted(uri, false);
                    } else {

                        if (null != tempFlag) {
                            setAttachTempFlag(featureIdL, attachIdL, tempFlag);
                        }

                        if (null != notSyncFlag) {
                            setAttachNotSyncFlag(featureIdL, attachIdL, notSyncFlag);
                        }

                        if (resetFlags && !hasAttachChanges(featureIdL, attachIdL)) {
                            addChange(featureIdL, CHANGE_OPERATION_NEW);
                        }

                        if (hasNotFlags) {
                            addChange(featureIdL, attachIdL, CHANGE_OPERATION_CHANGED);
                        }

                        notifyCommitted(uri, true);
                    }
                    return 1;
                }

            default:
                throw new IllegalArgumentException("Wrong URI: " + uri);
        }
    }


    public ParcelFileDescriptor openFile(
            Uri uri,
            String mode)
            throws FileNotFoundException
    {
        int uriType = mUriMatcher.match(uri);
        switch (uriType) {
            case TYPE_ATTACH_ID:
                List<String> pathSegments = uri.getPathSegments();
                String featureId = pathSegments.get(pathSegments.size() - 3);
                String attachId = uri.getLastPathSegment();
                int nMode = ParcelFileDescriptor.MODE_READ_ONLY;
                //mode 	May be "w", "wa", "rw", or "rwt".
                switch (mode) {
                    case "w":
                    case "rw":
                        nMode = ParcelFileDescriptor.MODE_READ_WRITE;
                        break;
                    case "wa":
                        nMode = ParcelFileDescriptor.MODE_READ_WRITE
                                | ParcelFileDescriptor.MODE_APPEND;
                        break;
                    case "rwt":
                        nMode = ParcelFileDescriptor.MODE_READ_WRITE
                                | ParcelFileDescriptor.MODE_TRUNCATE;
                        break;
                }

                return ParcelFileDescriptor.open(
                        new File(mPath, featureId + File.separator + attachId), nMode);
            default:
                throw new FileNotFoundException();
        }
    }


    public void addChange(
            long featureId,
            int operation)
    {
        //nothing to do
    }


    public void addChange(
            long featureId,
            long attachId,
            int attachOperation)
    {
        //nothing to do
    }


    public int getGeometryType()
    {
        return mGeometryType;
    }

    public boolean isEditable() {
        return mIsEditable;
    }

    public void setIsEditable(boolean isEditable) {
        mIsEditable = isEditable;
    }

    /** Collector project «Редактируемый» policy (default true for non-collector layers). */
    public boolean isCollectorEditable() {
        return mCollectorEditable;
    }

    public void setCollectorEditable(boolean collectorEditable) {
        mCollectorEditable = collectorEditable;
    }

    /**
     * Whether this layer may be edited outside a managed Collector project.
     *
     * <p>{@link NGWVectorLayer} overrides this for project-managed layers, whose user-facing
     * policy comes from the Collector item rather than the generic mobile {@code is_editable}
     * flag.</p>
     */
    public boolean isEditingAllowed() {
        return LayerEditingPolicy.isEditingAllowed(
                mIsEditable, mCollectorEditable, false, true);
    }

    public boolean isFieldsInitialized() {
        return mFields != null;
    }


    public List<Field> getFields()
    {
        if (null == mFields) {
            return new ArrayList<>();
        }
        return new LinkedList<>(mFields.values());
    }


    /**
     * Field used for feature titles and identify candidate names. This is independent from the
     * renderer's text-label field.
     */
    public String getFeatureLabelField()
    {
        String fieldName = getPreferences().getString(
                SettingsConstants.KEY_PREF_LAYER_LABEL,
                FIELD_ID);
        return FeatureLabelUtil.normalizeFieldName(fieldName, getFields());
    }


    /**
     * Persist the feature-title field both in the legacy per-layer preference and layer config.
     */
    public boolean setFeatureLabelField(String fieldName)
    {
        String normalized = FeatureLabelUtil.normalizeFieldName(fieldName, getFields());
        String previous = getPreferences().getString(
                SettingsConstants.KEY_PREF_LAYER_LABEL,
                FIELD_ID);

        if (!getPreferences().edit()
                .putString(SettingsConstants.KEY_PREF_LAYER_LABEL, normalized)
                .commit()) {
            return false;
        }

        if (save()) {
            return true;
        }

        getPreferences().edit()
                .putString(SettingsConstants.KEY_PREF_LAYER_LABEL, previous)
                .apply();
        return false;
    }


    public String getFeatureLabel(Feature feature)
    {
        return FeatureLabelUtil.resolve(feature, getFeatureLabelField());
    }


    public Field getFieldByName(String name)
    {
        return mFields.get(name);
    }

    /**
     * Apply "soft" config updates from server description without re-downloading data.
     * Handles: new fields (ALTER TABLE), alias changes, renderer, visibility, zoom, name,
     * sync settings, editable flag.
     * Does NOT touch geometry_type or field type changes (those require rebuild).
     *
     * @param diff result from {@link com.nextgis.maplib.util.LayerConfigDiff#compare}
     * @return true if any changes were applied
     */
    /** Set by {@link #applySoftConfigUpdate} when an ALTER TABLE (added column) failed to apply. */
    private boolean mLastSoftConfigAlterFailed = false;

    /**
     * @return true if the most recent {@link #applySoftConfigUpdate} left a schema change unapplied
     *         (e.g. ALTER TABLE failed). Callers should not advance the persisted config hash so the
     *         update is retried on the next sync.
     */
    public boolean wasLastSoftConfigUpdateIncomplete() {
        return mLastSoftConfigAlterFailed;
    }

    public boolean applySoftConfigUpdate(com.nextgis.maplib.util.LayerConfigDiff diff) {
        mLastSoftConfigAlterFailed = false;
        if (diff == null || diff.isMatch() || diff.isHard()) {
            return false;
        }
        boolean changed = false;
        JSONObject cfg = diff.getServerConfig();

        for (Field newField : diff.getAddedFields()) {
            try {
                String sqlType = fieldTypeToSql(newField.getType());
                MapContentProviderHelper map = DatabaseContext.getMapForLayer(this);
                if (map != null) {
                    SQLiteDatabase db = map.getDatabase(false);
                    db.execSQL("ALTER TABLE '" + mPath.getName() + "' ADD COLUMN '"
                            + newField.getName() + "' " + sqlType);
                    if (mFields == null) mFields = new LinkedHashMap<>();
                    mFields.put(newField.getName(), newField);
                    changed = true;
                    Log.i(TAG, "applySoftConfigUpdate: added column " + newField.getName());
                }
            } catch (Exception e) {
                // Keep schema drift visible in the exported log and signal the caller not to advance
                // the config hash, so this ALTER is retried on the next sync.
                mLastSoftConfigAlterFailed = true;
                HyperLog.w(Constants.TAG, "applySoftConfigUpdate: ALTER TABLE failed for "
                        + newField.getName() + " layer=\"" + getName() + "\"", e);
            }
        }

        for (Map.Entry<String, String> e : diff.getAliasChanges().entrySet()) {
            Field f = mFields != null ? mFields.get(e.getKey()) : null;
            if (f != null) {
                f.setAlias(e.getValue());
                changed = true;
            }
        }

        if (diff.isRendererChanged() && cfg.has(Constants.JSON_RENDERERPROPS_KEY)) {
            try {
                JSONObject renderer = cfg.getJSONObject(Constants.JSON_RENDERERPROPS_KEY);
                NgwLayerConfigAdapter.adaptRenderer(renderer);
                setRenderer(renderer);
                changed = true;
                Log.i(TAG, "applySoftConfigUpdate: renderer updated");
            } catch (JSONException e) {
                Log.w(TAG, "applySoftConfigUpdate: renderer update failed", e);
            }
        }

        if (diff.isLayerOpacityChanged() && cfg.has(Constants.JSON_LAYER_OPACITY_KEY)) {
            setLayerOpacity(cfg.optInt(Constants.JSON_LAYER_OPACITY_KEY, 255));
            changed = true;
            Log.i(TAG, "applySoftConfigUpdate: layer_opacity updated");
        }

        if (diff.isEditableChanged() && cfg.has(JSON_EDITABLE_KEY)) {
            setIsEditable(cfg.optBoolean(JSON_EDITABLE_KEY, true));
            changed = true;
            Log.i(TAG, "applySoftConfigUpdate: is_editable updated");
        }

        if (diff.isVisibilityChanged() && cfg.has(Constants.JSON_VISIBILITY_KEY)) {
            setVisible(cfg.optBoolean(Constants.JSON_VISIBILITY_KEY, isVisible()));
            changed = true;
        }

        if (diff.isZoomChanged()) {
            if (cfg.has(Constants.JSON_MAXLEVEL_KEY))
                setMaxZoom((float) cfg.optDouble(Constants.JSON_MAXLEVEL_KEY, getMaxZoom()));
            if (cfg.has(Constants.JSON_MINLEVEL_KEY))
                setMinZoom((float) cfg.optDouble(Constants.JSON_MINLEVEL_KEY, getMinZoom()));
            changed = true;
        }

        if (diff.isNameChanged() && cfg.has(Constants.JSON_NAME_KEY)) {
            String newName = cfg.optString(Constants.JSON_NAME_KEY, "");
            if (!newName.isEmpty()) {
                setName(newName);
                changed = true;
            }
        }

        if (diff.isRenderModeChanged() && this instanceof NGWVectorLayer) {
            String renderMode = LayerOriginMetadata.normalizeRenderMode(diff.getServerRenderMode());
            NGWVectorLayer ngwLayer = (NGWVectorLayer) this;
            LayerOriginMetadata origin = ngwLayer.getLayerOriginMetadata();
            if (origin == null) {
                // Foundation for future local-vector-tiles: legacy NGW layers may not have origin
                // metadata yet, but render mode still needs a stable place to live.
                origin = LayerOriginMetadata.manualNgwLayer(0L, renderMode);
            } else {
                origin.setRenderMode(renderMode);
            }
            ngwLayer.setLayerOriginMetadata(origin);
            changed = true;
            Log.i(TAG, "applySoftConfigUpdate: render_mode updated to " + renderMode);
        }

        if (changed) {
            save();
            if (diff.isRendererChanged() || diff.isZoomChanged() || diff.isVisibilityChanged()
                    || diff.isLayerOpacityChanged() || diff.isEditableChanged()
                    || diff.isRenderModeChanged()) {
                notifyLayerChanged();
            }
        }
        return changed;
    }

    private static String fieldTypeToSql(int type) {
        switch (type) {
            case GeoConstants.FTString:  return "TEXT";
            case GeoConstants.FTInteger:
            case GeoConstants.FTLong:    return "INTEGER";
            case GeoConstants.FTReal:    return "REAL";
            case GeoConstants.FTDateTime:
            case GeoConstants.FTDate:
            case GeoConstants.FTTime:    return "TIMESTAMP";
            default:                     return "TEXT";
        }
    }

    public List<String> validateSqliteSchemaAgainstFields() {
        return validateSqliteSchemaAgainstFields(getFields());
    }

    /**
     * Verify the physical SQLite table against an explicit field schema.
     *
     * <p>The overload is intentionally independent from {@link #mFields}: a downloaded NGW
     * description can be stale while the server resource metadata and the SQLite table are
     * already correct. In that case callers can prove that only serialized metadata needs repair
     * without rebuilding or downloading the layer again.</p>
     *
     * @return remote fields that are missing or have an incompatible SQLite affinity
     */
    public List<String> validateSqliteSchemaAgainstFields(List<Field> fields) {
        List<String> incompatible = new ArrayList<>();
        if (fields == null || fields.isEmpty()) {
            return incompatible;
        }
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, true);
        Map<String, String> sqliteColumns = new HashMap<>();
        try (Cursor c = db.rawQuery("PRAGMA table_info('" + mPath.getName() + "')", null)) {
            int nameIdx = c.getColumnIndex("name");
            int typeIdx = c.getColumnIndex("type");
            while (c.moveToNext()) {
                String name = c.getString(nameIdx);
                if (name != null) {
                    sqliteColumns.put(
                            LayerUtil.normalizeFieldName(name).toLowerCase(java.util.Locale.ROOT),
                            typeIdx >= 0 ? c.getString(typeIdx) : "");
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "validateSqliteSchemaAgainstFields: PRAGMA failed", e);
            // Unknown is not proof of a metadata-only mismatch. Force the conservative rebuild path.
            for (Field field : fields) {
                incompatible.add(field.getName());
            }
            return incompatible;
        }
        if (sqliteColumns.isEmpty()) {
            for (Field field : fields) {
                incompatible.add(field.getName());
            }
            return incompatible;
        }
        for (Field field : fields) {
            String normalized = LayerUtil.normalizeFieldName(field.getName())
                    .toLowerCase(java.util.Locale.ROOT);
            String sqliteType = sqliteColumns.get(normalized);
            if (sqliteType == null || !isSqliteAffinityCompatible(field.getType(), sqliteType)) {
                incompatible.add(field.getName());
            }
        }
        return incompatible;
    }

    private static boolean isSqliteAffinityCompatible(int fieldType, String declaredType) {
        String type = declaredType == null
                ? "" : declaredType.trim().toUpperCase(java.util.Locale.ROOT);
        switch (fieldType) {
            case GeoConstants.FTInteger:
            case GeoConstants.FTLong:
                return type.contains("INT");
            case GeoConstants.FTReal:
                return type.contains("REAL") || type.contains("FLOA") || type.contains("DOUB");
            case GeoConstants.FTDateTime:
            case GeoConstants.FTDate:
            case GeoConstants.FTTime:
                return type.contains("DATE") || type.contains("TIME") || type.contains("TEXT")
                        || type.contains("INT") || type.contains("REAL");
            case GeoConstants.FTBinary:
                return type.contains("BLOB") || type.isEmpty();
            case GeoConstants.FTString:
            default:
                return type.contains("CHAR") || type.contains("CLOB") || type.contains("TEXT");
        }
    }

    /**
     * Replace only the serialized field metadata after the physical table was verified against
     * authoritative NGW resource metadata. No table or feature data is changed.
     */
    public boolean repairFieldMetadataFromVerifiedSchema(List<Field> fields) {
        if (fields == null || !validateSqliteSchemaAgainstFields(fields).isEmpty()) {
            return false;
        }

        LinkedHashMap<String, Field> repaired = new LinkedHashMap<>(fields.size());
        for (Field source : fields) {
            String normalizedName = LayerUtil.normalizeFieldName(source.getName());
            repaired.put(normalizedName, new Field(
                    source.getType(), normalizedName, source.getAlias(), source.isRequired()));
        }

        LinkedHashMap<String, Field> previous = mFields;
        mFields = repaired;
        if (save()) {
            return true;
        }
        mFields = previous;
        return false;
    }

    /**
     * True if a SQLite user table named like this layer's storage folder exists.
     */
    public boolean hasLocalDataTable() {
        try {
            SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, true);
            try (Cursor c = db.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name=? LIMIT 1",
                    new String[] { mPath.getName() })) {
                return c.moveToFirst();
            }
        } catch (Exception e) {
            Log.w(TAG, "hasLocalDataTable: " + e.getMessage());
            return false;
        }
    }

    /**
     * Number of rows in the layer data table, or -1 if the table is missing or the query fails.
     */
    public int getSqliteTableRowCount() {
        try (MapRuntimeDiagnostics.StartupStep ignored =
                     MapRuntimeDiagnostics.startupStep(MapRuntimeDiagnostics.StartupPhase.SQLITE_ROW_COUNT)) {
            if (!hasLocalDataTable()) {
                return -1;
            }
            SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, true);
            try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + mPath.getName(), null)) {
                return c.moveToFirst() ? c.getInt(0) : 0;
            }
        } catch (Exception e) {
            Log.w(TAG, "getSqliteTableRowCount: " + e.getMessage());
            return -1;
        }
    }


    public int getCount()
    {
        if (!mCacheLoaded) {
            reloadCache();
        }

        return mCache.size();
    }


    public Feature cursorToFeature(Cursor cursor)
    {
        Feature out = new Feature((long) Constants.NOT_FOUND, getFields());
        out.fromCursor(cursor);
        //add extensions to feature
        out.addAttachments(getAttachMap("" + out.getId()));
        return out;
    }


    public Map<String, AttachItem> getAttachMap(String featureId)
    {
        return loadAttach(featureId);
    }


    protected AttachItem getAttach(
            String featureId,
            String attachId)
    {
        Map<String, AttachItem> attachMap = getAttachMap(featureId);
        if (null == attachMap) {
            return null;
        }

        return attachMap.get(attachId);
    }


    protected Map<String, AttachItem> loadAttach(String featureId)
    {
        File attachFolder = new File(mPath, featureId);
        File meta = new File(attachFolder, META);
        try {
            String metaContent = FileUtil.readFromFile(meta);
            JSONArray jsonArray = new JSONArray(metaContent);
            Map<String, AttachItem> attach = new HashMap<>();
            for (int i = 0; i < jsonArray.length(); i++) {
                JSONObject jsonValue = jsonArray.getJSONObject(i);
                AttachItem attachItem = new AttachItem();
                attachItem.fromJSON(jsonValue);
                attach.put(attachItem.getAttachId(), attachItem);
            }
            return attach;

        } catch (IOException | JSONException e) {
            // e.printStackTrace();
        }

        return null;
    }


    protected void saveAttach(
            String featureId,
            Map<String, AttachItem> attachMap)
    {
        if (null != attachMap) {
            JSONArray jsonArray = new JSONArray();

            for (AttachItem item : attachMap.values()) {
                try {
                    jsonArray.put(item.toJSON());
                } catch (JSONException e) {
                    e.printStackTrace();
                }
            }

            String payload = jsonArray.toString();
            File attachFolder = new File(mPath, featureId);
            FileUtil.createDir(attachFolder);
            File meta = new File(attachFolder, META);
            try {
                FileUtil.writeToFile(meta, payload);
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }


    protected void deleteAttaches(String featureId)
    {
        File attachFolder = new File(mPath, featureId);
        FileUtil.renameAndDelete(attachFolder);
    }


    protected void deleteAttach(
            String featureId,
            String attachId)
    {
        Map<String, AttachItem> attachMap = getAttachMap(featureId);
        if (null != attachMap) {
            attachMap.remove(attachId);

            if (attachMap.size() > 0) {
                saveAttach(featureId, attachMap);
            } else {
                deleteAttaches(featureId);
            }
        }
    }


    protected void addAttach(
            String featureId,
            AttachItem item)
    {
        Map<String, AttachItem> attachMap = getAttachMap(featureId);
        if (null == attachMap) {
            attachMap = new HashMap<>();
        }

        attachMap.put(item.getAttachId(), item);
        saveAttach(featureId, attachMap);
    }


    protected void setNewAttachId(
            String featureId,
            AttachItem item,
            String newAttachId)
    {
        File attachFile = new File(mPath, featureId + File.separator + item.getAttachId());
        attachFile.renameTo(new File(attachFile.getParentFile(), newAttachId));

        //save changes to meta.json
        Map<String, AttachItem> attaches = getAttachMap(featureId);

        if (null == attaches) {
            attaches = new HashMap<>();
        } else {
            attaches.remove(item.getAttachId());
        }

        item.setAttachId(newAttachId);
        attaches.put(item.getAttachId(), item);
        saveAttach(featureId, attaches);
    }

    /** NGW layers bump cache generation from sync/import paths; avoid double-invalidate per feature. */
    private void invalidateLocalRenderCache() {
        if (!(this instanceof NGWVectorLayer)) {
            VectorLayerRenderCache.invalidateOnDataChange(this);
        }
    }


    @Override
    public void notifyDelete(long rowId)
    {
        renderContentVersion.incrementAndGet();
        if (mBulkImportMode || mIsCacheRebuilding) {
            return;
        }
        //remove cached item
//        Log.e("CCACHH","pre mCache.removeItem");
        synchronized (mSpatialCacheLock) {
            if (mBulkImportMode || mIsCacheRebuilding) {
                return;
            }
            if (mCache.removeItem(rowId) != null) {
//            Log.e("CCACHH","mCache.removeItem");
                save();
            }
            // The committed SQLite deletion is authoritative. A missing legacy spatial-cache
            // item must not suppress retirement of the already visible native source/tiles.
            invalidateLocalRenderCache();
            notifyLayerChanged();
//        Log.e("CCACHH","mCache.save");
            mCache.save(new File(mPath, RTREE));
        }

    }


    @Override
    public void onUpgrade(
            SQLiteDatabase sqLiteDatabase,
            int oldVersion,
            int newVersion)
    {
        // upgrade db geometry storage
        if (oldVersion == 1) {
            // 1. alter table
            for (int i = 2; i <= GeoConstants.DEFAULT_CACHE_MAX_ZOOM; i += 2) {
                String tableAlter =
                        "ALTER TABLE " + mPath.getName() + " ADD COLUMN " + Constants.FIELD_GEOM_
                                + i + " BLOB;";
                try {
                    sqLiteDatabase.execSQL(tableAlter);
                } catch (SQLiteException e) {
                    e.printStackTrace();
                }
            }
            // 2. get geometry
            String[] columns = new String[] {FIELD_ID, FIELD_GEOM};
            Cursor cursor =
                    sqLiteDatabase.query(mPath.getName(), columns, null, null, null, null, null);
            List<Pair<Long, GeoGeometry>> changeValues = new LinkedList<>();
            if (null != cursor) {
                if (cursor.moveToFirst()) {
                    do {
                        try {
                            GeoGeometry geoGeometry =
                                    GeoGeometryFactory.fromBlobOld(cursor.getBlob(1));
                            if (null != geoGeometry) {
                                long rowId = cursor.getLong(0);
                                changeValues.add(new Pair<>(rowId, geoGeometry));
                            }
                        } catch (IOException | ClassNotFoundException e) {
                            Log.d(Constants.TAG, "Layer: " + getName());
                            e.printStackTrace();
                        }
                    } while (cursor.moveToNext());
                }
                cursor.close();
            }
            // 3. insert geometry
            for (Pair<Long, GeoGeometry> pair : changeValues) {
                String selection = FIELD_ID + " = " + pair.first;
                ContentValues values = new ContentValues();
                try {
                    values.put(FIELD_GEOM, pair.second.toBlob());
                    prepareGeometry(values);
                    int result = sqLiteDatabase.update(mPath.getName(), values, selection, null);
                    if (result > 0) {
                        cacheGeometryEnvelope(pair.first, pair.second);
                    }

                } catch (IOException | ClassNotFoundException | SQLiteException e) {
                    e.printStackTrace();
                }
            }
            // 4. save layer
            save();
        }
    }


    @Override
    public void notifyDeleteAll()
    {
        renderContentVersion.incrementAndGet();
        if (mBulkImportMode || mIsCacheRebuilding) {
            return;
        }
        //clear cache
//        Log.e("/**/CCACHH","mCache.clear");
        synchronized (mSpatialCacheLock) {
            if (mBulkImportMode || mIsCacheRebuilding) {
                return;
            }
            mCache.clear();
            save();
            invalidateLocalRenderCache();
            notifyLayerChanged();
        }
    }


    @Override
    public void notifyInsert(long rowId)
    {
        renderContentVersion.incrementAndGet();
        if (mBulkImportMode || mIsCacheRebuilding) {
            return;
        }

        if (Constants.DEBUG_MODE) {
            Log.d(Constants.TAG, "notifyInsert id: " + rowId);
        }

        synchronized (mSpatialCacheLock) {
            if (mBulkImportMode || mIsCacheRebuilding) {
                return;
            }
            GeoGeometry geom = getGeometryForId(rowId);
            if (null != geom) {
                cacheGeometryEnvelope(rowId, geom);
                save();
                invalidateLocalRenderCache();
                notifyLayerChanged();
            }
        }
    }


    @Override
    public void notifyUpdate(
            long rowId,
            long oldRowId,
            boolean attributesOnly)
    {
        renderContentVersion.incrementAndGet();
        if (mBulkImportMode || mIsCacheRebuilding) {
            return;
        }
        synchronized (mSpatialCacheLock) {
            if (mBulkImportMode || mIsCacheRebuilding) {
                return;
            }
        if (Constants.DEBUG_MODE) {
            Log.d(Constants.TAG, "notifyUpdate id: " + rowId + ", old_id: " + oldRowId);
        }

        boolean needSave = false;
        if (oldRowId != Constants.NOT_FOUND) {
//            Log.e("CCACHH","changeId from " + oldRowId + " to " + rowId);
            boolean result = mCache.changeId(oldRowId, rowId);


//            Log.e("CCACHH","changeId result " + (result? "TRUE" : "FALSE"));
            //mCache.changeIdForAll (oldRowId, rowId, mCache.getRoot());

            if (result) {
                if (mCache instanceof GeometryRTree)
                    ((GeometryRTree) mCache).setHasEdits(true);
                mCache.save(new File(mPath, RTREE));
            }



            if (DEBUG_MODE)
                Log.d(Constants.TAG, "mCache: changing id from " + oldRowId + " to " + rowId);
            needSave = true;
        }

        GeoGeometry geom = getGeometryForId(rowId);
        if (null != geom && !attributesOnly) {
//            Log.e("CCACHH","mCache.removeItem: " + rowId);
            mCache.removeItem(rowId);
            cacheGeometryEnvelope(rowId, geom);
            if (DEBUG_MODE)
                Log.d(Constants.TAG, "mCache: removing item " + oldRowId + " and caching env");
            needSave = true;
        }

        if (needSave) {
            save();
        }

        if (!mBulkImportMode) {
            invalidateLocalRenderCache();
        }

        notifyLayerChanged();

        if (rowId != -1 && oldRowId != -1 )
            notifyLayerChangedFeature(oldRowId, rowId, getId());
        }
    }


    @Override
    public void notifyUpdateAll()
    {
        renderContentVersion.incrementAndGet();
        reloadCache();
        invalidateLocalRenderCache();
        notifyLayerChanged();
    }



    protected GeoGeometry getLagreGeometryFromQuery(
            String[] columns,
            String selection,
            SQLiteDatabase db) {


        Cursor cursor = db.query(mPath.getName(), columns, selection, null, null, null, null);

        if (cursor != null) {
            cursor.close();
        }

        return null;

    }



        public GeoGeometry getLargeGeometryForId(long rowId) {
        MapContentProviderHelper map = DatabaseContext.getMapForLayer(this);
        if (null == map) {
            throw new IllegalArgumentException(
                    "The map should extends MapContentProviderHelper or inherited");
        }
        SQLiteDatabase db = map.getDatabase(true);

        byte[] geomBlob = readLargeBlob(db,mPath.getName(),  rowId );
        if (geomBlob != null) {
            try {
                return  GeoGeometryFactory.fromBlob(geomBlob);
            } catch (Exception ex){
                return null;
            }
        }
        return null;

    }

        public GeoGeometry getGeometryForId(long rowId)
    {
        MapContentProviderHelper map = DatabaseContext.getMapForLayer(this);
        if (null == map) {
            throw new IllegalArgumentException(
                    "The map should extends MapContentProviderHelper or inherited");
        }
        SQLiteDatabase db = map.getDatabase(true);
        String[] columns = new String[] {Constants.FIELD_GEOM};
        String selection = Constants.FIELD_ID + " = " + rowId;
        return getLargeGeometryForId( rowId);
        //return getGeometryFromQuery(columns, selection, db);
    }


    public GeoGeometry getGeometryForId(
            long rowId,
            SQLiteDatabase db)
    {
        String[] columns = new String[] {Constants.FIELD_GEOM};
        String selection = Constants.FIELD_ID + " = " + rowId;
        return getGeometryFromQuery(columns, selection, db);
    }


    protected GeoGeometry getGeometryFromQuery(
            String[] columns,
            String selection,
            SQLiteDatabase db)
    {
        Cursor cursor = db.query(mPath.getName(), columns, selection, null, null, null, null);
        if (null != cursor) {
            if (cursor.moveToFirst()) {
                try {
                    GeoGeometry result = GeoGeometryFactory.fromBlob(cursor.getBlob(0));
                    cursor.close();
                    return result;
                } catch (IOException e) {
                    // e.printStackTrace();
                }
            }
            cursor.close();
        }
        return null;
    }


    public long getUniqId()
    {
        if (Constants.NOT_FOUND == mUniqId) {
            String columns[] = {FIELD_ID};
            String sortOrder = FIELD_ID + " DESC";
            Cursor cursor = query(columns, null, null, sortOrder, "1");
            if (null != cursor) {
                try {
                    if (cursor.moveToFirst()) {
                        mUniqId = cursor.getLong(0) + 1;
                    }
                } catch (Exception e) {
                    //Log.d(TAG, e.getLocalizedMessage());
                } finally {
                    cursor.close();
                }
            }
        }

        return mUniqId;
    }


//    public GeoGeometry getGeometryForId(
//            long rowId,
//            int zoom)
//    {
//        if (zoom > GeoConstants.DEFAULT_CACHE_MAX_ZOOM) {
//            return getGeometryForId(rowId);
//        }
//
//        MapContentProviderHelper map = DatabaseContext.getMapForLayer(this);
//        if (null == map) {
//            throw new IllegalArgumentException(
//                    "The map should extends MapContentProviderHelper or inherited");
//        }
//        SQLiteDatabase db = map.getDatabase(true);
//        String[] columns = new String[] {Constants.FIELD_GEOM_ + zoom};
//        String selection = Constants.FIELD_ID + " = " + rowId;
//
//        return getGeometryFromQuery(columns, selection, db);
//    }


    public GeoGeometry getGeometryForId(
            long rowId,
            int zoom,
            SQLiteDatabase db)
    {
        if (zoom > GeoConstants.DEFAULT_CACHE_MAX_ZOOM) {
            return getGeometryForId(rowId, db);
        }

        String[] columns = new String[] {Constants.FIELD_GEOM_ + zoom};
        String selection = Constants.FIELD_ID + " = " + rowId;

        return getGeometryFromQuery(columns, selection, db);
    }


    public List<Long> query(GeoEnvelope env) {
        List<IGeometryCacheItem> items;
        if (null == env || !env.isInit() || !mExtents.isInit() || env.contains(mExtents))
            items = mCache.getAll();
        else
            items = mCache.search(env);

        List<Long> result = new ArrayList<>(items.size());
        for (IGeometryCacheItem item : items)
            result.add(item.getFeatureId());

        return result;
    }

    /** A complete spatial snapshot for native tiles; an unfinished index is retryable, never empty success. */
    public List<Long> queryForNativeRender(GeoEnvelope env)
            throws SqliteVectorTileBackend.RetryableTileException {
        if (mIsCacheRebuilding) throw nativeIndexNotReady();
        Object cache; long generation; int size;
        synchronized (mSpatialCacheLock) {
            if (mIsCacheRebuilding) throw nativeIndexNotReady();
            cache = mCache; generation = getDataGeneration(); size = mCache.size();
            if (mCacheLoaded && mNativeValidatedSpatialCache != null && cache == mNativeValidatedSpatialCache.get()
                    && generation == mNativeValidatedDataGeneration && size == mNativeValidatedSpatialSize)
                return nativeSpatialIds(env, cache, generation, size);
        }
        // Do not wait for SQLite while holding the spatial writer lock: bulk writers may own a transaction.
        // COUNT reads IDs/pages only, once per observed tree/data/size generation, never full geometries.
        int rows = getSqliteTableRowCount();
        synchronized (mSpatialCacheLock) {
            if (mIsCacheRebuilding || cache != mCache || generation != getDataGeneration()
                    || size != mCache.size() || rows < 0 || rows != size) throw nativeIndexNotReady();
            // A newly created empty table needs no index scan; failed/canceled nonempty indexes remain unready.
            if (!mCacheLoaded && size == 0) mCacheLoaded = true;
            if (!mCacheLoaded) throw nativeIndexNotReady();
            mNativeValidatedSpatialCache = new java.lang.ref.WeakReference<>(cache); mNativeValidatedDataGeneration = generation;
            mNativeValidatedSpatialSize = size;
            return nativeSpatialIds(env, cache, generation, size);
        }
    }

    /** Called only while holding mSpatialCacheLock; old disk load also synchronizes RTree load/search. */
    private List<Long> nativeSpatialIds(GeoEnvelope env, Object cache, long generation, int size)
            throws SqliteVectorTileBackend.RetryableTileException {
        List<Long> ids = query(env);
        if (!mCacheLoaded || mIsCacheRebuilding || cache != mCache || generation != getDataGeneration()
                || size != mCache.size()) throw nativeIndexNotReady();
        return ids;
    }
    private static SqliteVectorTileBackend.RetryableTileException nativeIndexNotReady() {
        return new SqliteVectorTileBackend.RetryableTileException("spatial_index_not_ready", 100);
    }


    /**
     * All {@link #FIELD_ID} values in this layer's SQLite table.
     * Prefer this over {@link #query(GeoEnvelope)} with {@code null} for sync and bulk operations:
     * the spatial cache may omit or stale-list features relative to the table.
     */
    public List<Long> queryAllFeatureIdsFromDb() {
        List<Long> result = new ArrayList<>();
        Cursor cursor = query(new String[] { FIELD_ID }, null, null, FIELD_ID, null);
        if (cursor == null) {
            return result;
        }
        try {
            int col = cursor.getColumnIndexOrThrow(FIELD_ID);
            while (cursor.moveToNext()) {
                result.add(cursor.getLong(col));
            }
        } finally {
            cursor.close();
        }
        return result;
    }


    public void hideFeature(long featureId)
    {
        if (featureId != NOT_FOUND && !mIgnoreFeatures.contains(featureId)) {
            renderContentVersion.incrementAndGet();
            mIgnoreFeatures.add(featureId);
            //notifyLayerChanged();
        }
    }


    public void showFeature(long featureId)
    {
        if (mIgnoreFeatures.isEmpty() || featureId == NOT_FOUND) {
            return;
        }

        if (mIgnoreFeatures.remove(Long.valueOf(featureId))) {
            notifyLayerChanged();
        }
    }


    public void showAllFeatures()
    {
        if (mIgnoreFeatures.isEmpty()) {
            return;
        }
        mIgnoreFeatures.clear();
        notifyLayerChanged();
    }


    public boolean isFeatureHidden(long featureId)
    {
        return mIgnoreFeatures.contains(featureId);
    }


    public void swapFeaturesVisibility(
            long previousFeatureId,
            long featureId)
    {
        mIgnoreFeatures.remove(previousFeatureId);
        mIgnoreFeatures.add(featureId);
        notifyLayerChanged();
    }

    protected IGeometryCache createNewCache() {
        return new GeometryRTree();
    }

    public void rebuildCache(IProgressor progressor)
    {
        rebuildCache(progressor, true);
    }


    private void rebuildCache(
            IProgressor progressor,
            boolean persistLayerConfigAfterRebuild)
    {
        synchronized (mSpatialCacheLock) {
        if (null != progressor) {
            progressor.setMessage(mContext.getString(R.string.rebuild_cache));
        }

        String columns[] = {FIELD_ID, FIELD_GEOM};
        Cursor cursor = null;
        int counter = 0;
        int cached = 0;
        try {
            mIsCacheRebuilding = true;
            mCacheLoaded = false;
            mCache = createNewCache();
            mExtents.unInit();

            cursor = query(columns, null, null, null, null);
            if (null == cursor) {
                return;
            }
            if (null != progressor) {
                progressor.setMax(cursor.getCount());
            }

            while (cursor.moveToNext()) {
                GeoGeometry geometry = null;
                try {
                    geometry = GeoGeometryFactory.fromBlob(cursor.getBlob(1));
                } catch (IOException e) {
                    e.printStackTrace();
                }

                if (null != geometry) {
                    long rowId = cursor.getLong(0);
                    try { // fail on debugapp
//                            Log.e("CCACHH","mCache.addItem: geometry.getEnvelope" );
                        cacheGeometryEnvelope(rowId, geometry);
                        cached++;
                    } catch ( Exception ex){
                        Log.e("rebuild cache envelope fail", ex != null ? ex.getMessage() : "null message");
                    }
                }

                if (null != progressor) {
                    if (progressor.isCanceled()) {
                        break;
                    }
                    progressor.setValue(++counter);
                    progressor.setMessage(
                            mContext.getString(R.string.process_features) + ": " + counter);
                }
            }

            mCacheLoaded = cached == cursor.getCount() && (progressor == null || !progressor.isCanceled());
        } finally {
            if (null != cursor) {
                cursor.close();
            }
            mIsCacheRebuilding = false;
        }
        if (!mCacheLoaded) {
            HyperLog.w(Constants.TAG, "Spatial cache rebuild incomplete; native rendering waits for a complete index");
            return;
        }
        if (persistLayerConfigAfterRebuild) {
            save();
        } else {
            // The enclosing fromJSON() still has subclass fields to restore. Persist only the
            // rebuilt index; a normal save after the complete load may persist updated extents.
            mCache.save(new File(mPath, RTREE));
            mDeferredConfigSaveAfterLoad = true;
        }
        HyperLog.d(Constants.TAG, "VectorLayer: " + getName()
                + " spatial cache rebuilt features=" + cached);
        }
    }


    public boolean isChanges()
    {
        return false;
    }


    protected boolean hasFeatureChanges(long featureId)
    {
        return false;
    }


    protected boolean haveFeaturesNotSyncFlag()
    {
        return false;
    }


    protected boolean hasAttachChanges(
            long featureId,
            long attachId)
    {
        return false;
    }


    public boolean hasFeatureAttaches(long featureId)
    {
        Map<String, AttachItem> attachMap = getAttachMap("" + featureId);
        if (null == attachMap) {
            return false;
        }

        Set<String> attachIds = attachMap.keySet();

        return attachIds.size() > 0;
    }

    public final  LinkedHashMap<Long, Feature> getFeatures(){
        if (useNewLargeDataload)
            return getFeaturesLARGEDATA();
        else
            return getFeaturesOLDDATA();
    }



    public final  LinkedHashMap<Long, Feature> getFeaturesOLDDATA(){
        final LinkedHashMap<Long, Feature> featureListMap = new LinkedHashMap<>();

        final Cursor cursor = query(null, null, null, null, null);
        if (null == cursor) {
            return featureListMap;
        }

        final List<Field> fields = getFields();
        while (cursor.moveToNext()) {
            final Feature feature1 = new Feature(cursor.getLong(0), fields);
            feature1.fromCursor(cursor);
            featureListMap.put(feature1.getId(), feature1);
        }
        cursor.close();
        return featureListMap;
    }

    public final  LinkedHashMap<Long, Feature> getFeaturesLARGEDATA(){
        final LinkedHashMap<Long, Feature> featureListMap = new LinkedHashMap<>();

        final List<Field> fields = getFields();
        String[] projection = new String[fields.size() +1] ; // only ID, better all fields except  geom
        projection[0] = "_id";
        for (int i = 0; i < fields.size(); i++)
            projection[i+1] = "\"" + fields.get(i).getName() + "\"";

        Cursor cursor = query(projection,  null, null, "_id", null);
//        final Cursor cursor = query(null, null, null, null, null);
        if (null == cursor) {
            return featureListMap;
        }

        MapContentProviderHelper map = DatabaseContext.getMapForLayer(this);
        if (null == map) {
            Log.d(TAG, "The map should extends MapContentProviderHelper or inherited");
            throw new IllegalArgumentException(
                    "The map should extends MapContentProviderHelper or inherited");
        }

        SQLiteDatabase db = map.getDatabase(true);

        while (cursor.moveToNext()) {
            final Feature feature1 = new Feature(cursor.getLong(0), fields);
            feature1.fromCursorWithoutGeometry(cursor);

            byte[] geomBlob = readLargeBlob(db,mPath.getName(),  feature1.getId() );
            if (geomBlob != null) {
                try {
                    feature1.setGeometry(GeoGeometryFactory.fromBlob(geomBlob));
                } catch (Exception ex){
                    cursor.close();
                    return featureListMap;
                }
            }
            featureListMap.put(feature1.getId(), feature1);
        }
        cursor.close();
        return featureListMap;
    }

    public static byte[] readLargeBlob(SQLiteDatabase db, String tableName, long rowId) {
        String sql = "SELECT " + FIELD_GEOM + " FROM " + tableName + " WHERE _id = ?";
        try (SQLiteStatement statement = db.compileStatement(sql)) {
            statement.bindLong(1, rowId);
            ParcelFileDescriptor descriptor;
            try { descriptor = statement.simpleQueryForBlobFileDescriptor(); }
            catch (SQLiteDoneException absent) { return null; }
            return descriptor == null ? null : readBlob(descriptor);
        }
    }

    static byte[] readBlob(ParcelFileDescriptor descriptor) {
        try (java.io.InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            long length = descriptor.getStatSize();
            if (length > 0 && length <= Integer.MAX_VALUE - 8) {
                // The SQLite BLOB descriptor is immutable. Avoid the growing byte stream
                // and its second full-size toByteArray copy on every MVT feature read.
                byte[] bytes = new byte[(int) length]; int used = 0;
                while (used < bytes.length) {
                    int count = input.read(bytes, used, bytes.length - used);
                    if (count < 0) break;
                    used += count;
                }
                return used == bytes.length ? bytes : java.util.Arrays.copyOf(bytes, used);
            }
            try (ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = input.read(buffer)) != -1) {
                bos.write(buffer, 0, bytesRead);
            }
            return bos.toByteArray();
            }
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }


    public final  Feature getFeature(long featureId){
        if (useNewLargeDataload)
            return getFeatureLargeData(featureId);
        else
            return getFeatureOldData(featureId);
    }

    /** A visit owns bounded attributes cursors and one BLOB statement; editor/sync reads stay independent. */
    void visitOriginalsForNativeRender(java.util.Iterator<Long> ids,
            com.nextgis.maplib.util.MapRuntimeDiagnostics.SqliteScope diagnostics,
            java.util.function.BooleanSupplier current,SqliteVectorFeatureReader.Visitor visitor) throws Exception {
        if(!ids.hasNext())return;
        if(!useNewLargeDataload) {
            while(ids.hasNext()) {
                if(Thread.currentThread().isInterrupted() || !current.getAsBoolean())
                    throw new java.util.concurrent.CancellationException("Obsolete SQLite original reader");
                visitor.beforeRead();
                Feature feature=getFeatureOldData(ids.next());
                if(feature==null || feature.getGeometry()==null)
                    throw new IOException("Incomplete indexed original feature read");
                visitor.accept(feature);
            }
            return;
        }
        if(diagnostics!=null)diagnostics.phase(com.nextgis.maplib.util.MapRuntimeDiagnostics.SqlitePhase.SQL_ATTRIBUTES);
        MapContentProviderHelper map=DatabaseContext.getMapForLayer(this);
        if(map==null)throw new IllegalStateException("Missing native original owner");
        SqliteVectorFeatureReader.visit(ids,SqliteVectorFeatureReader.sqlite(map.getDatabase(true),mPath.getName(),getFields()),
                current,diagnostics,visitor);
    }

    /** Same original read, with optional phase markers; no additional SQLite reads. */
    Feature getFeatureForNativeRender(long featureId,
            com.nextgis.maplib.util.MapRuntimeDiagnostics.SqliteScope diagnostics) {
        if (useNewLargeDataload) return getFeatureLargeData(featureId, diagnostics);
        // Kept explicit for a future legacy switch: this fallback is not a split BLOB/decode measurement.
        return getFeatureOldData(featureId);
    }

    public final  Feature getFeatureOldData(long featureId)
    {
        Cursor cursor = query(null, FIELD_ID + " = " + featureId, null, null, null);
        if (null == cursor) {
            return null;
        }

        Feature feature = null;
        if (cursor.moveToFirst()) {
            feature = new Feature(featureId, getFields());
            feature.fromCursor(cursor);
        }

        cursor.close();

        return feature;
    }

    public final  Feature getFeatureLargeData(long featureId)
    {
        return getFeatureLargeData(featureId, null);
    }

    private Feature getFeatureLargeData(long featureId,
            com.nextgis.maplib.util.MapRuntimeDiagnostics.SqliteScope diagnostics)
    {
        Feature feature = null;
        if (diagnostics != null) diagnostics.phase(com.nextgis.maplib.util.MapRuntimeDiagnostics.SqlitePhase.SQL_ATTRIBUTES);

        final List<Field> fields = getFields();
        String[] projection = new String[fields.size() +1] ; // only ID, but beter all fields exept  geom
        projection[0] = "_id";
        for (int i = 0; i < fields.size(); i++)
            projection[i+1] = "\"" + fields.get(i).getName() + "\"";

        Cursor cursor = query(projection,  FIELD_ID + " = " + featureId, null, null, null);
//        final Cursor cursor = query(null, null, null, null, null);


//        Cursor cursor = query(null, FIELD_ID + " = " + featureId, null, null, null);
        if (null == cursor) {
            return null;
        }

        if (cursor.moveToFirst()) {

            MapContentProviderHelper map = DatabaseContext.getMapForLayer(this);
            if (null == map) {
                Log.d(TAG, "The map should extends MapContentProviderHelper or inherited");
                throw new IllegalArgumentException(
                        "The map should extends MapContentProviderHelper or inherited");
            }

            SQLiteDatabase db = map.getDatabase(true);


            feature = new Feature(cursor.getLong(0), fields);
            feature.fromCursorWithoutGeometry(cursor);

            if (diagnostics != null) diagnostics.phase(com.nextgis.maplib.util.MapRuntimeDiagnostics.SqlitePhase.BLOB_READ);
            byte[] geomBlob = readLargeBlob(db,mPath.getName(),  feature.getId() );
            if (geomBlob != null) {
                if (diagnostics != null) {
                    diagnostics.count(com.nextgis.maplib.util.MapRuntimeDiagnostics.SqliteCount.BLOB_BYTES, geomBlob.length);
                    diagnostics.phase(com.nextgis.maplib.util.MapRuntimeDiagnostics.SqlitePhase.GEOMETRY_DECODE);
                }
                try {
                    feature.setGeometry(GeoGeometryFactory.fromBlob(geomBlob));
                } catch (Exception ex){
                    return null;
                }
            }
//            feature = new Feature(featureId, getFields());
//            feature.fromCursor(cursor);
        }
        cursor.close();
        return feature;
    }


    public Feature getFeatureWithAttaches(long featureId)
    {
        Feature feature = getFeature(featureId);

        if (null != feature) {
            feature.addAttachments(getAttachMap("" + feature.getId()));
        }

        return feature;
    }


    public Cursor queryFirstTempFeatureFlags()
    {
        // TODO: move work with temp features into VectorLayer
        return null;
    }


    public Cursor queryFirstTempAttachFlags()
    {
        // TODO: move work with temp features into VectorLayer
        return null;
    }


    public Feature getNewTempFeature()
    {
        Feature feature = new Feature(NOT_FOUND, getFields());
        Uri uri = insertTempFeature(feature);

        if (uri == null) {
            return null;
        }

        long featureId = Long.parseLong(uri.getLastPathSegment());
        feature.setId(featureId);

        return feature;
    }


    public AttachItem getNewTempAttach(Feature feature)
    {
        long featureId = feature.getId();
        AttachItem attachItem = new AttachItem("" + NOT_FOUND, "", "", "");
        Uri uri = insertTempAttach(featureId, attachItem);

        if (uri == null) {
            return null;
        }

        String attachId = uri.getLastPathSegment();
        attachItem = getAttach("" + featureId, attachId);
        feature.addAttachment(attachItem);

        return attachItem;
    }


    public boolean insertAttachFile(
            long featureId,
            long attachId,
            InputStream inputStream)
    {
        Uri uri = Uri.parse("content://" + mAuthority + "/" + mPath.getName() +
                "/" + featureId + "/" + Constants.URI_ATTACH + "/" + attachId);
        try {
            OutputStream attachOutStream = mContext.getContentResolver().openOutputStream(
                    com.nextgis.maplib.util.SyncWorkspaceSession.bindUri(this, uri));
            if (attachOutStream != null) {
                FileUtil.copy(inputStream, attachOutStream);
                attachOutStream.close();
            }

        } catch (IOException e) {
            Log.d(TAG, "create attach file failed, " + e.getLocalizedMessage());
            return false;
        }

        return true;
    }


    protected Uri insertTempFeature(Feature feature)
    {
        Uri uri = Uri.parse("content://" + mAuthority + "/" + mPath.getName());

        uri = uri.buildUpon()
                .appendQueryParameter(URI_PARAMETER_TEMP, Boolean.TRUE.toString())
                .build();

        Uri result = insert(uri, feature.getContentValues(false));

        if (result == null) {
            Log.d(TAG, "insert feature failed");
            return null;
        }

        return result;
    }


    protected Uri insertTempAttach(
            long featureId,
            AttachItem attachItem)
    {
        Uri uri = Uri.parse("content://" + mAuthority + "/" + mPath.getName() +
                "/" + featureId + "/" + Constants.URI_ATTACH);

        uri = uri.buildUpon()
                .appendQueryParameter(URI_PARAMETER_TEMP, Boolean.TRUE.toString())
                .build();

        Uri result = insert(uri, attachItem.getContentValues(false));

        if (result == null) {
            Log.d(TAG, "insert attach failed");
            return null;
        }

        return result;
    }


    public int updateFeatureWithFlags(Feature feature)
    {
        boolean tempFlag = hasFeatureTempFlag(feature.getId());
        boolean notSyncFlag = hasFeatureNotSyncFlag(feature.getId());

        if (!tempFlag && !notSyncFlag) {
            return 0;
        }

        String layerPathName = mPath.getName();

        Uri uri =
                Uri.parse("content://" + mAuthority + "/" + layerPathName + "/" + feature.getId());

        if (tempFlag) {
            uri = uri.buildUpon()
                    .appendQueryParameter(URI_PARAMETER_TEMP, Boolean.TRUE.toString())
                    .build();
        }

        if (notSyncFlag) {
            uri = uri.buildUpon()
                    .appendQueryParameter(URI_PARAMETER_NOT_SYNC, Boolean.TRUE.toString())
                    .build();
        }

        return update(uri, feature.getContentValues(false), null, null);
    }


    public int updateAttachWithFlags(
            Feature feature,
            AttachItem attachItem)
    {
        String layerPathName = mPath.getName();
        long featureIdL = feature.getId();
        long attachIdL = Long.parseLong(attachItem.getAttachId());

        boolean tempFlag = hasAttachTempFlag(featureIdL, attachIdL);
        boolean notSyncFlag = hasAttachNotSyncFlag(featureIdL, attachIdL);

        if (!tempFlag && !notSyncFlag) {
            return 0;
        }

        Uri uri = Uri.parse("content://" + mAuthority + "/" + layerPathName + "/" + featureIdL + "/"
                + Constants.URI_ATTACH + "/" + attachIdL);

        if (tempFlag) {
            uri = uri.buildUpon()
                    .appendQueryParameter(URI_PARAMETER_TEMP, Boolean.TRUE.toString())
                    .build();
        }

        if (notSyncFlag) {
            uri = uri.buildUpon()
                    .appendQueryParameter(URI_PARAMETER_NOT_SYNC, Boolean.TRUE.toString())
                    .build();
        }

        return update(uri, attachItem.getContentValues(false), null, null);
    }


    public int updateAttach(Feature feature, AttachItem attachItem) {
        String layerPathName = mPath.getName();
        long featureIdL = feature.getId();
        long attachIdL = Long.parseLong(attachItem.getAttachId());
        Uri uri = Uri.parse("content://" + mAuthority + "/" + layerPathName + "/" + featureIdL + "/" + Constants.URI_ATTACH + "/" + attachIdL);
        return update(uri, attachItem.getContentValues(false), null, null);
    }


    public int updateFeature(Feature feature) {
        String layerPathName = mPath.getName();
        Uri uri = Uri.parse("content://" + mAuthority + "/" + layerPathName + "/" + feature.getId());
        return update(uri, feature.getContentValues(false), null, null);
    }


    public int updateFeatureWithAttachesWithFlags(Feature feature)
    {
        int res = updateFeatureWithFlags(feature);

        long featureIdL = feature.getId();

        Map<String, AttachItem> attaches = getAttachMap("" + featureIdL);
        if (null != attaches) {
            for (AttachItem attachItem : attaches.values()) {
                res += updateAttachWithFlags(feature, attachItem);
            }
        }

        return res;
    }


    public int updateFeatureWithAttaches(Feature feature) {
        int res = updateFeature(feature);
        long featureIdL = feature.getId();

        Map<String, AttachItem> attaches = getAttachMap("" + featureIdL);
        if (null != attaches)
            for (AttachItem attachItem : attaches.values())
                res += updateAttach(feature, attachItem);

        return res;
    }


    public int deleteAttachWithFlags(
            long featureId,
            long attachId)
    {
        boolean tempFlag = hasAttachTempFlag(featureId, attachId);
        boolean notSyncFlag = hasAttachNotSyncFlag(featureId, attachId);

        if (!tempFlag && !notSyncFlag) {
            return 0;
        }

        Uri uri = Uri.parse(
                "content://" + mAuthority + "/" + mPath.getName() + "/" + featureId + "/"
                        + Constants.URI_ATTACH + "/" + attachId);

        if (tempFlag) {
            uri = uri.buildUpon()
                    .appendQueryParameter(URI_PARAMETER_TEMP, Boolean.FALSE.toString())
                    .build();
        }

        if (notSyncFlag) {
            uri = uri.buildUpon()
                    .appendQueryParameter(URI_PARAMETER_NOT_SYNC, Boolean.FALSE.toString())
                    .build();
        }

        return delete(uri, null, null);
    }


    public void deleteAllTempFeatures()
    {
        String layerPathName = mPath.getName();

        while (true) {
            Cursor cursor = queryFirstTempFeatureFlags();
            Long featureId;

            if (null != cursor) {
                int featureIdColumn = cursor.getColumnIndex(Constants.FIELD_FEATURE_ID);
                featureId = cursor.getLong(featureIdColumn);
                cursor.close();
            } else {
                break;
            }

            // delete all feature's attaches
            Uri uri = Uri.parse(
                    "content://" + mAuthority + "/" + layerPathName + "/" + featureId + "/"
                            + URI_ATTACH);
            uri = uri.buildUpon()
                    .appendQueryParameter(URI_PARAMETER_TEMP, Boolean.FALSE.toString())
                    .build();
            delete(uri, null, null);

            // delete feature
            uri = Uri.parse("content://" + mAuthority + "/" + layerPathName + "/" + featureId);
            uri = uri.buildUpon()
                    .appendQueryParameter(URI_PARAMETER_TEMP, Boolean.FALSE.toString())
                    .build();
            delete(uri, null, null);
        }
    }


    public void deleteAllFeatures(IProgressor progressor)
    {
        String layerPathName = mPath.getName();
        List<Long> ids = queryAllFeatureIdsFromDb();
        if (progressor != null)
            progressor.setMax(ids.size());
        int c = 0;

        for (Long id : ids) {
            if (progressor != null) {
                progressor.setValue(c++);

                if (progressor.isCanceled())
                    break;
            }

            // delete all feature's attaches
            Uri uri = Uri.parse("content://" + mAuthority + "/" + layerPathName + "/" + id + "/" + URI_ATTACH);
            uri = uri.buildUpon().appendQueryParameter(URI_PARAMETER_TEMP, Boolean.FALSE.toString()).build();
            delete(uri, null, null);

            // delete feature
            uri = Uri.parse("content://" + mAuthority + "/" + layerPathName + "/" + id);
            uri = uri.buildUpon().appendQueryParameter(URI_PARAMETER_TEMP, Boolean.FALSE.toString()).build();
            delete(uri, null, null);
        }
    }


    public void deleteAllTempAttaches()
    {
        String layerPathName = mPath.getName();

        while (true) {
            Cursor cursor = queryFirstTempAttachFlags();
            Long featureId, attachId;

            if (null != cursor) {
                int featureIdColumn = cursor.getColumnIndex(Constants.FIELD_FEATURE_ID);
                int attachIdColumn = cursor.getColumnIndex(Constants.FIELD_ATTACH_ID);
                featureId = cursor.getLong(featureIdColumn);
                attachId = cursor.getLong(attachIdColumn);
                cursor.close();
            } else {
                break;
            }

            Uri uri = Uri.parse(
                    "content://" + mAuthority + "/" + layerPathName + "/" + featureId + "/"
                            + Constants.URI_ATTACH + "/" + attachId);
            uri = uri.buildUpon()
                    .appendQueryParameter(URI_PARAMETER_TEMP, Boolean.FALSE.toString())
                    .build();
            delete(uri, null, null);
        }
    }


    public void deleteAllTemps()
    {
        deleteAllTempAttaches();
        deleteAllTempFeatures();

        deleteAllTempAttachesFlags();
        deleteAllTempFeaturesFlags();
    }


    public int deleteAllTempFeaturesFlags()
    {
        // TODO: move work with temp features into VectorLayer
        return 0;
    }


    public int deleteAllTempAttachesFlags()
    {
        // TODO: move work with temp features into VectorLayer
        return 0;
    }


    public boolean hasFeatureTempFlag(long featureId)
    {
        // TODO: move work with temp features into VectorLayer
        return false;
    }


    public boolean hasFeatureNotSyncFlag(long featureId)
    {
        return false;
    }


    public boolean hasAttachTempFlag(
            long featureId,
            long attachId)
    {
        // TODO: move work with temp features into VectorLayer
        return false;
    }


    public boolean hasAttachNotSyncFlag(
            long featureId,
            long attachId)
    {
        return false;
    }


    public long setFeatureTempFlag(
            long featureId,
            boolean flag)
    {
        // TODO: move work with temp features into VectorLayer
        return 0;
    }


    public long setFeatureNotSyncFlag(
            long featureId,
            boolean flag)
    {
        return 0;
    }


    public long setAttachTempFlag(
            long featureId,
            long attachId,
            boolean flag)
    {
        // TODO: move work with temp features into VectorLayer
        return 0;
    }


    public long setAttachNotSyncFlag(
            long featureId,
            long attachId,
            boolean flag)
    {
        return 0;
    }


    public long setAttachesTempFlag(
            long featureId,
            boolean flag)
    {
        Map<String, AttachItem> attachMap = getAttachMap("" + featureId);
        if (null == attachMap) {
            return 0;
        }

        Set<String> attachIds = attachMap.keySet();
        long res = 0;

        for (String attachId : attachIds) {
            res += setAttachTempFlag(featureId, Long.parseLong(attachId), flag);
        }

        return res;
    }


    public long setAttachesNotSyncFlag(
            long featureId,
            boolean flag)
    {
        Map<String, AttachItem> attachMap = getAttachMap("" + featureId);
        if (null == attachMap) {
            return 0;
        }

        Set<String> attachIds = attachMap.keySet();
        long res = 0;

        for (String attachId : attachIds) {
            res += setAttachNotSyncFlag(featureId, Long.parseLong(attachId), flag);
        }

        return res;
    }


    public long setFeatureWithAttachesTempFlag(
            Feature feature,
            boolean flag)
    {
        return setFeatureWithAttachesTempFlag(feature.getId(), flag);
    }


    public long setFeatureWithAttachesTempFlag(
            long featureId,
            boolean flag)
    {
        return setFeatureTempFlag(featureId, flag) + setAttachesTempFlag(featureId, flag);
    }


    public long setFeatureWithAttachesNotSyncFlag(
            Feature feature,
            boolean flag)
    {
        return setFeatureWithAttachesNotSyncFlag(feature.getId(), flag);
    }


    public long setFeatureWithAttachesNotSyncFlag(
            long featureId,
            boolean flag)
    {
        return setFeatureNotSyncFlag(featureId, flag) + setAttachesNotSyncFlag(featureId, flag);
    }


    public SharedPreferences getPreferences()
    {
        return mContext.getSharedPreferences(getPath().getName(), Context.MODE_PRIVATE);
    }


    public void setLocked(boolean state)
    {
        mIsLocked = state;
    }


    public boolean isLocked()
    {
        return mIsLocked || isReservedForWalk();
    }

    public boolean isReservedForWalk() {
        Context app = mContext.getApplicationContext();
        return app instanceof IGISApplication && ((IGISApplication) app).isLayerReservedForWalk(getId());
    }

    public void toNGW(Long id, String account, int syncType, Pair<Integer, Integer> ver) {
        if (id != null && id != NOT_FOUND) {
            mLayerType = Constants.LAYERTYPE_NGW_VECTOR;
            try {
                JSONObject rootConfig = toJSON();
                if (ver != null) {
                    rootConfig.put(NGWVectorLayer.JSON_NGW_VERSION_MAJOR_KEY, ver.first);
                    rootConfig.put(NGWVectorLayer.JSON_NGW_VERSION_MINOR_KEY, ver.second);
                }

                rootConfig.put(NGWVectorLayer.JSON_ACCOUNT_KEY, account);
                rootConfig.put(Constants.JSON_ID_KEY, id);
                rootConfig.put(NGWVectorLayer.JSON_SYNC_TYPE_KEY, syncType);
                rootConfig.put(NGWVectorLayer.JSON_NGWLAYER_TYPE_KEY, Connection.NGWResourceTypeVectorLayer);
                FileUtil.writeToFile(getFileName(), rootConfig.toString());
                MapBase map = MapDrawable.getInstance();
                map.clearLayers();
                ((MapDrawable)map).clearMaplLibreMap();
                ((MapDrawable)map).loadMarkersTopPart();
                map.load();
                new Sync().executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
            } catch (IOException | JSONException ignored) {
                HyperLog.w(Constants.TAG, "VectorLayer.toNGWLayer: " + ignored.getMessage(), ignored);
            }
        }
    }

    public void toVectorLayer(Long id) {
        if (id != null && id != NOT_FOUND) {
            mLayerType = Constants.LAYERTYPE_LOCAL_VECTOR;
            try {
                JSONObject rootConfig = toJSON();
                rootConfig.put(NGWVectorLayer.JSON_ACCOUNT_KEY, "");
                rootConfig.put(Constants.JSON_ID_KEY, id);
                rootConfig.put(NGWVectorLayer.JSON_SYNC_TYPE_KEY, 0);
                rootConfig.put(NGWVectorLayer.JSON_NGWLAYER_TYPE_KEY, Connection.NGWResourceTypeVectorLayer);
                FileUtil.writeToFile(getFileName(), rootConfig.toString());
                MapBase map = MapDrawable.getInstance();
                map.load();
                //new Sync().execute();
            } catch (IOException | JSONException ignored) {
                HyperLog.w(Constants.TAG, "VectorLayer.toVectorLayer: " + ignored.getMessage(), ignored);
            }
        }
    }

    class Sync extends AsyncTask<Void, Void, Void> {
        protected Void doInBackground(Void... params) {
            try {
                NGWVectorLayer layer = (NGWVectorLayer) MapDrawable.getInstance().getLayerByPathName(getPath().getName());
                FeatureChanges.initialize(layer.getChangeTableName());
                FeatureAttachments.initialize(layer.getAttachmentsTableName());
                List<Long> ids = queryAllFeatureIdsFromDb();
                Collections.sort(ids);
                for (Long id : ids) {
                    Feature feature = getFeatureWithAttaches(id);
                    layer.addChange(feature.getId(), CHANGE_OPERATION_NEW);
                    Map<String, AttachItem> attaches = feature.getAttachments();
                    for (AttachItem attach : attaches.values())
                        layer.addChange(feature.getId(), Long.parseLong(attach.getAttachId()), CHANGE_OPERATION_NEW);
                }

                Pair<Integer, Integer> ver = NGWUtil.getNgwVersion(mContext, layer.getAccountName());


                ((IGISApplication)getContext().getApplicationContext()).startCreateNGWLayerSync(
                        layer.getPath().toString());

                //layer.sync(mAuthority, ver, new SyncResult());
            } catch (Exception ignored) {
                Log.e("NGW", "send to ngw sync ERROR!!!!");
                Log.e("NGW", ignored.getMessage());
            }

            return null;
        }
    }
}
