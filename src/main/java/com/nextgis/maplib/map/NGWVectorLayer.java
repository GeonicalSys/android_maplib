/*
 * Project:  NextGIS Mobile
 * Purpose:  Mobile GIS for Android.
 * Author:   Dmitry Baryshnikov (aka Bishop), bishop.dev@gmail.com
 * Author:   NikitaFeodonit, nfeodonit@yandex.com
 * Author:   Stanislav Petriakov, becomeglory@gmail.com
 * *****************************************************************************
 * Copyright (c) 2015-2021 NextGIS, info@nextgis.com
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
import android.content.SyncResult;
import android.database.Cursor;
import android.os.SystemClock;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;
import com.nextgis.maplib.datasource.ngw.CollectorProjectCompositionSync;
import android.database.sqlite.SQLiteException;
import android.net.Uri;
import android.text.TextUtils;
import android.util.JsonReader;
import android.util.Log;
import android.util.Pair;

import com.hypertrack.hyperlog.HyperLog;
import com.nextgis.maplib.R;
import com.nextgis.maplib.api.IGISApplication;
import com.nextgis.maplib.api.INGWLayer;
import com.nextgis.maplib.api.IProgressor;
import com.nextgis.maplib.datasource.Feature;
import com.nextgis.maplib.datasource.Field;
import com.nextgis.maplib.datasource.GeoGeometry;
import com.nextgis.maplib.datasource.GeoGeometryFactory;
import com.nextgis.maplib.datasource.ngw.Connection;
import com.nextgis.maplib.datasource.ngw.SyncAdapter;
import com.nextgis.maplib.util.AccountUtil;
import com.nextgis.maplib.util.FieldTrace;
import com.nextgis.maplib.util.SyncWorkspaceSession;
import com.nextgis.maplib.util.AttachItem;
import com.nextgis.maplib.util.Constants;
import com.nextgis.maplib.util.DatabaseContext;
import com.nextgis.maplib.util.ExistFeatureResult;
import com.nextgis.maplib.util.NgwFeatureCountParser;
import com.nextgis.maplib.util.NgwPullDecision;
import com.nextgis.maplib.util.NgwSyncNoneReloadDecision;
import com.nextgis.maplib.util.NgwSnapshotCheckpoint;
import com.nextgis.maplib.util.NgwSyncIo;
import com.nextgis.maplib.util.NgwServerPass;
import com.nextgis.maplib.util.UploadOperationJournal;
import com.nextgis.maplib.util.UploadRecoveryJournal;
import com.nextgis.maplib.util.LegacyUploadStore;
import com.nextgis.maplib.util.LegacyUploadLinks;
import com.nextgis.maplib.util.NgwFeatureData;
import com.nextgis.maplib.util.UploadTransactionJournal;
import com.nextgis.maplib.util.UploadAttachmentRemap;
import com.nextgis.maplib.util.LayerDatabaseTransaction;
import com.nextgis.maplib.util.NgwSyncResourceBudget;
import com.nextgis.maplib.util.NgwFeatureBudgetReader;
import com.nextgis.maplib.util.NgwSyncProgress;
import com.nextgis.maplib.util.NgwSyncTrace;
import com.nextgis.maplib.util.DistrictFilterUtil;
import com.nextgis.maplib.util.FeatureAttachments;
import com.nextgis.maplib.util.FeatureChanges;
import com.nextgis.maplib.util.FileUtil;
import com.nextgis.maplib.util.GeoConstants;
import com.nextgis.maplib.util.HttpResponse;
import com.nextgis.maplib.util.NGException;
import com.nextgis.maplib.util.NGWUtil;
import com.nextgis.maplib.util.LayerConfigDiff;
import com.nextgis.maplib.util.LayerConfigUtil;
import com.nextgis.maplib.util.LisaHistoryFields;
import com.nextgis.maplib.util.NGWLayerSchemaCompat;
import com.nextgis.maplib.util.NetworkUtil;
import com.nextgis.maplib.util.ProdLogUtil;
import com.nextgis.maplib.util.NgwFeatureGeometryValidator;
import com.nextgis.maplib.util.ProgressBufferedInputStream;
import com.nextgis.maplib.util.RemoteAttachmentSyncPolicy;
import com.nextgis.maplib.util.SettingsConstants;
import com.nextgis.maplib.util.SyncResultUtil;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.SocketException;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

import static com.nextgis.maplib.datasource.ngw.Connection.NGWResourceTypePostgisLayer;
import static com.nextgis.maplib.util.Constants.CHANGE_OPERATION_ATTACH;
import static com.nextgis.maplib.util.Constants.CHANGE_OPERATION_TEMP;
import static com.nextgis.maplib.util.Constants.FIELD_ATTACH_ID;
import static com.nextgis.maplib.util.Constants.FIELD_ATTACH_OPERATION;
import static com.nextgis.maplib.util.Constants.FIELD_FEATURE_ID;
import static com.nextgis.maplib.util.Constants.FIELD_ID;
import static com.nextgis.maplib.util.Constants.FIELD_OPERATION;
import static com.nextgis.maplib.util.Constants.MESSAGE_ALERT_INTENT;
import static com.nextgis.maplib.util.Constants.MESSAGE_EXTRA;
import static com.nextgis.maplib.util.Constants.MESSAGE_TITLE_EXTRA;
import static com.nextgis.maplib.util.Constants.MIN_LOCAL_FEATURE_ID;
import static com.nextgis.maplib.util.Constants.TAG;
import static com.nextgis.maplib.util.Constants.URI_ATTACH;
import static com.nextgis.maplib.util.Constants.URI_CHANGES;
import static com.nextgis.maplib.util.MapUtil.convertTime;
import static com.nextgis.maplib.util.NGWUtil.appendix;
import static com.nextgis.maplib.util.NetworkUtil.configureSSLdefault;
import static com.nextgis.maplib.util.NetworkUtil.getUserAgent;


public class NGWVectorLayer
        extends VectorLayer
        implements INGWLayer
{
    protected static final String JSON_ACCOUNT_KEY           = "account";
    protected static final String JSON_NGW_VERSION_MAJOR_KEY = "ngw_version_major";
    protected static final String JSON_NGW_VERSION_MINOR_KEY = "ngw_version_minor";
    protected static final String JSON_SYNC_TYPE_KEY         = "sync_type";
    protected static final String JSON_NGWLAYER_TYPE_KEY     = "ngw_layer_type";
    protected static final String JSON_SERVERWHERE_KEY       = "server_where";
    protected static final String JSON_TRACKED_KEY           = "tracked";
    protected static final String JSON_SYNC_DIRECTION_KEY    = "sync_direction";
    protected static final String JSON_LAYER_ORIGIN_KEY      = "layer_origin";

    protected static final int TYPE_CHANGES_TABLE     = 125;
    protected static final int TYPE_CHANGES_FEATURE   = 126;
    protected static final int TYPE_CHANGES_ATTACH    = 127;
    protected static final int TYPE_CHANGES_ATTACH_ID = 128;

    /** Limits progressor calls during bulk fill (every N features or after min interval). */
    private static final int NGW_FILL_PROGRESS_FEATURE_STEP = 50;
    private static final long NGW_FILL_PROGRESS_MIN_INTERVAL_MS = 250L;
    /**
     * Commit SQLite writes every N features so other threads (map/UI) can read the DB instead of
     * blocking on one multi‑minute transaction while streaming NGW JSON into {@link #createFeatureBatch}.
     */
    private static final int NGW_FILL_SQL_TX_BATCH = 250;
    private static final int NGW_SYNC_PULL_MAX_ATTEMPTS = 3;
    private static final long NGW_SYNC_PULL_RETRY_DELAY_MS = 1200L;
    private static final String NGW_SYNC_SNAPSHOT_FILE_PREFIX = ".ngw-sync-snapshot-";
    private static final int NGW_SYNC_INVALID_FEATURE_LOG_LIMIT = 20;
    private transient boolean mDeferTransientPullFailureAccounting;
    private transient boolean mLastSyncHadTransientPullFailure;
    private static final class QueuedMutation {
        final com.nextgis.maplib.util.UploadOperationJournal.Entry receipt;
        int httpStatus = -1;
        boolean finalRequestStarted, attachmentImplementationEntered;
        QueuedMutation(com.nextgis.maplib.util.UploadOperationJournal.Entry receipt) { this.receipt = receipt; }
    }
    private final ThreadLocal<QueuedMutation> mQueuedMutation = new ThreadLocal<>();

    private static final class FeaturePushResult {
        final boolean success;
        final long remoteFeatureId, localFeatureId;

        FeaturePushResult(boolean success, long remoteFeatureId, long localFeatureId) {
            this.success = success;
            this.remoteFeatureId = remoteFeatureId;
            this.localFeatureId = localFeatureId;
        }

        static FeaturePushResult failed() {
            return new FeaturePushResult(false, Constants.NOT_FOUND, Constants.NOT_FOUND);
        }

        static FeaturePushResult success(long remoteFeatureId, long localFeatureId) {
            return new FeaturePushResult(true, remoteFeatureId, localFeatureId);
        }
    }

    protected static final int DIRECTION_TO = 1;
    protected static final int DIRECTION_FROM = 2;
    protected static final int DIRECTION_BOTH = 3;

    protected static boolean mIsAddedToUriMatcher = false;

    protected NetworkUtil mNet;

    protected int mNgwVersionMajor = Constants.NOT_FOUND;
    protected int mNgwVersionMinor = Constants.NOT_FOUND;

    protected String mAccountName;
    protected long   mRemoteId;
    protected int    mSyncType;
    private static final String POLICY_KEY = "webgis_sync_required";
    private boolean mSyncRequired;
    private boolean mWriteDenied;

    public boolean isSyncRequired() { return mSyncRequired; }

    public void applyWritePermission(boolean allowed) {
        mWriteDenied = !allowed;
        if (!allowed) mSyncDirection = DIRECTION_FROM;
    }
    protected int    mNGWLayerType;
    protected int    mCRS = GeoConstants.CRS_WEB_MERCATOR;
    protected String mServerWhere;
    protected boolean mTracked;
    protected int mSyncDirection = DIRECTION_BOTH; //1 - to server only, 2 - from server only, 3 - both directions
    protected LayerOriginMetadata mLayerOriginMetadata;
    // Runtime proof from authoritative resource metadata; never trust a mobile config for this.
    private volatile LisaHistoryFields mVerifiedLisaHistory;
    private volatile boolean mLisaHistoryMetadataAvailable;
    //check where to sync on GSM/WI-FI for data/attachments

    /** Log SQLite error text once per getChangesFromServer when createNewFeature insert fails. */
    private boolean mLoggedCreateInsertSqlError;

    /** True when {@link #mServerWhere} was set from parent {@link LayerGroup} district filter (runtime only). */
    private transient boolean mDistrictFilterActive;
    private transient String mAppliedDistrict;
    private transient String mConfiguredWhere;

    private boolean belongsToProject(Feature feature) throws NGException {
        if (!mDistrictFilterActive) return true;
        Object field = feature == null ? null : feature.getFieldValue(DistrictFilterUtil.DISTRICT_FIELD_KEY);
        if (!(field instanceof String) || !((String)field).contains(mAppliedDistrict))
            throw new NGException(getContext().getString(R.string.error_download_data));
        return DistrictFilterUtil.containsDistrict(field, mAppliedDistrict);
    }
    private transient Sync01Shadow.Hint mSync01Hint;

    /**
     * District from import {@link LayerGroup} during fill, before the layer is attached to the group.
     */
    private transient String mCollectorDistrictOverride;

    public static final String LOG_DISTRICT_FILTER = "DistrictFilter";

    public NGWVectorLayer(
            Context context,
            File path)
    {
        super(context, path);

        if (null == mNet) {
            mNet = new NetworkUtil(context);
        }

        mSyncType = Constants.SYNC_NONE;
        mLayerType = Constants.LAYERTYPE_NGW_VECTOR;
        mNGWLayerType = Connection.NGWResourceTypeNone;

        if (!mIsAddedToUriMatcher) {
            // get changes for all rows
            mUriMatcher.addURI(mAuthority, "*/" + URI_CHANGES, TYPE_CHANGES_TABLE);

            // get changes for single row
            mUriMatcher.addURI(mAuthority, "*/" + URI_CHANGES + "/#", TYPE_CHANGES_FEATURE);

            //get changes for all attaches of row
            mUriMatcher.addURI(
                    mAuthority, "*/" + URI_CHANGES + "/#/" + URI_ATTACH, TYPE_CHANGES_ATTACH);

            //get changes for single attach by id
            mUriMatcher.addURI(mAuthority, "*/" + URI_CHANGES + "/#/" + URI_ATTACH + "/#",
                    TYPE_CHANGES_ATTACH_ID);

            mIsAddedToUriMatcher = true;
        }
    }


    @Override
    public String getAccountName()
    {
        return mAccountName;
    }


    @Override
    public void setAccountName(String accountName)
    {
        if (!java.util.Objects.equals(mAccountName, accountName)) {
            mVerifiedLisaHistory = null;
        }
        mAccountName = accountName;
        setAccountCacheData();
    }


    @Override
    public long getRemoteId()
    {
        return mRemoteId;
    }


    public String getRemoteUrl()
    {
        try {
            AccountUtil.AccountData accountData = AccountUtil.getAccountData(mContext, mAccountName);
            return NGWUtil.getResourceUrl(accountData.url, mRemoteId);
        } catch (IllegalStateException e) {
            return null;
        }
    }


    @Override
    public void setRemoteId(long remoteId)
    {
        if (mRemoteId != remoteId) {
            mVerifiedLisaHistory = null;
        }
        mRemoteId = remoteId;
    }


    public String getServerWhere()
    {
        return mServerWhere;
    }


    public void setServerWhere(String serverWhere)
    {
        if (mDistrictFilterActive) mConfiguredWhere = serverWhere;
        else mServerWhere = serverWhere;
    }

    public LayerOriginMetadata getLayerOriginMetadata() {
        return mLayerOriginMetadata;
    }

    /**
     * Collector architecture foundation.
     *
     * Persisted layer ownership is consumed by future Collector composition/form/tile sync. Keep
     * this metadata even when current layer data sync only needs account + remote id.
     */
    public void setLayerOriginMetadata(LayerOriginMetadata layerOriginMetadata) {
        mLayerOriginMetadata = layerOriginMetadata;
    }

    public boolean isDistrictFilterActive() {
        return mDistrictFilterActive;
    }

    /**
     * During collector import fill the layer is not yet in {@link LayerGroup}; pass district explicitly.
     */
    public void setCollectorDistrictOverride(String collectorDistrict) {
        mCollectorDistrictOverride = TextUtils.isEmpty(collectorDistrict)
                ? null
                : collectorDistrict.trim();
    }

    /**
     * Opt-in collector district filter from parent {@link LayerGroup#getCollectorDistrict()}.
     *
     * @return {@code true} if {@code fld_district__like=} filter is active for this fill/pull
     */
    protected boolean applyDistrictFilterFromProjectGroup() {
        String district = mCollectorDistrictOverride;
        final String districtSource;
        if (!TextUtils.isEmpty(district)) {
            districtSource = "fill override";
        } else {
            district = LayerGroup.findCollectorDistrict(this);
            districtSource = TextUtils.isEmpty(district) ? "none" : "parent group";
        }
        HyperLog.d(Constants.TAG, LOG_DISTRICT_FILTER + " layer=\"" + getName() + "\" remoteId=" + mRemoteId
                + " districtSource=" + districtSource
                + " district=" + (TextUtils.isEmpty(district) ? "<empty>" : district)
                + " ngwLayerType=" + mNGWLayerType
                + " vectorType=" + Connection.NGWResourceTypeVectorLayer
                + " postgisType=" + NGWResourceTypePostgisLayer);

        DistrictFilterUtil.Decision decision = DistrictFilterUtil.resolveDistrictFilter(
                mNGWLayerType, mFields, district);
        mCollectorDistrictOverride = null;
        if (mDistrictFilterActive) mServerWhere = mConfiguredWhere;
        mConfiguredWhere = mServerWhere;
        mAppliedDistrict = decision.active ? district.trim() : null;
        mDistrictFilterActive = decision.active;
        if (!decision.active) {
            HyperLog.d(Constants.TAG, LOG_DISTRICT_FILTER + " OFF: " + decision.inactiveReason);
            return false;
        }
        mServerWhere = TextUtils.isEmpty(mConfiguredWhere) ? decision.serverWhere
                : mConfiguredWhere + "&" + decision.serverWhere;
        mTracked = false;
        HyperLog.d(Constants.TAG, LOG_DISTRICT_FILTER + " ON serverWhere=" + mServerWhere + " mTracked=false");
        return true;
    }


    public String getChangeTableName()    {
        return mPath.getName() + Constants.CHANGES_NAME_POSTFIX;
    }


    public String getAttachmentsTableName()    {
        return mPath.getName() + Constants.ATTACHMENTS_NAME_POSTFIX;
    }

    @Override
    public JSONObject toJSON()
            throws JSONException
    {
        JSONObject rootConfig = super.toJSON();
        rootConfig.put(JSON_NGW_VERSION_MAJOR_KEY, mNgwVersionMajor);
        rootConfig.put(JSON_NGW_VERSION_MINOR_KEY, mNgwVersionMinor);
        rootConfig.put(JSON_ACCOUNT_KEY, mAccountName);
        rootConfig.put(Constants.JSON_ID_KEY, mRemoteId);
        rootConfig.put(JSON_SYNC_TYPE_KEY, mSyncType);
        rootConfig.put(POLICY_KEY, mSyncRequired);
        rootConfig.put("webgis_write_denied", mWriteDenied);
        rootConfig.put(JSON_NGWLAYER_TYPE_KEY, mNGWLayerType);
        rootConfig.put(JSON_SERVERWHERE_KEY, mDistrictFilterActive ? mConfiguredWhere : mServerWhere);
        rootConfig.put(JSON_TRACKED_KEY, mTracked);
        rootConfig.put(GeoConstants.GEOJSON_CRS, mCRS);
        rootConfig.put(JSON_SYNC_DIRECTION_KEY, mSyncDirection);
        if (mLayerOriginMetadata != null) {
            rootConfig.put(JSON_LAYER_ORIGIN_KEY, mLayerOriginMetadata.toJSON());
        }

        return rootConfig;
    }


    @Override
    public void fromJSON(JSONObject jsonObject)
            throws JSONException, SQLiteException
    {
        readConfiguration(jsonObject, false);
    }

    private void readConfiguration(JSONObject jsonObject, boolean published) throws JSONException {
        mVerifiedLisaHistory = null;
        super.fromJSON(jsonObject);

        mTracked = jsonObject.optBoolean(JSON_TRACKED_KEY);
        mCRS = jsonObject.optInt(GeoConstants.GEOJSON_CRS, GeoConstants.CRS_WEB_MERCATOR);
        if (jsonObject.has(JSON_NGW_VERSION_MAJOR_KEY)) {
            mNgwVersionMajor = jsonObject.getInt(JSON_NGW_VERSION_MAJOR_KEY);
        }
        if (jsonObject.has(JSON_NGW_VERSION_MINOR_KEY)) {
            mNgwVersionMinor = jsonObject.getInt(JSON_NGW_VERSION_MINOR_KEY);
        }

        setAccountName(jsonObject.optString(JSON_ACCOUNT_KEY));

        mRemoteId = jsonObject.optLong(Constants.JSON_ID_KEY);
        mSyncType = jsonObject.optInt(JSON_SYNC_TYPE_KEY, Constants.SYNC_NONE);
        // Do not use Constants.LAYERTYPE_NGW_VECTOR as the fallback here. Its numeric value
        // happens to equal Connection.NGWResourceTypePostgisLayer, so a legacy config without
        // ngw_layer_type would otherwise be misclassified as PostGIS during schema preflight.
        mNGWLayerType = jsonObject.optInt(
                JSON_NGWLAYER_TYPE_KEY, Connection.NGWResourceTypeNone);
        mDistrictFilterActive = false;
        mAppliedDistrict = mConfiguredWhere = null;
        mServerWhere = jsonObject.optString(JSON_SERVERWHERE_KEY);
        mSyncDirection = jsonObject.optInt(JSON_SYNC_DIRECTION_KEY, DIRECTION_BOTH);
        mLayerOriginMetadata = LayerOriginMetadata.fromJSON(
                jsonObject.optJSONObject(JSON_LAYER_ORIGIN_KEY));

        if (published) {
            mSyncRequired = jsonObject.has(JSON_SYNC_TYPE_KEY) && mSyncType != Constants.SYNC_NONE;
            return; // A portable description is never a damaged on-device identity.
        }
        mSyncRequired = jsonObject.optBoolean(POLICY_KEY, false);
        mWriteDenied = jsonObject.optBoolean("webgis_write_denied", false);
        if (mWriteDenied) mSyncDirection = DIRECTION_FROM;
        if (recoverNgwIdentityFromBackupIfNeeded()) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: restored durable identity layer=\""
                    + getName() + "\" account=" + mAccountName + " remoteId=" + mRemoteId);
            if (!save()) {
                HyperLog.w(Constants.TAG, "NGWVectorLayer: failed to heal config after identity"
                        + " recovery layer=\"" + getName() + "\" remoteId=" + mRemoteId);
            }
        } else if (!persistNgwIdentityBackup()) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: failed to refresh identity backup after"
                    + " load layer=\"" + getName() + "\" remoteId=" + mRemoteId);
        }
    }


    @Override
    public boolean save()
    {
        if (!super.save()) {
            return false;
        }
        persistNgwIdentityBackup();
        return true;
    }


    private boolean persistNgwIdentityBackup()
    {
        try {
            String encoded = NgwLayerIdentityBackup.encode(
                    mAccountName,
                    mRemoteId,
                    mSyncType,
                    mNGWLayerType,
                    mSyncDirection,
                    mTracked,
                    mLayerOriginMetadata);
            if (encoded == null) {
                // Never erase the last complete identity with partially initialized defaults.
                return true;
            }
            boolean committed = getPreferences().edit()
                    .putString(SettingsConstants.KEY_PREF_NGW_IDENTITY_BACKUP, encoded)
                    .commit();
            if (!committed) {
                HyperLog.w(Constants.TAG, "NGWVectorLayer: identity backup commit failed layer=\""
                        + getName() + "\" remoteId=" + mRemoteId);
            }
            return committed;
        } catch (JSONException | RuntimeException e) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: identity backup failed layer=\""
                    + getName() + "\" remoteId=" + mRemoteId + ": " + e.getMessage(), e);
            return false;
        }
    }


    private boolean recoverNgwIdentityFromBackupIfNeeded()
    {
        NgwLayerIdentityBackup.Snapshot backup = NgwLayerIdentityBackup.decode(
                getPreferences().getString(
                        SettingsConstants.KEY_PREF_NGW_IDENTITY_BACKUP, null));
        if (backup == null) {
            return false;
        }

        boolean accountMissing = TextUtils.isEmpty(mAccountName);
        boolean remoteIdMissing = mRemoteId <= 0L;
        boolean identityIncomplete = accountMissing || remoteIdMissing;
        boolean accountCompatible = accountMissing
                || TextUtils.equals(mAccountName, backup.accountName);
        boolean remoteIdCompatible = remoteIdMissing || mRemoteId == backup.remoteId;
        boolean changed = false;

        if (identityIncomplete && accountCompatible && remoteIdCompatible) {
            setAccountName(backup.accountName);
            mRemoteId = backup.remoteId;
            if (!mSyncRequired) mSyncType = backup.syncType;
            mNGWLayerType = backup.ngwLayerType;
            if (!mSyncRequired && !mWriteDenied) mSyncDirection = backup.syncDirection;
            mTracked = backup.tracked;
            changed = true;
        }

        boolean sameIdentity = TextUtils.equals(mAccountName, backup.accountName)
                && mRemoteId == backup.remoteId;
        if (sameIdentity && mLayerOriginMetadata == null && backup.layerOrigin != null) {
            mLayerOriginMetadata = LayerOriginMetadata.fromJSON(backup.layerOrigin);
            changed = mLayerOriginMetadata != null || changed;
        }
        return changed;
    }


    @Override
    public void setAccountCacheData()
    {
        // do nothing
    }


    @Override
    public long getUniqId() {
        long candidate = super.getUniqId();
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        long reserved = com.nextgis.maplib.util.UploadOperationJournal.lastLocalFeatureId(db, mPath.getName());
        // A missing feature still owns its queued ID. Reusing it would give its receipt a different row.
        try (Cursor table = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
                new String[]{getChangeTableName()})) {
            if (table.moveToFirst()) try (Cursor cursor = db.rawQuery("SELECT max(" + FIELD_FEATURE_ID + ") FROM \""
                    + getChangeTableName().replace("\"", "\"\"") + "\"", null)) {
                if (cursor.moveToFirst() && !cursor.isNull(0)) reserved = Math.max(reserved, cursor.getLong(0));
            }
        }
        if (reserved == Long.MAX_VALUE) throw new SQLiteException("Local feature identifiers are exhausted");
        return Math.max(candidate, reserved + 1);
    }

    @Override
    protected long insertInternal(ContentValues contentValues)
    {
        if (!contentValues.containsKey(Constants.FIELD_ID)) {
            long id = getUniqId();
            if (MIN_LOCAL_FEATURE_ID > id) {
                id = MIN_LOCAL_FEATURE_ID;
            }
            contentValues.put(FIELD_ID, id);
        }

        return super.insertInternal(contentValues);
    }


    @Override
    protected boolean checkGeometryType(Feature feature)
    {
        return mNgwVersionMajor < Constants.NGW_v3 || super.checkGeometryType(feature);
    }


    // for overriding in the subclasses
    protected String getFeaturesUrl(AccountUtil.AccountData accountData)
    {
        if (mTracked) {
            MapBase owner = DatabaseContext.getMapForLayer(this);
            long since = com.nextgis.maplib.util.ProjectSyncState.changesSince(getContext(),
                    owner == null ? null : owner.getPath().getAbsolutePath());
            return NGWUtil.getTrackedFeaturesUrl(accountData.url, mRemoteId, since);
        } else
            return NGWUtil.getFeaturesUrl(accountData.url, mRemoteId, mServerWhere);
    }


    // for overriding in the subclasses
    protected String getResourceMetaUrl(AccountUtil.AccountData accountData)
    {
        return NGWUtil.getResourceUrl(accountData.url, mRemoteId);
    }


    // for overriding in the subclasses
    protected String getRequiredCls()
    {
        return "vector_layer";
    }

    private String getExpectedServerResourceCls() {
        if (mNGWLayerType == NGWResourceTypePostgisLayer) {
            return "postgis_layer";
        }
        if (mNGWLayerType == Connection.NGWResourceTypeVectorLayer) {
            return getRequiredCls();
        }
        // Legacy configs may not have persisted the resource type. Keep them fail-open until a
        // successful fill records it, rather than rebuilding solely because metadata is absent.
        return null;
    }

    /**
     * Apply presentation/sync policy from a published mobile config without allowing that config
     * to replace identity and schema already read from authoritative NGW resource metadata.
     */
    public void applyMobileConfigPreservingAuthoritativeSchema(JSONObject config)
            throws JSONException, SQLiteException {
        LisaHistoryFields authoritativeHistory = mVerifiedLisaHistory;
        int authoritativeGeometryType = mGeometryType;
        LinkedHashMap<String, Field> authoritativeFields = mFields;
        int authoritativeCrs = mCRS;
        int authoritativeNgwLayerType = mNGWLayerType;
        int authoritativeNgwVersionMajor = mNgwVersionMajor;
        int authoritativeNgwVersionMinor = mNgwVersionMinor;
        String authoritativeAccount = mAccountName;
        long authoritativeRemoteId = mRemoteId;
        LayerOriginMetadata origin = mLayerOriginMetadata;
        try {
            NgwSyncPolicy.validate(config);
            readConfiguration(config, true);
        } finally {
            mLayerOriginMetadata = origin;
            if (mWriteDenied) mSyncDirection = DIRECTION_FROM;
            mGeometryType = authoritativeGeometryType;
            mFields = authoritativeFields;
            mCRS = authoritativeCrs;
            mNGWLayerType = authoritativeNgwLayerType;
            mNgwVersionMajor = authoritativeNgwVersionMajor;
            mNgwVersionMinor = authoritativeNgwVersionMinor;
            setAccountName(authoritativeAccount);
            mRemoteId = authoritativeRemoteId;
            mVerifiedLisaHistory = authoritativeHistory;
        }
    }


    /**
     * download and create new NGW layer from GeoJSON data
     */
    public void createFromNGW(IProgressor progressor)
            throws NGException, IOException, JSONException, SQLiteException
    {
        mVerifiedLisaHistory = null;
        if (!mNet.isNetworkAvailable()) { //return tile from cache
            throw new NGException(getContext().getString(R.string.error_network_unavailable));
        }

        if (Constants.DEBUG_MODE) {
            Log.d(Constants.TAG, "download layer " + getName());
        }

        // get account
        AccountUtil.AccountData accountData;
        try {
            accountData = AccountUtil.getAccountData(mContext, mAccountName);
        } catch (IllegalStateException e) {
            throw new NGException(getContext().getString(R.string.error_auth));
        }

        if (null == accountData.url) {
            throw new NGException(getContext().getString(R.string.error_404));
        }

        // get NGW version
        Pair<Integer, Integer> ver = null;
        try {
            ver = NGWUtil.getNgwVersion(accountData.url, accountData.login, accountData.password);
        } catch (IOException | JSONException | NumberFormatException ignored) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer.createFromNGW: " + ignored.getMessage(), ignored);
        }

        if (null != ver) {
            mNgwVersionMajor = ver.first;
            mNgwVersionMinor = ver.second;
        }

        // get layer description
        JSONObject geoJSONObject;
        HttpResponse response = NetworkUtil.get(getResourceMetaUrl(accountData), accountData.login,
                accountData.password, false);
        if (!response.isOk()) {
            HyperLog.w(Constants.TAG, ProdLogUtil.ngwHttpFailure("resourceMeta", getName(), mRemoteId, -1, -1,
                    response));
            throw new com.nextgis.maplib.util.NgwHttpResponseException(mContext, response);
        }
        geoJSONObject = new JSONObject(response.getResponseBody());
        verifyLisaHistoryMetadata(geoJSONObject, accountData.url);

        //fill field list
        JSONObject featureLayerJSONObject = geoJSONObject.getJSONObject("feature_layer");
        JSONArray fieldsJSONArray = featureLayerJSONObject.getJSONArray(NGWUtil.NGWKEY_FIELDS);
        final int serverExpectedFeatureCount =
                featureLayerJSONObject.optInt(NGWUtil.NGWKEY_FEATURE_COUNT, -1);
        List<Field> fields = NGWUtil.getFieldsFromJson(fieldsJSONArray);

        //fill SRS
        JSONObject vectorLayerJSONObject = null;
        if (geoJSONObject.has(getRequiredCls())) {
            vectorLayerJSONObject = geoJSONObject.getJSONObject(getRequiredCls());
            mNGWLayerType = Connection.NGWResourceTypeVectorLayer;
        } else if (mNgwVersionMajor >= Constants.NGW_v3 && geoJSONObject.has("postgis_layer")) {
            vectorLayerJSONObject = geoJSONObject.getJSONObject("postgis_layer");
            mNGWLayerType = NGWResourceTypePostgisLayer;
        }
        if (null == vectorLayerJSONObject) {
            throw new NGException(getContext().getString(R.string.error_download_data));
        }

        String geomTypeString = vectorLayerJSONObject.getString(JSON_GEOMETRY_TYPE_KEY);
        int geomType = GeoGeometryFactory.typeFromString(geomTypeString);
        JSONObject srs = vectorLayerJSONObject.getJSONObject(NGWUtil.NGWKEY_SRS);
        mCRS = srs.getInt("id");
        if (mCRS != GeoConstants.CRS_WEB_MERCATOR && mCRS != GeoConstants.CRS_WGS84) {
            throw new NGException(getContext().getString(R.string.error_crs_unsupported));
        }

        create(geomType, fields);

        applyDistrictFilterFromProjectGroup();

        String sURL = getFeaturesUrl(accountData);
        HyperLog.d(Constants.TAG, LOG_DISTRICT_FILTER + " fill featuresUrl="
                + sURL + (mDistrictFilterActive ? " (filtered)" : " (full pull)"));
        if (Constants.DEBUG_MODE) {
            Log.d(Constants.TAG, "download features from: " + sURL);
        }

        HttpURLConnection urlConnection = NetworkUtil.getHttpConnection("GET", sURL, accountData.login, accountData.password);
        if (null == urlConnection) {
            if (Constants.DEBUG_MODE) {
                Log.d(TAG, "Error get connection object: " + sURL);
            }
            if (null != progressor) {
                progressor.setMessage(getContext().getString(R.string.error_connect_failed));
            }
            throw new NGException(getContext().getString(R.string.error_connect_failed));
        }

        try {
            if (urlConnection.getResponseCode() == HttpURLConnection.HTTP_MOVED_PERM && urlConnection.getURL().getProtocol().equals("http")) {
                sURL = sURL.replace("http", "https");
                urlConnection = NetworkUtil.getHttpConnection("GET", sURL, accountData.login, accountData.password);
                if (null == urlConnection) {
                    if (null != progressor) {
                        progressor.setMessage(getContext().getString(R.string.error_connect_failed));
                    }
                    throw new NGException(getContext().getString(R.string.error_connect_failed));
                }
            }

            final int responseCode = urlConnection.getResponseCode();
            final String responseMessage = urlConnection.getResponseMessage();
            final int contentLength = urlConnection.getContentLength();
            HyperLog.d(Constants.TAG, "NGW feature pull response layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100)
                    + "\" res=" + mRemoteId
                    + " http=" + responseCode
                    + (TextUtils.isEmpty(responseMessage) ? "" : " msg=\""
                    + ProdLogUtil.truncateForLog(responseMessage, 120) + "\"")
                    + " contentLength=" + contentLength
                    + " contentType=" + ProdLogUtil.truncateForLog(urlConnection.getContentType(), 120)
                    + " expectedFeatures=" + serverExpectedFeatureCount
                    + " url=" + ProdLogUtil.scrubUrlForLog(sURL));
            if (responseCode != HttpURLConnection.HTTP_OK) {
                String errorBody = null;
                try {
                    errorBody = NetworkUtil.responseToString(urlConnection.getErrorStream());
                } catch (IOException bodyError) {
                    HyperLog.w(Constants.TAG, "NGW feature pull error body read failed: "
                            + bodyError.getMessage(), bodyError);
                }
                HttpResponse featureResponse =
                        new HttpResponse(responseCode, responseMessage, errorBody);
                String httpFailure = ProdLogUtil.ngwHttpFailure(
                        "featurePull",
                        getName(),
                        mRemoteId,
                        -1,
                        -1,
                        featureResponse)
                        + " expectedFeatures=" + serverExpectedFeatureCount
                        + " url=" + ProdLogUtil.scrubUrlForLog(sURL);
                HyperLog.w(Constants.TAG, httpFailure);
                if (Constants.DEBUG_MODE) {
                    Log.w(Constants.TAG, httpFailure);
                }
                String error = NetworkUtil.getError(mContext, responseCode);
                if (NetworkUtil.isTransientNgwHttpError(responseCode, errorBody, responseMessage)) {
                    throw new com.nextgis.maplib.util.NgwHttpException(
                            responseCode, errorBody, responseMessage,
                            "NGW feature pull HTTP " + responseCode
                            + (TextUtils.isEmpty(responseMessage) ? "" : " " + responseMessage)
                            + " " + ProdLogUtil.scrubUrlForLog(sURL));
                }
                throw new NGException(error);
            }

            final long fillStartMs = SystemClock.elapsedRealtime();

            InputStream in = new ProgressBufferedInputStream(urlConnection.getInputStream(), contentLength);
            JsonReader reader = new JsonReader(new InputStreamReader(in, "UTF-8"));
            reader.beginArray();

            SQLiteDatabase dbTx = DatabaseContext.getDbForLayer(this);

            int streamSize = in.available();
            if (null != progressor) {
                progressor.setIndeterminate(false);
                if (streamSize > 0)
                    progressor.setMax(streamSize);
                progressor.setMessage(getContext().getString(R.string.start_fill_layer) + " " + getName());
            }

            int featureCount = 0;
            int featureIndex = 0;
            boolean jsonTruncated = false;
            try {
                beginBulkImport();
                dbTx.beginTransaction();
                try {
                    long lastProgressElapsedMs = 0L;
                    while (reader.hasNext()) {
                        final int currentFeatureIndex = featureIndex++;
                        try {
                            final Feature feature = NGWUtil.readNGWFeature(reader, fields, mCRS);
                            if (!belongsToProject(feature)) continue;
                            if (!NgwFeatureGeometryValidator.isValid(feature.getGeometry()))
                                continue;

                            createFeatureBatch(feature, dbTx, false);
                        } catch (OutOfMemoryError | IllegalStateException | IOException | NumberFormatException |
                                 NGException e) {
                            final String errorMessage = e.getMessage();
                            final String failureLog = "NGW feature fill failed layer=\""
                                    + ProdLogUtil.truncateForLog(getName(), 100) + "\" res=" + mRemoteId
                                    + " featureIndex=" + currentFeatureIndex
                                    + " error=" + e.getClass().getName()
                                    + (TextUtils.isEmpty(errorMessage) ? "" : " message=\""
                                    + ProdLogUtil.truncateForLog(errorMessage, 240) + "\"");
                            HyperLog.w(Constants.TAG, ProdLogUtil.withStack(failureLog, e));
                            if (Constants.DEBUG_MODE) {
                                Log.w(Constants.TAG, failureLog, e);
                            }
                            if (e instanceof NGException && ((NGException) e).getMessage() != null)
                                throw new NGException(((NGException) e).getMessage(), e);
                            if (null != progressor)
                                throw new NGException(
                                        getContext().getString(R.string.error_download_data), e);

                            jsonTruncated = true;
                            break;
                        }

                        if (null != progressor) {
                            if (progressor.isCanceled()) {
                                break;
                            }
                            final long elapsed = SystemClock.elapsedRealtime();
                            final boolean reportProgress =
                                    (featureCount % NGW_FILL_PROGRESS_FEATURE_STEP == 0)
                                            || (elapsed - lastProgressElapsedMs >= NGW_FILL_PROGRESS_MIN_INTERVAL_MS);
                            if (reportProgress) {
                                lastProgressElapsedMs = elapsed;
                                progressor.setValue(streamSize - in.available());
                                progressor.setMessage(
                                        getContext().getString(R.string.process_features) + ": " + featureCount);
                            }
                        }

                        ++featureCount;
                        if (featureCount % NGW_FILL_SQL_TX_BATCH == 0) {
                            dbTx.setTransactionSuccessful();
                            dbTx.endTransaction();
                            dbTx.beginTransaction();
                        }
                    }
                    if (!jsonTruncated) {
                        reader.endArray();
                    }
                    dbTx.setTransactionSuccessful();
                } finally {
                    if (dbTx.inTransaction()) {
                        dbTx.endTransaction();
                    }
                    endBulkImport();
                }
            } finally {
                reader.close();
            }

            mTracked = vectorLayerJSONObject.optBoolean(JSON_TRACKED_KEY);
            if (mDistrictFilterActive) {
                mTracked = false;
            }
            save();
            notifyLayerChanged();
            VectorLayerRenderCache.invalidateOnDataChange(this);

            if (Constants.DEBUG_MODE) {
                Log.d(Constants.TAG, "feature count: " + featureCount);
                Log.d(Constants.TAG, "createFromNGW fill wall ms: " + (SystemClock.elapsedRealtime() - fillStartMs));
            }

            List<String> missingCols = validateSqliteSchemaAgainstFields();
            if (!missingCols.isEmpty()) {
                String msg = "createFromNGW: SQLite table missing columns: " + missingCols
                        + " for layer \"" + getName() + "\"";
                HyperLog.w(Constants.TAG, msg);
                throw new NGException(msg);
            }

            boolean fillCanceled = progressor != null && progressor.isCanceled();
            if (!hasLocalDataTable()) {
                throw new NGException(getContext().getString(R.string.error_download_data));
            }
            if (!jsonTruncated && !fillCanceled && serverExpectedFeatureCount >= 0
                    && !mDistrictFilterActive) {
                int rows = getSqliteTableRowCount();
                if (rows >= 0 && rows != serverExpectedFeatureCount) {
                    String msg = getContext().getString(R.string.error_ngw_feature_count_mismatch,
                            rows, serverExpectedFeatureCount);
                    HyperLog.w(Constants.TAG, "createFromNGW: " + msg + " layer=\"" + getName() + "\"");
                    throw new NGException(msg);
                }
            }
        } finally {
            urlConnection.disconnect();
        }
    }

    /** Missing column or missing layer table — local storage must be refilled from the server. */
    private static boolean sqliteMessageNeedsLayerRefillFromServer(String msg) {
        if (msg == null) {
            return false;
        }
        String m = msg.toLowerCase(Locale.ROOT);
        return m.contains("has no column") || m.contains("no such table");
    }


    @Override
    public boolean applySoftConfigUpdate(com.nextgis.maplib.util.LayerConfigDiff diff) {
        boolean changed = super.applySoftConfigUpdate(diff);
        if (diff == null || diff.isMatch() || diff.isHard()) {
            return changed;
        }
        JSONObject cfg = diff.getServerConfig();
        if (diff.isSyncSettingsChanged()) {
            if (cfg.has(JSON_SYNC_TYPE_KEY)) {
                mSyncType = cfg.optInt(JSON_SYNC_TYPE_KEY, mSyncType);
                changed = true;
            }
            if (cfg.has(JSON_SYNC_DIRECTION_KEY)) {
                mSyncDirection = mWriteDenied ? DIRECTION_FROM : cfg.optInt(JSON_SYNC_DIRECTION_KEY, mSyncDirection);
                changed = true;
            }
            if (cfg.has(JSON_TRACKED_KEY)) {
                mTracked = cfg.optBoolean(JSON_TRACKED_KEY, mTracked);
                changed = true;
            }
            if (cfg.has(JSON_SERVERWHERE_KEY)) {
                setServerWhere(cfg.optString(JSON_SERVERWHERE_KEY, ""));
                changed = true;
            }
            if (changed) save();
        }
        return changed;
    }

    @Override
    public void create(
            int geometryType,
            List<Field> fields)
            throws SQLiteException
    {
        if (com.nextgis.maplib.util.ProjectRecoveryGuard.isSyncBlocked(this))
            throw new SQLiteException("Restored project requires reconciliation before replacing NGW data");
        if (mNgwVersionMajor < Constants.NGW_v3 && geometryType < 4
                && mNGWLayerType == Connection.NGWResourceTypeVectorLayer) {
            // to multi
            geometryType += 3;
        }

        super.create(geometryType, fields);
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        FeatureChanges.initialize(db, getChangeTableName());
        FeatureAttachments.initialize(db, getAttachmentsTableName());
    }



    @Override
    public void addChange(
            long featureId,
            int operation)
    {
        if (0 == (mSyncType & Constants.SYNC_DATA) && !retainWhileDisabled()) {
            return;
        }

        String changeTableName = getChangeTableName();
        boolean canAddChanges = true;

        // for delete operation
        if (operation == Constants.CHANGE_OPERATION_DELETE) {

            // if featureId == NOT_FOUND remove all changes for all features
            if (featureId == Constants.NOT_FOUND) {
                FeatureChanges.removeAllChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName);

                // if feature has changes then remove them for the feature
            } else if (FeatureChanges.isChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, featureId)) {
                // if feature was new then just remove its changes
                canAddChanges = !FeatureChanges.isChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, featureId,
                        Constants.CHANGE_OPERATION_NEW);
                FeatureChanges.removeChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, featureId);
            }
        }

        // we are trying to re-create feature - warning
        if (operation == Constants.CHANGE_OPERATION_NEW && FeatureChanges.isChanges(DatabaseContext.getDatabaseForLayer(this, false),
                changeTableName, featureId)) {
            Log.w(Constants.TAG, "Something wrong. Should nether get here");
            canAddChanges = false;
        }

        // if can then add change
        if (canAddChanges) {
            FeatureChanges.add(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, featureId, operation);
            notifyLocalChangesCommitted();
        }
    }


    @Override
    public void addChange(
            long featureId,
            long attachId,
            int attachOperation)
    {
        if (0 == (mSyncType & Constants.SYNC_ATTACH) && !retainWhileDisabled()) {
            return;
        }

        String changeTableName = getChangeTableName();
        boolean canAddChanges = true;

        // for delete operation
        if (attachOperation == Constants.CHANGE_OPERATION_DELETE) {

            // if attachId == NOT_FOUND remove all attach changes for the feature
            if (attachId == Constants.NOT_FOUND) {
                FeatureChanges.removeAllAttachChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, featureId);

                // if attachment has changes then remove them for the attachment
            } else if (FeatureChanges.isAttachChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, featureId, attachId)) {
                // if attachment was new then just remove its changes
                canAddChanges =
                        !FeatureChanges.isAttachChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, featureId, attachId,
                                Constants.CHANGE_OPERATION_NEW);
                FeatureChanges.removeAttachChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, featureId, attachId);
            }
        }

        // we are trying to re-create the attach - warning
        // TODO: replace to attachOperation == CHANGE_OPERATION_NEW ???
        if (0 != (attachOperation & Constants.CHANGE_OPERATION_NEW)
                && FeatureChanges.isAttachChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, featureId, attachId)) {
            Log.w(Constants.TAG, "Something wrong. Should nether get here");
            canAddChanges = false;
        }

        if (canAddChanges) {
            FeatureChanges.add(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, featureId, attachId, attachOperation);
            notifyLocalChangesCommitted();
        }
    }

    // Before the first online verification the old on-disk switch can still be wrong.
    private boolean retainWhileDisabled() {
        return mSyncType == Constants.SYNC_NONE && mRemoteId > 0 && !TextUtils.isEmpty(mAccountName)
                && !mWriteDenied && isRemoteSendAllowed();
    }

    private void notifyLocalChangesCommitted() {
        if (isRemoteReadOnly() || !isRemoteSendAllowed() || (mSyncType & Constants.SYNC_NONE) != 0) return;
        MapBase owner = DatabaseContext.getMapForLayer(this);
        Object application = getContext().getApplicationContext();
        if (owner == null || !(application instanceof IGISApplication)) return;
        com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(
                DatabaseContext.getDatabaseForLayer(this, false),
                () -> ((IGISApplication) application).onLocalChangesCommitted(owner));
    }


    protected void replaceUuidWithUrl(SyncResult syncResult) {
        AccountUtil.AccountData accountData;
        try {
            accountData = AccountUtil.getAccountData(mContext, mAccountName);
            String uuidPattern = "([a-z0-9]{8}-[a-z0-9]{4}-[a-z0-9]{4}-[a-z0-9]{4}-[a-z0-9]{12})";
            String url = accountData.url;
            Matcher uuidMatcher = Pattern.compile(uuidPattern).matcher(url);
            if (!uuidMatcher.find()) {
                return;
            }
            String uuid = uuidMatcher.group();
            HttpResponse response =
                    NetworkUtil.get(NGWUtil.getNgwVersionUrl(accountData.url), accountData.login, accountData.password, false);
            if (!response.isOk() && response.getResponseCode() == 404) {
                String gcUrl = NGWUtil.getNgwUrlResolverUrl(uuid);
                String newUrl = NGWUtil.getRealNgwUrlFromUuid(gcUrl).replace("\"", "");
                IGISApplication app = (IGISApplication) mContext.getApplicationContext();
                app.setUserData(mAccountName, "url", newUrl);
            }
        } catch (IllegalStateException e) {
            log(e, "replaceUuidWithUrl(): account is null " + e.getMessage());
            syncResult.stats.numAuthExceptions++;
        } catch (IOException e) {
            log(e, "replaceUuidWithUrl(): IOException: " + e.getMessage());
            SyncResultUtil.markConnectFailed(syncResult);
        }
    }


    /**
     * Synchronize changes with NGW. Should be run from non UI thread.
     *
     * @param authority
     *         - a content resolver authority (i.e. com.nextgis.mobile.provider)
     * @param syncResult
     *         - report some errors via this parameter
     */
    @Override
    public void sync(
            String authority,
            Pair<Integer, Integer> ver,
            SyncResult syncResult)
    {
        com.nextgis.maplib.util.FieldTrace.event("sync.layer","layer",getId(),"hasAccount",!TextUtils.isEmpty(mAccountName));
        mLastSyncHadTransientPullFailure = false;
        if (TextUtils.isEmpty(mAccountName)) return;
        if (com.nextgis.maplib.util.ProjectRecoveryGuard.isSyncBlocked(this)) {
            syncResult.stats.numConflictDetectedExceptions++;
            return;
        }
        Log.d("SSYNC", "sync of " + getName());
        if (mFields == null) return;

        // 1. check for old UUID URL and replace it
        replaceUuidWithUrl(syncResult);

        // Validate resource class/geometry/physical table before any write. This also repairs the
        // common metadata-only drift (for example, idqgs present in NGW + SQLite but absent from a
        // published mobile config) without scheduling a refill.
        com.nextgis.maplib.util.SyncWorkspaceSession.observe(this, "configuration", -1, null, 0, null);
        ConfigRefreshOutcome preflightOutcome = tryRefreshServerResourceMetaAndConfig(syncResult);
        if (NgwServerPass.unavailable() || NgwSyncIo.isCancellationRequested()) {
            if (!SyncResultUtil.hasConnectFailed(syncResult)) SyncResultUtil.markConnectFailed(syncResult);
            return;
        }
        if (preflightOutcome == ConfigRefreshOutcome.NETWORK_UNAVAILABLE) {
            SyncResultUtil.markNetworkUnavailable(syncResult);
            return;
        }
        if (preflightOutcome == ConfigRefreshOutcome.FINISH_LAYERSYNC_OK) {
            return;
        }

        if (mSyncType != Constants.SYNC_NONE) syncVerifiedFeatures(authority, syncResult);
    }

    public boolean hasUnqueuedFieldWork() {
        try {
            // Validate the account of any active alternate IDs before excluding them.
            uploadLinks(DatabaseContext.getDatabaseForLayer(this,true));
            return !com.nextgis.maplib.util.FeatureSaveJournal.reconcileMissingCreates(
                    DatabaseContext.getDatabaseForLayer(this,true),mPath,getChangeTableName(),false,false);
        } catch (RuntimeException unavailable) {
            return true;
        }
    }

    private boolean hasPendingQueue() {
        return FeatureChanges.isChanges(DatabaseContext.getDatabaseForLayer(this,true), getChangeTableName());
    }

    private boolean repairUnqueuedForms(SyncResult result) {
        if (!hasUnqueuedFieldWork()) return true;
        try {
            boolean managed = mLayerOriginMetadata != null && mLayerOriginMetadata.isManagedByProject();
            if (mSyncRequired && !isRemoteReadOnly() && isRemoteSendAllowed()
                    && (managed ? mCollectorEditable : mIsEditable)
                    && (mSyncType & Constants.SYNC_DATA) == Constants.SYNC_DATA) {
                SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this,false);
                if (com.nextgis.maplib.util.LayerDatabaseTransaction.run(db, () ->
                        com.nextgis.maplib.util.FeatureSaveJournal.reconcileMissingCreates(
                                db,mPath,getChangeTableName(),true,(mSyncType & Constants.SYNC_ATTACH)!=0)))
                    return true;
            }
        } catch (RuntimeException failure) {
            HyperLog.w(Constants.TAG, "Cannot restore field queue", failure);
        }
        result.stats.numConflictDetectedExceptions++;
        com.nextgis.maplib.util.SyncWorkspaceSession.observe(this,"review_required",-1,null,0,null);
        com.nextgis.maplib.util.FieldTrace.event("sync.review_required","layer",getId());
        return false;
    }

    /** A restored form may have no queue row yet. Inspect it before the worker filters by count. */
    public boolean prepareImmediateUpload(SyncResult result) {
        if (!prepareLegacyUploads()) result.stats.numConflictDetectedExceptions++;
        boolean unqueued = hasUnqueuedFieldWork();
        if (!unqueued && !hasPendingQueue()) return true;
        if (TextUtils.isEmpty(mAccountName) || mFields == null
                || com.nextgis.maplib.util.ProjectRecoveryGuard.isSyncBlocked(this)) return false;
        if (unqueued || mSyncType == Constants.SYNC_NONE || !isRemoteSendAllowed() || mWriteDenied) {
            ConfigRefreshOutcome refresh = tryRefreshServerResourceMetaAndConfig(result);
            if (refresh == ConfigRefreshOutcome.NETWORK_UNAVAILABLE || refresh == ConfigRefreshOutcome.FINISH_LAYERSYNC_OK
                    || result.hasError() || NgwSyncIo.isCancellationRequested()) return false;
        }
        return repairUnqueuedForms(result) && (!hasPendingQueue()
                || !isRemoteReadOnly() && isRemoteSendAllowed() && !mWriteDenied && mSyncType != Constants.SYNC_NONE);
    }

    private void syncVerifiedFeatures(String authority, SyncResult syncResult) {
        if (!repairUnqueuedForms(syncResult)) return;
        // Protect field work first. Pulling a large server snapshot before uploading local edits
        // needlessly keeps the only unsent copy exposed to process death and remote conflicts.
        if (!isRemoteReadOnly() && isRemoteSendAllowed()) {
            com.nextgis.maplib.util.SyncWorkspaceSession.observe(this, "upload", -1, null, 0, null);
            HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName()
                    + " send local changes before pull");
            if (!sendLocalChanges(syncResult)) {
                if (!syncResult.hasError()) syncResult.stats.numConflictDetectedExceptions++;
                if (syncResult.databaseError || NgwSyncIo.isCancellationRequested() || hasUnqueuedFieldWork()) return;
                SyncWorkspaceSession.observe(this, "upload_incomplete", -1, null, 0, null);
                // A failed upload is not a reason to miss independent office edits.
                // Pull rechecks the outbox inside the apply transaction.
            }
        }

        //ExistFeatureResult result = null;
//        if (isRemoteGetAllowed()) {
//            result = checkFeatureForExists(authority, syncResult, this);
//            if (result.result) {
//                return;
//            }
//        }

        // 2. get remote changes
        HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName() + " isRemoteGetAllowed is " + isRemoteGetAllowed());
        if (isRemoteGetAllowed()) {
            com.nextgis.maplib.util.SyncWorkspaceSession.observe(this, "download", -1, null, 0, null);
            if (!getChangesFromServer(authority, syncResult)) {
                if (Constants.DEBUG_MODE) {
                    Log.d(Constants.TAG, "Get remote changes failed");
                }
                HyperLog.w(Constants.TAG, "NGWVectorLayer pull aborted layer=\""
                        + ProdLogUtil.truncateForLog(getName(), 100) + "\" res=" + mRemoteId
                        + " " + ProdLogUtil.formatSyncResultStats(syncResult));

                HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName() + " getChangesFromServer return null - EXIT" );

                return; // layer not exist - exits
            }
            com.nextgis.maplib.util.SyncWorkspaceSession.observe(this, "download_applied", -1, null, 0, null);
        }

        if (isRemoteReadOnly()) {
            HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName()
                    + " isRemoteReadOnly is true - pull-only sync finished");
        }
    }


    /**
     * Run the normal layer sync but leave a final transient pull failure unaccounted so the account
     * adapter can retry only this layer after the first pass. All non-transient errors are reported
     * immediately.
     *
     * @return {@code true} when the pull should be retried in the deferred layer pass
     */
    public boolean syncDeferringTransientPullFailure(
            String authority,
            Pair<Integer, Integer> ver,
            SyncResult syncResult)
    {
        mDeferTransientPullFailureAccounting = true;
        try {
            sync(authority, ver, syncResult);
            return mLastSyncHadTransientPullFailure;
        } finally {
            mDeferTransientPullFailureAccounting = false;
        }
    }


    public boolean didLastSyncHaveTransientPullFailure()
    {
        return mLastSyncHadTransientPullFailure;
    }

    private boolean isRemoteGetAllowed() {
        return (mSyncDirection & DIRECTION_FROM) != 0;
    }

    public boolean isRemoteSendAllowed() {
        return (mSyncDirection & DIRECTION_TO) != 0;
    }

    @Override
    public boolean isEditingAllowed() {
        boolean collectorManaged = mLayerOriginMetadata != null
                && mLayerOriginMetadata.isManagedByProject();
        return LayerEditingPolicy.isEditingAllowed(
                mIsEditable,
                mCollectorEditable,
                collectorManaged,
                isRemoteSendAllowed());
    }

    public int getSyncDirection() {
        return mSyncDirection;
    }

    /**
     * Whether the user may change this layer's synchronization direction.
     *
     * <p>Collector-managed layers use the Collector item's edit policy. Their generic mobile
     * {@code is_editable} flag may legitimately be false and must not lock the direction control
     * or silently replace a persisted two-way direction.</p>
     */
    public boolean isSyncDirectionConfigurable() {
        if (mSyncRequired || mWriteDenied) return false;
        boolean collectorManaged = mLayerOriginMetadata != null
                && mLayerOriginMetadata.isManagedByProject();
        return LayerEditingPolicy.isSyncDirectionConfigurable(
                mIsEditable, mCollectorEditable, collectorManaged);
    }

    public void setSyncDirection(int direction) {
        if (!mSyncRequired && !mWriteDenied) mSyncDirection = direction;
    }

    /** Capture file contents without waiting for an internet connection. A failure in one
     * row must not prevent a different family of changes from being protected or sent. */
    public boolean prepareLegacyUploads() {
        if (TextUtils.isEmpty(mAccountName) || com.nextgis.maplib.util.ProjectRecoveryGuard.isSyncBlocked(this))
            return true;
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        String changes = getChangeTableName();
        LegacyUploadStore.capture(db);
        if (!LegacyUploadStore.pending(db, mPath.getName(), changes)) return true;
        AccountUtil.AccountData account = AccountUtil.getAccountData(mContext, mAccountName);
        long next = 0;
        boolean complete = true;
        while (true) {
            try (Cursor c = FeatureChanges.getFirstChangeFromRecordId(db, changes, next)) {
                if (!c.moveToFirst()) break;
                long record = c.getLong(c.getColumnIndexOrThrow(FIELD_ID));
                next = record + 1;
                String id = FeatureChanges.operationId(db, changes, record);
                if (!LegacyUploadStore.contains(db, mPath.getName(), id)) continue;
                long feature = c.getLong(c.getColumnIndexOrThrow(FIELD_FEATURE_ID));
                long file = c.getLong(c.getColumnIndexOrThrow(FIELD_ATTACH_ID));
                String operation = queuedOperation(c.getInt(c.getColumnIndexOrThrow(FIELD_OPERATION)),
                        c.getInt(c.getColumnIndexOrThrow(FIELD_ATTACH_OPERATION)));
                try {
                    UploadOperationJournal.Entry entry = reserveLegacy(db, account, id, record, feature, file, operation);
                    if (entry == null || entry.payload.isEmpty()) complete = false;
                } catch (IOException | JSONException | RuntimeException unavailable) {
                    complete = false;
                }
                if (Thread.currentThread().isInterrupted()) return false;
            }
        }
        return complete;
    }

    private UploadOperationJournal.Entry reserveLegacy(SQLiteDatabase db, AccountUtil.AccountData account, String id,
            long record, long feature, long file, String operation) throws JSONException, IOException {
        String layer = mPath.getName(), changes = getChangeTableName(), target = uploadTarget(account);
        UploadOperationJournal.Entry entry = LayerDatabaseTransaction.run(db, () -> {
            if (!reviewable(db, record, id, feature, file, operation)) return null;
            LegacyUploadStore.bind(db, layer, id, target);
            UploadOperationJournal.Entry prior = UploadOperationJournal.metadata(db, layer, id);
            UploadOperationJournal.Entry frozen = UploadOperationJournal.prepareReview(db, layer, changes, record,
                    feature, file, operation, target, () -> {
                        if ("create".equals(operation) || "update".equals(operation)) {
                            try (Cursor original = LegacyUploadStore.original(db, layer, id)) {
                                if (original != null && original.moveToFirst()) return cursorToJson(original, true);
                            }
                            try (Cursor live = db.query(layer,null,FIELD_ID+"=?",
                                    new String[]{Long.toString(feature)},null,null,null)) {
                                return live.moveToFirst() ? cursorToJson(live,true) : null;
                            }
                        }
                        if ("attachment_update".equals(operation))
                            return UploadAttachmentRemap.snapshot(mPath, feature, file, true);
                        return mutationSnapshot(operation, feature, file, db);
                    }, record);
            if (!id.equals(frozen.id) || frozen.featureId != feature || frozen.attachId != file
                    || !operation.equals(frozen.operation) || !target.equals(frozen.target) || record != frozen.changeId)
                throw new SQLiteException("Recovered operation changed owner");
            if (prior == null && !frozen.payload.isEmpty()) {
                // Taking a local snapshot is not an HTTP attempt. A pre-UUID creation
                // is still looked up before sending, even without a previous receipt.
                UploadOperationJournal.state(db,frozen,UploadOperationJournal.PREPARING,-1,"upgrade_prepared");
                return UploadOperationJournal.find(db,layer,id);
            }
            return frozen;
        });
        if (entry != null && operation.startsWith("attachment_") && !operation.endsWith("delete")
                && !entry.payload.isEmpty()) {
            try {
                File base=mContext.getExternalFilesDir(null);
                if (base==null) base=mContext.getExternalCacheDir();
                if (base==null) base=mContext.getFilesDir();
                UploadAttachmentRemap.prepareRecoveredFile(db,mPath,entry,new File(base,"LayerBackups"),
                        DatabaseContext.getMapForLayer(this).getPath(),mAccountName,mRemoteId);
            } catch (IOException | JSONException unavailable) {
                UploadOperationJournal.state(db,entry,entry.state,entry.remoteId,"upgrade_file_unavailable");
                throw unavailable;
            }
            entry = UploadOperationJournal.find(db, layer, id);
        }
        return entry;
    }

    private boolean currentLegacy(SQLiteDatabase db, UploadOperationJournal.Entry entry) {
        if (isRemoteReadOnly() || !isRemoteSendAllowed() || (getSyncType() & Constants.SYNC_NONE) != 0
                || com.nextgis.maplib.util.ProjectRecoveryGuard.isSyncBlocked(this)
                || NgwSyncIo.isCancellationRequested()
                || !reviewable(db, entry.changeId, entry.id, entry.featureId, entry.attachId, entry.operation)
                || !entry.target.equals(uploadTarget(AccountUtil.getAccountData(mContext, mAccountName)))) return false;
        UploadOperationJournal.Entry current = UploadOperationJournal.find(db, mPath.getName(), entry.id);
        return current != null && current.state.equals(entry.state) && current.updated == entry.updated
                && current.remoteId == entry.remoteId && current.payload.equals(entry.payload)
                && current.target.equals(entry.target) && current.featureId == entry.featureId
                && current.operation.equals(entry.operation) && current.attachId == entry.attachId;
    }

    private LegacyUploadLinks uploadLinks(SQLiteDatabase db) {
        return LegacyUploadLinks.load(db,mPath.getName(),
                () -> uploadTarget(AccountUtil.getAccountData(mContext,mAccountName)));
    }

    // Pin the selected identity before any PUT. A pin is never sufficient to clear an outbox row.
    private long recoverPoint(SQLiteDatabase db, UploadOperationJournal.Entry entry,
            FieldUploadRecovery lookup, JSONObject submitted, int srs, String where,
            AccountUtil.AccountData account) throws Exception {
        long destination = UploadRecoveryJournal.selected(db, entry);
        final long office = UploadRecoveryJournal.office(db, entry);
        if (destination < 0) {
            final java.util.List<JSONObject> photos = new java.util.ArrayList<>();
            for (long file : UploadAttachmentRemap.localFiles(mPath, entry.featureId)) {
                String data = UploadAttachmentRemap.snapshot(mPath, entry.featureId, file, true);
                if (data == null) throw new IOException("Incomplete local attachment");
                photos.add(new JSONObject(data));
            }
            destination = lookup.point(submitted, srs, where, new RecoverySelection.Files() {
                @Override public boolean eligible(long id, boolean equalFields) {
                    return office < 0 || id != office && equalFields;
                }
                @Override public int matching(long id) throws Exception {
                    int similar = 0;
                    for (JSONObject photo : photos) {
                        AttachItem item = new AttachItem();
                        item.fromJSON(photo.getJSONObject("metadata"));
                        if (lookup.attachment(id, item, file -> attachmentBytesMatch(photo, id, file, account)) >= 0)
                            similar++;
                    }
                    return similar;
                }
                @Override public void considered(long id, int fields, int files) {
                    SyncWorkspaceSession.recovery(entry, mRemoteId, "candidate", id, fields, files);
                }
            });
            if (destination == FieldUploadRecovery.ABSENT && !where.isEmpty())
                throw new IOException("Cannot establish absence in a filtered selection");
            if (destination < 0) {
                SyncWorkspaceSession.recovery(entry, mRemoteId, "selection_empty", -1, -1, -1);
                return destination;
            }
        } else {
            SyncWorkspaceSession.recovery(entry, mRemoteId, "reuse_destination", destination, -1, -1);
        }
        final long chosen = destination;
        final JSONObject before = lookup.feature(chosen, srs);
        if (!NgwFeatureData.sameGeometry(submitted.getString("geom"), before.getString("geom")))
            throw new IOException("Recovery destination changed");
        if (!NgwFeatureData.sameSubmittedData(submitted, before)) {
            // A geometry match is not permission to overwrite another person's fields.
            // Preserve the original and bind the next search to the separate field copy.
            if (office >= 0 || UploadRecoveryJournal.selected(db,entry) >= 0)
                throw new IOException("Recovery version changed during lookup");
            preserveOfficeVersion(db, entry, chosen, before.toString());
            return FieldUploadRecovery.COPY;
        }
        LayerDatabaseTransaction.run(db, () -> {
            if (!currentLegacy(db, entry)) throw new SQLiteException("Recovery snapshot changed");
            UploadRecoveryJournal.select(db, entry, chosen);
            return null;
        });
        SyncWorkspaceSession.recovery(entry, mRemoteId,
                office < 0 ? "pinned_unchanged" : "field_copy_found", chosen, -1, -1);
        return chosen;
    }

    private void preserveOfficeVersion(SQLiteDatabase db, UploadOperationJournal.Entry entry,
                                       long remote, String version) {
        LayerDatabaseTransaction.run(db, () -> {
            if (!currentLegacy(db,entry)) throw new SQLiteException("Recovery snapshot changed");
            UploadRecoveryJournal.preserveOffice(db,entry,remote,version);
            return null;
        });
        SyncWorkspaceSession.recovery(entry,mRemoteId,"office_preserved",remote,-1,-1);
    }

    private static boolean exactAttachment(JSONObject parent,long file,AttachItem submitted) throws JSONException {
        JSONObject extensions = parent.optJSONObject("extensions");
        JSONArray files = extensions == null ? null : extensions.optJSONArray("attachment");
        if (files == null) return false;
        JSONObject found = null;
        for (int i=0; i<files.length(); i++) {
            JSONObject candidate = files.getJSONObject(i);
            if (UploadOperationJournal.serverId(candidate) != file) continue;
            if (found != null) throw new JSONException("Duplicate attachment ID");
            found = candidate;
        }
        return found != null && submitted.getDisplayName().equals(found.opt("name"))
                && found.has("description") && java.util.Objects.equals(
                submitted.getDescription()==null ? "" : submitted.getDescription(),
                found.isNull("description") ? "" : found.get("description"));
    }

    long lookupLegacyFeature(FieldUploadRecovery lookup, JSONObject submitted, int srs,
                             String selection) throws Exception {
        return lookup.legacyFeature(submitted,srs,selection);
    }

    JSONObject readLegacyDestination(FieldUploadRecovery lookup, long id, int srs) throws Exception {
        return lookup.feature(id, srs);
    }

    private boolean recoverLegacy(SQLiteDatabase db, AccountUtil.AccountData account, SyncResult result,
            String token, long record, long feature, long file, String operation, LegacyUploadRecovery schema) {
        long trace = FieldTrace.next();
        long startedAt = android.os.SystemClock.elapsedRealtime();
        FieldTrace.event("sync.recovery_start","op",trace,"layer",getId(),"row",record,"kind",operation);
        boolean complete = false;
        try (FieldTrace.Operation ignoredOwner=FieldTrace.operation(trace)) {
            UploadOperationJournal.Entry saved = reserveLegacy(db, account, token, record, feature, file, operation);
            if (saved == null || !currentLegacy(db,saved)) return false;
            // A durable FID wins even when the server no longer supports transactions.
            if (saved.remoteId >= 0 && (UploadOperationJournal.ACCEPTED.equals(saved.state)
                    || UploadOperationJournal.CONFIRMED.equals(saved.state))) {
                complete = finishRecovered(db, saved, saved.remoteId, result);
                return complete;
            }
            if (saved.payload.isEmpty() || "unknown".equals(operation) || "attachment_unknown".equals(operation))
                return false;
            if (schema == null) {
                UploadOperationJournal.state(db,saved,saved.state,-1,"upgrade_metadata_unavailable");
                return false;
            }
            LegacyUploadLinks links = uploadLinks(db);
            boolean displaced = links.displaced(feature);
            long destination = displaced ? -1 : links.server(feature);
            if (operation.endsWith("delete")) {
                complete = displaced ? preserveDeletion(db,saved,false) : recoverDeletion(db,saved,account,destination);
                return complete;
            }
            boolean photo = operation.startsWith("attachment_");
            FieldUploadRecovery lookup = new FieldUploadRecovery(account,mRemoteId);
            long match;
            LegacyUploadRecovery.Projection projection = null;
            if (photo) {
                // An attachment can never create its own parent or leave this account.
                if (displaced) return false; // Wait for the original parent's own new copy.
                HttpResponse response = readFeatureForReview(destination, account);
                if (response.getResponseCode() != 200
                        || UploadOperationJournal.serverId(new JSONObject(response.getResponseBody())) != destination)
                    return false;
                AttachItem submitted = UploadAttachmentRemap.submitted(saved);
                if ("attachment_update".equals(operation)
                        && exactAttachment(new JSONObject(response.getResponseBody()),file,submitted)) {
                    // The association already existed. Only acknowledge this exact ID,
                    // with both the submitted caption and the verified file contents.
                    if (!attachmentBytesMatch(saved,file,account)) return false;
                    match = file;
                } else {
                    match = lookup.legacyAttachment(destination,submitted,
                            new JSONObject(saved.payload).getLong("bytes"), id -> attachmentBytesMatch(saved,id,account));
                }
            } else {
                UploadTransactionJournal.Entry tx = UploadTransactionJournal.find(db,saved.layer,token);
                if (tx != null) {
                    if (!tx.target.equals(saved.target) || !tx.sourceSha.equals(UploadTransactionJournal.sha256(saved.payload)))
                        return false;
                    if (UploadTransactionJournal.COMMITTED.equals(tx.phase) && tx.remoteId >= 0) {
                        complete = finishRecovered(db,saved,tx.remoteId,result);
                        return complete;
                    }
                    if (tx.commitStarted) {
                        com.nextgis.maplib.util.NgwFeatureTransaction.Result replay =
                                com.nextgis.maplib.util.NgwFeatureTransaction.execute(db, saved, saved.target,
                                        mRemoteId, account, this::requestFeatureTransaction);
                        if (replay.accepted) {
                            complete = finishRecovered(db,saved,replay.remoteId,result);
                            return complete;
                        }
                        // Never execute a second commit. A transient failed read must be retried.
                        if (replay.response == null || replay.response.getResponseCode() >= 500
                                || replay.response.getResponseCode() == 401 || replay.response.getResponseCode() == 403)
                            return false;
                    }
                }
                String original = saved.payload;
                if (tx != null && mCRS != GeoConstants.CRS_WEB_MERCATOR) {
                    // Transaction data is frozen in SQLite's CRS. The plain route sends the layer CRS.
                    JSONObject body = new JSONObject(original);
                    if (body.has("geom")) {
                        GeoGeometry geom = GeoGeometryFactory.fromWKT(body.getString("geom"), GeoConstants.CRS_WEB_MERCATOR);
                        if (geom == null || !geom.project(mCRS)) return false;
                        body.put("geom",geom.toWKT(true));
                    }
                    original = body.toString();
                }
                projection = schema.project(original);
                if ("update".equals(operation) && !displaced && UploadRecoveryJournal.office(db,saved) < 0) {
                    HttpResponse response = readFeatureForReview(destination,account);
                    if (response.getResponseCode() == 200) {
                        JSONObject remote = new JSONObject(response.getResponseBody());
                        if (UploadOperationJournal.serverId(remote) != destination) return false;
                        if (!projection.deferred.isEmpty()) return holdForReview(db,saved,result,"upgrade_version_conflict");
                        if (NgwFeatureData.sameSubmittedData(projection.comparable,remote)) {
                            complete = finishRecovered(db,saved,destination,result);
                            return complete;
                        }
                        String before = LegacyUploadStore.baseline(db,saved);
                        if (before != null) {
                            LegacyUploadRecovery.Projection baseline = schema.project(before);
                            JSONObject patch = baseline.deferred.isEmpty()
                                    ? NgwFeatureData.pendingEdit(baseline.comparable,projection.comparable,remote) : null;
                            if (patch != null && patch.length() == 0) {
                                complete = finishRecovered(db,saved,destination,result);
                                return complete;
                            }
                            if (patch != null && !patch.has("geom") && remote.has("vid")) {
                                JSONObject meta = readResourceMetadataForHistory(account);
                                LegacyUploadRecovery current = transactionSchema(account,meta);
                                if (!currentLegacy(db,saved) || current.srs != schema.srs) return false;
                                NgwSyncIo.checkInterrupted();
                                try (UploadOperationJournal.Flight ignored = UploadOperationJournal.sending(db,saved)) {
                                    if (!com.nextgis.maplib.util.NgwFeatureTransaction.updateFields(mRemoteId,destination,
                                            remote,patch,meta,new JSONObject(current.transactionTypes),account,
                                            this::requestFeatureTransaction)) return false;
                                }
                                if (!NgwFeatureData.sameSubmittedData(patch,lookup.feature(destination,schema.srs)))
                                    return false;
                                complete = finishRecovered(db,saved,destination,result);
                                return complete;
                            }
                        }
                        preserveOfficeVersion(db,saved,destination,remote.toString());
                    } else if (response.getResponseCode() == 404) {
                        preserveOfficeVersion(db,saved,destination,new JSONObject().put("id",destination)
                                .put("status",404).toString());
                    } else return false;
                }
                String selection = mServerWhere == null ? "" : mServerWhere;
                DistrictFilterUtil.Decision filter = DistrictFilterUtil.resolveDistrictFilter(mNGWLayerType, mFields,
                        LayerGroup.findCollectorDistrict(this));
                if (filter.active && !mDistrictFilterActive)
                    selection = selection.isEmpty() ? filter.serverWhere : selection + "&" + filter.serverWhere;
                if (!("create".equals(operation) || "update".equals(operation)) || !projection.deferred.isEmpty())
                    return holdForReview(db,saved,result,"upgrade_version_conflict");
                if (getGeometryType() == GeoConstants.GTPoint) {
                    match = recoverPoint(db, saved, lookup, projection.comparable, schema.srs, selection, account);
                    if (match >= 0) {
                        complete = finishRecovered(db, saved, match, result);
                        return complete;
                    }
                } else {
                    long pinned = UploadRecoveryJournal.selected(db, saved);
                    match = pinned >= 0 ? pinned : selection.isEmpty()
                            ? lookupLegacyFeature(lookup,projection.comparable,schema.srs,selection)
                            : LegacyUploadRecovery.REVIEW;
                    if (match >= 0 && match != UploadRecoveryJournal.office(db,saved)) {
                        final long chosen = match;
                        // The list and item can change independently. Never acknowledge a
                        // different geometry, an office version or a changed field.
                        if (!NgwFeatureData.sameSubmittedData(projection.comparable, readLegacyDestination(lookup, chosen, schema.srs)))
                            return holdForReview(db, saved, result, "upgrade_version_conflict");
                        LayerDatabaseTransaction.run(db, () -> {
                            if (!currentLegacy(db, saved)) throw new SQLiteException("Archived row changed");
                            UploadRecoveryJournal.select(db, saved, chosen);
                            return null;
                        });
                        SyncWorkspaceSession.recovery(saved, mRemoteId,
                                pinned >= 0 ? "reuse_destination" : "pinned_unchanged", chosen, -1, -1);
                        complete = finishRecovered(db,saved,chosen,result);
                        return complete;
                    }
                }
                // Neither a missing result nor a search can disprove an external commit.
                if (tx != null && tx.commitStarted || UploadTransactionJournal.hasCommittedProof(tx))
                    return holdForReview(db, saved, result, "upgrade_committed_waiting_fid");
            }
            NgwSyncIo.checkInterrupted();
            if (photo) SyncWorkspaceSession.recovery(saved, mRemoteId,
                    match >= 0 ? "file_found" : match == LegacyUploadRecovery.ABSENT ? "file_missing" : "incomplete",
                    match, -1, -1);
            if (photo && match >= 0) {
                complete = finishRecovered(db,saved,match,result);
                return complete;
            }
            // A complete search is conclusive for other geometries too. A prior
            // incomplete response must not strand an old line or polygon forever.
            // Committed transactions and incomplete selections stopped above.
            if (match != LegacyUploadRecovery.ABSENT && match != FieldUploadRecovery.COPY)
                return holdForReview(db,saved,result,photo ? "upgrade_photo_review" : "upgrade_creation_review");
            UploadOperationJournal.Entry attempt = LayerDatabaseTransaction.run(db, () -> {
                if (!currentLegacy(db,saved) || !LegacyUploadStore.reserveCopy(db,saved,System.currentTimeMillis()))
                    return null;
                UploadOperationJournal.state(db,saved,UploadOperationJournal.SENDING,-1,"upgrade_copy_started");
                return UploadOperationJournal.find(db,saved.layer,saved.id);
            });
            if (attempt == null) return false;
            NgwSyncIo.checkInterrupted();
            if (photo) {
                complete = sendRecoveredAttachment(db,attempt,destination,result);
                return complete;
            }
            long assigned;
            try (UploadOperationJournal.Flight ignored = UploadOperationJournal.sending(db, attempt)) {
                HttpResponse post = addFeatureOnServer(projection.body.toString(),account);
                if (!post.isOk()) {
                    UploadOperationJournal.httpFailure(db,attempt,post.getResponseCode());
                    reportSyncHttpFailure("addFeature",feature,-1,result,post);
                    return false;
                }
                assigned = UploadOperationJournal.serverId(new JSONObject(post.getResponseBody()));
                // Persist the accepted ID before moving a single local file.
                LayerDatabaseTransaction.run(db, () -> {
                    UploadOperationJournal.state(db,attempt,UploadOperationJournal.ACCEPTED,assigned,"upgrade_copy_accepted");
                    LegacyUploadStore.outcome(db,attempt,assigned,"copy_accepted");
                    return null;
                });
            }
            UploadOperationJournal.Entry accepted = UploadOperationJournal.find(db,attempt.layer,attempt.id);
            complete = finishRecovered(db,accepted,assigned,result);
            return complete;
        } catch (InterruptedIOException cancelled) {
            result.stats.numIoExceptions++;
        } catch (IOException failure) {
            result.stats.numIoExceptions++;
        } catch (SQLiteException failure) {
            result.databaseError = true;
        } catch (Exception unverifiable) {
            result.stats.numConflictDetectedExceptions++;
        } finally {
            FieldTrace.event("sync.recovery_result","op",trace,"layer",getId(),"row",record,"ok",complete,
                    "duration",android.os.SystemClock.elapsedRealtime()-startedAt);
        }
        return false;
    }


    private boolean holdForReview(SQLiteDatabase db, UploadOperationJournal.Entry entry,
                                  SyncResult result, String reason) {
        LayerDatabaseTransaction.run(db, () -> {
            if (currentLegacy(db,entry) && !reason.equals(entry.reason))
                UploadOperationJournal.state(db,entry,UploadOperationJournal.UNCERTAIN,-1,reason);
            return null;
        });
        result.stats.numConflictDetectedExceptions++;
        return false;
    }

    private boolean sendRecoveredAttachment(SQLiteDatabase db, UploadOperationJournal.Entry entry,
                                             long parent, SyncResult result) {
        if (!currentLegacy(db,entry)) return false;
        QueuedMutation mutation = new QueuedMutation(entry);
        mQueuedMutation.set(mutation);
        try (UploadOperationJournal.Flight ignored = UploadOperationJournal.sending(db,entry)) {
            boolean sent = sendAttachOnServer(parent,entry.attachId,true,result);
            UploadOperationJournal.Entry current = UploadOperationJournal.find(db,entry.layer,entry.id);
            if (UploadOperationJournal.CONFIRMED.equals(current.state)) {
                LegacyUploadStore.outcome(db,current,current.remoteId,"file_confirmed");
                return sent;
            }
            if (UploadOperationJournal.SENDING.equals(current.state)) {
                if (mutation.httpStatus >= 0) UploadOperationJournal.httpFailure(db,current,mutation.httpStatus);
                else UploadOperationJournal.transportFailure(db,current,mutation.finalRequestStarted);
            }
            return false;
        } finally { mQueuedMutation.remove(); }
    }

    private boolean finishRecovered(SQLiteDatabase db, UploadOperationJournal.Entry entry, long remote,
                                    SyncResult result) {
        if (remote < 0) return false;
        final boolean file = entry.operation.startsWith("attachment_");
        UploadOperationJournal.Entry accepted = LayerDatabaseTransaction.run(db, () -> {
            if (!currentLegacy(db,entry)) return null;
            // A frozen upload is proof of only that version. If an old client reused
            // the change row during the upload, enqueue the newer version separately.
            if (!file && !entry.operation.endsWith("delete")) preserveLaterVersion(db,entry);
            if (!file && remote != entry.featureId && !uploadLinks(db).separate(entry.featureId,remote))
                preserveLocalFiles(db,entry);
            UploadOperationJournal.state(db,entry,UploadOperationJournal.ACCEPTED,remote,"upgrade_verified");
            LegacyUploadStore.outcome(db,entry,remote,"accepted");
            return UploadOperationJournal.find(db,entry.layer,entry.id);
        });
        if (accepted == null) return false;
        if (file) return finishCreatedAttachment(accepted,result);
        if ("update".equals(accepted.operation) && (remote == accepted.featureId
                || uploadLinks(db).separate(accepted.featureId,remote))) {
            UploadOperationJournal.acknowledge(db,getChangeTableName(),accepted,remote,-1);
            return true;
        }
        return finishCreatedFeature(accepted,result).success;
    }

    private void preserveLaterVersion(SQLiteDatabase db, UploadOperationJournal.Entry entry) {
        String changes = getChangeTableName();
        long later = -1;
        try (Cursor rows = FeatureChanges.getChanges(db,changes,entry.featureId)) {
            while (rows.moveToNext()) {
                int flags = rows.getInt(rows.getColumnIndexOrThrow(FIELD_OPERATION));
                long id = rows.getLong(rows.getColumnIndexOrThrow(FIELD_ID));
                if (id != entry.changeId && (flags & CHANGE_OPERATION_ATTACH) == 0
                        && (flags & Constants.CHANGE_OPERATION_CHANGED) != 0) {
                    LegacyUploadStore.follow(db,entry.layer,changes,id,entry.target);
                    if (later < 0) later = id;
                }
            }
        }
        if (LegacyUploadStore.waitingForSchema(db,entry)) return;
        try (Cursor current = db.query(entry.layer,null,FIELD_ID+"=?",
                new String[]{Long.toString(entry.featureId)},null,null,null)) {
            if (!current.moveToFirst()) return;
            JSONObject submitted = new JSONObject(entry.payload);
            JSONObject local = new JSONObject(cursorToJson(current,true));
            if (hasVerifiedLisaHistorySource()) {
                submitted = LisaHistoryFields.forComparison(submitted);
                local = LisaHistoryFields.forComparison(local);
            }
            // The wire representation used by the old client is lossy: SQL NULL can
            // disappear (text) or become zero (numbers). Never normalize the current
            // version that way. Reproduce the request only from the captured original.
            JSONObject proven = null;
            try (Cursor original = LegacyUploadStore.original(db,entry.layer,entry.id)) {
                if (original != null && original.moveToFirst()) {
                    JSONObject baseline = new JSONObject(cursorToJson(original,true));
                    if (hasVerifiedLisaHistorySource())
                        baseline = LisaHistoryFields.forComparison(baseline);
                    if (NgwFeatureData.sameSnapshot(submitted,baseline)) {
                        proven = baseline;
                    } else {
                        UploadTransactionJournal.Entry tx = UploadTransactionJournal.find(db,entry.layer,entry.id);
                        JSONObject wire = new JSONObject(tx == null ? cursorToJson(original, false, true)
                                : cursorToTransactionJson(original, true));
                        if (hasVerifiedLisaHistorySource()) wire = LisaHistoryFields.forComparison(wire);
                        if (NgwFeatureData.sameSnapshot(submitted,wire)) proven = baseline;
                    }
                } else if (LegacyUploadStore.baseline(db,entry) != null) {
                    proven = submitted;
                }
            }
            if (later < 0 && NgwFeatureData.sameSnapshot(proven == null ? submitted : proven,local)) return;
            long id = later >= 0 ? later : FeatureChanges.add(db,changes,entry.featureId,Constants.CHANGE_OPERATION_CHANGED);
            if (id < 0) throw new SQLiteException("Cannot preserve the later local version");
            LegacyUploadStore.follow(db,entry.layer,changes,id,entry.target);
            if (proven != null)
                LegacyUploadStore.rememberBaseline(db,entry.layer,changes,id,entry.target,proven.toString());
        } catch (Exception error) {
            throw new SQLiteException("Cannot compare local version before recovery",error);
        }
    }

    private void preserveLocalFiles(SQLiteDatabase db, UploadOperationJournal.Entry entry) {
        if (!"update".equals(entry.operation)) return;
        // The office feature and its attachments are never moved on the server. All
        // locally stored files need their own association when a field copy is made.
        File directory = new File(mPath,Long.toString(entry.featureId));
        if (!new File(directory,"meta.json").isFile()) return;
        try {
            for (long id : UploadAttachmentRemap.localFiles(mPath,entry.featureId)) {
                if (FeatureChanges.isAttachChanges(db,getChangeTableName(),entry.featureId,id)) continue;
                long row = FeatureChanges.add(db,getChangeTableName(),entry.featureId,id,Constants.CHANGE_OPERATION_NEW);
                LegacyUploadStore.follow(db,entry.layer,getChangeTableName(),row,entry.target);
            }
        } catch (IOException | JSONException badMetadata) {
            throw new SQLiteException("Invalid attachment inventory",badMetadata);
        }
    }

    private boolean recoverDeletion(SQLiteDatabase db, UploadOperationJournal.Entry entry,
                                    AccountUtil.AccountData account, long destination) throws Exception {
        // Old delete records carry {} rather than the previous remote version. Never
        // issue a blind DELETE, even after a prior timeout or a filtered empty list.
        HttpResponse response = readFeatureForReview(destination,account);
        boolean file = "attachment_delete".equals(entry.operation);
        boolean absent = response.getResponseCode() == 404;
        if (!absent) {
            if (response.getResponseCode() != 200) return false;
            JSONObject item = new JSONObject(response.getResponseBody());
            if (UploadOperationJournal.serverId(item) != destination) return false;
            if (file) {
                JSONObject extensions = item.getJSONObject("extensions");
                if (!extensions.has("attachment")) return false;
                JSONArray files = extensions.isNull("attachment") ? new JSONArray() : extensions.getJSONArray("attachment");
                absent = true;
                for (int i=0;i<files.length();i++) {
                    if (UploadOperationJournal.serverId(files.getJSONObject(i)) == entry.attachId) absent = false;
                }
            }
        }
        return preserveDeletion(db,entry,absent);
    }

    private boolean preserveDeletion(SQLiteDatabase db, UploadOperationJournal.Entry entry, boolean missing) {
        return LayerDatabaseTransaction.run(db, () -> {
            if (!currentLegacy(db,entry)) return false;
            if (FeatureChanges.acknowledgeRecord(db,getChangeTableName(),entry.changeId,entry.id) != 1)
                throw new SQLiteException("Delete intent changed");
            String reason = missing ? "upgrade_target_absent" : "upgrade_kept_remote";
            LegacyUploadStore.outcome(db,entry,-1,reason);
            UploadOperationJournal.state(db,entry,UploadOperationJournal.PRESERVED,-1,reason);
            return true;
        });
    }

    public boolean sendLocalChanges(SyncResult syncResult)
    {
        com.nextgis.maplib.util.FieldTrace.event("sync.outbox","layer",getId());
        if (TextUtils.isEmpty(mAccountName)) return true;
        if (mSyncType == Constants.SYNC_NONE || mWriteDenied || !isRemoteSendAllowed()
                || hasUnqueuedFieldWork()) {
            syncResult.stats.numConflictDetectedExceptions++;
            return false;
        }
        if (com.nextgis.maplib.util.ProjectRecoveryGuard.isSyncBlocked(this)) {
            syncResult.stats.numConflictDetectedExceptions++;
            return false;
        }
        try (NgwSyncIo.OutboundWrite ignored = NgwSyncIo.beginOutboundWrite()) {
            return sendLocalChangesInternal(syncResult);
        } finally {
            // A later immediate-upload pass must verify the source again, including after restart.
            mVerifiedLisaHistory = null;
        }
    }

    private boolean sendLocalChangesInternal(SyncResult syncResult)
    {
        HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName() + " sendLocalChanges START" );

        String changeTableName = getChangeTableName();
        if (DatabaseContext.getDatabaseForLayer(this, false).inTransaction()) {
            syncResult.databaseError = true;
            return false;
        }
        long changesCount = FeatureChanges.getChangeCount(DatabaseContext.getDatabaseForLayer(this, false), changeTableName);
        if (Constants.DEBUG_MODE) {
            Log.d(Constants.TAG, "sendLocalChanges: " + changesCount);
        }

        HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName() + " sendLocalChanges changesCount " + changesCount);
        if (0 == changesCount) {
            HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName() + " sendLocalChanges 0 - EXIT" );
            return true;
        }

        boolean isError = false;
        // Freeze the ready queue after policy/legacy repair, before FID reassignment or HTTP.
        SyncWorkspaceSession.plan(this, DatabaseContext.getDatabaseForLayer(this, false), changeTableName);
        int pushTotal = changesCount > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) changesCount;
        int sent = 0;
        NgwSyncProgress.reportPush(0, pushTotal);

        try {
            NgwSyncIo.checkInterrupted();
            LegacyUploadStore.capture(DatabaseContext.getDatabaseForLayer(this,false));
            FeatureChanges.ensureOperationIdentity(DatabaseContext.getDatabaseForLayer(this, false), changeTableName);
            // get column's IDs, there is at least one entry
            Cursor changeCursor = FeatureChanges.getFirstChangeFromRecordId(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, 0);
            changeCursor.moveToFirst();

            int recordIdColumn = changeCursor.getColumnIndex(Constants.FIELD_ID);
            int featureIdColumn = changeCursor.getColumnIndex(Constants.FIELD_FEATURE_ID);
            int operationColumn = changeCursor.getColumnIndex(Constants.FIELD_OPERATION);
            int attachIdColumn = changeCursor.getColumnIndex(Constants.FIELD_ATTACH_ID);
            int attachOperationColumn =
                    changeCursor.getColumnIndex(Constants.FIELD_ATTACH_OPERATION);

            long nextChangeRecordId = changeCursor.getLong(recordIdColumn);

            changeCursor.close();

            final AccountUtil.AccountData accountData = AccountUtil.getAccountData(mContext, mAccountName);
            // Immediate upload can bypass full sync, and a resource can be rebound since import.
            SQLiteDatabase owner = DatabaseContext.getDatabaseForLayer(this, false);
            LegacyUploadLinks links = uploadLinks(owner);
            if (!links.empty()) links.protectOccupied(owner,mPath.getName(),changeTableName,uploadTarget(accountData));
            UploadOperationJournal.recoverUnanswered(owner,mPath.getName(),changeTableName);
            boolean recovering = LegacyUploadStore.pending(owner,mPath.getName(),changeTableName);
            LegacyUploadRecovery schema = null;
            if (recovering) {
                prepareLegacyUploads();
                JSONObject metadata = readResourceMetadataForHistory(accountData);
                verifyLisaHistoryMetadata(metadata, accountData.url);
                try {
                    schema = new LegacyUploadRecovery(metadata,mRemoteId,mCRS,mAccountName,accountData.url);
                    String cls = metadata.getJSONObject("resource").getString("cls");
                    if (!("vector_layer".equals(cls) && mNGWLayerType == Connection.NGWResourceTypeVectorLayer
                            || "postgis_layer".equals(cls) && mNGWLayerType == NGWResourceTypePostgisLayer))
                        throw new JSONException("Resource class changed");
                } catch (JSONException unavailable) {
                    schema = null;
                    // Already acknowledged IDs can still be finished locally. No writes without proof.
                    syncResult.stats.numIoExceptions++;
                }
            } else refreshLisaHistoryFromServer(accountData);
            Set<Long> blockedFamilies = new HashSet<>();
            long recoveryBoundary = recovering ? FeatureChanges.getLastChangeRecordId(owner,changeTableName) : Long.MAX_VALUE;
            while (true) {
                // Do not start another remote mutation after cancellation. A mutation already
                // sent is allowed to resolve so its local change record has an unambiguous state.
                NgwSyncIo.checkInterrupted();

                changeCursor = FeatureChanges.getFirstChangeFromRecordId(DatabaseContext.getDatabaseForLayer(this, false), changeTableName,
                        nextChangeRecordId);

                if (null == changeCursor) {
                    break;
                }

                if (!changeCursor.moveToFirst()) {
                    // no more change records
                    changeCursor.close();
                    break;
                }

                long changeRecordId = changeCursor.getLong(recordIdColumn);
                if (changeRecordId > recoveryBoundary) {
                    changeCursor.close();
                    break;
                }
                nextChangeRecordId = changeRecordId + 1;

                long changeFeatureId = changeCursor.getLong(featureIdColumn);
                int changeOperation = changeCursor.getInt(operationColumn);
                long changeAttachId = changeCursor.getLong(attachIdColumn);
                int changeAttachOperation = changeCursor.getInt(attachOperationColumn);

                changeCursor.close();

                long lastChangeRecordId = FeatureChanges.getLastChangeRecordId(DatabaseContext.getDatabaseForLayer(this, false), changeTableName);

                SQLiteDatabase uploadDb = DatabaseContext.getDatabaseForLayer(this, false);
                boolean creating = (changeOperation & Constants.CHANGE_OPERATION_ATTACH) == 0
                        && (changeOperation & Constants.CHANGE_OPERATION_NEW) != 0
                        && (changeOperation & Constants.CHANGE_OPERATION_DELETE) == 0;
                if (blockedFamilies.contains(changeFeatureId)
                        || com.nextgis.maplib.util.FeatureSaveJournal.isUploadHeld(uploadDb, mPath.getName(), changeFeatureId)
                        || !creating && (com.nextgis.maplib.util.UploadOperationJournal.blocksFeature(
                                uploadDb, mPath.getName(), changeTableName, changeFeatureId)
                        || FeatureChanges.isChanges(uploadDb, changeTableName, changeFeatureId, Constants.CHANGE_OPERATION_NEW))) {
                    isError = true;
                    continue;
                }

                String token = recovering ? FeatureChanges.operationId(uploadDb,changeTableName,changeRecordId) : null;
                if (recovering && LegacyUploadStore.contains(uploadDb,mPath.getName(),token)) {
                    String kind = queuedOperation(changeOperation,changeAttachOperation);
                    if (!recoverLegacy(uploadDb,accountData,syncResult,token,changeRecordId,
                            changeFeatureId,changeAttachId,kind,schema)) {
                        isError = true;
                        if (!kind.startsWith("attachment_"))
                            blockedFamilies.add(changeFeatureId);
                    } else if (kind.endsWith("delete")) {
                        SyncWorkspaceSession.observe(this,"delete_intent_preserved",-1,null,0,null);
                    } else SyncWorkspaceSession.confirmed(this, kind, changeFeatureId, changeAttachId);
                } else if (creating) {
                    FeaturePushResult pushed = addFeatureOnServer(changeFeatureId, syncResult, accountData,
                            changeRecordId, lastChangeRecordId);
                    if (pushed.success) SyncWorkspaceSession.confirmed(this, "create", pushed.remoteFeatureId, -1);
                    if (pushed.success && !NgwSyncIo.isCancellationRequested())
                        refreshFeatureFromServerAfterPush(pushed.localFeatureId, accountData, "addFeature");
                    if (!pushed.success) {
                        isError = true;
                        blockedFamilies.add(changeFeatureId);
                    }
                } else {
                    boolean attachment = (changeOperation & Constants.CHANGE_OPERATION_ATTACH) != 0;
                    String operation = attachment
                            ? changeAttachOperation == Constants.CHANGE_OPERATION_NEW ? "attachment_create"
                            : changeAttachOperation == Constants.CHANGE_OPERATION_CHANGED ? "attachment_update"
                            : changeAttachOperation == Constants.CHANGE_OPERATION_DELETE ? "attachment_delete" : null
                            : (changeOperation & Constants.CHANGE_OPERATION_DELETE) != 0 ? "delete"
                            : (changeOperation & Constants.CHANGE_OPERATION_CHANGED) != 0 ? "update" : null;
                    if (operation == null || !sendQueuedMutation(operation, changeFeatureId, changeAttachId,
                            changeRecordId, lastChangeRecordId, accountData, syncResult)) {
                        isError = true;
                        if (!attachment) blockedFamilies.add(changeFeatureId);
                    } else SyncWorkspaceSession.confirmed(this, operation, changeFeatureId, changeAttachId);
                }
                sent++;
                NgwSyncProgress.reportPush(sent, pushTotal);
            }

            // check records count changing
            if (changesCount != FeatureChanges.getChangeCount(DatabaseContext.getDatabaseForLayer(this, false), changeTableName)) {
//                mCache.save(new File(mPath, RTREE));  // useless due to save in notifyUpdate
//                if (DEBUG_MODE)
//                    Log.d(Constants.TAG, "mCache: saving sendLocalChanges");
                //notify to reload changes
                getContext().sendBroadcast(
                        new Intent(SyncAdapter.SYNC_CHANGES)
                                .setPackage(getContext().getPackageName())
                );
            }

        } catch (InterruptedIOException canceled) {
            HyperLog.v(Constants.TAG, "NGW sendLocalChanges canceled layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100) + "\"");
            return false;
        } catch (SQLiteException e) {
            HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName() + " SQLiteException " + e.getMessage());
            isError = true;
            syncResult.databaseError = true;
            syncResult.stats.numConflictDetectedExceptions++;
            if (Constants.DEBUG_MODE) {
                Log.d(Constants.TAG, "proceed sendLocalChanges() failed");
            }
            e.printStackTrace();
        }

        if (isError) {
            HyperLog.w(Constants.TAG, "NGW sendLocalChanges incomplete layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100) + "\" res=" + mRemoteId
                    + " pendingChanges=" + FeatureChanges.getChangeCount(DatabaseContext.getDatabaseForLayer(this, false), changeTableName));
        }

        return !isError && FeatureChanges.getChangeCount(DatabaseContext.getDatabaseForLayer(this, false), changeTableName) == 0;
    }


    private boolean changeAttachOnServer(long featureId,long attachId,SyncResult syncResult) {
        if(!mNet.isNetworkAvailable()) {SyncResultUtil.markNetworkUnavailable(syncResult);return false;}
        try {
            QueuedMutation mutation=mQueuedMutation.get();
            AttachItem attach=mutation==null?getAttach(Long.toString(featureId),Long.toString(attachId))
                    :com.nextgis.maplib.util.UploadAttachmentRemap.submitted(mutation.receipt);
            if(attach==null) {syncResult.databaseError=true;return false;}
            JSONObject body=new JSONObject().put(Constants.JSON_NAME_KEY,attach.getDisplayName()).put("description",attach.getDescription());
            HttpResponse response=changeAttachOnServer(featureId,attachId,body.toString());
            if(!response.isOk()) {reportSyncHttpFailure("changeAttach",featureId,attachId,syncResult,response);return false;}
            return true;
        }catch(IOException error) {
            SyncResultUtil.markConnectFailed(syncResult);syncResult.stats.numUpdates++;return false;
        }catch(JSONException error) {syncResult.stats.numParseExceptions++;return false;}
        catch(IllegalStateException error) {syncResult.stats.numAuthExceptions++;return false;}
    }


    protected HttpResponse changeAttachOnServer(long featureId, long attachId, String putData) throws IOException {
        AccountUtil.AccountData accountData = AccountUtil.getAccountData(mContext, mAccountName);
        String url = NGWUtil.getFeatureAttachmentUrl(accountData.url, mRemoteId, featureId) + attachId;
        return NetworkUtil.put(url, putData, accountData.login,
                accountData.password, false);
    }

    private boolean deleteAttachOnServer(
            long featureId,
            long attachId,
            SyncResult syncResult)
    {
        if (!mNet.isNetworkAvailable()) {
            SyncResultUtil.markNetworkUnavailable(syncResult);
            return false;
        }

        try {
            HttpResponse response = deleteAttachOnServer(featureId, attachId);

            if (!response.isOk()) {
                reportSyncHttpFailure("deleteAttach", featureId, attachId, syncResult, response);
                return false;
            }

            return true;
        } catch (IOException e) {
            HyperLog.v(Constants.TAG, "deleteAttachOnServer IOException: " + e.getMessage());
            log(e, "deleteAttachOnServer IOException");
            SyncResultUtil.markConnectFailed(syncResult);
            syncResult.stats.numDeletes++;
            return false;
        } catch (IllegalStateException e) {
            HyperLog.v(Constants.TAG, "deleteAttachOnServer IllegalStateException: " + e.getMessage());
            log(e, "deleteAttachOnServer IllegalStateException");
            syncResult.stats.numAuthExceptions++;
            return false;
        }
    }

    protected HttpResponse deleteAttachOnServer(long featureId, long attachId) throws IOException {
        AccountUtil.AccountData accountData = AccountUtil.getAccountData(mContext, mAccountName);

        return NetworkUtil.delete(NGWUtil.getFeatureAttachmentUrl(accountData.url, mRemoteId, featureId)
                + attachId, accountData.login, accountData.password, false);
    }


    protected boolean sendAttachOnServer(long featureId,long attachId,boolean useTus,SyncResult syncResult) {
        QueuedMutation mutation=mQueuedMutation.get();
        if(mutation==null) {
            // A non-idempotent transfer must have a durable queued identity.
            syncResult.databaseError=true;return false;
        }
        mutation.attachmentImplementationEntered=true;
        if(!mNet.isNetworkAvailable()) {SyncResultUtil.markNetworkUnavailable(syncResult);return false;}
        SQLiteDatabase db=DatabaseContext.getDatabaseForLayer(this,false);
        boolean firstPhase=true;
        try {
            AttachItem attach=com.nextgis.maplib.util.UploadAttachmentRemap.submitted(mutation.receipt);
            com.nextgis.maplib.util.UploadAttachmentRemap.payloadFile(mPath,mutation.receipt);
            NgwSyncIo.checkInterrupted();
            HttpResponse response;JSONObject upload;
            if(useTus) {
                response=sendAttachOnServerViaTus(featureId,attach);
                if(!response.isOk()) {reportSyncHttpFailure("sendAttachTus",featureId,attachId,syncResult,response);return false;}
                firstPhase=false;upload=new JSONObject(response.getResponseBody());
                if(!proceedAttachFromTus(upload,syncResult))return false;
            } else {
                firstPhase=false;response=sendAttachOnServerOldStyle(featureId,attach);
                if(!response.isOk()) {reportSyncHttpFailure("sendAttachOld",featureId,attachId,syncResult,response);return false;}
                upload=new JSONObject(response.getResponseBody());
                if(!proceedAttachOldStyle(upload,syncResult))return false;
                upload=upload.getJSONArray("upload_meta").getJSONObject(0);
            }
            NgwSyncIo.checkInterrupted();
            // Persist the association boundary before the only non-idempotent object POST.
            com.nextgis.maplib.util.UploadOperationJournal.state(db,mutation.receipt,
                    com.nextgis.maplib.util.UploadOperationJournal.SENDING,-1,"awaiting_attachment_association");
            mutation.finalRequestStarted=true;mutation.httpStatus=-1;
            response=sendFeatureAttachOnServer(upload,featureId,attach);
            if(!response.isOk()) {reportSyncHttpFailure("sendFeatureAttach",featureId,attachId,syncResult,response);return false;}
            long id=com.nextgis.maplib.util.UploadOperationJournal.serverId(new JSONObject(response.getResponseBody()));
            com.nextgis.maplib.util.UploadOperationJournal.state(db,mutation.receipt,
                    com.nextgis.maplib.util.UploadOperationJournal.ACCEPTED,id,"server_attachment_id_received");
            return finishCreatedAttachment(com.nextgis.maplib.util.UploadOperationJournal.find(db,mPath.getName(),mutation.receipt.id),syncResult);
        }catch(IOException error) {
            if(firstPhase&&error instanceof SocketException)return sendAttachOnServer(featureId,attachId,false,syncResult);
            SyncResultUtil.markConnectFailed(syncResult);syncResult.stats.numInserts++;return false;
        }catch(JSONException error) {
            if(mutation.finalRequestStarted)com.nextgis.maplib.util.UploadOperationJournal.state(db,mutation.receipt,
                    com.nextgis.maplib.util.UploadOperationJournal.UNCERTAIN,-1,"invalid_server_attachment_id");
            syncResult.stats.numParseExceptions++;return false;
        }catch(IllegalStateException error) {
            syncResult.stats.numAuthExceptions++;return false;
        }
    }


    protected boolean proceedAttachFromTus(JSONObject result, SyncResult syncResult) throws JSONException {
        // get attach info // old json  answer
        //        if (!result.has("upload_meta")) {
        //            if (Constants.DEBUG_MODE) {
        //                Log.d(Constants.TAG, "Problem sendAttachOnServer(), result has not upload_meta, result: " + result.toString());
        //            }
        //            syncResult.stats.numParseExceptions++;
        //            return false;
        //        }

        if (!(result.has("id" ) || result.has("size") || result.has("mime_type") )){
            if (Constants.DEBUG_MODE) {
                Log.d(Constants.TAG, "Problem sendAttachOnServer(), result upload_meta length() == 0");
            }
            HyperLog.v(Constants.TAG, "NGWVectorLayer: sendAttachOnServer  proceedAttach FAILED with result " + result.toString());
            syncResult.stats.numParseExceptions++;
            return false;
        }

        //old json  answer
        //        JSONArray uploadMetaArray = result.getJSONArray("upload_meta");
        //        if (uploadMetaArray.length() == 0) {
        //            if (Constants.DEBUG_MODE) {
        //                Log.d(Constants.TAG, "Problem sendAttachOnServer(), result upload_meta length() == 0");
        //            }
        //            syncResult.stats.numParseExceptions++;
        //            return false;
        //        }
        return true;
    }


    protected boolean proceedAttachOldStyle(JSONObject result, SyncResult syncResult) throws JSONException {
        // get attach info
        if (!result.has("upload_meta")) {
            if (Constants.DEBUG_MODE) {
                Log.d(Constants.TAG, "Problem sendAttachOnServer(), result has not upload_meta, result: " + result.toString());
            }
            syncResult.stats.numParseExceptions++;
            return false;
        }

        JSONArray uploadMetaArray = result.getJSONArray("upload_meta");
        if (uploadMetaArray.length() == 0) {
            if (Constants.DEBUG_MODE) {
                Log.d(Constants.TAG, "Problem sendAttachOnServer(), result upload_meta length() == 0");
            }
            syncResult.stats.numParseExceptions++;
            return false;
        }

        return true;

    }

    protected HttpResponse sendFeatureAttachOnServer(JSONObject result, long featureId, AttachItem attach) throws JSONException, IOException {

        // add attachment to row
        JSONObject postJsonData = new JSONObject();
        //JSONArray uploadMetaArray = result.getJSONArray("upload_meta");
        //postJsonData.put("file_upload", uploadMetaArray.get(0));
        postJsonData.put("file_upload", result);
        postJsonData.put("description", attach.getDescription());
        postJsonData.put("name",attach.getDisplayName() ); //  result.has("name") ? result.getString("name") : "");
        String postload = postJsonData.toString();
        if (Constants.DEBUG_MODE) {
            Log.d(Constants.TAG, "postload: " + postload);
        }

        // get account data
        AccountUtil.AccountData accountData = AccountUtil.getAccountData(mContext, mAccountName);

        // upload file
        String url = NGWUtil.getFeatureAttachmentUrl(accountData.url, mRemoteId, featureId);

        HyperLog.v(Constants.TAG, "sendFeatureAttachOnServer start url = " + url + " data" + postload);

        // update record in NGW
        return NetworkUtil.post(url, postload, accountData.login, accountData.password, false);
    }

    protected HttpResponse sendAttachOnServerViaTus(long featureId, AttachItem attach) throws IOException {
        // fill attach info
        String fileName = attach.getDisplayName();
        File filePath = attachmentTransferFile(featureId, attach);
        long length = 0;
        if (filePath.exists())
            length = filePath.length();

        String fileMime = attach.getMimetype();

        // get account data
        AccountUtil.AccountData accountData = AccountUtil.getAccountData(mContext, mAccountName);

        // upload file
        String url = NGWUtil.getFileUploadUrlViaTus(accountData.url);

        HyperLog.v(Constants.TAG, "sendAttachOnServer start url = " + url + " filename = "+ fileName + " filepath=" + filePath);

        return NetworkUtil.postFileViaTus(url, fileName, filePath, length, fileMime, accountData.login, accountData.password, false);
    }


    protected HttpResponse sendAttachOnServerOldStyle(long featureId, AttachItem attach) throws IOException {
        // fill attach info
        String fileName = attach.getDisplayName();
        File filePath = attachmentTransferFile(featureId, attach);
        long length = 0;
        if (filePath.exists())
            length = filePath.length();

        String fileMime = attach.getMimetype();

        // get account data
        AccountUtil.AccountData accountData = AccountUtil.getAccountData(mContext, mAccountName);

        // upload file
        String url = NGWUtil.getFileUploadUrlOld(accountData.url);

        HyperLog.v(Constants.TAG, "sendAttachOnServer start url = " + url + " filename = "+ fileName + " filepath=" + filePath);

        HyperLog.v(Constants.TAG, "NGWVectorLayer: start sent attach to " + url);

        return NetworkUtil.postFileOld(url, fileName, filePath, fileMime, accountData.login, accountData.password, false);
    }

    private File attachmentTransferFile(long featureId, AttachItem attach) throws IOException {
        QueuedMutation mutation=mQueuedMutation.get();
        if(mutation==null)return new File(mPath,featureId+File.separator+attach.getAttachId());
        try {return com.nextgis.maplib.util.UploadAttachmentRemap.payloadFile(mPath,mutation.receipt);}
        catch(JSONException error) {throw new IOException("Invalid immutable attachment snapshot",error);}
    }

    /**
     * Classifies HTTP failure into {@link SyncResult} counters and writes one bounded diagnostic line.
     */
    protected void reportSyncHttpFailure(
            String operation,
            long featureId,
            long attachId,
            SyncResult syncResult,
            HttpResponse response) {
        com.nextgis.maplib.util.SyncWorkspaceSession.observe(this, operation,
                response == null ? 0 : response.getResponseCode(), null, 0, null);
        if (response != null) {
            QueuedMutation mutation = mQueuedMutation.get();
            if (mutation != null) mutation.httpStatus = response.getResponseCode();
            long ioBefore = syncResult.stats.numIoExceptions;
            log(syncResult, String.valueOf(response.getResponseCode()));
            if (ioBefore >= 0 && ioBefore < Long.MAX_VALUE
                    && syncResult.stats.numIoExceptions == ioBefore + 1
                    && NetworkUtil.isTransientNgwHttpError(response.getResponseCode(),
                            response.getResponseBody(), response.getResponseMessage())
                    && NetworkUtil.isTemporaryNgwServerFailure(response.getResponseCode(),
                            response.getResponseBody(), response.getResponseMessage())) {
                SyncResultUtil.recordServerTemporarilyUnavailableReason(syncResult);
            }
        }
        HyperLog.w(Constants.TAG, ProdLogUtil.ngwHttpFailure(operation, getName(), mRemoteId, featureId, attachId,
                response));
    }

    protected void log(SyncResult syncResult, String code) {
        int responseCode;
        try {
            responseCode = Integer.parseInt(code);
        } catch (NumberFormatException e) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer bad HTTP token layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100) + "\" res=" + mRemoteId
                    + " token=\"" + ProdLogUtil.truncateForLog(code, 48) + "\"");
            syncResult.stats.numIoExceptions++;
            syncResult.stats.numEntries++;
            return;
        }
        switch (responseCode) {
            case HttpURLConnection.HTTP_UNAUTHORIZED:
            case HttpURLConnection.HTTP_FORBIDDEN:
                syncResult.stats.numAuthExceptions++;
                break;
            case 1:
                syncResult.stats.numParseExceptions++;
                break;
            case 0:
                SyncResultUtil.markConnectFailed(syncResult);
                break;
            case HttpURLConnection.HTTP_NOT_FOUND:
            case HttpURLConnection.HTTP_INTERNAL_ERROR:
                syncResult.stats.numIoExceptions++;
                syncResult.stats.numEntries++;
                break;
            default:
                syncResult.stats.numIoExceptions++;
                syncResult.stats.numEntries++;
                break;
        }
    }


    protected void log(Exception e, String tag) {
        e.printStackTrace();
        HyperLog.w(Constants.TAG, tag + ": " + e.getClass().getSimpleName()
                + (e.getMessage() != null ? " " + ProdLogUtil.truncateForLog(e.getMessage(), 360) : ""));
        if (Constants.DEBUG_MODE) {
            String error = e.getLocalizedMessage() == null ? tag + ": Exception" : e.getLocalizedMessage();
            Log.d(Constants.TAG, error);
        }
    }


    protected void changeFeatureId(
            long oldFeatureId,
            long newFeatureId)
    {
        if (oldFeatureId == newFeatureId) {
//            Log.e("FEA", "changeFeatureId equals  - exit");

            return;
        }

        MapContentProviderHelper map = DatabaseContext.getMapForLayer(this);
        //update id in DB
        if (Constants.DEBUG_MODE) {
            Log.d(Constants.TAG, "old id: " + oldFeatureId + " new id: " + newFeatureId);
        }
        SQLiteDatabase db = map.getDatabase(false);
        ContentValues values = new ContentValues();
        values.put(Constants.FIELD_ID, newFeatureId);
        if (db.update(mPath.getName(), values, Constants.FIELD_ID + " = " + oldFeatureId, null)
                != 1) {
            Log.w(Constants.TAG, "failed to set new id");
//            Log.e("FEA", "changeFeatureId failed!!!");

        }

        //update id in cache
        Intent notify = new Intent(Constants.NOTIFY_UPDATE);
        notify.putExtra(Constants.FIELD_OLD_ID, oldFeatureId);
        notify.putExtra(Constants.FIELD_ID, newFeatureId);
        notify.putExtra(Constants.ATTRIBUTES_ONLY, true);
        notify.putExtra(Constants.NOTIFY_LAYER_NAME, mPath.getName());
        notify.setPackage(getContext().getPackageName());
        sendWorkspaceNotification(notify);

        //rename photo id folder if exist
        File photoFolder = new File(mPath, "" + oldFeatureId);
        if (photoFolder.exists()) {
            if (photoFolder.renameTo(new File(mPath, "" + newFeatureId))) {

                int chRes = FeatureChanges.changeFeatureIdForAttaches(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(),
                        oldFeatureId, newFeatureId);
                if (chRes <= 0) {
                    if (Constants.DEBUG_MODE) {
                        Log.d(Constants.TAG,
                                "Feature ID for attaches not changed, oldFeatureId: " + oldFeatureId
                                        + ", newFeatureId: " + newFeatureId);
                    }
                }

            } else {
                if (Constants.DEBUG_MODE) {
                    Log.d(Constants.TAG, "rename photo folder " + oldFeatureId + "failed");
                }
            }
        }
    }

    // true - 404 was and proceed, false - no 404 happen
    public void clearLayerSync(final NGWVectorLayer ngwVectorLayer) {

        if (!shouldConvertMissingNgwLayerToLocal(
                ngwVectorLayer == null ? null : ngwVectorLayer.getLayerOriginMetadata())) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: managed layer 404 deferred to Collector"
                    + " composition sync layer=\"" + ngwVectorLayer.getName() + "\" remoteId="
                    + ngwVectorLayer.getRemoteId());
            return;
        }

        // 404 response  on get feature - reature not on server (deleted)
        // need to turn off sync,
        ngwVectorLayer.setSyncType(Constants.SYNC_NONE);
        VectorLayerRenderCache.invalidateOnDataChange(ngwVectorLayer);
        ngwVectorLayer.toVectorLayer(ngwVectorLayer.getUniqId());


        String message = String.format(getContext().getString(R.string.warning_layer_not_exist),
                ngwVectorLayer.getName());
        String title = getContext().getString(R.string.warning_layer_not_exist_title);

        Intent msg = new Intent(MESSAGE_ALERT_INTENT);
        msg.putExtra(MESSAGE_EXTRA, message);
        msg.putExtra(MESSAGE_TITLE_EXTRA, title);
        msg.setPackage(getContext().getPackageName());
        getContext().sendBroadcast(msg);
        com.nextgis.maplib.datasource.ngw.SyncAdapter.showNotify(getContext(), message, title);
        return;
    }


    static boolean shouldConvertMissingNgwLayerToLocal(LayerOriginMetadata origin)
    {
        return origin == null || !origin.isManagedByProject();
    }

    private enum ConfigRefreshOutcome {
        CONTINUE_TO_FEATURES,
        FINISH_LAYERSYNC_OK,
        /** Device has no network; pull cannot run. */
        NETWORK_UNAVAILABLE,
    }

    /**
     * Fetches NGW resource metadata and reconciles server description (style/config) with local
     * state. Used from full data sync and from SYNC_NONE paths so server-side description updates
     * are always applied.
     */
    private ConfigRefreshOutcome tryRefreshServerResourceMetaAndConfig() {
        return tryRefreshServerResourceMetaAndConfig(null);
    }

    private ConfigRefreshOutcome tryRefreshServerResourceMetaAndConfig(SyncResult syncResult) {
        long start = android.os.SystemClock.elapsedRealtime();
        try {
            return refreshResourceConfig(syncResult);
        } finally {
            syncMetric("config", start);
        }
    }

    public boolean saveVerifiedSyncConfig() {
        if (!save() || !persistNgwIdentityBackup()) return false;
        try {
            JSONObject disk = new JSONObject(new String(
                    new android.util.AtomicFile(getFileName()).readFully(), java.nio.charset.StandardCharsets.UTF_8));
            return disk.getInt(JSON_SYNC_TYPE_KEY) == mSyncType
                    && disk.getInt(JSON_SYNC_DIRECTION_KEY) == mSyncDirection
                    && disk.getBoolean(POLICY_KEY) == mSyncRequired
                    && disk.getLong(Constants.JSON_ID_KEY) == mRemoteId
                    && TextUtils.equals(disk.getString(JSON_ACCOUNT_KEY), mAccountName);
        } catch (IOException | JSONException e) {
            return false;
        }
    }

    void applyPublishedSync(JSONObject cfg, JSONObject meta) throws JSONException {
        NgwSyncPolicy.validate(cfg);
        if (!cfg.has(JSON_SYNC_TYPE_KEY)) return;
        if (mRemoteId <= 0 || meta.getJSONObject("resource").getLong("id") != mRemoteId)
            throw new JSONException("Mismatched WebGIS resource");
        int mask = cfg.getInt(JSON_SYNC_TYPE_KEY);
        int direction = cfg.optInt(JSON_SYNC_DIRECTION_KEY, mSyncDirection);
        boolean managed = mLayerOriginMetadata != null && mLayerOriginMetadata.isManagedByProject();
        // Old manually imported read-only layers predate the explicit permission marker.
        if (!managed && !mIsEditable && mSyncDirection == DIRECTION_FROM) mWriteDenied = true;
        if (mWriteDenied) direction = DIRECTION_FROM;
        boolean required = mask != Constants.SYNC_NONE;
        if (mask == mSyncType && direction == mSyncDirection && required == mSyncRequired) return;
        int old = mSyncType, oldDirection = mSyncDirection;
        boolean wasRequired = mSyncRequired;
        mSyncType = mask;
        mSyncDirection = direction;
        mSyncRequired = required;
        if (!saveVerifiedSyncConfig()) {
            mSyncType = old;
            mSyncDirection = oldDirection;
            mSyncRequired = wasRequired;
            throw new JSONException("Cannot verify saved WebGIS policy");
        }
        if (old != mask || oldDirection != direction)
            com.nextgis.maplib.util.SyncWorkspaceSession.observe(this,"policy_repaired",-1,null,0,null);
        com.nextgis.maplib.util.FieldTrace.event("sync.policy", "layer", getId(),
                "before", old, "after", mask, "direction", direction, "collector", managed);
    }

    private ConfigRefreshOutcome stopUnsafeRefresh(SyncResult result) {
        if (result != null) result.stats.numConflictDetectedExceptions++;
        return ConfigRefreshOutcome.FINISH_LAYERSYNC_OK;
    }

    private ConfigRefreshOutcome refreshResourceConfig(SyncResult syncResult) {
        mSync01Hint = null;
        mVerifiedLisaHistory = null;
        mLisaHistoryMetadataAvailable = false;
        if (!mNet.isNetworkAvailable()) {
            HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName() + " network is unavailable -stop getChangesFromServer");
            return ConfigRefreshOutcome.NETWORK_UNAVAILABLE;
        }

        if (Constants.DEBUG_MODE) {
            Log.d(Constants.TAG, "The network is available. Get changes from server");
        }

        if (!hasLocalDataTable()) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                    + " — SQLite data table missing, scheduling full refill from server");
            try {
                ((IGISApplication) mContext.getApplicationContext())
                        .scheduleNgwLayerRebuildAfterSchemaMismatch(this, "missing_table");
            } catch (Exception rebuildEx) {
                HyperLog.w(Constants.TAG, "NGWVectorLayer: refill scheduling failed", rebuildEx);
            }
            return ConfigRefreshOutcome.FINISH_LAYERSYNC_OK;
        }

        try {
            AccountUtil.AccountData accountDataForSchema = AccountUtil.getAccountData(mContext, mAccountName);
            if (accountDataForSchema.url != null) {
                JSONObject resourceMeta = NGWLayerSchemaCompat.fetchResourceMetaJson(
                        getResourceMetaUrl(accountDataForSchema),
                        accountDataForSchema.login,
                        accountDataForSchema.password, syncResult);
                if (NgwServerPass.unavailable()) {
                    SyncResultUtil.markConnectFailed(syncResult);
                    return ConfigRefreshOutcome.FINISH_LAYERSYNC_OK;
                }
                JSONObject resource = resourceMeta == null ? null : resourceMeta.optJSONObject("resource");
                if ((resourceMeta == null && mSyncRequired)
                        || (resource != null && resource.has("id") && resource.optLong("id", -1) != mRemoteId))
                    return stopUnsafeRefresh(syncResult);
                verifyLisaHistoryMetadata(resourceMeta, accountDataForSchema.url);
                Sync01Shadow.Hint hint = Sync01Shadow.hint(resourceMeta, mRemoteId);
                if (hint != null && com.nextgis.maplib.datasource.ngw.CollectorProjectCompositionSync
                        .hasCurrentSelection(LayerGroup.collectorOwner(this), accountDataForSchema)) {
                    mSync01Hint = hint;
                }
                NGWLayerSchemaCompat.SchemaComparison schemaComparison = null;
                if (resourceMeta != null) {
                    schemaComparison = NGWLayerSchemaCompat.compareLocalWithServerMeta(
                            this,
                            resourceMeta,
                            mNgwVersionMajor,
                            getRequiredCls(),
                            getExpectedServerResourceCls());

                    if (schemaComparison.needsRebuild()) {
                        // The replacement service checks both the queue and saved forms under its lease.
                        HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                                + " authoritative server schema mismatch"
                                + " resourceClass=" + schemaComparison.getActualResourceClass()
                                + " classMatch=" + schemaComparison.isResourceClassMatch()
                                + " geometryMatch=" + schemaComparison.isGeometryMatch()
                                + " sqliteMatch=" + schemaComparison.isSqliteFieldsMatch()
                                + " — scheduling layer rebuild");
                        ((IGISApplication) mContext.getApplicationContext())
                                .scheduleNgwLayerRebuildAfterSchemaMismatch(
                                        this,
                                        "server_meta:" + NGWLayerSchemaCompat.schemaFingerprint(
                                                resourceMeta,
                                                mNgwVersionMajor,
                                                getRequiredCls()));
                        return ConfigRefreshOutcome.FINISH_LAYERSYNC_OK;
                    }

                    if (schemaComparison.isMetadataOnlyMismatch()) {
                        if (!repairVerifiedServerMetadata(schemaComparison)) {
                            HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                                    + " could not persist verified field metadata;"
                                    + " deferring data pull without rebuilding the table");
                            return ConfigRefreshOutcome.FINISH_LAYERSYNC_OK;
                        }
                        HyperLog.i(Constants.TAG, "NGWVectorLayer: " + getName()
                                + " repaired serialized fields from authoritative resource meta"
                                + " without layer refill");
                    }
                }

                if (resourceMeta != null) {
                    try {
                        String descriptionRaw = LayerConfigUtil.extractNgwResourceDescriptionJson(resourceMeta);
                        // NGW also accepts free-text descriptions on ordinary layers.
                        if (LayerConfigUtil.unwrapLayerConfigJsonText(descriptionRaw).startsWith("{")) {
                            // A matching raw hash says nothing about the effective policy in a 230 database.
                            JSONObject serverCfg = LayerConfigUtil.parseLayerConfigObject(descriptionRaw);
                            applyPublishedSync(serverCfg, resourceMeta);
                            String descHash = LayerConfigUtil.md5(descriptionRaw.trim());
                            String lastHash = getPreferences().getString(
                                    SettingsConstants.KEY_PREF_LAST_CONFIG_HASH, "");
                            if (descHash.equals(lastHash)) {
                                HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName()
                                        + " config description unchanged (hash match), skipping");
                            } else if (lastHash.isEmpty()) {
                                HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName()
                                        + " no previous config hash stored, saving current hash (skip comparison)");
                                getPreferences().edit()
                                        .putString(SettingsConstants.KEY_PREF_LAST_CONFIG_HASH, descHash)
                                        .apply();
                            } else {
                                LayerConfigDiff configDiff = LayerConfigDiff.compare(serverCfg, this);
                                if (configDiff.isHard()) {
                                    // The same replacement gate applies to configuration changes.
                                    HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName()
                                            + " config hard mismatch: " + configDiff.getHardReason()
                                            + " — scheduling rebuild");
                                    ((IGISApplication) mContext.getApplicationContext())
                                            .scheduleNgwLayerRebuildAfterSchemaMismatch(
                                                    this, "config:" + descHash);
                                    return ConfigRefreshOutcome.FINISH_LAYERSYNC_OK;
                                }
                                boolean softUpdateIncomplete = false;
                                if (configDiff.isSoftOnly()) {
                                    HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName()
                                            + " applying soft config update: " + configDiff);
                                    applySoftConfigUpdate(configDiff);
                                    softUpdateIncomplete = wasLastSoftConfigUpdateIncomplete();
                                }
                                if (softUpdateIncomplete) {
                                    mSync01Hint = null;
                                    // A schema change (e.g. ALTER TABLE) failed; keep the old hash so
                                    // the update is retried next sync instead of being marked applied.
                                    HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                                            + " soft config update incomplete - not advancing config hash");
                                } else {
                                    getPreferences().edit()
                                            .putString(SettingsConstants.KEY_PREF_LAST_CONFIG_HASH, descHash)
                                            .apply();
                                }
                            }
                        } else if (mSyncRequired) {
                            return stopUnsafeRefresh(syncResult);
                        }
                    } catch (JSONException cfgEx) {
                        mSync01Hint = null;
                        HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                                + " cannot verify sync policy: " + cfgEx.getMessage());
                        return stopUnsafeRefresh(syncResult);
                    }
                }
            }
        } catch (IllegalStateException ignored) {
            mSync01Hint = null;
            // account missing; getFeatures will report auth if needed
        }

        return ConfigRefreshOutcome.CONTINUE_TO_FEATURES;
    }

    void verifyLisaHistoryMetadata(JSONObject resourceMeta, String serverUrl) {
        mLisaHistoryMetadataAvailable = resourceMeta != null;
        mVerifiedLisaHistory = LisaHistoryFields.fromResourceMetadata(
                resourceMeta, mAccountName, serverUrl, mRemoteId);
    }

    private boolean hasVerifiedLisaHistorySource() {
        LisaHistoryFields verified = mVerifiedLisaHistory;
        if (verified == null) {
            return false;
        }
        if (mFields == null || !LisaHistoryFields.hasCompatibleLocalSchema(mFields.values())) {
            mVerifiedLisaHistory = null;
            return false;
        }
        try {
            AccountUtil.AccountData account = AccountUtil.getAccountData(mContext, mAccountName);
            if (verified.matchesTarget(mAccountName, account.url, mRemoteId)) {
                return true;
            }
        } catch (IllegalStateException missingAccount) {
            // No account can prove ownership of this target.
        }
        mVerifiedLisaHistory = null;
        return false;
    }

    /** Read-only proof for upload/review after restart; never taken from a saved description. */
    protected JSONObject readResourceMetadataForHistory(AccountUtil.AccountData account) {
        return NGWLayerSchemaCompat.fetchResourceMetaJson(
                getResourceMetaUrl(account), account.login, account.password);
    }

    private JSONObject refreshLisaHistoryFromServer(AccountUtil.AccountData account) {
        mVerifiedLisaHistory = null;
        mLisaHistoryMetadataAvailable = false;
        // Local names/types only decide whether to request proof, never whether to omit fields.
        if (account.url != null && mFields != null
                && LisaHistoryFields.hasCompatibleLocalSchema(mFields.values())) {
            JSONObject metadata = readResourceMetadataForHistory(account);
            verifyLisaHistoryMetadata(metadata, account.url);
            return metadata;
        }
        return null;
    }

    private boolean repairVerifiedServerMetadata(
            NGWLayerSchemaCompat.SchemaComparison comparison) {
        int verifiedLayerType;
        if (getRequiredCls().equals(comparison.getActualResourceClass())) {
            verifiedLayerType = Connection.NGWResourceTypeVectorLayer;
        } else if ("postgis_layer".equals(comparison.getActualResourceClass())) {
            verifiedLayerType = NGWResourceTypePostgisLayer;
        } else {
            return false;
        }

        if (!repairFieldMetadataFromVerifiedSchema(comparison.getRemoteFields())) {
            return false;
        }
        int previousLayerType = mNGWLayerType;
        mNGWLayerType = verifiedLayerType;
        if (save()) {
            return true;
        }
        mNGWLayerType = previousLayerType;
        return false;
    }

    /**
     * Reconciles NGW resource meta and description when vector data sync is off ({@code SYNC_NONE}).
     * Invoked from {@link com.nextgis.maplib.datasource.ngw.SyncAdapter} for layers excluded
     * from the main sync list. After config refresh, compares the local SQLite row count with
     * the filtered server feature count and, if the server has objects and the counts differ,
     * replaces the local table with a full untracked snapshot. A server count of zero or a
     * failed count request leaves local features unchanged.
     *
     * @param authority content resolver authority (for parity with {@link #sync})
     * @param syncResult  sync result object
     */
    @SuppressWarnings("unused")
    public void syncNgwResourceConfigOnly(String authority, SyncResult syncResult) {
        syncNgwResourceConfigOnly(authority, syncResult, false);
    }

    public void syncNgwResourceConfigOnly(String authority, SyncResult syncResult,
                                         boolean forceRecheck) {
        if (com.nextgis.maplib.util.ProjectRecoveryGuard.isSyncBlocked(this)) {
            syncResult.stats.numConflictDetectedExceptions++;
            return;
        }
        com.nextgis.maplib.util.SyncWorkspaceSession.observe(this, "configuration", -1, null, 0, null);
        ConfigRefreshOutcome refreshOutcome = tryRefreshServerResourceMetaAndConfig(syncResult);
        if (refreshOutcome == ConfigRefreshOutcome.NETWORK_UNAVAILABLE) {
            SyncResultUtil.markNetworkUnavailable(syncResult);
            return;
        }
        if (refreshOutcome == ConfigRefreshOutcome.FINISH_LAYERSYNC_OK) {
            return;
        }

        if (mSyncType != Constants.SYNC_NONE) {
            // This layer was omitted by the legacy first-pass filter. Finish it now.
            syncVerifiedFeatures(authority, syncResult);
            return;
        }
        applyDistrictFilterFromProjectGroup();

        int localCount = getSqliteTableRowCount();
        int serverCount = fetchFilteredServerFeatureCount(syncResult);
        NgwSyncNoneReloadDecision.Action action =
                NgwSyncNoneReloadDecision.decide(localCount, serverCount);
        HyperLog.i(Constants.TAG, "NGWVectorLayer: SYNC_NONE count layer=\""
                + ProdLogUtil.truncateForLog(getName(), 100)
                + "\" remoteId=" + mRemoteId
                + " local=" + localCount
                + " server=" + serverCount
                + " action=" + action
                + (mDistrictFilterActive ? " filtered" : " unfiltered"));
        if (action != NgwSyncNoneReloadDecision.Action.RELOAD) {
            return;
        }
        // A count is useful for diagnostics even if metadata failed, but cannot authorize a refill.
        if (!mLisaHistoryMetadataAvailable || hasUnqueuedFieldWork() || hasPendingQueue()) {
            stopUnsafeRefresh(syncResult);
            return;
        }
        String scope = snapshotCheckpointScope();
        String checkpoint = mContext.getSharedPreferences("ngw_snapshot_checkpoints", Context.MODE_PRIVATE)
                .getString(LayerConfigUtil.md5(scope), null);
        if (NgwSnapshotCheckpoint.canReuse(checkpoint, scope, localCount, serverCount,
                System.currentTimeMillis(), forceRecheck)) {
            HyperLog.i(Constants.TAG, "NGWVectorLayer: count mismatch already accounted for"
                    + " remoteId=" + mRemoteId + " recheckWithinMs="
                    + NgwSnapshotCheckpoint.RECHECK_AFTER_MS);
            return;
        }
        // Snapshot must hit /feature/ with mServerWhere, not the tracked diff endpoint.
        mTracked = false;
        NgwSyncProgress.beginLayer(0);
        try {
            getFullSnapshotChangesFromServerStreaming(authority, syncResult);
        } finally {
            NgwSyncProgress.completeLayer();
        }
    }

    private String snapshotCheckpointScope() {
        return snapshotCheckpointScope(mServerWhere);
    }

    private String snapshotCheckpointScope(String serverWhere) {
        // The layer directory identifies its workspace; schema/config and district changes expire it.
        StringBuilder scope = new StringBuilder(mPath.getAbsolutePath()).append('|')
                .append(mAccountName).append('|').append(mRemoteId).append('|')
                .append(serverWhere).append('|').append(mCRS).append('|').append(mGeometryType);
        try {
            scope.append('|').append(AccountUtil.getAccountData(mContext, mAccountName).url);
        } catch (IllegalStateException missingAccount) {
            scope.append("|account-unavailable");
        }
        for (Field field : getFields()) {
            scope.append('|').append(field.getName()).append(':').append(field.getType());
        }
        return scope.toString();
    }

    /**
     * Filtered NGW object count for the current {@link #mServerWhere}. Negative values mean
     * the count is unknown (keep local). Does not use resource-meta {@code total_count}:
     * that figure is unfiltered and would false-trigger a district-subset reload every sync.
     */
    private int fetchFilteredServerFeatureCount(SyncResult syncResult) {
        AccountUtil.AccountData accountData;
        try {
            accountData = AccountUtil.getAccountData(mContext, mAccountName);
        } catch (IllegalStateException e) {
            log(e, "SYNC_NONE feature count");
            return NgwFeatureCountParser.UNKNOWN;
        }
        if (accountData.url == null) {
            return NgwFeatureCountParser.UNKNOWN;
        }
        boolean hasWhere = !TextUtils.isEmpty(mServerWhere);
        String countUrl = NGWUtil.getFeatureCountUrl(accountData.url, mRemoteId, mServerWhere);
        try {
            HttpResponse response = NetworkUtil.get(
                    countUrl, accountData.login, accountData.password, false);
            if (!response.isOk()) {
                HyperLog.w(Constants.TAG, ProdLogUtil.ngwHttpFailure(
                        "featureCount", getName(), mRemoteId, -1, -1, response));
                if (response.getResponseCode() == NetworkUtil.ERROR_CONNECT_FAILED) {
                    SyncResultUtil.markConnectFailed(syncResult);
                } else if (NetworkUtil.isTransientNgwHttpError(response.getResponseCode(),
                        response.getResponseBody(), response.getResponseMessage())
                        && NetworkUtil.isTemporaryNgwServerFailure(response.getResponseCode(),
                                response.getResponseBody(), response.getResponseMessage())) {
                    SyncResultUtil.markServerTemporarilyUnavailable(syncResult);
                }
                return NgwFeatureCountParser.UNKNOWN;
            }
            int parsed = NgwFeatureCountParser.parse(response.getResponseBody(), hasWhere);
            if (parsed == NgwFeatureCountParser.NEED_FALLBACK) {
                HyperLog.d(Constants.TAG, "NGWVectorLayer: SYNC_NONE count layer=\""
                        + ProdLogUtil.truncateForLog(getName(), 100)
                        + "\" feature_count lacks filtered_count, counting id-only list");
                return countFilteredFeaturesWithoutGeometry(accountData, syncResult);
            }
            return parsed;
        } catch (IOException e) {
            log(e, "SYNC_NONE feature count");
            SyncResultUtil.markConnectFailed(syncResult);
            return NgwFeatureCountParser.UNKNOWN;
        }
    }

    private int countFilteredFeaturesWithoutGeometry(
            AccountUtil.AccountData accountData,
            SyncResult syncResult) {
        String sURL = NGWUtil.getFeaturesIdOnlyUrl(accountData.url, mRemoteId, mServerWhere);
        HttpURLConnection urlConnection = null;
        try {
            urlConnection = NetworkUtil.getHttpConnection(
                    NetworkUtil.HTTP_GET, sURL, accountData.login, accountData.password);
            if (urlConnection == null) {
                SyncResultUtil.markConnectFailed(syncResult);
                return NgwFeatureCountParser.UNKNOWN;
            }
            NgwSyncIo.registerReadConnection(urlConnection);
            if (NgwServerPass.readStatus(urlConnection) == HttpURLConnection.HTTP_MOVED_PERM
                    && urlConnection.getURL().getProtocol().equals("http")) {
                sURL = sURL.replace("http", "https");
                NgwSyncIo.unregisterReadConnection(urlConnection);
                urlConnection.disconnect();
                urlConnection = NetworkUtil.getHttpConnection(
                        NetworkUtil.HTTP_GET, sURL, accountData.login, accountData.password);
                if (urlConnection == null) {
                    SyncResultUtil.markConnectFailed(syncResult);
                    return NgwFeatureCountParser.UNKNOWN;
                }
                NgwSyncIo.registerReadConnection(urlConnection);
            }
            int code = urlConnection.getResponseCode();
            if (code < 200 || code >= 300) {
                HttpResponse response = new HttpResponse(code, urlConnection.getResponseMessage());
                HyperLog.w(Constants.TAG, ProdLogUtil.ngwHttpFailure(
                        "featureCountFallback", getName(), mRemoteId, -1, -1, response));
                if (NetworkUtil.isTransientNgwHttpError(code, null, response.getResponseMessage())
                        && NetworkUtil.isTemporaryNgwServerFailure(code, null, response.getResponseMessage())) {
                    SyncResultUtil.markServerTemporarilyUnavailable(syncResult);
                }
                return NgwFeatureCountParser.UNKNOWN;
            }
            try (JsonReader reader = new JsonReader(new InputStreamReader(
                    new BufferedInputStream(urlConnection.getInputStream()), "UTF-8"))) {
                reader.beginArray();
                int count = 0;
                while (reader.hasNext()) {
                    NgwSyncIo.checkInterrupted();
                    reader.skipValue();
                    count++;
                }
                reader.endArray();
                return count;
            }
        } catch (IOException e) {
            log(e, "SYNC_NONE id-only feature count");
            SyncResultUtil.markConnectFailed(syncResult);
            return NgwFeatureCountParser.UNKNOWN;
        } catch (IllegalStateException | NumberFormatException e) {
            log(e, "SYNC_NONE id-only feature count parse");
            return NgwFeatureCountParser.UNKNOWN;
        } catch (OutOfMemoryError e) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: SYNC_NONE id-only count OOM layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100) + "\"");
            syncResult.stats.numIoExceptions++;
            return NgwFeatureCountParser.UNKNOWN;
        } finally {
            if (urlConnection != null) {
                NgwSyncIo.unregisterReadConnection(urlConnection);
                urlConnection.disconnect();
            }
        }
    }

    private boolean protectFromPull(SQLiteDatabase db, String changes, long featureId) {
        if (com.nextgis.maplib.util.FeatureSaveJournal.isUploadHeld(db, mPath.getName(), featureId)
                || UploadRecoveryJournal.pending(db, mPath.getName(), featureId)) return true;
        // Include attachment-only edits, deletes, drafts and rows not ready for immediate upload.
        try (Cursor rows = db.query(changes, new String[]{FIELD_FEATURE_ID}, FIELD_FEATURE_ID + "=?",
                new String[]{Long.toString(featureId)}, null, null, null, "1")) {
            return rows.moveToFirst();
        }
    }

    private List<Feature> independentRows(SQLiteDatabase db, String changes, List<Feature> input, SyncResult result) {
        if (input == null) return null;
        List<Feature> ready = new ArrayList<>();
        for (Feature row : input) {
            if (protectFromPull(db, changes, row.getId())) result.stats.numConflictDetectedExceptions++;
            else ready.add(row);
        }
        return ready;
    }

    public boolean getChangesFromServer(
            String authority,
            SyncResult syncResult)
    {
        Log.d("SSYNC", "getChangesFromServer " + getName());

        int countChanges = 0;
        int createNewFeatureCount = 0;
        mLoggedCreateInsertSqlError = false;
        HyperLog.v(Constants.TAG, "NGWVectorLayer: getChangesFromServer " + getName());
        if (hasUnqueuedFieldWork()) {
            syncResult.stats.numConflictDetectedExceptions++;
            return false;
        }
        ConfigRefreshOutcome refreshOutcome = tryRefreshServerResourceMetaAndConfig(syncResult);
        if (refreshOutcome == ConfigRefreshOutcome.NETWORK_UNAVAILABLE) {
            SyncResultUtil.markNetworkUnavailable(syncResult);
            return true;
        }
        if (refreshOutcome == ConfigRefreshOutcome.FINISH_LAYERSYNC_OK) {
            return true;
        }

        applyDistrictFilterFromProjectGroup();

        HyperLog.d(Constants.TAG, LOG_DISTRICT_FILTER + " sync layer=\"" + getName() + "\" remoteId=" + mRemoteId
                + (mDistrictFilterActive ? " filtered serverWhere=" + mServerWhere : " no district filter"));

        if (!mTracked) {
            return getFullSnapshotChangesFromServerStreaming(authority, syncResult);
        }

        List<Feature> features, added = new ArrayList<>(), deleted =  new ArrayList<>(), changed =  new ArrayList<>();
        List<Long> deleteItems = new ArrayList<>();
        boolean bulkPullStarted = false;

        ExistFeatureResult result =  getFeatures(syncResult, mTracked);
        switch (NgwPullDecision.decide(result)) {
            case ABORT_404:
                HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName() + " 404 from getFeatures - stop getChangesFromServer");
                clearLayerSync(this);
                return false;
            case ABORT_FAILED:
                // Pull failed (result null, or I/O / parse / OOM / connect): getFeatures already bumped
                // syncResult.stats. Treating this as success would push local changes + advance the
                // tracked timestamp as if the pull succeeded, permanently skipping server deltas.
                HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                        + " getFeatures failed (code=" + (result == null ? "null" : result.code)
                        + ") - abort sync for this layer " + ProdLogUtil.formatSyncResultStats(syncResult));
                return false;
            case EMPTY_OK:
                return true;
            case PROCEED:
            default:
                break;
        }
        if (!(result.object instanceof HashMap)){
            syncResult.stats.numParseExceptions++;
            return false;
        }
        HashMap<Integer, List<Feature>> tracked = (HashMap<Integer, List<Feature>>)result.object;


        if (tracked == null) {
            HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName() + " tracked = null");
            return true;
        }

        if (mTracked) {
            added = tracked.get(0);
            changed = tracked.get(1);
            deleted = tracked.get(2);
            features = new ArrayList<>();
            if(null != added)
                features.addAll(added);
            if(null != changed)
                features.addAll(changed);
            if(null != deleted)
                features.addAll(deleted);

            if (Constants.DEBUG_MODE) {
                Log.d(TAG, "Layer " + mName + " is tracked for history");
                Log.d(Constants.TAG, "added: " + added.size() + " | changed: " + changed.size() + " | deleted: " + deleted.size());
            }
        } else
            features = tracked.get(0);

        if (features == null) {
            HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName() + " features = null");
            return true;
        }
        // The tracked lists share these same Feature instances. Translate once before
        // calculating destructive changes or touching any of the local rows.
        LegacyUploadLinks links = uploadLinks(DatabaseContext.getDatabaseForLayer(this,true));
        if (!links.empty()) for (Feature feature : features) links.translate(feature);

        if (Constants.DEBUG_MODE) {
            Log.d(Constants.TAG, "Got " + features.size() + " feature(s) from server");
        }
        NgwSyncProgress.reportApply(0, features.size());

        try {
            if (!mCacheLoaded) {
                reloadCache();
            }
            // Incremental pulls can replace most of a layer. Per-row insert/update/delete
            // broadcasts would make the main thread mutate the same R-tree that is rebuilt at
            // the end of this method. Suppress those events and publish one final reload instead.
            beginBulkImport();
            bulkPullStarted = true;

            String changeTableName = getChangeTableName();
            if (mTracked) {
                Set<Long> destructiveIds = new LinkedHashSet<>();
                collectRemoteDeleteFeatureIds(deleted, destructiveIds);
                collectRemoteOverwriteFeatureIds(changed, changeTableName, destructiveIds);
                collectRemoteOverwriteFeatureIds(added, changeTableName, destructiveIds);
                if (!backupBeforeRemoteDestructiveApply(destructiveIds)) {
                    HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                            + " tracked pull aborted: backup gate blocked destructive apply");
                    syncResult.stats.numConflictDetectedExceptions++;
                    return false;
                }
                NgwSyncIo.checkInterrupted();
                SQLiteDatabase database = DatabaseContext.getDatabaseForLayer(this, false);
                List<Long> attachmentCleanupIds = new ArrayList<>();
                database.beginTransaction();
                try {
                    added = independentRows(database, changeTableName, added, syncResult);
                    changed = independentRows(database, changeTableName, changed, syncResult);
                    deleted = independentRows(database, changeTableName, deleted, syncResult);
                    proceedAddedFeatures(added, authority, changeTableName);
                    proceedChangedFeatures(changed, authority, changeTableName);
                    proceedDeletedFeatures(
                            deleted, changeTableName, database, attachmentCleanupIds);
                    NgwSyncIo.checkInterrupted();
                    database.setTransactionSuccessful();
                } finally {
                    if (database.inTransaction()) {
                        database.endTransaction();
                    }
                }
                deleteCommittedAttachmentFolders(attachmentCleanupIds);
                NgwSyncProgress.reportApply(features.size(), features.size());
            } else {
                throw new ConcurrentModificationException("Layer tracking mode changed while reading");
            }
        } catch (InterruptedIOException canceled) {
            HyperLog.v(Constants.TAG, "NGWVectorLayer: tracked pull canceled layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100) + "\"");
            return false;
        } catch (SQLiteException | ConcurrentModificationException e) {
            String errMsg = e.getMessage();
            HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName() + " getChangesFromServer Exception " + errMsg);
            syncResult.stats.numConflictDetectedExceptions++;
            if (Constants.DEBUG_MODE) {
                Log.d(Constants.TAG, "proceed getChangesFromServer() failed");
            }
            e.printStackTrace();

            if (e instanceof SQLiteException && sqliteMessageNeedsLayerRefillFromServer(errMsg)) {
                HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                        + " — SQLite storage error, scheduling rebuild: " + errMsg);
                try {
                    ((IGISApplication) mContext.getApplicationContext())
                            .scheduleNgwLayerRebuildAfterSchemaMismatch(
                                    this,
                                    "sqlite:" + LayerConfigUtil.md5(
                                            errMsg != null ? errMsg : "unknown"));
                } catch (Exception rebuildEx) {
                    HyperLog.w(Constants.TAG, "NGWVectorLayer: rebuild scheduling failed", rebuildEx);
                }
            }
            return true;
        } finally {
            if (bulkPullStarted) {
                endBulkImport();
            }
        }

        int trackedAddedCount = added == null ? 0 : added.size();
        int trackedChangedCount = changed == null ? 0 : changed.size();
        int trackedDeletedCount = deleted == null ? 0 : deleted.size();
        HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName()
                + " pull summary updated=" + countChanges
                + " created=" + createNewFeatureCount
                + " deleted=" + deleteItems.size()
                + " trackedAdded=" + trackedAddedCount
                + " trackedChanged=" + trackedChangedCount
                + " trackedDeleted=" + trackedDeletedCount);
        HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName() + " getChangesFromServer END");
        // call reload on maplibre if changes > 0
        boolean hasRemoteDataChanges = countChanges > 0 || createNewFeatureCount > 0
                || !deleteItems.isEmpty() || trackedAddedCount > 0 || trackedChangedCount > 0
                || trackedDeletedCount > 0;
        if (hasRemoteDataChanges) {
            try {
                rebuildCache(null);
            } catch (RuntimeException e) {
                HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                        + " spatial cache rebuild after pull failed: " + e.getMessage(), e);
            }
            VectorLayerRenderCache.invalidateOnDataChange(this);
            ((IGISApplication)getContext().getApplicationContext()).reloadLayerByID(getId());
        }
        return !syncResult.hasError();
    }

    private static final class Sync01Observation {
        final String identity;
        final Sync01Shadow.Snapshot sample;
        final Sync01Store store;
        final String prior;
        Object pilot;
        Sync01Shadow.Snapshot selection;
        String outcome;

        Sync01Observation(String identity, Sync01Shadow.Snapshot sample, Sync01Store store,
                          String prior) {
            this.identity = identity;
            this.sample = sample;
            this.store = store;
            this.prior = prior;
            outcome = sample == null ? "unavailable" : "incomplete";
        }
    }

    private String sync01Identity(SyncWorkspaceSession run, AccountUtil.AccountData account,
                                  Sync01Shadow.Hint hint) {
        LayerGroup group = LayerGroup.collectorOwner(this);
        if (group == null || group.districtUnconfirmed() || run == null || run.isCancelled()
                || hint == null || hint != mSync01Hint || isEditingAllowed() || TextUtils.isEmpty(account.url)
                || TextUtils.isEmpty(account.login) || run.getMap() != DatabaseContext.getMapForLayer(this)
                || !Sync01Shadow.eligible(mTracked, isRemoteGetAllowed(), isRemoteSendAllowed(),
                        mDistrictFilterActive, mServerWhere, (mSyncType & Constants.SYNC_NONE) != 0))
            return null;
        CollectorProjectMetadata meta = group.getCollectorProjectMetadata();
        if (!meta.isValid() || !meta.isCompositionSyncEnabled() || !mAccountName.equals(meta.getAccountName())
                || !java.util.Objects.equals(meta.getDistrict(), group.getCollectorDistrict())
                || (!TextUtils.isEmpty(group.getCollectorDistrict()) && !mDistrictFilterActive)
                || (mDistrictFilterActive && (!TextUtils.isEmpty(mConfiguredWhere)
                    || !mAppliedDistrict.equals(group.getCollectorDistrict())
                    || !DistrictFilterUtil.buildFldLikeContainsQuery("district", mAppliedDistrict).equals(mServerWhere))))
            return null;
        JSONArray schema = new JSONArray();
        for (Field field : getFields()) schema.put(new JSONArray().put(field.getName()).put(field.getType()));
        return new JSONArray().put(run.getWorkspaceKey()).put(mPath.getAbsolutePath())
                .put(mAccountName).put(account.url).put(account.login).put(meta.getProjectUid())
                .put(meta.getProjectRemoteId()).put(group.getCollectorDistrict())
                .put(mRemoteId).put(getName()).put(mCRS).put(mGeometryType).put(schema)
                .put(mSyncDirection).put(mSyncType).put(mNGWLayerType).put(mNgwVersionMajor)
                .put(mServerWhere == null ? "" : mServerWhere).put(hint.binding).put(hint.config)
                .put(java.util.TimeZone.getDefault().getID()).toString();
    }

    private void syncMetric(String stage, long start) {
        if (FieldTrace.active()) FieldTrace.event("sync.stage", "stage", stage,
                "ms", android.os.SystemClock.elapsedRealtime() - start);
    }

    private Sync01Observation sampleSync01(Sync01Shadow.Hint hint) {
        if (hint == null) return null;
        try {
            SyncWorkspaceSession run = SyncWorkspaceSession.current();
            AccountUtil.AccountData account = AccountUtil.getAccountData(mContext, mAccountName);
            String identity = sync01Identity(run, account, hint);
            if (identity == null) return null;
            String scope = new JSONArray().put(run.getWorkspaceKey()).put(mAccountName)
                    .put(account.url).put(account.login).toString();
            Object pilot = sync01Pilot(run, account, hint, true);
            Sync01Shadow.Snapshot sample = Sync01Shadow.sample(pilot == null ? run : pilot,
                    scope, hint, service -> readSync01(account, service));
            long start = android.os.SystemClock.elapsedRealtime();
            Sync01Store store = new Sync01Store(DatabaseContext.getDatabaseForLayer(this, false), this, identity);
            String prior = store.inspect(sample);
            syncMetric("sqlite_check", start);
            Sync01Observation observation = new Sync01Observation(identity, sample, store, prior);
            observation.pilot = pilot;
            return observation;
        } catch (IOException | RuntimeException unavailable) {
            if (FieldTrace.active()) FieldTrace.event("sync.full", "reason", "unverified");
            return null;
        }
    }

    // Only a verification process can opt in, for the lifetime of this exact pass.
    // A process restart, a new pass or removal of the token restores ordinary reads.
    private Object sync01Pilot(SyncWorkspaceSession run, AccountUtil.AccountData account,
                               Sync01Shadow.Hint hint, boolean claim) {
        if (!"com.nextgis.mobile.verification.debug".equals(mContext.getPackageName())
                || !"https://azimuth.nextgis.com".equals(account.url)
                || !"v1:1886:1833:1838:1831".equals(hint.binding)
                || mRemoteId != (hint.index == 0 ? 1833 : 1838)
                || mCollectorEditable || mSyncDirection != DIRECTION_FROM
                || mDistrictFilterActive || !TextUtils.isEmpty(mServerWhere)
                || !TextUtils.isEmpty(mConfiguredWhere) || run == null || run.hasFailed()
                || SyncWorkspaceSession.resolve(run.getToken()) != run
                || !run.getToken().equals(mContext.getSharedPreferences("sync01_pilot", Context.MODE_PRIVATE)
                        .getString("pass", null))) return null;
        LayerGroup group = LayerGroup.collectorOwner(this);
        if (group == null || !TextUtils.isEmpty(group.getCollectorDistrict())
                || group.getCollectorProjectMetadata().getProjectRemoteId() != 1403
                || !run.getProjectUid().equals(group.getCollectorProjectMetadata().getProjectUid())) return null;
        return CollectorProjectCompositionSync.pilotSelection(group, account, mRemoteId, claim);
    }

    private boolean skipConfirmedSnapshot(Sync01Shadow.Hint hint, Sync01Observation observation)
            throws java.io.InterruptedIOException {
        if (observation == null || observation.pilot == null || !"candidate".equals(observation.prior)
                || observation.sample == null || !observation.sample.signature.startsWith(
                "20e3d70e-4d9d-47c5-8705-976279afc0a1/c460f5f46a9c693aab92e248e51aeb5b019a804c99aab1be789e1b2b94362e38/"))
            return false;
        long start = android.os.SystemClock.elapsedRealtime();
        SyncWorkspaceSession run = SyncWorkspaceSession.current();
        SQLiteDatabase writer = DatabaseContext.getDatabaseForLayer(this, false);
        if (writer.inTransaction()) return false;
        writer.beginTransaction();
        try {
            NgwSyncIo.checkInterrupted();
            if (!observation.store.confirmedFull(writer, observation.sample)) return false;
            AccountUtil.AccountData account = AccountUtil.getAccountData(mContext, mAccountName);
            if (!observation.identity.equals(sync01Identity(run, account, hint))
                    || observation.pilot != sync01Pilot(run, account, hint, false)
                    || writer != DatabaseContext.getDatabaseForLayer(this, false)) return false;
            NgwSyncIo.checkInterrupted();
            writer.setTransactionSuccessful();
        } finally {
            writer.endTransaction();
            syncMetric("sqlite_decision", start);
        }
        NgwSyncIo.checkInterrupted();
        return !run.isCancelled();
    }

    String readSync01(AccountUtil.AccountData account, long service) throws IOException {
        long start = android.os.SystemClock.elapsedRealtime();
        try {
            HttpResponse response = NetworkUtil.get(NGWUtil.getFeaturesUrl(account.url, service)
                            + "?geom=no&extensions=&limit=3", account.login, account.password, false);
            return response.getResponseCode() == 200 ? response.getResponseBody() : null;
        } finally {
            syncMetric("marker", start);
        }
    }

    // All requests, including the closing observation, precede the SQLite writer.
    private void confirmSync01(Sync01Shadow.Hint hint, Sync01Observation observation,
                               FullSnapshotScan scan) {
        if (observation == null || observation.sample == null || scan.skippedInvalid != 0
                || scan.acceptedRows != scan.remoteIds.size() || !scan.missingInvalidIds.isEmpty()) return;
        long start = android.os.SystemClock.elapsedRealtime();
        try {
            AccountUtil.AccountData account = AccountUtil.getAccountData(mContext, mAccountName);
            if (!observation.identity.equals(sync01Identity(SyncWorkspaceSession.current(), account, hint))) return;
            Sync01Shadow.Snapshot global = observation.sample;
            Sync01Shadow.Snapshot selected = global;
            if (mDistrictFilterActive) {
                HttpResponse count = NetworkUtil.get(NGWUtil.getFeatureCountUrl(account.url, mRemoteId, mServerWhere),
                        account.login, account.password, false);
                if (count.getResponseCode() != 200) return;
                int candidates = NgwFeatureCountParser.parse(count.getResponseBody(), true);
                if (candidates < 0 || candidates > global.rows || candidates > 50000) return;
                HttpResponse ids = NetworkUtil.get(NGWUtil.getFeaturesUrl(account.url, mRemoteId)
                        + "?geom=no&extensions=&fields=district&limit=" + (candidates + 1) + "&" + mServerWhere,
                        account.login, account.password, false);
                if (ids.getResponseCode() != 200) return;
                selected = global.selection(mAppliedDistrict, candidates, ids.getResponseBody(), scan.remoteIds);
                if (selected == null) return;
            } else if (!global.matchesGlobalIds(scan.remoteIds)) return;
            Sync01Shadow.Snapshot after = Sync01Shadow.sample(new Object(), "verify", hint,
                    id -> readSync01(account, id));
            if (global.sameReadWindow(after)) observation.selection = selected;
            else observation.outcome = after == null ? "closing_unavailable" : "window_changed";
        } catch (Exception unavailable) {
            observation.outcome = "control_failed";
        } finally {
            syncMetric("completeness", start);
        }
    }

    private void reportSync01(Sync01Observation observation, boolean changed) {
        if (observation == null) return;
        String phase = "sync01_incomplete";
        if ("saved".equals(observation.outcome)) {
            switch (observation.prior) {
                case "candidate": phase = changed ? "sync01_mismatch" : "sync01_match"; break;
                case "server": case "local": phase = "sync01_refresh"; break;
                default: phase = "sync01_baseline";
            }
        }
        SyncWorkspaceSession.observe(this, phase, -1, null, 0, null);
        if (FieldTrace.active()) FieldTrace.event("sync.proof", "prior", observation.prior,
                "outcome", observation.outcome, "phase", phase);
        HyperLog.i(Constants.TAG, "SYNC-01 remoteId=" + mRemoteId + " result=" + phase
                + " prior=" + observation.prior + " proof=" + observation.outcome);
    }

    /**
     * Full (untracked) snapshots can contain very large geometries. Keeping the parsed response,
     * the local comparison objects and MapLibre's next GeoJSON snapshot alive at the same time was
     * the dominant memory peak in the reported SIGABRT. Stage the HTTP body on disk, scan it once
     * for the backup/delete plan, then apply one feature at a time in an atomic SQLite transaction.
     */
    private boolean getFullSnapshotChangesFromServerStreaming(
            String authority,
            SyncResult syncResult) {
        LegacyUploadLinks links = uploadLinks(DatabaseContext.getDatabaseForLayer(this,true));
        Sync01Shadow.Hint hint = links.empty() ? mSync01Hint : null;
        Sync01Observation observation = sampleSync01(hint);
        try {
            if (skipConfirmedSnapshot(hint, observation)) {
                SyncWorkspaceSession.observe(this, "sync01_skip", -1, null, 0, null);
                if (FieldTrace.active()) FieldTrace.event("sync.skip", "reason", "confirmed");
                return true;
            }
        } catch (java.io.InterruptedIOException cancelled) {
            SyncResultUtil.markConnectFailed(syncResult);
            return false;
        } catch (RuntimeException unavailable) {
            // A failed optional check never establishes a match.
        }
        if (FieldTrace.active() && observation != null)
            FieldTrace.event("sync.full", "reason", observation.prior);
        NgwSyncTrace trace = new NgwSyncTrace(mRemoteId);
        long downloadStart = android.os.SystemClock.elapsedRealtime();
        FullSnapshotDownload download = downloadFullSnapshot(syncResult, trace);
        syncMetric("features", downloadStart);
        if (download.httpCode == 404) {
            trace.finish(false);
            clearLayerSync(this);
            return false;
        }
        if (download.file == null) {
            trace.finish(false);
            return false;
        }

        File snapshot = download.file;
        String changeTableName = getChangeTableName();
        boolean bulkPullStarted = false;
        boolean committed = false;
        try (FullSnapshotScan scan = new FullSnapshotScan(mPath,links)) {
            trace.stage("scan");
            if (observation != null && observation.sample != null && download.httpCode == 200)
                scan.proof = observation.store;
            long scanStart = android.os.SystemClock.elapsedRealtime();
            scanFullSnapshot(snapshot, changeTableName, trace, scan);
            syncMetric("scan", scanStart);
            if (FieldTrace.active()) FieldTrace.event("sync.snapshot", "bytes", snapshot.length(),
                    "objects", scan.received, "selected", scan.acceptedRows);
            if (scan.proof != null && !scan.deferred) confirmSync01(hint, observation, scan);
            NgwSyncIo.checkInterrupted();
            NgwSyncProgress.reportApply(0, Math.max(1, scan.remoteIds.size()));
            trace.stage("backup");
            if (!backupBeforeFullSnapshotApply(scan.destructiveIds)) {
                HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                        + " streamed snapshot apply blocked by backup gate ids="
                        + scan.destructiveIds.size());
                syncResult.stats.numConflictDetectedExceptions++;
                return false;
            }

            SQLiteDatabase database = DatabaseContext.getDatabaseForLayer(this, false);
            NgwSyncIo.checkInterrupted();
            beginBulkImport();
            bulkPullStarted = true;
            trace.stage("database-wait");
            long applyStart = android.os.SystemClock.elapsedRealtime();
            database.beginTransaction();
            FullSnapshotApply apply = new FullSnapshotApply();
            try {
                if (observation != null) {
                    if (!observation.identity.equals(sync01Identity(SyncWorkspaceSession.current(),
                            AccountUtil.getAccountData(mContext, mAccountName), hint)))
                        throw new ConcurrentModificationException("Layer context changed");
                    observation.store.requireUnchanged();
                }
                boolean hadProof = Sync01Store.invalidate(database, mPath.getName());
                if ((hint != null || hadProof) && !isRemoteSendAllowed()
                        && (mSyncType & Constants.SYNC_NONE) == 0
                        && Sync01Store.pending(database, changeTableName))
                    throw new ConcurrentModificationException("Pending read-only edits");
                trace.stage("apply");
                applyFullSnapshot(snapshot, authority, changeTableName, scan, apply, trace);
                // A pull cannot acknowledge a POST, update, deletion or an attachment.
                if (!scan.deferred && observation != null && observation.selection != null) {
                    observation.outcome = observation.store.publish(observation.sample, observation.selection);
                    if (FieldTrace.active()) FieldTrace.event("sync.before_commit", "proof", observation.outcome);
                }
                if (SyncWorkspaceSession.current() != null && SyncWorkspaceSession.current().isCancelled())
                    throw new java.io.InterruptedIOException("Snapshot cancelled");
                NgwSyncIo.checkInterrupted();
                trace.stage("commit");
                database.setTransactionSuccessful();
            } finally {
                if (database.inTransaction()) {
                    database.endTransaction();
                }
            }
            committed = true;
            syncMetric("apply_commit", applyStart);
            deleteCommittedAttachmentFolders(scan.index.ids(NgwFullSnapshotIndex.CLEANUP));
            // Publish evidence only after a complete apply. A partial pull must be retried.
            if (!scan.deferred && scan.skippedInvalid == 0) try {
                String scope = snapshotCheckpointScope();
                String checkpoint = NgwSnapshotCheckpoint.encode(scope, getSqliteTableRowCount(),
                        scan.remoteIds.size(), scan.missingInvalidIds.size(), System.currentTimeMillis());
                boolean saved = mContext.getSharedPreferences("ngw_snapshot_checkpoints", Context.MODE_PRIVATE)
                        .edit().putString(LayerConfigUtil.md5(scope), checkpoint).commit();
                if (!saved) HyperLog.w(Constants.TAG, "Snapshot count checkpoint was not persisted");
            } catch (JSONException | RuntimeException checkpointFailure) {
                // Optional retry suppression must never prevent publication of the committed data.
                HyperLog.w(Constants.TAG, "Snapshot count checkpoint unavailable", checkpointFailure);
            }

            boolean changed = apply.updated > 0 || apply.created > 0
                    || !scan.deleteIds.isEmpty();
            reportSync01(observation, changed);
            HyperLog.i(Constants.TAG, "NGWVectorLayer: streamed full snapshot layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100)
                    + "\" remoteId=" + mRemoteId
                    + " bytes=" + snapshot.length()
                    + " features=" + scan.remoteIds.size()
                    + " updated=" + apply.updated
                    + " created=" + apply.created
                    + " deleted=" + scan.deleteIds.size()
                    + " skippedInvalid=" + scan.skippedInvalid);
            if (changed) {
                trace.stage("cache-rebuild");
                try {
                    rebuildCache(null);
                } catch (RuntimeException e) {
                    HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                            + " spatial cache rebuild after streamed pull failed", e);
                }
                VectorLayerRenderCache.invalidateOnDataChange(this);
                ((IGISApplication) getContext().getApplicationContext())
                        .reloadLayerByID(getId());
            }
            if (scan.skippedInvalid != 0) {
                syncResult.stats.numParseExceptions++;
                return false;
            }
            if (scan.deferred) {
                syncResult.stats.numConflictDetectedExceptions++;
                return false;
            }
            return true;
        } catch (NGException | IllegalStateException | NumberFormatException e) {
            log(e, "streamed full snapshot parse failed");
            syncResult.stats.numParseExceptions++;
            return false;
        } catch (IOException e) {
            log(e, "streamed full snapshot I/O failed");
            SyncResultUtil.markConnectFailed(syncResult);
            return false;
        } catch (SQLiteException | ConcurrentModificationException e) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: streamed full snapshot SQLite apply failed"
                    + " layer=\"" + ProdLogUtil.truncateForLog(getName(), 100) + "\"", e);
            syncResult.stats.numConflictDetectedExceptions++;
            return false;
        } catch (OutOfMemoryError e) {
            // A single pathological geometry can still exceed the heap even though the collection
            // as a whole is bounded. Preserve the old transaction and let the framework retry.
            HyperLog.w(Constants.TAG, "NGWVectorLayer: streamed snapshot single-feature OOM layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100) + "\" remoteId=" + mRemoteId);
            syncResult.stats.numIoExceptions++;
            syncResult.stats.numSkippedEntries++;
            return false;
        } finally {
            trace.finish(committed);
            if (!committed && observation != null && FieldTrace.active())
                FieldTrace.event("sync.proof", "prior", observation.prior, "outcome", "not_committed");
            if (bulkPullStarted) {
                endBulkImport();
            }
            if (snapshot.exists() && !snapshot.delete()) {
                HyperLog.w(Constants.TAG, "NGWVectorLayer: could not remove staged sync snapshot"
                        + " layer=\"" + ProdLogUtil.truncateForLog(getName(), 100) + "\"");
            }
        }
    }

    private void scanFullSnapshot(
            File snapshot,
            String changeTableName, NgwSyncTrace trace, FullSnapshotScan scan) throws IOException, NGException {
        NGWUtil.SnapshotShape shape = scan.proof == null ? null : new NGWUtil.SnapshotShape(getFields());
        String localRowBudgetSql = fullSnapshotRowBudgetSql();
        try (NgwFeatureBudgetReader input = new NgwFeatureBudgetReader(new InputStreamReader(
                new BufferedInputStream(new FileInputStream(snapshot)), "UTF-8"));
             JsonReader reader = new JsonReader(input)) {
            reader.beginArray();
            int featureIndex = 0;
            while (reader.hasNext()) {
                NgwSyncIo.checkInterrupted();
                int currentFeatureIndex = featureIndex++;
                scan.received++;
                trace.progress(featureIndex, "features");
                input.beginFeature();
                NgwSyncResourceBudget.requireSpace(mPath, 64 * 1024);
                Feature remoteFeature = NGWUtil.readNGWFeature(reader, getFields(), mCRS, shape);
                if (shape != null && !shape.complete()) scan.proof = null;
                if (!belongsToProject(remoteFeature)) continue;
                scan.links.translate(remoteFeature);
                scan.acceptedRows++;
                if (scan.proof != null) scan.proof.accept(remoteFeature);
                if (remoteFeature != null) scan.index.mark(remoteFeature.getId(), NgwFullSnapshotIndex.REMOTE);
                if (!isFullSnapshotFeatureGeometryUsable(remoteFeature)) {
                    scan.skippedInvalid++;
                    if (remoteFeature != null) {
                        Cursor existing = query(new String[]{Constants.FIELD_ID},
                                Constants.FIELD_ID + " = " + remoteFeature.getId(), null, null, null);
                        try {
                            if (existing != null && !existing.moveToFirst()) {
                                scan.index.mark(remoteFeature.getId(), NgwFullSnapshotIndex.MISSING_INVALID);
                            }
                        } finally {
                            if (existing != null) existing.close();
                        }
                    }
                    logSkippedFullSnapshotFeature(
                            remoteFeature, currentFeatureIndex, scan.skippedInvalid);
                    continue;
                }
                requireFullSnapshotLocalRowBudget(localRowBudgetSql, remoteFeature.getId());
                if (protectFromPull(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, remoteFeature.getId())) {
                    scan.deferred = true;
                }
                if (willRemoteOverwriteLocalFeature(remoteFeature, changeTableName)) {
                    scan.index.mark(remoteFeature.getId(), NgwFullSnapshotIndex.DESTRUCTIVE);
                }
            }
            reader.endArray();
            if (shape != null && reader.peek() != android.util.JsonToken.END_DOCUMENT) scan.proof = null;
        }

        try (Cursor local = query(new String[]{Constants.FIELD_ID}, null, null, null, null)) {
            if (local == null) throw new SQLiteException("Cannot enumerate local snapshot identifiers");
            while (local.moveToNext()) {
                NgwSyncIo.checkInterrupted();
                long featureId = local.getLong(0);
                if (scan.links.displaced(featureId) || scan.remoteIds.contains(featureId)) continue;
                SQLiteDatabase database = DatabaseContext.getDatabaseForLayer(this, false);
                if (protectFromPull(database, changeTableName, featureId)) {
                    // A local NEW not present in the server snapshot is expected.
                    // It is still pending outbound, but no incoming change was
                    // skipped. Never turn the missing server row into a deletion.
                    if (!FeatureChanges.isChanges(database, changeTableName, featureId, Constants.CHANGE_OPERATION_NEW))
                        scan.deferred = true;
                    continue;
                }
                scan.index.mark(featureId,
                        NgwFullSnapshotIndex.DELETE | NgwFullSnapshotIndex.DESTRUCTIVE);
            }
        }
    }

    private void applyFullSnapshot(
            File snapshot,
            String authority,
            String changeTableName,
            FullSnapshotScan scan,
            FullSnapshotApply apply, NgwSyncTrace trace) throws IOException, NGException {
        String localRowBudgetSql = fullSnapshotRowBudgetSql();
        try (NgwFeatureBudgetReader input = new NgwFeatureBudgetReader(new InputStreamReader(
                new BufferedInputStream(new FileInputStream(snapshot)), "UTF-8"));
             JsonReader reader = new JsonReader(input)) {
            reader.beginArray();
            int processed = 0;
            while (reader.hasNext()) {
                NgwSyncIo.checkInterrupted();
                trace.progress(++processed, "features");
                NgwSyncProgress.reportApply(processed, Math.max(processed, scan.remoteIds.size()));
                if ((processed & 1023) == 0)
                    com.nextgis.maplib.util.SyncWorkspaceSession.observe(this, "layer_progress", -1, null, 0, null);
                input.beginFeature();
                NgwSyncResourceBudget.requireSpace(mPath, 64 * 1024);
                Feature remoteFeature = NGWUtil.readNGWFeature(reader, getFields(), mCRS);
                if (!belongsToProject(remoteFeature)) continue;
                scan.links.translate(remoteFeature);
                if (!isFullSnapshotFeatureGeometryUsable(remoteFeature)) {
                    continue;
                }
                if (protectFromPull(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, remoteFeature.getId())) {
                    scan.deferred = true;
                    continue;
                }
                requireFullSnapshotLocalRowBudget(localRowBudgetSql, remoteFeature.getId());
                Cursor cursor = query(
                        null,
                        Constants.FIELD_ID + " = " + remoteFeature.getId(),
                        null,
                        null,
                        null);
                try {
                    if (cursor == null || cursor.getCount() == 0) {
                        if (!FeatureChanges.isChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, remoteFeature.getId())) {
                            if (!createNewFeature(remoteFeature, authority)) {
                                throw new SQLiteException(
                                        "streamed snapshot feature insert failed");
                            }
                            apply.created++;
                        }
                    } else {
                        apply.updated += compareFeature(
                                cursor, authority, remoteFeature, changeTableName);
                    }
                } finally {
                    if (cursor != null) {
                        cursor.close();
                    }
                }
            }
            reader.endArray();
        }
        trace.stage("delete");
        for (long featureId : scan.deleteIds) {
            NgwSyncIo.checkInterrupted();
            SQLiteDatabase database = DatabaseContext.getDatabaseForLayer(this, false);
            if (protectFromPull(database, changeTableName, featureId)) {
                scan.deferred = true;
                continue;
            }
            if (deleteDatabaseRowWithoutAttachmentCleanup(database, featureId) > 0) {
                scan.index.mark(featureId, NgwFullSnapshotIndex.CLEANUP);
            }
        }
    }

    private static String snapshotSqlName(String value) {
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    /** Inspect SQLite lengths before materializing an old geometry/attribute row into Java. */
    private String fullSnapshotRowBudgetSql() {
        StringBuilder size = new StringBuilder("coalesce(length(")
                .append(snapshotSqlName(Constants.FIELD_GEOM)).append("),0)");
        for (com.nextgis.maplib.datasource.Field field : getFields())
            size.append("+coalesce(length(").append(snapshotSqlName(field.getName())).append("),0)");
        return "SELECT coalesce((SELECT " + size + " FROM " + snapshotSqlName(mPath.getName())
                + " WHERE " + snapshotSqlName(Constants.FIELD_ID) + "=? LIMIT 1),0)";
    }

    private void requireFullSnapshotLocalRowBudget(String sql, long id) throws IOException {
        NgwSyncResourceBudget.requireFeatureBytes(android.database.DatabaseUtils.longForQuery(
                DatabaseContext.getDatabaseForLayer(this, false), sql, new String[]{Long.toString(id)}));
    }

    static boolean trackFullSnapshotFeatureAndCheckGeometry(
            Feature remoteFeature,
            Set<Long> remoteIds) {
        if (remoteFeature == null) {
            return false;
        }
        remoteIds.add(remoteFeature.getId());
        return isFullSnapshotFeatureGeometryUsable(remoteFeature);
    }

    static boolean isFullSnapshotFeatureGeometryUsable(Feature remoteFeature) {
        return remoteFeature != null
                && NgwFeatureGeometryValidator.isValid(remoteFeature.getGeometry());
    }

    private void logSkippedFullSnapshotFeature(
            Feature remoteFeature,
            int featureIndex,
            int skippedInvalid) {
        if (skippedInvalid <= NGW_SYNC_INVALID_FEATURE_LOG_LIMIT) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: skipping invalid geometry in full snapshot"
                    + " layer=\"" + ProdLogUtil.truncateForLog(getName(), 100)
                    + "\" remoteId=" + mRemoteId
                    + " featureId=" + (remoteFeature == null
                            ? Constants.NOT_FOUND : remoteFeature.getId())
                    + " featureIndex=" + featureIndex);
        } else if (skippedInvalid == NGW_SYNC_INVALID_FEATURE_LOG_LIMIT + 1) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: additional invalid full snapshot"
                    + " geometries omitted from log layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100)
                    + "\" remoteId=" + mRemoteId);
        }
    }

    private FullSnapshotDownload downloadFullSnapshot(SyncResult syncResult, NgwSyncTrace trace) {
        AccountUtil.AccountData accountData;
        try {
            accountData = AccountUtil.getAccountData(mContext, mAccountName);
        } catch (IllegalStateException e) {
            log(e, "downloadFullSnapshot: account is null");
            syncResult.stats.numAuthExceptions++;
            return FullSnapshotDownload.failed(0);
        }

        cleanupStaleFullSnapshotFiles();
        for (int attempt = 1; attempt <= NGW_SYNC_PULL_MAX_ATTEMPTS; attempt++) {
            HttpURLConnection connection = null;
            File snapshot = null;
            boolean retained = false;
            try {
                NgwSyncIo.checkInterrupted();
                trace.stage("connect-" + attempt);
                connection = getConnection(accountData);
                int code = connection.getResponseCode();
                boolean partial = code == HttpURLConnection.HTTP_PARTIAL
                        || code == HttpURLConnection.HTTP_OK && connection.getHeaderField("Content-Range") != null;
                if (partial || code < 200 || code >= 300) {
                    com.nextgis.maplib.util.SyncWorkspaceSession.observe(this, "snapshot_http",
                            code, connection.getHeaderField("X-Request-ID"), attempt, null);
                }
                if (partial) {
                    syncResult.stats.numIoExceptions++;
                    return FullSnapshotDownload.failed(code);
                }
                if (code < 200 || code >= 300) {
                    String responseMessage = connection.getResponseMessage();
                    String errorBody = null;
                    try {
                        errorBody = NgwSyncResourceBudget.readErrorText(connection.getErrorStream());
                    } catch (IOException ignored) {
                    }
                    if (code == 404) {
                        return FullSnapshotDownload.failed(404);
                    }
                    boolean transientHttpError = NetworkUtil.isTransientNgwHttpError(
                            code, errorBody, responseMessage);
                    if (transientHttpError && attempt < NGW_SYNC_PULL_MAX_ATTEMPTS) {
                        sleepBeforeNgwSyncPullRetry(attempt, "HTTP " + code);
                        continue;
                    }
                    if (transientHttpError) {
                        recordTransientPullFailure(
                                syncResult,
                                NetworkUtil.isTemporaryNgwServerFailure(
                                        code, errorBody, responseMessage));
                    } else {
                        syncResult.stats.numIoExceptions++;
                    }
                    return FullSnapshotDownload.failed(code);
                }

                int contentLength = connection.getContentLength();
                NgwSyncResourceBudget.requireSpace(mPath, Math.max(0L, contentLength));

                snapshot = File.createTempFile(
                        NGW_SYNC_SNAPSHOT_FILE_PREFIX,
                        ".json",
                        mPath);
                trace.stage("download-" + attempt);
                try (InputStream input = new BufferedInputStream(connection.getInputStream());
                     BufferedOutputStream output = new BufferedOutputStream(
                             NgwSyncResourceBudget.reserving(new FileOutputStream(snapshot, false), mPath))) {
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    long received = 0;
                    long nextDiagnosticProgress = 1024 * 1024;
                    while ((read = input.read(buffer)) >= 0) {
                        NgwSyncIo.checkInterrupted();
                        if (read > 0) {
                            output.write(buffer, 0, read);
                            received += read;
                            if (received >= nextDiagnosticProgress) {
                                com.nextgis.maplib.util.SyncWorkspaceSession.observe(this, "layer_progress", -1, null, 0, null);
                                nextDiagnosticProgress = received + 1024 * 1024;
                            }
                            trace.progress(received, "bytes");
                            NgwSyncProgress.reportDownload(received, contentLength);
                        }
                    }
                }
                NgwSyncProgress.reportDownloadComplete();
                retained = true;
                return FullSnapshotDownload.success(snapshot, code);
            } catch (MalformedURLException e) {
                log(e, "downloadFullSnapshot: malformed URL");
                syncResult.stats.numIoExceptions++;
                return FullSnapshotDownload.failed(0);
            } catch (FileNotFoundException e) {
                log(e, "downloadFullSnapshot: file not found");
                SyncResultUtil.markConnectFailed(syncResult);
                return FullSnapshotDownload.failed(0);
            } catch (IOException e) {
                if (snapshot != null && snapshot.exists()) {
                    snapshot.delete();
                }
                com.nextgis.maplib.util.SyncWorkspaceSession.observe(this, "snapshot_io", 0, null, attempt, e);
                boolean transientFailure = !NgwSyncIo.isCancellationRequested() && !NgwServerPass.unavailable()
                        && !(e instanceof NgwSyncResourceBudget.LimitException)
                        && NetworkUtil.isTransientNetworkFailure(e);
                if (transientFailure && attempt < NGW_SYNC_PULL_MAX_ATTEMPTS) {
                    sleepBeforeNgwSyncPullRetry(attempt, e.getMessage());
                    continue;
                }
                log(e, "downloadFullSnapshot: I/O failed");
                if (transientFailure) {
                    recordTransientPullFailure(syncResult, false);
                } else {
                    SyncResultUtil.markConnectFailed(syncResult);
                }
                return FullSnapshotDownload.failed(0);
            } finally {
                if (connection != null) {
                    NgwSyncIo.unregisterReadConnection(connection);
                    connection.disconnect();
                }
                if (!retained && snapshot != null && snapshot.exists() && !snapshot.delete())
                    HyperLog.w(Constants.TAG, "Failed download staging cleanup is pending");
            }
        }
        return FullSnapshotDownload.failed(0);
    }

    private void cleanupStaleFullSnapshotFiles() {
        if (mPath == null) {
            return;
        }
        File[] files = mPath.listFiles((dir, name) -> name != null
                && name.startsWith(NGW_SYNC_SNAPSHOT_FILE_PREFIX)
                && (name.endsWith(".json") || name.endsWith(".sqlite")
                || name.endsWith(".sqlite-journal") || name.endsWith(".sqlite-wal")
                || name.endsWith(".sqlite-shm")));
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file != null && file.isFile() && !file.delete()) {
                HyperLog.w(Constants.TAG, "NGWVectorLayer: stale staged snapshot remained"
                        + " layer=\"" + ProdLogUtil.truncateForLog(getName(), 100) + "\"");
            }
        }
    }

    private static final class FullSnapshotDownload {
        final File file;
        final int httpCode;

        private FullSnapshotDownload(File file, int httpCode) {
            this.file = file;
            this.httpCode = httpCode;
        }

        static FullSnapshotDownload success(File file, int httpCode) {
            return new FullSnapshotDownload(file, httpCode);
        }

        static FullSnapshotDownload failed(int httpCode) {
            return new FullSnapshotDownload(null, httpCode);
        }
    }

    private static final class FullSnapshotScan implements AutoCloseable {
        final NgwFullSnapshotIndex index;
        int acceptedRows, received;
        boolean deferred;
        Sync01Store proof;
        final Collection<Long> remoteIds, destructiveIds, deleteIds, missingInvalidIds;
        int skippedInvalid;
        final LegacyUploadLinks links;
        FullSnapshotScan(File directory, LegacyUploadLinks links) throws IOException {
            this.links = links;
            index = new NgwFullSnapshotIndex(directory);
            remoteIds = index.ids(NgwFullSnapshotIndex.REMOTE);
            destructiveIds = index.ids(NgwFullSnapshotIndex.DESTRUCTIVE);
            deleteIds = index.ids(NgwFullSnapshotIndex.DELETE);
            missingInvalidIds = index.ids(NgwFullSnapshotIndex.MISSING_INVALID);
        }
        @Override public void close() { index.close(); }
    }

    private static final class FullSnapshotApply {
        int updated;
        int created;
    }


    protected void proceedAddedFeatures(
            List<Feature> added,
            String authority,
            String changeTableName)
            throws InterruptedIOException {
        if (added != null) {
            for (Feature remoteFeature : added) {
                NgwSyncIo.checkInterrupted();
                Cursor cursor = query(null, Constants.FIELD_ID + " = " + remoteFeature.getId(), null, null, null);
                boolean hasFeature = false;
                if (cursor != null) {
                    try {
                        if (cursor.moveToFirst()) {
                            compareFeature(cursor, authority, remoteFeature, changeTableName);
                            hasFeature = true;
                        }
                    } finally {
                        cursor.close();
                    }
                }

                if (!hasFeature && !createNewFeature(remoteFeature, authority)) {
                    throw new SQLiteException("tracked added feature insert failed");
                }
            }
        }
    }


    protected void proceedChangedFeatures(
            List<Feature> changed,
            String authority,
            String changeTableName)
            throws InterruptedIOException {
        if (changed != null) {
            for (Feature remoteFeature : changed) {
                NgwSyncIo.checkInterrupted();
                Cursor cursor = query(null, Constants.FIELD_ID + " = " + remoteFeature.getId(), null, null, null);
                if (cursor != null) {
                    try {
                        if (cursor.moveToFirst()) {
                            compareFeature(cursor, authority, remoteFeature, changeTableName);
                        } else {
                            throw new SQLiteException(
                                    "tracked changed feature is missing locally");
                        }
                    } finally {
                        cursor.close();
                    }
                } else {
                    throw new SQLiteException("tracked changed feature query failed");
                }
            }
        }
    }


    protected void proceedDeletedFeatures(
            List<Feature> deleted,
            String changeTableName,
            SQLiteDatabase database,
            List<Long> attachmentCleanupIds)
            throws InterruptedIOException {
        if (deleted != null) {
            for (Feature remoteFeature : deleted) {
                NgwSyncIo.checkInterrupted();
                long itemId = remoteFeature.getId();
                if (deleteDatabaseRowWithoutAttachmentCleanup(database, itemId) > 0) {
                    attachmentCleanupIds.add(itemId);
                }
            }
        }
    }

    private int deleteDatabaseRowWithoutAttachmentCleanup(
            SQLiteDatabase database,
            long featureId) {
        return database.delete(
                mPath.getName(),
                Constants.FIELD_ID + " = " + featureId,
                null);
    }

    private void deleteCommittedAttachmentFolders(Collection<Long> featureIds) {
        for (long featureId : featureIds) {
            FileUtil.deleteRecursive(new File(mPath, String.valueOf(featureId)));
        }
    }


    protected boolean createNewFeature(Feature remoteFeature, String authority) {
        ContentValues values = remoteFeature.getContentValues(true);
        Uri uri = Uri.parse("content://" + authority + "/" + getPath().getName());
        //prevent add changes and events
        uri = uri.buildUpon().fragment(NO_SYNC).build();
        Uri newFeatureUri = insert(uri, values);
        if (Constants.DEBUG_MODE) {
            Log.d(Constants.TAG, "Add new feature from server - " + newFeatureUri);
        }
        if (newFeatureUri == null) {
            HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName()
                    + " createNewFeature insert failed (remote _id=" + remoteFeature.getId() + ")");
            if (!mLoggedCreateInsertSqlError) {
                mLoggedCreateInsertSqlError = true;
                try {
                    MapContentProviderHelper map = DatabaseContext.getMapForLayer(this);
                    map.getDatabase(false).insertOrThrow(mPath.getName(), null, values);
                } catch (SQLiteException e) {
                    HyperLog.v(Constants.TAG, "NGWVectorLayer: " + getName()
                            + " createNewFeature SQLite (sample): " + e.getMessage());
                }
            }
            return false;
        }
        try {
            FeatureAttachments.replaceRemoteAttachments(
                    DatabaseContext.getDatabaseForLayer(this, false),
                    getAttachmentsTableName(),
                    remoteFeature.getId(),
                    remoteFeature.getAttachments().values());
        } catch (SQLiteException | NumberFormatException e) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                    + " could not persist remote attachment metadata featureId="
                    + remoteFeature.getId(), e);
            return false;
        }
        return true;
    }


    protected void deleteFeatures(List<Long> deleteItems) {
        for (long itemId : deleteItems) {
            if (Constants.DEBUG_MODE) {
                Log.d(Constants.TAG, "Delete feature #" + itemId + " not exist on server");
            }
            delete(itemId, Constants.FIELD_ID + " = " + itemId, null);
        }
    }

    /**
     * Reason string must match {@code LayerBackupManager.REASON_SYNC_REMOTE_APPLY}.
     */
    private static final String BACKUP_REASON_SYNC_REMOTE_APPLY = "sync_remote_apply";
    /**
     * Reason string must match {@code LayerBackupManager.REASON_MANUAL_FEATURE_DELETE}.
     */
    private static final String BACKUP_REASON_MANUAL_FEATURE_DELETE = "manual_feature_delete";

    /** Bound selective backup metadata/SQL parameters; larger plans retain the whole layer. */
    protected boolean backupBeforeFullSnapshotApply(Collection<Long> featureIds) {
        if (featureIds.size() <= 512) return backupBeforeRemoteDestructiveApply(featureIds);
        try {
            Context app = mContext.getApplicationContext();
            return app instanceof IGISApplication && ((IGISApplication) app)
                    .backupEditableLayerData(this, BACKUP_REASON_SYNC_REMOTE_APPLY);
        } catch (RuntimeException failure) {
            HyperLog.w(Constants.TAG, "Full snapshot backup gate failed", failure);
            return false;
        }
    }

    protected boolean backupBeforeRemoteDestructiveApply(Collection<Long> featureIds) {
        if (featureIds == null || featureIds.isEmpty()) {
            return true;
        }
        try {
            Context appCtx = mContext.getApplicationContext();
            if (!(appCtx instanceof IGISApplication)) {
                HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                        + " backup gate unavailable (no IGISApplication)");
                return false;
            }
            return ((IGISApplication) appCtx).backupEditableLayerFeatures(
                    this, featureIds, BACKUP_REASON_SYNC_REMOTE_APPLY);
        } catch (RuntimeException e) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                    + " backupBeforeRemoteDestructiveApply failed: " + e.getMessage(), e);
            return false;
        }
    }

    protected void collectRemoteDeleteFeatureIds(
            List<Feature> deleted,
            Set<Long> outIds) {
        if (deleted == null || outIds == null) {
            return;
        }
        for (Feature remoteFeature : deleted) {
            if (remoteFeature == null) {
                continue;
            }
            long id = remoteFeature.getId();
            Cursor cursor = query(null, Constants.FIELD_ID + " = " + id, null, null, null);
            try {
                if (cursor != null && cursor.moveToFirst()) {
                    outIds.add(id);
                }
            } finally {
                if (cursor != null) {
                    cursor.close();
                }
            }
        }
    }

    protected void collectRemoteOverwriteFeatureIds(
            List<Feature> remotes,
            String changeTableName,
            Set<Long> outIds) {
        if (remotes == null || outIds == null) {
            return;
        }
        for (Feature remoteFeature : remotes) {
            if (remoteFeature == null) {
                continue;
            }
            if (willRemoteOverwriteLocalFeature(remoteFeature, changeTableName)) {
                outIds.add(remoteFeature.getId());
            }
        }
    }

    /** True when remote apply would replace local geometry/attributes. */
    protected boolean willRemoteOverwriteLocalFeature(
            Feature remoteFeature,
            String changeTableName) {
        Cursor cursor = query(null, Constants.FIELD_ID + " = " + remoteFeature.getId(),
                null, null, null);
        try {
            if (cursor == null || !cursor.moveToFirst()) {
                return false;
            }
            Feature currentFeature = cursorToFeature(cursor);
            boolean eqData = remoteFeature.equalsData(currentFeature);
            return RemoteAttachmentSyncPolicy.remoteApplyRequiresBackup(
                    eqData,
                    FeatureChanges.isChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, remoteFeature.getId()));
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    @Override
    public int deleteAddChanges(long id) {
        if (id == Constants.NOT_FOUND) {
            List<Long> ids = queryAllFeatureIdsFromDb();
            if (!backupBeforeManualFeatureDelete(ids)) {
                return 0;
            }
            return super.deleteAddChanges(id);
        }
        List<Long> ids = new ArrayList<>(1);
        ids.add(id);
        if (!backupBeforeManualFeatureDelete(ids)) {
            return 0;
        }
        return super.deleteAddChanges(id);
    }

    @Override
    public void deleteAllFeatures(IProgressor progressor) {
        List<Long> ids = queryAllFeatureIdsFromDb();
        if (!backupBeforeManualFeatureDelete(ids)) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                    + " deleteAllFeatures aborted: backup gate blocked");
            return;
        }
        super.deleteAllFeatures(progressor);
    }

    protected boolean backupBeforeManualFeatureDelete(Collection<Long> featureIds) {
        if (featureIds == null || featureIds.isEmpty()) {
            return true;
        }
        try {
            Context appCtx = mContext.getApplicationContext();
            if (!(appCtx instanceof IGISApplication)) {
                HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                        + " manual feature backup gate unavailable");
                return false;
            }
            return ((IGISApplication) appCtx).backupEditableLayerFeatures(
                    this, featureIds, BACKUP_REASON_MANUAL_FEATURE_DELETE);
        } catch (RuntimeException e) {
            HyperLog.w(Constants.TAG, "NGWVectorLayer: " + getName()
                    + " backupBeforeManualFeatureDelete failed: " + e.getMessage(), e);
            return false;
        }
    }

    protected int compareFeature(Cursor cursor, String authority, Feature remoteFeature, String changeTableName) {
        int count = 0;
        cursor.moveToFirst();
        // with the given ID (remoteFeature.getId()) must be only one feature
        Feature currentFeature = cursorToFeature(cursor);

        //compare features
        boolean eqData = remoteFeature.equalsData(currentFeature);
        SQLiteDatabase database = DatabaseContext.getDatabaseForLayer(this, false);
        boolean eqAttach = RemoteAttachmentSyncPolicy.metadataMatches(
                remoteFeature.getAttachments(),
                FeatureAttachments.getRemoteAttachments(
                        database, getAttachmentsTableName(), remoteFeature.getId()));

        if (!eqAttach) {
            FeatureAttachments.replaceRemoteAttachments(
                    database,
                    getAttachmentsTableName(),
                    remoteFeature.getId(),
                    remoteFeature.getAttachments().values());
        }





        //process data
        if (eqData) {
            //remove from changes
            if (FeatureChanges.isChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, remoteFeature.getId())) {
                if (eqAttach && !FeatureChanges.isAttachesForDelete(DatabaseContext.getDatabaseForLayer(this, false),
                        changeTableName, remoteFeature.getId())
                        || !FeatureChanges.isAttachChanges(DatabaseContext.getDatabaseForLayer(this, false),
                        changeTableName, remoteFeature.getId())) {

                    FeatureChanges.removeChanges(DatabaseContext.getDatabaseForLayer(this, false),
                            changeTableName, remoteFeature.getId());
                }
            }
        } else {
            // we have local changes ready for sent to server
            boolean isChangedLocal = FeatureChanges.isChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName,
                    remoteFeature.getId());

            //no local changes - update local feature
            if (!isChangedLocal) {
                ContentValues values = remoteFeature.getContentValues(false);

                Uri uri = Uri.parse(
                        "content://" + authority + "/" + getPath().getName());
                Uri updateUri =
                        ContentUris.withAppendedId(uri, remoteFeature.getId());
                updateUri = updateUri.buildUpon().fragment(NO_SYNC).build();
                //prevent add changes
                count = update(updateUri, values, null, null);
                if (Constants.DEBUG_MODE) {
                    Log.d(Constants.TAG,
                            "Update feature (" + count + ") from server - " +
                                    remoteFeature.getId());
                }
            }
        }

        //process attachments
        if (eqAttach) {
            if (FeatureChanges.isChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, remoteFeature.getId())
                    && (eqData || FeatureChanges.isAttachChanges(DatabaseContext.getDatabaseForLayer(this, false),
                    changeTableName, remoteFeature.getId()))) {

                if (Constants.DEBUG_MODE) {
                    Log.d(Constants.TAG, "The feature " + remoteFeature.getId() +
                            " already changed on server. Remove changes for it");
                }

                FeatureChanges.removeChanges(DatabaseContext.getDatabaseForLayer(this, false),
                        changeTableName, remoteFeature.getId());
            }

        } else {
            boolean isChangedLocal = FeatureChanges.isAttachChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName,
                    remoteFeature.getId());

            if (!isChangedLocal) {
                Iterator<String> iterator =
                        currentFeature.getAttachments().keySet().iterator();

                while (iterator.hasNext()) {
                    String attachId = iterator.next();

                    //delete attachment which not exist on server
                    if (!remoteFeature.getAttachments().containsKey(attachId)) {
                        iterator.remove();

                    } else { //or change attachment properties
                        AttachItem currentItem =
                                currentFeature.getAttachments().get(attachId);
                        AttachItem remoteItem =
                                remoteFeature.getAttachments().get(attachId);

                        if (null != currentItem && !currentItem.equals(
                                remoteItem)) {
                            long attachIdL =
                                    Long.parseLong(remoteItem.getAttachId());
                            boolean changeOnServer =
                                    !FeatureChanges.isAttachChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName,
                                            remoteFeature.getId(), attachIdL);

                            if (changeOnServer) {
                                currentItem.setDescription(
                                        remoteItem.getDescription());
                                currentItem.setMimetype(remoteItem.getMimetype());
                                currentItem.setDisplayName(
                                        remoteItem.getDisplayName());
                            }
                        }
                    }
                }
            }
        }
        return count;
    }


    protected void authenticate(AccountUtil.AccountData accountData, HttpURLConnection connection) {
        final String basicAuth = NetworkUtil.getHTTPBaseAuth(accountData.login, accountData.password);
        if (null != basicAuth) {
            connection.setRequestProperty("Authorization", basicAuth);
        }
    }

    protected HttpURLConnection getConnection(AccountUtil.AccountData accountData) throws IOException {
        NgwSyncIo.checkInterrupted();
        NgwServerPass.checkAvailable();
        URL url = new URL(getFeaturesUrl(accountData));
        HttpURLConnection connection = NgwSyncIo.registerReadConnection(
                (HttpURLConnection) url.openConnection());
        try {
            NgwSyncIo.configure(connection);
            if (FieldTrace.active()) FieldTrace.event("http.start", "method", "GET", "stream", true);

            connection.setRequestProperty("User-Agent", getUserAgent(Constants.MAPLIB_USER_AGENT_PART));
            connection.setRequestProperty("connection", "keep-alive");
            authenticate(accountData, connection);

            if (NgwServerPass.readStatus(connection) == HttpURLConnection.HTTP_MOVED_PERM && url.getProtocol().equals("http")) {
                NgwSyncIo.unregisterReadConnection(connection);
                connection.disconnect();
                NgwSyncIo.checkInterrupted();
                url = new URL("https" + url.toString().substring(4));
                configureSSLdefault();
                connection = NgwSyncIo.registerReadConnection(
                        (HttpsURLConnection) url.openConnection());
                NgwSyncIo.configure(connection);
                if (FieldTrace.active()) FieldTrace.event("http.start", "method", "GET", "stream", true);
                connection.setRequestProperty("User-Agent",
                        getUserAgent(Constants.MAPLIB_USER_AGENT_PART));
                authenticate(accountData, connection);
            }
            return connection;
        } catch (IOException | RuntimeException failure) {
            NgwSyncIo.unregisterReadConnection(connection);
            connection.disconnect();
            throw failure;
        }
    }


    // read layer contents as string
    protected ExistFeatureResult getFeatures(SyncResult syncResult, boolean tracked) {
        AccountUtil.AccountData accountData;
        try {
            accountData = AccountUtil.getAccountData(mContext, mAccountName);
        } catch (IllegalStateException e) {
            log(e, "getFeatures(): account is null");
            syncResult.stats.numAuthExceptions++;
            return null;
        }

        for (int attempt = 1; attempt <= NGW_SYNC_PULL_MAX_ATTEMPTS; attempt++) {
            HashMap<Integer, List<Feature>> results = new HashMap<>();
            HttpURLConnection urlConnection = null;
            try {
                urlConnection = getConnection(accountData);
                if (Constants.DEBUG_MODE)
                    Log.d("SSYNC", "url: " + urlConnection.getURL().toString());

                int code = urlConnection.getResponseCode();
                if (code == HttpURLConnection.HTTP_PARTIAL || code == HttpURLConnection.HTTP_OK
                        && urlConnection.getHeaderField("Content-Range") != null) {
                    SyncWorkspaceSession.observe(this, "download_http", code,
                            urlConnection.getHeaderField("X-Request-ID"), attempt, null);
                    syncResult.stats.numIoExceptions++;
                    return new ExistFeatureResult(null, false, code);
                }
                if (code < 200 || code >= 300) {
                    com.nextgis.maplib.util.SyncWorkspaceSession.observe(this, "download_http",
                            code, urlConnection.getHeaderField("X-Request-ID"), attempt, null);
                    String urlStr = "";
                    try {
                        if (urlConnection.getURL() != null) {
                            urlStr = urlConnection.getURL().toString();
                        }
                    } catch (Exception ignored) {
                    }
                    String responseMessage = urlConnection.getResponseMessage();
                    String errorBody = null;
                    try {
                        errorBody = NetworkUtil.responseToString(urlConnection.getErrorStream());
                    } catch (IOException bodyError) {
                        HyperLog.w(Constants.TAG, "NGW sync pull error body read failed: "
                                + bodyError.getMessage(), bodyError);
                    }
                    HttpResponse response = new HttpResponse(code, responseMessage, errorBody);
                    HyperLog.w(Constants.TAG, ProdLogUtil.ngwHttpFailure(
                            "syncPull", getName(), mRemoteId, -1, -1, response)
                            + " attempt=" + attempt + "/" + NGW_SYNC_PULL_MAX_ATTEMPTS
                            + " url=" + ProdLogUtil.scrubUrlForLog(urlStr));
                    if (code == 404){
                        Log.d("SSYNC", "url: " + urlConnection.getURL().toString() + " = FAIL 404");
                        return new ExistFeatureResult(null, false, 404);
                    }
                    boolean transientHttpError =
                            NetworkUtil.isTransientNgwHttpError(code, errorBody, responseMessage);
                    if (transientHttpError && attempt < NGW_SYNC_PULL_MAX_ATTEMPTS) {
                        sleepBeforeNgwSyncPullRetry(attempt, "HTTP " + code);
                        continue;
                    }
                    if (transientHttpError) {
                        recordTransientPullFailure(
                                syncResult,
                                NetworkUtil.isTemporaryNgwServerFailure(
                                        code, errorBody, responseMessage));
                    } else {
                        syncResult.stats.numIoExceptions++;
                    }
                    return new ExistFeatureResult(null, false, 0);
                }

//            if (code == 403){
//                return new ExistFeatureResult(null, false, 404);
//            }
                if (Constants.DEBUG_MODE)
                    Log.d(TAG, "code: " + code);

                InputStream in = new ProgressBufferedInputStream(urlConnection.getInputStream(),
                        urlConnection.getContentLength());
                JsonReader reader = new JsonReader(new InputStreamReader(in, "UTF-8"));

                if (tracked) {
                    List<Feature> added = new LinkedList<>(), changed = new LinkedList<>(), deleted = new LinkedList<>();
                    reader.beginObject();
                    while (reader.hasNext()) {
                        String name = reader.nextName();
                        switch (name) {
                            case "deleted":
                                reader.beginArray();
                                while (reader.hasNext()) {
                                    NgwSyncIo.checkInterrupted();
                                    deleted.add(new Feature(reader.nextLong(), getFields()));
                                }
                                reader.endArray();
                                break;
                            case "added":
                                readFeatures(reader, added);
                                break;
                            case "changed":
                                readFeatures(reader, changed);
                                break;
                        }
                    }
                    reader.endObject();

                    results.put(0, added);
                    results.put(1, changed);
                    results.put(2, deleted);
                } else {
                    List<Feature> features = new LinkedList<>();
                    readFeatures(reader, features);
                    results.put(0, features);
                }
                reader.close();

                //MapUtil.logFeatures(results);
                return new ExistFeatureResult(results, true, 200);
            } catch (MalformedURLException e) {
                log(e, "getFeatures(): MalformedURLException");
                syncResult.stats.numIoExceptions++;
                return new ExistFeatureResult(null, false, 0);
            } catch (FileNotFoundException e) {
                log(e, "getFeatures(): FileNotFoundException");
                SyncResultUtil.markConnectFailed(syncResult);
                return new ExistFeatureResult(null, false, 0);
            } catch (IOException e) {
                boolean transientNetworkFailure = !NgwSyncIo.isCancellationRequested() && !NgwServerPass.unavailable()
                        && NetworkUtil.isTransientNetworkFailure(e);
                com.nextgis.maplib.util.SyncWorkspaceSession.observe(this, "download_io", 0, null, attempt, e);
                if (transientNetworkFailure && attempt < NGW_SYNC_PULL_MAX_ATTEMPTS) {
                    sleepBeforeNgwSyncPullRetry(attempt, e.getMessage());
                    continue;
                }
                log(e, "getFeatures(): IOException");
                if (transientNetworkFailure) {
                    recordTransientPullFailure(syncResult, false);
                } else {
                    SyncResultUtil.markConnectFailed(syncResult);
                }
                return new ExistFeatureResult(null, false, 0);
            } catch (NGException e) {
                log(e, "getFeatures(): NGException");
                syncResult.stats.numParseExceptions++;
                return new ExistFeatureResult(null, false, 0);
            } catch (OutOfMemoryError e) {
                HyperLog.w(Constants.TAG, "NGW pull OOM layer=\"" + ProdLogUtil.truncateForLog(getName(), 100)
                        + "\" res=" + mRemoteId);
                e.printStackTrace();
                syncResult.stats.numIoExceptions++;
                syncResult.stats.numSkippedEntries++;
                return new ExistFeatureResult(null, false, 0);
            } catch (IllegalStateException | NumberFormatException e) {
                log(e, "getFeatures(): IllegalStateException | NumberFormatException");
                syncResult.stats.numParseExceptions++;
                return new ExistFeatureResult(null, false, 0);
            } finally {
                if (urlConnection != null) {
                    NgwSyncIo.unregisterReadConnection(urlConnection);
                    urlConnection.disconnect();
                }
            }
        }

        return new ExistFeatureResult(null, false, 0);
    }

    private void recordTransientPullFailure(
            SyncResult syncResult,
            boolean temporaryServerFailure)
    {
        mLastSyncHadTransientPullFailure = true;
        if (mDeferTransientPullFailureAccounting) {
            return;
        }
        if (temporaryServerFailure) {
            SyncResultUtil.markServerTemporarilyUnavailable(syncResult);
        } else {
            SyncResultUtil.markConnectFailed(syncResult);
        }
    }

    private void sleepBeforeNgwSyncPullRetry(int attempt, String reason) {
        HyperLog.w(Constants.TAG, "NGW sync pull retry layer=\""
                + ProdLogUtil.truncateForLog(getName(), 100)
                + "\" res=" + mRemoteId
                + " attempt=" + attempt + "/" + NGW_SYNC_PULL_MAX_ATTEMPTS
                + (TextUtils.isEmpty(reason) ? "" : " reason=\""
                + ProdLogUtil.truncateForLog(reason, 160) + "\""));
        try {
            Thread.sleep(NGW_SYNC_PULL_RETRY_DELAY_MS * attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    protected void readFeatures(JsonReader reader, List<Feature> features) throws IOException, IllegalStateException,
            NumberFormatException, OutOfMemoryError, NGException {
        reader.beginArray();
        while (reader.hasNext()) {
            NgwSyncIo.checkInterrupted();
            final Feature feature = NGWUtil.readNGWFeature(reader, getFields(), mCRS);
            if (!NgwFeatureGeometryValidator.isValid(feature.getGeometry()))
                continue;
            features.add(feature);
        }
        reader.endArray();
    }

    /**
     * A pending change references a feature row that is not present locally, so we currently drop the
     * change (treat as handled). Returning false instead would keep the change but risks a perpetual
     * sync error when the row is genuinely orphaned. Logged at WARN with full context for diagnosis.
     * TODO (further review): distinguish a transient query failure from a truly missing row and decide
     * whether such changes should be repaired/retried rather than dropped.
     */
    private void logBuggyChangeDrop(String op, long featureId) {
        HyperLog.w(Constants.TAG, op + ": missing local feature row, dropping pending change layer=\""
                + ProdLogUtil.truncateForLog(getName(), 100) + "\" res=" + mRemoteId
                + " fid=" + featureId);
    }

    // A photo has an identified parent and frozen bytes. Its proof is independent
    // of the parent's geometry. Never infer a new feature's ID from that proof.
    private boolean fieldReviewAllowed(SQLiteDatabase db, UploadOperationJournal.Entry e, LisaHistoryFields source,
            long resultOnly) {
        UploadTransactionJournal.Entry tx = UploadTransactionJournal.find(db, mPath.getName(), e.id);
        if (resultOnly < 0 ? tx != null : tx == null || !tx.commitStarted || tx.transactionId != resultOnly
                || !UploadTransactionJournal.COMMIT_STARTED.equals(tx.phase)
                || !tx.target.equals(e.target) || !tx.sourceSha.equals(UploadTransactionJournal.sha256(e.payload))
                || tx.resourceSrs != mCRS || !"create".equals(e.operation)) return false;
        boolean photo = "attachment_create".equals(e.operation);
        boolean supported = mNGWLayerType == NGWResourceTypePostgisLayer
                || mNGWLayerType == Connection.NGWResourceTypeVectorLayer;
        boolean knownSource = source == null || source == mVerifiedLisaHistory && source.resourceSrs() == mCRS
                && hasVerifiedLisaHistorySource();
        return supported && (photo || "create".equals(e.operation) && knownSource
                && (mCRS == GeoConstants.CRS_WEB_MERCATOR || mCRS == GeoConstants.CRS_WGS84))
                && !isRemoteReadOnly() && isRemoteSendAllowed() && (mSyncType & Constants.SYNC_NONE) == 0
                && !com.nextgis.maplib.util.ProjectRecoveryGuard.isSyncBlocked(this)
                && e.remoteId < 0 && e.needsReconciliation() && !UploadOperationJournal.ACCEPTED.equals(e.state)
                && !e.payload.isEmpty()
                && uploadTarget(AccountUtil.getAccountData(mContext, mAccountName)).equals(e.target)

                && reviewable(db, e.changeId, e.id, e.featureId, e.attachId, e.operation);
    }

    private boolean occupiedFeatureId(SQLiteDatabase db, long id) {
        String[] args = { Long.toString(id) };
        try (Cursor feature = db.query(mPath.getName(), new String[]{FIELD_ID}, FIELD_ID + "=?", args, null, null, null);
             Cursor queued = db.query(getChangeTableName(), new String[]{FIELD_FEATURE_ID}, FIELD_FEATURE_ID + "=?", args, null, null, null)) {
            if (feature.moveToFirst() || queued.moveToFirst() || new File(mPath, args[0]).exists()) return true;
        }
        try (Cursor table = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
                new String[]{getAttachmentsTableName()})) {
            if (!table.moveToFirst()) return false;
        }
        try (Cursor attachments = db.query(getAttachmentsTableName(), new String[]{FIELD_FEATURE_ID},
                FIELD_FEATURE_ID + "=?", args, null, null, null)) {
            return attachments.moveToFirst();
        }
    }

    /** Null keeps the outbox. ACCEPTED resumes the existing recoverable remap. SENDING
     * owns exactly one retry of the original payload and its frozen acknowledgement set. */
    private UploadOperationJournal.Entry resolveFieldCreate(SQLiteDatabase db, UploadOperationJournal.Entry e,
            AccountUtil.AccountData account, SyncResult result) {
        return resolveFieldCreate(db, e, account, result, -1);
    }

    // After a transaction commit attempt the server may already have written
    // external PostGIS data. In that case only a positive match can advance us.
    private UploadOperationJournal.Entry resolveFieldCreate(SQLiteDatabase db, UploadOperationJournal.Entry e,
            AccountUtil.AccountData account, SyncResult result, long resultOnly) {
        LisaHistoryFields source = mVerifiedLisaHistory;
        try {
            if (db.inTransaction() || !uploadTarget(account).equals(e.target) || !fieldReviewAllowed(db, e, source, resultOnly)) {
                result.stats.numConflictDetectedExceptions++;
                return null;
            }
            final boolean photo = "attachment_create".equals(e.operation);
            final long parent = photo ? uploadLinks(db).server(e.featureId) : -1;
            final String district = LayerGroup.findCollectorDistrict(this);
            final String where = mServerWhere;
            FieldUploadRecovery recovery = new FieldUploadRecovery(account, mRemoteId);
            long found;
            try {
                if (photo) {
                    AttachItem item = UploadAttachmentRemap.submitted(e);
                    UploadAttachmentRemap.payloadFile(mPath, e);
                    found = recovery.attachment(parent, item,
                            id -> attachmentBytesMatch(e, id, account));
                } else {
                    String payload = e.payload;
                    if (resultOnly >= 0 && mCRS != GeoConstants.CRS_WEB_MERCATOR) {
                        JSONObject body = new JSONObject(payload);
                        GeoGeometry shape = GeoGeometryFactory.fromWKT(body.getString("geom"), GeoConstants.CRS_WEB_MERCATOR);
                        if (shape == null || !shape.project(mCRS)) throw new IOException("Cannot verify transaction geometry");
                        payload = body.put("geom", shape.toWKT(true)).toString();
                    }
                    JSONObject submitted;
                    if (source != null) {
                        submitted = LisaHistoryFields.forComparison(new JSONObject(payload));
                        JSONObject types = new JSONObject(source.fieldTypesJson());
                        for (java.util.Iterator<String> it = submitted.getJSONObject("fields").keys(); it.hasNext();)
                            if (!types.has(it.next())) throw new JSONException("Unknown submitted field");
                    } else {
                        JSONObject metadata = readResourceMetadataForHistory(account);
                        LegacyUploadRecovery schema = new LegacyUploadRecovery(metadata,mRemoteId,mCRS,mAccountName,account.url);
                        String cls = metadata.getJSONObject("resource").getString("cls");
                        if (("postgis_layer".equals(cls)) != (mNGWLayerType == NGWResourceTypePostgisLayer))
                            throw new JSONException("Resource class changed");
                        LegacyUploadRecovery.Projection projected = schema.project(payload);
                        if (!projected.deferred.isEmpty()) throw new JSONException("Incomplete field projection");
                        submitted = projected.comparable;
                    }
                    String selection = where == null ? "" : where;
                    DistrictFilterUtil.Decision filter = DistrictFilterUtil.resolveDistrictFilter(mNGWLayerType, mFields, district);
                    if (filter.active && !mDistrictFilterActive)
                        selection = selection.isEmpty() ? filter.serverWhere : selection + "&" + filter.serverWhere;
                    if (getGeometryType() == GeoConstants.GTPoint) {
                        found = recoverPoint(db, e, recovery, submitted, mCRS, selection, account);
                    } else {
                        found = recovery.legacyFeature(submitted,mCRS,selection);
                        if (found >= 0 && !NgwFeatureData.sameSubmittedData(submitted,recovery.feature(found,mCRS)))
                            throw new IOException("Server changed during recovery");
                    }
                    if (found == FieldUploadRecovery.ABSENT && !selection.isEmpty())
                        throw new IOException("Cannot prove absence outside selection");
                }
            } catch (Exception unreadable) {
                NgwSyncIo.checkInterrupted();
                found = FieldUploadRecovery.INCOMPLETE;
            }
            NgwSyncIo.checkInterrupted();
            final long outcome = found;
            // Only after proving absence on the original server may an old
            // frozen POST become a transaction. Its coordinates must already be
            // in SQLite's CRS and its body free from trigger-maintained history.
            boolean eligible = resultOnly < 0 && !photo && source != null
                    && mCRS == GeoConstants.CRS_WEB_MERCATOR
                    && (outcome == FieldUploadRecovery.ABSENT || outcome == FieldUploadRecovery.COPY);
            final boolean reserveTransaction = eligible && reviewedServerMajor(account) == 5
                    && historyFreePayload(e.payload);
            SyncWorkspaceSession.recovery(e, mRemoteId, outcome == FieldUploadRecovery.INCOMPLETE ? "incomplete"
                    : outcome == FieldUploadRecovery.COPY ? "field_copy_needed"
                        : outcome == FieldUploadRecovery.ABSENT ? "verified_absence"
                    : photo ? "file_found" : "point_found", outcome, -1, -1);
            return LayerDatabaseTransaction.run(db, () -> {
                UploadOperationJournal.Entry current = UploadOperationJournal.find(db, mPath.getName(), e.id);
                if (current == null || !current.target.equals(e.target) || !current.state.equals(e.state)
                        || current.updated != e.updated || current.changeId != e.changeId || current.boundary != e.boundary
                        || current.featureId != e.featureId || current.attachId != e.attachId || !current.operation.equals(e.operation)
                        || !current.payload.equals(e.payload) || !current.acknowledgedChanges.equals(e.acknowledgedChanges)
                        || !java.util.Objects.equals(where, mServerWhere)
                        || !java.util.Objects.equals(district, LayerGroup.findCollectorDistrict(this))
                        || photo && parent != uploadLinks(db).server(current.featureId)
                        || !fieldReviewAllowed(db, current, source, resultOnly) || NgwSyncIo.isCancellationRequested()) {
                    result.stats.numConflictDetectedExceptions++;
                    return null;
                }
                try (Cursor local = db.query(mPath.getName(), new String[]{FIELD_ID}, FIELD_ID + "=?",
                        new String[]{Long.toString(e.featureId)}, null, null, null)) {
                    if (!local.moveToFirst()) { result.databaseError = true; return null; }
                }
                if (resultOnly >= 0 && outcome < 0) {
                    result.stats.numIoExceptions++;
                    return null;
                }
                if (outcome == FieldUploadRecovery.INCOMPLETE) {
                    result.stats.numIoExceptions++;
                    UploadOperationJournal.state(db, e, UploadOperationJournal.UNCERTAIN, -1, "field_review_incomplete");
                    return null;
                }
                if (outcome == FieldUploadRecovery.ABSENT || outcome == FieldUploadRecovery.COPY) {
                    if (reserveTransaction) {
                        UploadTransactionJournal.reserve(db, current.id, current.layer, current.target,
                                UploadTransactionJournal.sha256(current.payload), source.resourceSrs(), source.fieldTypesJson());
                    }
                    UploadOperationJournal.state(db, current, UploadOperationJournal.SENDING, -1,
                            outcome == FieldUploadRecovery.COPY ? "field_copy_started" : "verified_absence");
                    return UploadOperationJournal.find(db, current.layer, current.id);
                }
                if (outcome < 0) {
                    result.stats.numConflictDetectedExceptions++;
                    UploadOperationJournal.state(db, e, UploadOperationJournal.UNCERTAIN, -1,
                            photo ? "upgrade_photo_review" : "upgrade_creation_review");
                    return null;
                }
                UploadOperationJournal.state(db, e, UploadOperationJournal.ACCEPTED, outcome, "field_read_confirmed");
                return UploadOperationJournal.find(db, mPath.getName(), e.id);
            });
        } catch (InterruptedIOException cancelled) {
            result.stats.numIoExceptions++;
        } catch (SQLiteException failure) {
            result.databaseError = true;
        } catch (IllegalStateException changedAccount) {
            result.stats.numConflictDetectedExceptions++;
        }
        return null;
    }

    private static boolean historyFreePayload(String payload) {
        try {
            JSONObject fields = new JSONObject(payload).getJSONObject("fields");
            for (java.util.Iterator<String> keys = fields.keys(); keys.hasNext();)
                if (LisaHistoryFields.isServerManaged(keys.next())) return false;
            return true;
        } catch (JSONException malformed) {
            return false;
        }
    }

    protected FeaturePushResult addFeatureOnServer(
            long featureId,
            SyncResult syncResult,
            AccountUtil.AccountData accountData,
            long changeId,
            long boundary)
            throws SQLiteException
    {
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        com.nextgis.maplib.util.UploadOperationJournal.Entry receipt =
                com.nextgis.maplib.util.UploadOperationJournal.queued(db, mPath.getName(), getChangeTableName(), changeId);
        boolean postStarted = false;
        com.nextgis.maplib.util.UploadOperationJournal.Flight flight = null;
        if (receipt != null && com.nextgis.maplib.util.UploadTransactionJournal.find(
                db, mPath.getName(), receipt.id) != null) {
            return sendReviewedFeatureTransaction(receipt, syncResult);
        }
        if (receipt != null && receipt.needsReconciliation()) {
            if (!uploadTarget(accountData).equals(receipt.target)) {
                syncResult.stats.numConflictDetectedExceptions++;
                return FeaturePushResult.failed();
            }
            if (com.nextgis.maplib.util.UploadOperationJournal.ACCEPTED.equals(receipt.state))
                return finishCreatedFeature(receipt, syncResult);
            // begin() returns the frozen receipt without changing it, including after a restart.
        }

        if (!mNet.isNetworkAvailable()) {
            HyperLog.v(Constants.TAG, "addFeatureOnServer !mNet.isNetworkAvailable() no network!!! ");
            SyncResultUtil.markNetworkUnavailable(syncResult);
            return FeaturePushResult.failed();
        }
        final Uri uri = ContentUris.withAppendedId(getContentUri(), featureId).buildUpon().fragment(NO_SYNC).build();
        boolean reviewedCreation = receipt != null
                && com.nextgis.maplib.util.UploadOperationJournal.RETRY_ALLOWED.equals(receipt.state);
        if (reviewedCreation && mFields != null
                && LisaHistoryFields.hasCompatibleLocalSchema(mFields.values())
                && !mLisaHistoryMetadataAvailable) {
            syncResult.stats.numIoExceptions++;
            return FeaturePushResult.failed();
        }
        final String transactionTypes;
        final int transactionSrs;
        if (reviewedCreation && hasVerifiedLisaHistorySource()) {
            int serverMajor = reviewedServerMajor(accountData);
            if (serverMajor < 0 || serverMajor >= 5 && mVerifiedLisaHistory.resourceSrs() <= 0) {
                syncResult.stats.numConflictDetectedExceptions++;
                return FeaturePushResult.failed();
            }
            transactionTypes = serverMajor >= 5 ? mVerifiedLisaHistory.fieldTypesJson() : null;
            transactionSrs = mVerifiedLisaHistory.resourceSrs();
        } else if (receipt == null && mNgwVersionMajor == 5 && mNgwVersionMinor >= 7
                && !TextUtils.isEmpty(FeatureChanges.operationId(db,getChangeTableName(),changeId))) {
            // First submission of a modern creation only. Never start a transaction
            // to repeat a legacy POST whose outcome is unknown. Version 5.7 is the
            // verified automatic path; reviewed creations retain their old policy.
            try {
                LegacyUploadRecovery schema = transactionSchema(accountData);
                transactionTypes = schema.transactionTypes;
                transactionSrs = schema.srs;
            } catch (JSONException unavailable) {
                syncResult.stats.numConflictDetectedExceptions++;
                return FeaturePushResult.failed();
            }
        } else {
            transactionTypes = null;
            transactionSrs = -1;
        }

        try {
                // Capture data, coalesced edit identities and the durable reservation in one
                // transaction. A concurrent edit cannot slip between payload and ACK boundary.
                receipt = com.nextgis.maplib.util.UploadOperationJournal.begin(db, mPath.getName(),
                        getChangeTableName(), changeId, featureId, -1, "create", uploadTarget(accountData), () -> {
                            if (com.nextgis.maplib.util.FeatureSaveJournal.isUploadHeld(db,mPath.getName(),featureId)
                                    || FeatureChanges.hasFeatureTempFlag(db,getChangeTableName(),featureId)
                                    || FeatureChanges.hasFeatureNotSyncFlag(db,getChangeTableName(),featureId))
                                throw new SQLiteException("The form still owns this feature");
                            try (Cursor snapshot=query(uri,null,null,null,"_id",null)) {
                                if(snapshot==null)throw new IOException("Cannot read feature for upload");
                                if (!snapshot.moveToFirst()) return null;
                                String body = transactionTypes == null ? cursorToJson(snapshot) : cursorToTransactionJson(snapshot);
                                if (transactionTypes != null) {
                                    String operationId = FeatureChanges.operationId(db, getChangeTableName(), changeId);
                                    com.nextgis.maplib.util.UploadTransactionJournal.reserve(db, operationId,
                                            mPath.getName(), uploadTarget(accountData),
                                            com.nextgis.maplib.util.UploadTransactionJournal.sha256(body),
                                            transactionSrs, transactionTypes);
                                }
                                return body;
                            }
                        }, boundary);
                if (!receipt.wasStarted() && receipt.needsReconciliation()) {
                    if (receipt.changeId != changeId || receipt.featureId != featureId
                            || receipt.attachId != -1 || !"create".equals(receipt.operation)) {
                        syncResult.stats.numConflictDetectedExceptions++;
                        return FeaturePushResult.failed();
                    }
                    receipt = resolveFieldCreate(db, receipt, accountData, syncResult);
                    if (receipt == null) return FeaturePushResult.failed();
                    if (UploadOperationJournal.ACCEPTED.equals(receipt.state))
                        return finishCreatedFeature(receipt, syncResult);
                    if (!UploadOperationJournal.SENDING.equals(receipt.state)) return FeaturePushResult.failed();
                } else if (!receipt.wasStarted()) {
                    if(com.nextgis.maplib.util.UploadOperationJournal.LOCAL_MISSING.equals(receipt.state)
                            ||com.nextgis.maplib.util.UploadOperationJournal.READ_FAILED.equals(receipt.state))syncResult.databaseError=true;
                    else syncResult.stats.numConflictDetectedExceptions++;
                    return FeaturePushResult.failed();
                }
                if (com.nextgis.maplib.util.UploadTransactionJournal.find(db, mPath.getName(), receipt.id) != null)
                    return sendReviewedFeatureTransaction(receipt, syncResult);
                // A process death after this durable boundary is an uncertain POST, never a blind replay.
                flight = com.nextgis.maplib.util.UploadOperationJournal.sending(db, receipt);
                postStarted = true;
                String body = hasVerifiedLisaHistorySource()
                        ? LisaHistoryFields.withoutServerManagedFields(new JSONObject(receipt.payload)).toString()
                        : receipt.payload;
                HttpResponse response = addFeatureOnServer(body, accountData);


                // add 403 processinge
                if (!response.isOk()) {
                    com.nextgis.maplib.util.UploadOperationJournal.httpFailure(db, receipt, response.getResponseCode());
//                    Log.e("FEA", "addFeatureOnServer 403" );
                    if (response.getResponseCode() == 403){
                        // no access right
                        ((IGISApplication)mContext.getApplicationContext()).setError(
                                getAccountName(),
                                getContext().getResources().getString(R.string.error_no_access_403),
                                403);
                    }
                    reportSyncHttpFailure("addFeature", featureId, -1, syncResult, response);
                    return FeaturePushResult.failed();
                }

                JSONObject result = new JSONObject(response.getResponseBody());
                long id = com.nextgis.maplib.util.UploadOperationJournal.serverId(result);
                com.nextgis.maplib.util.UploadOperationJournal.state(db, receipt,
                        com.nextgis.maplib.util.UploadOperationJournal.ACCEPTED, id, "server_id_received");
                return finishCreatedFeature(com.nextgis.maplib.util.UploadOperationJournal.find(
                        db, mPath.getName(), receipt.id), syncResult);

        } catch (JSONException e) {
            if (postStarted) com.nextgis.maplib.util.UploadOperationJournal.state(db, receipt,
                    com.nextgis.maplib.util.UploadOperationJournal.UNCERTAIN, -1, "invalid_server_id");
            HyperLog.v(Constants.TAG, "addFeatureOnServer JSONException: " + e.getMessage());
            log(e, "addFeatureOnServer JSONException");
            syncResult.stats.numParseExceptions++;
            return FeaturePushResult.failed();
        } catch (IOException e) {
            if (postStarted) com.nextgis.maplib.util.UploadOperationJournal.state(db, receipt,
                    com.nextgis.maplib.util.UploadOperationJournal.UNCERTAIN, -1, "response_lost");
            HyperLog.v(Constants.TAG, "addFeatureOnServer IOException: " + e.getMessage());
            log(e, "addFeatureOnServer IOException");
            SyncResultUtil.markConnectFailed(syncResult);
            syncResult.stats.numInserts++;
            return FeaturePushResult.failed();
        } catch (SQLiteConstraintException e) {
            HyperLog.v(Constants.TAG, "addFeatureOnServer SQLiteConstraintException: " + e.getMessage());
            log(e, "addFeatureOnServer SQLiteConstraintException");
            syncResult.stats.numConflictDetectedExceptions++;
            return FeaturePushResult.failed();
        } catch (IllegalStateException e) {
            HyperLog.v(Constants.TAG, "addFeatureOnServer IllegalStateException: " + e.getMessage());
            log(e, "addFeatureOnServer IllegalStateException");
            syncResult.stats.numAuthExceptions++;
            return FeaturePushResult.failed();
        } finally {
            if (flight != null) flight.close();
        }
    }

    protected HttpResponse addFeatureOnServer(String payload, AccountUtil.AccountData accountData) throws IOException {
//        AccountUtil.AccountData accountData = AccountUtil.getAccountData(mContext, mAccountName);

        return NetworkUtil.post(NGWUtil.getFeaturesUrl(accountData.url, mRemoteId) + appendix(),
                payload, accountData.login, accountData.password, false);
    }

    private String mutationSnapshot(String operation,long featureId,long attachmentId,SQLiteDatabase db)
            throws IOException,JSONException {
        if (com.nextgis.maplib.util.FeatureSaveJournal.isUploadHeld(db,mPath.getName(),featureId)
                || FeatureChanges.hasFeatureTempFlag(db,getChangeTableName(),featureId)
                || FeatureChanges.hasFeatureNotSyncFlag(db,getChangeTableName(),featureId))
            throw new SQLiteException("The form still owns this feature");
        if (operation.startsWith("attachment_") && !"attachment_delete".equals(operation)) {
            if (FeatureChanges.hasAttachTempFlag(db,getChangeTableName(),featureId,attachmentId)
                    || FeatureChanges.hasAttachNotSyncFlag(db,getChangeTableName(),featureId,attachmentId))
                throw new SQLiteException("The form still owns this attachment");
            return com.nextgis.maplib.util.UploadAttachmentRemap.snapshot(mPath,featureId,attachmentId,
                    "attachment_create".equals(operation));
        }
        if (!"update".equals(operation)&&!"create".equals(operation)) return "{}";
        Uri uri=ContentUris.withAppendedId(getContentUri(),featureId).buildUpon().fragment(NO_SYNC).build();
        try(Cursor cursor=query(uri,null,null,null,"_id",null)) {
            if(cursor==null)throw new IOException("Cannot read feature for update");
            return cursor.moveToFirst()?cursorToJson(cursor):null;
        }
    }

    private boolean sendQueuedMutation(String operation,long featureId,long attachmentId,long changeId,long boundary,
            AccountUtil.AccountData account,SyncResult result) {
        SQLiteDatabase db=DatabaseContext.getDatabaseForLayer(this,false);
        long serverFeature = uploadLinks(db).server(featureId);
        com.nextgis.maplib.util.UploadOperationJournal.Entry receipt=
                com.nextgis.maplib.util.UploadOperationJournal.queued(db,mPath.getName(),getChangeTableName(),changeId);
        if(receipt!=null&&!uploadTarget(account).equals(receipt.target)) {result.stats.numConflictDetectedExceptions++;return false;}
        if(receipt!=null&&receipt.needsReconciliation()) {
            if("attachment_create".equals(operation)&&com.nextgis.maplib.util.UploadOperationJournal.ACCEPTED.equals(receipt.state))
                return finishCreatedAttachment(receipt,result);
            if(!"attachment_create".equals(operation)) {result.stats.numConflictDetectedExceptions++;return false;}
        }
        if(!mNet.isNetworkAvailable()) {SyncResultUtil.markNetworkUnavailable(result);return false;}
        try {
            receipt=com.nextgis.maplib.util.UploadOperationJournal.begin(db,mPath.getName(),getChangeTableName(),changeId,
                    featureId,attachmentId,operation,uploadTarget(account),()->mutationSnapshot(operation,featureId,attachmentId,db),boundary);
            if (!receipt.wasStarted() && receipt.needsReconciliation() && "attachment_create".equals(operation)) {
                if (receipt.changeId != changeId || receipt.featureId != featureId
                        || receipt.attachId != attachmentId || !operation.equals(receipt.operation)) {
                    result.stats.numConflictDetectedExceptions++;
                    return false;
                }
                receipt = resolveFieldCreate(db, receipt, account, result);
                if (receipt == null) return false;
                if (UploadOperationJournal.ACCEPTED.equals(receipt.state))
                    return finishCreatedAttachment(receipt, result);
            } else if(!receipt.wasStarted()) {
                if(com.nextgis.maplib.util.UploadOperationJournal.LOCAL_MISSING.equals(receipt.state)
                        ||com.nextgis.maplib.util.UploadOperationJournal.READ_FAILED.equals(receipt.state))result.databaseError=true;
                else result.stats.numConflictDetectedExceptions++;
                return false;
            }
            QueuedMutation mutation=new QueuedMutation(receipt);mQueuedMutation.set(mutation);
            mutation.finalRequestStarted=!"attachment_create".equals(operation);
            try(com.nextgis.maplib.util.UploadOperationJournal.Flight ignored=com.nextgis.maplib.util.UploadOperationJournal.sending(db,receipt)) {
                boolean success;
                switch(operation) {
                    case "delete":success=deleteFeatureOnServer(serverFeature,result);break;
                    case "update":success=changeFeatureOnServer(serverFeature,result,account);break;
                    case "attachment_delete":success=deleteAttachOnServer(serverFeature,attachmentId,result);break;
                    case "attachment_update":success=changeAttachOnServer(serverFeature,attachmentId,result);break;
                    case "attachment_create":success=sendAttachOnServer(serverFeature,attachmentId,true,result);break;
                    default:throw new SQLiteException("Unsupported queued mutation");
                }
                if("attachment_create".equals(operation)) {
                    com.nextgis.maplib.util.UploadOperationJournal.Entry current=com.nextgis.maplib.util.UploadOperationJournal.find(db,mPath.getName(),receipt.id);
                    if(com.nextgis.maplib.util.UploadOperationJournal.CONFIRMED.equals(current.state))return success;
                    if(com.nextgis.maplib.util.UploadOperationJournal.PREPARING.equals(current.state)
                            ||com.nextgis.maplib.util.UploadOperationJournal.SENDING.equals(current.state)) {
                        if(mutation.attachmentImplementationEntered&&!mutation.finalRequestStarted)
                            com.nextgis.maplib.util.UploadOperationJournal.state(db,current,com.nextgis.maplib.util.UploadOperationJournal.RETRY_PENDING,-1,
                                    mutation.httpStatus>=0?"http_"+mutation.httpStatus:"upload_preparation_failed");
                        else if(mutation.httpStatus>=0)com.nextgis.maplib.util.UploadOperationJournal.httpFailure(db,current,mutation.httpStatus);
                        else com.nextgis.maplib.util.UploadOperationJournal.transportFailure(db,current,true);
                    }
                    return false;
                }
                if(!success) {
                    if(mutation.httpStatus>=0)com.nextgis.maplib.util.UploadOperationJournal.httpFailure(db,receipt,mutation.httpStatus);
                    else com.nextgis.maplib.util.UploadOperationJournal.transportFailure(db,receipt,mutation.finalRequestStarted);
                    return false;
                }
                com.nextgis.maplib.util.UploadOperationJournal.acknowledge(db,getChangeTableName(),receipt,featureId,
                        operation.startsWith("attachment_")?attachmentId:-1);
                if("update".equals(operation)&&!NgwSyncIo.isCancellationRequested())
                    refreshFeatureFromServerAfterPush(featureId,account,"changeFeature");
                return true;
            } finally {mQueuedMutation.remove();}
        } catch(IOException|JSONException error) {
            result.databaseError=true;return false;
        }
    }

    private boolean finishCreatedAttachment(com.nextgis.maplib.util.UploadOperationJournal.Entry receipt,SyncResult result) {
        SQLiteDatabase db=DatabaseContext.getDatabaseForLayer(this,false);
        try {
            com.nextgis.maplib.util.LayerDatabaseTransaction.run(db,()->{
                if(!FeatureChanges.matchesOperation(db,getChangeTableName(),receipt.changeId,receipt.id)
                        ||com.nextgis.maplib.util.FeatureSaveJournal.isUploadHeld(db,mPath.getName(),receipt.featureId)
                        ||FeatureChanges.hasFeatureTempFlag(db,getChangeTableName(),receipt.featureId)
                        ||FeatureChanges.hasFeatureNotSyncFlag(db,getChangeTableName(),receipt.featureId))
                    throw new SQLiteException("The attachment operation changed or its form still owns it");
                try(Cursor feature=db.rawQuery("SELECT 1 FROM \""+mPath.getName().replace("\"","\"\"")+"\" WHERE _id=?",
                        new String[]{Long.toString(receipt.featureId)})) {
                    if(!feature.moveToFirst())throw new SQLiteException("The attachment's feature is missing");
                }
                try {
                    com.nextgis.maplib.util.UploadAttachmentRemap.finish(db,mPath,getChangeTableName(),getAttachmentsTableName(),receipt);
                }catch(IOException|JSONException error) {throw new SQLiteException("Cannot finish attachment acknowledgement",error);}
                return null;
            });
            com.nextgis.maplib.util.UploadAttachmentRemap.complete(db,mPath,receipt);
            return true;
        }catch(RuntimeException|IOException error) {result.databaseError=true;return false;}
    }

    /** Finalize only known acknowledged, operation-owned transfer files after an interrupted cleanup. */
    public void cleanupAcknowledgedUploads() {
        File[] stages=mPath.listFiles(file->file.getName().matches("\\.upload-attachment-[a-f0-9-]{36}"));
        if(stages==null)return;
        int checked=0;
        for(File stage:stages) {
            if(checked++>=16)break;
            try {
                SQLiteDatabase db=DatabaseContext.getDatabaseForLayer(this,false);
                String id=stage.getName().substring(".upload-attachment-".length());
                com.nextgis.maplib.util.UploadOperationJournal.Entry receipt=com.nextgis.maplib.util.UploadOperationJournal.find(db,mPath.getName(),id);
                if(receipt!=null&&"attachment_create".equals(receipt.operation)
                        &&com.nextgis.maplib.util.UploadOperationJournal.CONFIRMED.equals(receipt.state))
                    com.nextgis.maplib.util.UploadAttachmentRemap.complete(db,mPath,receipt);
            }catch(IOException|RuntimeException error) {Log.w(Constants.TAG,"Acknowledged upload cleanup deferred");}
        }
    }

    private String uploadTarget(AccountUtil.AccountData account) {
        try {
            return com.nextgis.maplib.util.UploadOperationJournal.target(DatabaseContext.getMapForLayer(this).getPath(),
                    mPath.getName(),mAccountName,account.url,account.login,mRemoteId);
        } catch (IOException error) {
            throw new SQLiteException("Cannot bind upload to its workspace");
        }
    }

    private long localIdForAcknowledgement(SQLiteDatabase db, UploadOperationJournal.Entry receipt) {
        long server = receipt.remoteId;
        if (server == receipt.featureId) return server;
        return LayerDatabaseTransaction.run(db, () -> {
            long reserved = LegacyUploadLinks.reserved(db,receipt);
            if (reserved >= 0) return reserved;
            LegacyUploadLinks links = uploadLinks(db);
            if (!occupiedFeatureId(db,server) && !links.displaced(server)) return server;
            if (com.nextgis.maplib.util.UploadIdRemap.movedBy(mPath,receipt.featureId,server,receipt.id))
                return server;
            // A temporary creation can keep its own local slot. For an earlier update, free
            // the original ID for the office version on the following pull.
            long local = receipt.featureId;
            if (!"create".equals(receipt.operation) || local < Constants.MIN_LOCAL_FEATURE_ID
                    || links.displaced(local) || links.server(local)!=local) {
                try (Cursor max=db.query(mPath.getName(),new String[]{"MAX("+FIELD_ID+")"},
                        null,null,null,null,null)) {
                    if (!max.moveToFirst()) throw new SQLiteException("Cannot reserve a local feature identifier");
                    local = Math.max(Constants.MIN_LOCAL_FEATURE_ID, Math.addExact(max.getLong(0),1L));
                }
                while (local == server || occupiedFeatureId(db,local)
                        || links.displaced(local) || links.server(local) != local) local = Math.addExact(local,1L);
            }
            // An unrelated local row can occupy a returned FID even on a modern creation.
            // Keep that occupant and map this receipt through the same durable link as upgrades.
            if (!LegacyUploadStore.contains(db,receipt.layer,receipt.id))
                LegacyUploadStore.follow(db,receipt.layer,getChangeTableName(),receipt.changeId,receipt.target);
            LegacyUploadLinks.reserve(db,receipt,local);
            return local;
        });
    }

    private FeaturePushResult finishCreatedFeature(com.nextgis.maplib.util.UploadOperationJournal.Entry receipt,
            SyncResult result) {
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        if(receipt==null) {result.databaseError=true;return FeaturePushResult.failed();}
        final long local;
        try { local=localIdForAcknowledgement(db,receipt); }
        catch(RuntimeException unavailable) {result.databaseError=true;return FeaturePushResult.failed();}
        final boolean[] filesAttempted={false};
        try {
            com.nextgis.maplib.util.LayerDatabaseTransaction.run(db, () -> {
                if(!FeatureChanges.matchesOperation(db,getChangeTableName(),receipt.changeId,receipt.id))
                    throw new SQLiteException("The original queued operation is no longer present");
                if (com.nextgis.maplib.util.FeatureSaveJournal.isUploadHeld(db, mPath.getName(), receipt.featureId)
                        || FeatureChanges.hasFeatureTempFlag(db, getChangeTableName(), receipt.featureId)
                        || FeatureChanges.hasFeatureNotSyncFlag(db, getChangeTableName(), receipt.featureId))
                    throw new SQLiteException("The form still owns this feature");
                com.nextgis.maplib.util.UploadIdRemap.rows(db, mPath.getName(), getChangeTableName(),
                        getAttachmentsTableName(), receipt.featureId, local);
                LegacyUploadStore.remap(db,receipt,local);
                if (local!=receipt.remoteId) LegacyUploadLinks.activate(db,receipt,local);
                try {
                    filesAttempted[0]=true;
                    com.nextgis.maplib.util.UploadIdRemap.files(mPath, receipt.featureId, local, receipt.id);
                } catch (IOException error) { throw new SQLiteException("Cannot remap attachments", error); }
                if (db.delete(getChangeTableName(), Constants.FIELD_ID + "=? AND " + Constants.FIELD_FEATURE_ID + "=? AND "+FeatureChanges.OPERATION_UUID+"=?",
                        new String[]{Long.toString(receipt.changeId), Long.toString(local),receipt.id}) != 1)
                    throw new SQLiteException("Creation outbox record changed during acknowledgement");
                if (!LegacyUploadStore.contains(db,receipt.layer,receipt.id))
                    FeatureChanges.acknowledgeChangedOperations(db,getChangeTableName(),receipt.remoteId,receipt.acknowledgedChanges);
                com.nextgis.maplib.util.UploadOperationJournal.state(db, receipt,
                        com.nextgis.maplib.util.UploadOperationJournal.CONFIRMED, receipt.remoteId, "server_confirmed");
                com.nextgis.maplib.util.LayerDatabaseTransaction.afterCommit(db, () -> {
                    Intent notify = new Intent(Constants.NOTIFY_UPDATE);
                    notify.putExtra(Constants.FIELD_OLD_ID, receipt.featureId);
                    notify.putExtra(Constants.FIELD_ID, local);
                    notify.putExtra(Constants.ATTRIBUTES_ONLY, true);
                    notify.putExtra(Constants.NOTIFY_LAYER_NAME, mPath.getName());
                    notify.setPackage(getContext().getPackageName());
                    sendWorkspaceNotification(notify);
                    VectorLayerRenderCache.invalidateOnDataChange(this);
                });
                return null;
            });
            com.nextgis.maplib.util.UploadIdRemap.completeFiles(mPath, local, receipt.id);
            return FeaturePushResult.success(receipt.remoteId, local);
        } catch (RuntimeException error) {
            if(filesAttempted[0])com.nextgis.maplib.util.UploadIdRemap.rollbackFiles(mPath, receipt.featureId, local, receipt.id);
            result.databaseError = true;
            return FeaturePushResult.failed();
        }
    }

    private String queuedOperation(int flags,int attachmentFlags) {
        boolean attachment=(flags&CHANGE_OPERATION_ATTACH)!=0;int value=attachment?attachmentFlags:flags;
        String operation=(value&Constants.CHANGE_OPERATION_DELETE)!=0?"delete":(value&Constants.CHANGE_OPERATION_NEW)!=0?"create"
                :(value&Constants.CHANGE_OPERATION_CHANGED)!=0?"update":"unknown";
        return attachment?"attachment_"+operation:operation;
    }

    private boolean reviewable(SQLiteDatabase db,long change,String identity,long feature,long attachment,String operation) {
        if(com.nextgis.maplib.util.FeatureSaveJournal.isUploadHeld(db,mPath.getName(),feature)
                ||FeatureChanges.hasFeatureTempFlag(db,getChangeTableName(),feature)
                ||FeatureChanges.hasFeatureNotSyncFlag(db,getChangeTableName(),feature)
                ||attachment>=0&&(FeatureChanges.hasAttachTempFlag(db,getChangeTableName(),feature,attachment)
                ||FeatureChanges.hasAttachNotSyncFlag(db,getChangeTableName(),feature,attachment)))return false;
        try(Cursor c=db.query(getChangeTableName(),null,FIELD_ID+"=?",new String[]{Long.toString(change)},null,null,null)) {
            if(!c.moveToFirst())return false;
            String current=FeatureChanges.operationId(db,getChangeTableName(),change);
            return java.util.Objects.equals(identity,current)&&c.getLong(c.getColumnIndexOrThrow(FIELD_FEATURE_ID))==feature
                    &&c.getLong(c.getColumnIndexOrThrow(FIELD_ATTACH_ID))==attachment
                    &&operation.equals(queuedOperation(c.getInt(c.getColumnIndexOrThrow(FIELD_OPERATION)),
                    c.getInt(c.getColumnIndexOrThrow(FIELD_ATTACH_OPERATION))))
                    &&!com.nextgis.maplib.util.UploadOperationJournal.isInFlight(db,mPath.getName(),identity);
        }
    }

    private boolean reviewTarget(com.nextgis.maplib.util.UploadOperationJournal.Entry receipt,AccountUtil.AccountData account) {
        File workspace=DatabaseContext.getMapForLayer(this).getPath();
        try {
            if(com.nextgis.maplib.util.ProjectRecoveryGuard.isHeld(workspace)) {
                String original=com.nextgis.maplib.util.ProjectRecoveryGuard.originalTarget(workspace,mPath,mAccountName,
                        account.url,account.login,mRemoteId,mNGWLayerType);
                return receipt.target.equals(original)||receipt.target.equals(uploadTarget(account));
            }
            return receipt.target.equals(uploadTarget(account));
        }catch(IOException error) {return false;}
    }

    /** Resolves an exact current queue identity; viewing the list alone never reserves anything. */
    public String prepareChangeReview(long changeId,String expectedIdentity,long featureId,long attachmentId,String operation) {
        SQLiteDatabase db=DatabaseContext.getDatabaseForLayer(this,false);
        AccountUtil.AccountData account=AccountUtil.getAccountData(mContext,mAccountName);
        return com.nextgis.maplib.util.LayerDatabaseTransaction.run(db,()->{
            try {com.nextgis.maplib.util.ProjectRecoveryGuard.releaseCompletedFormHolds(
                    DatabaseContext.getMapForLayer(this).getPath(),db,mPath.getName(),featureId);}
            catch(IOException error) {throw new SQLiteException("Cannot review recovered form",error);}
            if(isRemoteReadOnly()||!reviewable(db,changeId,expectedIdentity,featureId,attachmentId,operation))
                throw new SQLiteException("Queued operation changed or is still owned by a form");
            // A recovered project must still name the archived server, login and resource.
            if(com.nextgis.maplib.util.ProjectRecoveryGuard.isHeld(DatabaseContext.getMapForLayer(this).getPath())) {
                try {com.nextgis.maplib.util.ProjectRecoveryGuard.originalTarget(DatabaseContext.getMapForLayer(this).getPath(),
                        mPath,mAccountName,account.url,account.login,mRemoteId,mNGWLayerType);}
                catch(IOException error) {throw new SQLiteException("Recovered target changed",error);}
            }
            com.nextgis.maplib.util.UploadOperationJournal.Entry prior=expectedIdentity==null?null:
                    com.nextgis.maplib.util.UploadOperationJournal.find(db,mPath.getName(),expectedIdentity);
            if(prior!=null&&!reviewTarget(prior,account))throw new SQLiteException("Review destination changed");
            com.nextgis.maplib.util.UploadOperationJournal.Entry receipt=com.nextgis.maplib.util.UploadOperationJournal.prepareReview(
                    db,mPath.getName(),getChangeTableName(),changeId,featureId,attachmentId,operation,prior==null?uploadTarget(account):prior.target,
                    ()->mutationSnapshot(operation,featureId,attachmentId,db),FeatureChanges.getLastChangeRecordId(db,getChangeTableName()));
            if(!reviewTarget(receipt,account)||com.nextgis.maplib.util.UploadOperationJournal.CONFIRMED.equals(receipt.state)
                    ||receipt.payload.isEmpty())throw new SQLiteException("Cannot resolve queued operation");
            return receipt.id;
        });
    }

    public static final class CreationReviewCandidates {
        public final java.util.List<Long> serverIds;
        public final boolean truncated;
        public final boolean creationConfirmed;
        public final long knownServerId;
        public final boolean lookupUnavailable;
        private CreationReviewCandidates(java.util.List<Long> ids, boolean truncated, boolean confirmed, long knownId) {
            this(ids, truncated, confirmed, knownId, false);
        }
        private CreationReviewCandidates(java.util.List<Long> ids, boolean truncated, boolean confirmed, long knownId, boolean unavailable) {
            this.serverIds = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(ids));
            this.truncated = truncated;
            this.creationConfirmed = confirmed;
            this.knownServerId = knownId;
            this.lookupUnavailable = unavailable;
        }
    }

    /** Candidates assist an explicit identity decision; neither a match nor absence authorizes a POST. */
    public CreationReviewCandidates findCreationCandidates(String operationId) throws Exception {
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        com.nextgis.maplib.util.UploadOperationJournal.Entry receipt =
                com.nextgis.maplib.util.UploadOperationJournal.find(db, mPath.getName(), operationId);
        AccountUtil.AccountData account = AccountUtil.getAccountData(mContext, mAccountName);
        if (receipt == null || !"create".equals(receipt.operation) || receipt.payload.isEmpty()
                || !reviewTarget(receipt, account) || !reviewable(db, receipt.changeId, receipt.id,
                receipt.featureId, receipt.attachId, receipt.operation))
            throw new SQLiteException("The queued creation is no longer available for review");
        com.nextgis.maplib.util.UploadTransactionJournal.Entry transaction =
                com.nextgis.maplib.util.UploadTransactionJournal.find(db, mPath.getName(), operationId);
        if (transaction != null && (!transaction.target.equals(receipt.target)
                || !transaction.sourceSha.equals(com.nextgis.maplib.util.UploadTransactionJournal.sha256(receipt.payload))))
            throw new SQLiteException("The transaction identity changed");
        long knownId = receipt.remoteId >= 0 ? receipt.remoteId
                : transaction != null && com.nextgis.maplib.util.UploadTransactionJournal.COMMITTED.equals(transaction.phase)
                ? transaction.remoteId : -1;
        boolean confirmed = com.nextgis.maplib.util.UploadOperationJournal.ACCEPTED.equals(receipt.state)
                || transaction != null && com.nextgis.maplib.util.UploadTransactionJournal.hasCommittedProof(transaction);
        if (confirmed && knownId >= 0)
            return new CreationReviewCandidates(java.util.Collections.singletonList(knownId), false, true, knownId);
        try {
            refreshLisaHistoryFromServer(account);
            JSONObject submitted = new JSONObject(receipt.payload);
            boolean managedHistory = hasVerifiedLisaHistorySource();
            if (managedHistory) submitted = LisaHistoryFields.forComparison(submitted);
            int sourceSrs = com.nextgis.maplib.util.UploadTransactionJournal.find(db, mPath.getName(), operationId) != null
                    ? GeoConstants.CRS_WEB_MERCATOR : mCRS;
            if (sourceSrs != GeoConstants.CRS_WEB_MERCATOR && sourceSrs != GeoConstants.CRS_WGS84)
                throw new IOException("The saved request CRS cannot be verified for candidate lookup");
            JSONArray records;
            try { records = readCreationCandidatesForReview(submitted, account, sourceSrs); }
            catch (IOException | JSONException unavailable) {
                if (confirmed) return new CreationReviewCandidates(java.util.Collections.emptyList(), false, true, knownId, true);
                throw unavailable;
            }
            java.util.List<Long> matches = new java.util.ArrayList<>();
            java.util.Set<Long> seen = new java.util.HashSet<>();
            int limit = Math.min(records.length(), 51);
            for (int i = 0; i < limit; i++) {
                JSONObject remote = records.getJSONObject(i);
                long id = com.nextgis.maplib.util.UploadOperationJournal.serverId(remote);
                if (!seen.add(id)) throw new IOException("Duplicate server identifiers in review response");
                JSONObject comparable = managedHistory ? LisaHistoryFields.forComparison(remote) : remote;
                if (sameSubmittedData(submitted, comparable) && matches.size() < 50) matches.add(id);
            }
            if (!reviewTarget(receipt, AccountUtil.getAccountData(mContext, mAccountName))
                    || !reviewable(db, receipt.changeId, receipt.id, receipt.featureId, receipt.attachId, receipt.operation))
                throw new SQLiteException("The queued creation changed during review");
            return new CreationReviewCandidates(matches, records.length() >= 51, confirmed, knownId);
        } finally {
            mVerifiedLisaHistory = null;
        }
    }

    protected JSONArray readCreationCandidatesForReview(JSONObject submitted, AccountUtil.AccountData account, int sourceSrs)
            throws IOException, JSONException {
        String geometry = submitted.getString("geom");
        String url = Uri.parse(NGWUtil.getFeaturesUrl(account.url, mRemoteId)).buildUpon()
                .appendQueryParameter("srs", Integer.toString(sourceSrs))
                .appendQueryParameter("intersects_srs", Integer.toString(sourceSrs))
                .appendQueryParameter("intersects", geometry)
                .appendQueryParameter("geom_format", "wkt")
                .appendQueryParameter("dt_format", "iso")
                .appendQueryParameter("limit", "51").build().toString();
        java.net.HttpURLConnection connection = NetworkUtil.getHttpConnection("GET", url, account.login, account.password);
        if (connection == null) throw new IOException("Cannot connect for creation review");
        connection.setInstanceFollowRedirects(false);
        NgwSyncIo.registerReadConnection(connection);
        try {
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("Cannot read review candidates (HTTP " + status + ")");
            java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
            byte[] bytes = new byte[16384];
            try (java.io.InputStream input = connection.getInputStream()) {
                int count;
                while ((count = input.read(bytes)) != -1) {
                    NgwSyncIo.checkInterrupted();
                    if (body.size() + (long) count > 2L * 1024 * 1024)
                        throw new IOException("Review response exceeds the bounded candidate budget");
                    body.write(bytes, 0, count);
                }
            }
            return new JSONArray(body.toString("UTF-8"));
        } finally {
            NgwSyncIo.unregisterReadConnection(connection);
            connection.disconnect();
        }
    }

    /** Explicit reconciliation never sends a POST, PUT or DELETE. */
    public boolean reconcileUpload(String operationId,long serverId) throws Exception {
        if (serverId < 0) return false;
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        com.nextgis.maplib.util.UploadOperationJournal.Entry receipt =
                com.nextgis.maplib.util.UploadOperationJournal.find(db, mPath.getName(), operationId);
        AccountUtil.AccountData account = AccountUtil.getAccountData(mContext, mAccountName);
        if(receipt==null||!reviewTarget(receipt,account)||!reviewable(db,receipt.changeId,receipt.id,
                receipt.featureId,receipt.attachId,receipt.operation)||receipt.payload.isEmpty()
                ||com.nextgis.maplib.util.UploadOperationJournal.CONFIRMED.equals(receipt.state))return false;
        boolean held=com.nextgis.maplib.util.ProjectRecoveryGuard.isHeld(DatabaseContext.getMapForLayer(this).getPath());
        boolean accepted=com.nextgis.maplib.util.UploadOperationJournal.ACCEPTED.equals(receipt.state);
        if(accepted&&receipt.remoteId!=serverId)return false;
        com.nextgis.maplib.util.UploadTransactionJournal.Entry transaction =
                com.nextgis.maplib.util.UploadTransactionJournal.find(db, mPath.getName(), operationId);
        if (transaction != null && com.nextgis.maplib.util.UploadTransactionJournal.COMMITTED.equals(transaction.phase)) {
            if (transaction.remoteId != serverId || !transaction.target.equals(receipt.target)
                    || !transaction.sourceSha.equals(com.nextgis.maplib.util.UploadTransactionJournal.sha256(receipt.payload))) return false;
            accepted = true;
        }
        if(!accepted||held) {
            switch(receipt.operation) {
                case "create":case "update":
                    if("update".equals(receipt.operation)&&serverId!=receipt.featureId)return false;
                    refreshLisaHistoryFromServer(account);
                    Feature remote=getFeatureFromServer(serverId,account);
                    if(remote==null||remote.getId()!=serverId)return false;
                    ContentValues values=remote.getContentValues(false);String[] columns=values.keySet().toArray(new String[0]);
                    try(android.database.MatrixCursor cursor=new android.database.MatrixCursor(columns)) {
                        Object[] row=new Object[columns.length];for(int i=0;i<columns.length;i++)row[i]=values.get(columns[i]);
                        cursor.addRow(row);cursor.moveToFirst();
                        JSONObject submitted = new JSONObject(receipt.payload);
                        JSONObject actual = new JSONObject(transaction == null ? cursorToJson(cursor) : cursorToTransactionJson(cursor));
                        if (hasVerifiedLisaHistorySource()) {
                            // Compare copies: legacy frozen receipts retain their original bytes.
                            submitted = LisaHistoryFields.forComparison(submitted);
                            actual = LisaHistoryFields.forComparison(actual);
                        }
                        if (!sameSubmittedData(submitted, actual)) return false;
                    }
                    break;
                case "attachment_create":case "attachment_update":case "attachment_delete":
                    if(!"attachment_create".equals(receipt.operation)&&serverId!=receipt.attachId)return false;
                    HttpResponse feature=readFeatureForReview(receipt.featureId,account);
                    if(!feature.isOk())return false;
                    JSONObject data=new JSONObject(feature.getResponseBody());
                    if(com.nextgis.maplib.util.UploadOperationJournal.serverId(data)!=receipt.featureId)return false;
                    JSONObject extensions=data.getJSONObject("extensions");
                    if(!extensions.has("attachment"))return false;
                    JSONArray attachments=extensions.isNull("attachment")?new JSONArray():extensions.getJSONArray("attachment");
                    JSONObject found=null;
                    for(int i=0;i<attachments.length();i++) {
                        JSONObject candidate=attachments.getJSONObject(i);
                        if(com.nextgis.maplib.util.UploadOperationJournal.serverId(candidate)==serverId) {
                            if(found!=null)return false;found=candidate;
                        }
                    }
                    if("attachment_delete".equals(receipt.operation)) {if(found!=null)return false;break;}
                    if(found==null)return false;
                    AttachItem submitted=com.nextgis.maplib.util.UploadAttachmentRemap.submitted(receipt);
                    if(!submitted.getDisplayName().equals(found.getString("name"))
                            ||!java.util.Objects.equals(submitted.getDescription()==null?"":submitted.getDescription(),
                            found.isNull("description")?"":found.getString("description")))return false;
                    if("attachment_create".equals(receipt.operation)) {
                        if(!attachmentBytesMatch(receipt,serverId,account))return false;
                        com.nextgis.maplib.util.UploadAttachmentRemap.payloadFile(mPath,receipt);
                    }
                    break;
                case "delete":
                    if(serverId!=receipt.featureId)return false;
                    // A missing resource or hidden account is not proof that this feature was deleted.
                    if(!NetworkUtil.get(NGWUtil.getResourceUrl(account.url,mRemoteId),account.login,account.password,false).isOk()
                            ||readFeatureForReview(serverId,account).getResponseCode()!=404)return false;
                    break;
                default:return false;
            }
        }
        final com.nextgis.maplib.util.UploadOperationJournal.Entry checked=receipt;
        receipt=com.nextgis.maplib.util.LayerDatabaseTransaction.run(db,()->{
            if(!reviewable(db,checked.changeId,checked.id,checked.featureId,checked.attachId,checked.operation)
                    ||!reviewTarget(checked,AccountUtil.getAccountData(mContext,mAccountName)))throw new SQLiteException("Review changed");
            com.nextgis.maplib.util.UploadOperationJournal.Entry current=com.nextgis.maplib.util.UploadOperationJournal.rebindReviewed(db,checked,uploadTarget(account));
            if (LegacyUploadStore.contains(db,current.layer,current.id)
                    && ("create".equals(current.operation) || "update".equals(current.operation)))
                preserveLaterVersion(db,current);
            if(com.nextgis.maplib.util.UploadOperationJournal.nonIdempotent(current.operation))
                com.nextgis.maplib.util.UploadOperationJournal.state(db,current,com.nextgis.maplib.util.UploadOperationJournal.ACCEPTED,serverId,"server_read_confirmed");
            else com.nextgis.maplib.util.UploadOperationJournal.acknowledge(db,getChangeTableName(),current,current.featureId,current.attachId);
            return com.nextgis.maplib.util.UploadOperationJournal.find(db,mPath.getName(),current.id);
        });
        if("create".equals(receipt.operation))return finishCreatedFeature(receipt,new SyncResult()).success;
        if("attachment_create".equals(receipt.operation))return finishCreatedAttachment(receipt,new SyncResult());
        return true;
    }

    protected HttpResponse readFeatureForReview(long feature,AccountUtil.AccountData account) throws IOException {
        return NetworkUtil.get(NGWUtil.getFeatureUrl(account.url,mRemoteId,feature),account.login,account.password,false);
    }
    protected boolean attachmentBytesMatch(com.nextgis.maplib.util.UploadOperationJournal.Entry receipt,long serverId,
            AccountUtil.AccountData account) throws Exception {
        return attachmentBytesMatch(new JSONObject(receipt.payload),
                uploadLinks(DatabaseContext.getDatabaseForLayer(this,true)).server(receipt.featureId),serverId,account);
    }

    private boolean attachmentBytesMatch(JSONObject payload, long parent, long serverId,
            AccountUtil.AccountData account) throws Exception {
        long expected=payload.getLong("bytes");
        java.net.HttpURLConnection connection=NetworkUtil.getHttpConnection("GET",NGWUtil.getFeatureAttachmentUrl(account.url,
                mRemoteId,parent)
                +serverId+"/download",account.login,account.password);
        if(connection==null)throw new IOException("Attachment download unavailable");
        connection.setInstanceFollowRedirects(false);NgwSyncIo.registerReadConnection(connection);
        try {
            if(connection.getResponseCode()!=200 || connection.getHeaderField("Content-Range") != null)
                throw new IOException("Incomplete attachment download");
            java.security.MessageDigest digest=com.nextgis.maplib.util.UnderlayFiles.digest();long size=0;byte[] bytes=new byte[65536];
            try(java.io.InputStream input=connection.getInputStream()) {
                int count;while((count=input.read(bytes))!=-1) {
                    if(Thread.currentThread().isInterrupted()||NgwSyncIo.isCancellationRequested())throw new java.io.InterruptedIOException("Review cancelled");
                    size=Math.addExact(size,count);if(size>expected)return false;digest.update(bytes,0,count);
                }
            }
            if (connection.getContentLength() >= 0 && size != connection.getContentLength())
            throw new IOException("Truncated attachment download");
        return size==expected&&payload.getString("sha256").equals(com.nextgis.maplib.util.UnderlayFiles.hex(digest.digest()));
        } finally {NgwSyncIo.unregisterReadConnection(connection);connection.disconnect();}
    }

    public boolean reconcileCreatedFeature(String operationId,long serverId) throws Exception {
        com.nextgis.maplib.util.UploadOperationJournal.Entry receipt=com.nextgis.maplib.util.UploadOperationJournal.metadata(
                DatabaseContext.getDatabaseForLayer(this,false),mPath.getName(),operationId);
        if(receipt==null||!"create".equals(receipt.operation))return false;
        return reconcileUpload(operationId,serverId);
    }

    /**
     * Explicit operator identity decision after comparing the original server object.
     * This method performs GET only. Current local data is preserved as a separate update.
     */
    public boolean linkReviewedCreation(String operationId, long serverId) throws Exception {
        if (serverId < 0 || isRemoteReadOnly()) return false;
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        if (db.inTransaction()) throw new SQLiteException("Review HTTP requires a durable transaction boundary");
        com.nextgis.maplib.util.UploadOperationJournal.Entry receipt =
                com.nextgis.maplib.util.UploadOperationJournal.find(db, mPath.getName(), operationId);
        AccountUtil.AccountData account = AccountUtil.getAccountData(mContext, mAccountName);
        if (receipt == null || !"create".equals(receipt.operation) || receipt.payload.isEmpty()
                || com.nextgis.maplib.util.UploadOperationJournal.CONFIRMED.equals(receipt.state)
                || !reviewTarget(receipt, account) || !reviewable(db, receipt.changeId, receipt.id,
                receipt.featureId, receipt.attachId, receipt.operation)) return false;
        if (receipt.remoteId >= 0 && receipt.remoteId != serverId) return false;
        com.nextgis.maplib.util.UploadTransactionJournal.Entry transaction =
                com.nextgis.maplib.util.UploadTransactionJournal.find(db, mPath.getName(), receipt.id);
        if (transaction != null && (!transaction.target.equals(receipt.target)
                || !transaction.sourceSha.equals(com.nextgis.maplib.util.UploadTransactionJournal.sha256(receipt.payload))
                || transaction.remoteId >= 0 && transaction.remoteId != serverId)) return false;
        if (transaction != null && com.nextgis.maplib.util.UploadTransactionJournal.COMMITTED.equals(transaction.phase)
                && transaction.remoteId < 0) return false;

        Feature remote = getFeatureFromServer(serverId, account);
        if (remote == null || remote.getId() != serverId || remote.getGeometry() == null
                || remote.getGeometry().getType() != getGeometryType()) return false;
        final com.nextgis.maplib.util.UploadOperationJournal.Entry reviewed = receipt;
        receipt = com.nextgis.maplib.util.LayerDatabaseTransaction.run(db, () -> {
            AccountUtil.AccountData currentAccount = AccountUtil.getAccountData(mContext, mAccountName);
            if (isRemoteReadOnly() || !java.util.Objects.equals(account.url, currentAccount.url)
                    || !java.util.Objects.equals(account.login, currentAccount.login)
                    || !reviewTarget(reviewed, currentAccount) || !reviewable(db, reviewed.changeId,
                    reviewed.id, reviewed.featureId, reviewed.attachId, reviewed.operation)) return null;
            com.nextgis.maplib.util.UploadOperationJournal.Entry current =
                    com.nextgis.maplib.util.UploadOperationJournal.find(db, mPath.getName(), reviewed.id);
            if (current == null || !current.target.equals(reviewed.target) || !current.payload.equals(reviewed.payload)
                    || !current.state.equals(reviewed.state) || current.boundary != reviewed.boundary
                    || current.featureId != reviewed.featureId || current.attachId != reviewed.attachId
                    || !current.operation.equals(reviewed.operation)
                    || !current.acknowledgedChanges.equals(reviewed.acknowledgedChanges)
                    || current.remoteId >= 0 && current.remoteId != serverId
                    || com.nextgis.maplib.util.UploadOperationJournal.CONFIRMED.equals(current.state)) return null;
            com.nextgis.maplib.util.UploadTransactionJournal.Entry currentTransaction =
                    com.nextgis.maplib.util.UploadTransactionJournal.find(db, mPath.getName(), current.id);
            if (currentTransaction != null && (!currentTransaction.target.equals(current.target)
                    || !currentTransaction.sourceSha.equals(com.nextgis.maplib.util.UploadTransactionJournal.sha256(current.payload))
                    || currentTransaction.remoteId >= 0 && currentTransaction.remoteId != serverId
                    || com.nextgis.maplib.util.UploadTransactionJournal.COMMITTED.equals(currentTransaction.phase)
                    && currentTransaction.remoteId < 0)) return null;

            // Neither a local destination row nor its pending records/files may be merged implicitly.
            if (current.featureId != serverId && occupiedFeatureId(db, serverId)) return null;
            try (Cursor local = db.query(mPath.getName(), new String[]{Constants.FIELD_GEOM},
                    Constants.FIELD_ID + "=?", new String[]{Long.toString(current.featureId)}, null, null, null)) {
                if (!local.moveToFirst() || local.isNull(0)) return null;
                GeoGeometry localGeometry;
                try { localGeometry = GeoGeometryFactory.fromBlob(local.getBlob(0)); }
                catch (IOException error) { throw new SQLiteException("Cannot read the local geometry", error); }
                if (localGeometry == null || localGeometry.getType() != remote.getGeometry().getType()
                        || localGeometry.getType() != getGeometryType()) return null;
            }
            boolean alreadyAccepted = com.nextgis.maplib.util.UploadOperationJournal.ACCEPTED.equals(current.state);
            if (alreadyAccepted && current.remoteId != serverId) return null;
            if (!alreadyAccepted) {
                // A fresh identity cannot belong to the creation receipt's frozen ACK tokens.
                long updateId = FeatureChanges.add(db, getChangeTableName(), current.featureId,
                        Constants.CHANGE_OPERATION_CHANGED);
                String updateIdentity = FeatureChanges.operationId(db, getChangeTableName(), updateId);
                if (updateId < 0 || updateIdentity == null || updateIdentity.equals(current.id)
                        || current.acknowledgedChanges.contains(updateIdentity))
                    throw new SQLiteException("Cannot preserve the local data as a separate update");
            }
            com.nextgis.maplib.util.UploadOperationJournal.Entry bound =
                    com.nextgis.maplib.util.UploadOperationJournal.rebindReviewed(db, current, uploadTarget(currentAccount));
            if (!alreadyAccepted)
                com.nextgis.maplib.util.UploadOperationJournal.state(db, bound,
                        com.nextgis.maplib.util.UploadOperationJournal.ACCEPTED, serverId, "operator_linked_existing_creation");
            return com.nextgis.maplib.util.UploadOperationJournal.find(db, mPath.getName(), current.id);
        });
        // ACCEPTED + the separate CHANGED row are durable before the recoverable ID/files remap.
        // A process death here resumes the ordinary ACK; it cannot create another update or POST.
        return receipt != null && finishCreatedFeature(receipt, new SyncResult()).success;
    }

    static boolean sameSubmittedData(JSONObject submitted, JSONObject actual) throws Exception {
        return com.nextgis.maplib.util.NgwFeatureData.sameSubmittedData(submitted, actual);
    }

    /** The caller must obtain explicit confirmation after checking the server for a duplicate. */
    public boolean authorizeUploadRetry(String operationId) {
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        com.nextgis.maplib.util.UploadOperationJournal.Entry receipt =
                com.nextgis.maplib.util.UploadOperationJournal.find(db, mPath.getName(), operationId);
        AccountUtil.AccountData account=AccountUtil.getAccountData(mContext,mAccountName);
        if(receipt==null||receipt.payload.isEmpty()||com.nextgis.maplib.util.UploadOperationJournal.ACCEPTED.equals(receipt.state)
                ||com.nextgis.maplib.util.UploadOperationJournal.CONFIRMED.equals(receipt.state))return false;
        return com.nextgis.maplib.util.LayerDatabaseTransaction.run(db,()->{
            if(!reviewTarget(receipt,account)||!reviewable(db,receipt.changeId,receipt.id,receipt.featureId,receipt.attachId,receipt.operation))return false;
            com.nextgis.maplib.util.UploadTransactionJournal.Entry transaction =
                    com.nextgis.maplib.util.UploadTransactionJournal.find(db, mPath.getName(), receipt.id);
            if (transaction != null)
                com.nextgis.maplib.util.UploadTransactionJournal.resetAfterExplicitReview(db, transaction, receipt);
            com.nextgis.maplib.util.UploadOperationJournal.Entry current=com.nextgis.maplib.util.UploadOperationJournal.rebindReviewed(db,receipt,uploadTarget(account));
            com.nextgis.maplib.util.UploadOperationJournal.state(db,current,
                    com.nextgis.maplib.util.UploadOperationJournal.RETRY_ALLOWED,-1,"explicit_retry_authorized");return true;
        });
    }
    public boolean authorizeCreationRetry(String operationId) {
        com.nextgis.maplib.util.UploadOperationJournal.Entry receipt=com.nextgis.maplib.util.UploadOperationJournal.metadata(
                DatabaseContext.getDatabaseForLayer(this,false),mPath.getName(),operationId);
        if(receipt==null||!"create".equals(receipt.operation))return false;
        return authorizeUploadRetry(operationId);
    }

    /** Bind restored operations to the same resource in the new SQLite workspace.
     * Called only after checking device-local provenance and exclusive ownership. */
    public void prepareArchivedDelivery() {
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        if (!db.inTransaction()) throw new SQLiteException("Missing archive transaction");
        AccountUtil.AccountData account = AccountUtil.getAccountData(mContext, mAccountName);
        try {
            String previous = com.nextgis.maplib.util.ProjectRecoveryGuard.originalTarget(
                    DatabaseContext.getMapForLayer(this).getPath(), mPath, mAccountName,
                    account.url, account.login, mRemoteId, mNGWLayerType);
            LegacyUploadStore.adoptArchive(db, mPath.getName(), previous, uploadTarget(account));
        } catch (IOException ex) {
            throw new SQLiteException("Archive resource changed");
        }
    }

    /**
     * Read-only on the server. An archive never becomes the second sender of a pending
     * operation. The ID must come from its saved ACK or the registered source journal.
     * Do not keep an SQLite cursor or a transaction open across a network request.
     */
    public void recoverArchivedAcknowledgements(SQLiteDatabase original) throws IOException {
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        File workspace = DatabaseContext.getMapForLayer(this).getPath();
        if (!com.nextgis.maplib.util.ProjectRecoveryGuard.isHeld(workspace)
                || com.nextgis.maplib.util.ProjectRecoveryGuard.isDeliveryBlocked(workspace)) return;
        AccountUtil.AccountData account = AccountUtil.getAccountData(mContext, mAccountName);
        String origin = com.nextgis.maplib.util.ProjectRecoveryGuard.originalTarget(workspace, mPath,
                mAccountName, account.url, account.login, mRemoteId, mNGWLayerType);
        String layer = mPath.getName(), changes = getChangeTableName();
        String siblingTarget = original == null ? null : UploadOperationJournal.target(
                new File(original.getPath()).getParentFile(), layer, mAccountName, account.url,
                account.login, mRemoteId);
        SyncWorkspaceSession.plan(this, db, changes);
        if (!FeatureChanges.hasOperationIdentity(db, changes)) return;
        long last = FeatureChanges.getLastChangeRecordId(db, changes);
        long change = -1;
        while (change < last) {
            if (Thread.currentThread().isInterrupted() || NgwSyncIo.isCancellationRequested())
                throw new java.io.InterruptedIOException("Archive verification interrupted");
            String id;
            try (Cursor row = db.query(changes, new String[]{FIELD_ID, FeatureChanges.OPERATION_UUID},
                    FIELD_ID + ">? AND " + FIELD_ID + "<=?", new String[]{Long.toString(change), Long.toString(last)},
                    null, null, FIELD_ID, "1")) {
                if (!row.moveToFirst()) break;
                change = row.getLong(0);
                id = row.getString(1);
            }
            if (TextUtils.isEmpty(id)) continue;
            try {
                UploadOperationJournal.Entry saved = UploadOperationJournal.find(db, layer, id);
                UploadOperationJournal.Entry source = original == null ? null : UploadOperationJournal.find(original, layer, id);
                UploadOperationJournal.Entry proof = source == null ? saved : source;
                if (proof == null || proof.remoteId < 0 || proof.changeId != change || proof.payload.isEmpty()
                        || !(UploadOperationJournal.CONFIRMED.equals(proof.state)
                            || UploadOperationJournal.ACCEPTED.equals(proof.state))
                        || (!origin.equals(proof.target) && !(source != null && proof.target.equals(siblingTarget))
                            && !(source == null && uploadTarget(account).equals(proof.target)))
                        || !reviewable(db, change, id, proof.featureId, proof.attachId, proof.operation)) continue;
                if (saved != null && (!reviewTarget(saved, account) || saved.remoteId >= 0 && saved.remoteId != proof.remoteId
                        || saved.changeId != change || saved.featureId != proof.featureId || saved.attachId != proof.attachId
                        || !saved.operation.equals(proof.operation) || !saved.payload.equals(proof.payload))) continue;
                // A later local save must not disappear behind a source-only acknowledgement.
                if (!proof.payload.equals(mutationSnapshot(proof.operation, proof.featureId, proof.attachId, db))) continue;
                String prepared = prepareChangeReview(change, id, proof.featureId, proof.attachId, proof.operation);
                UploadOperationJournal.Entry local = UploadOperationJournal.find(db, layer, prepared);
                if (!id.equals(prepared) || local == null || !proof.payload.equals(local.payload)
                        || !proof.acknowledgedChanges.containsAll(local.acknowledgedChanges)) continue;
                SyncWorkspaceSession.recovery(local, mRemoteId, "archive_receipt", proof.remoteId, -1, -1);
                if (reconcileUpload(id, proof.remoteId)) {
                    SyncWorkspaceSession.confirmed(this, proof.operation,
                            "create".equals(proof.operation) ? proof.remoteId : proof.featureId,
                            "attachment_create".equals(proof.operation) ? proof.remoteId : proof.attachId);
                }
            } catch (Exception unavailable) {
                if (unavailable instanceof java.io.InterruptedIOException || Thread.currentThread().isInterrupted()
                        || NgwSyncIo.isCancellationRequested())
                    throw new java.io.InterruptedIOException("Archive verification interrupted");
                // Keep the affected row and proceed to independent evidence on this layer.
                SyncWorkspaceSession.observe(this, "upload_incomplete", 0, null, 0, unavailable);
            }
        }
    }

    /** Called while the recovery workspace's database transaction and project lease are held. */
    public boolean isRecoveryQueueReviewed() {
        SQLiteDatabase db=DatabaseContext.getDatabaseForLayer(this,false);
        if(!db.inTransaction())throw new SQLiteException("Recovery review requires a transaction");
        AccountUtil.AccountData account=AccountUtil.getAccountData(mContext,mAccountName);
        try {com.nextgis.maplib.util.ProjectRecoveryGuard.originalTarget(DatabaseContext.getMapForLayer(this).getPath(),
                mPath,mAccountName,account.url,account.login,mRemoteId,mNGWLayerType);}
        catch(IOException error) {return false;}
        try(Cursor rows=db.query(getChangeTableName(),null,null,null,null,null,null)) {
            while(rows.moveToNext()) {
                int flags=rows.getInt(rows.getColumnIndexOrThrow(FIELD_OPERATION));
                int attachFlags=rows.getInt(rows.getColumnIndexOrThrow(FIELD_ATTACH_OPERATION));
                if((flags&CHANGE_OPERATION_TEMP)!=0||(attachFlags&CHANGE_OPERATION_TEMP)!=0)return false;
                String operation=queuedOperation(flags,attachFlags);
                if(operation.endsWith("unknown"))continue;
                long feature=rows.getLong(rows.getColumnIndexOrThrow(FIELD_FEATURE_ID));
                long attachment=rows.getLong(rows.getColumnIndexOrThrow(FIELD_ATTACH_ID));
                if(FeatureChanges.hasFeatureNotSyncFlag(db,getChangeTableName(),feature)
                        ||attachment>=0&&FeatureChanges.hasAttachNotSyncFlag(db,getChangeTableName(),feature,attachment))continue;
                long change=rows.getLong(rows.getColumnIndexOrThrow(FIELD_ID));
                String identity=FeatureChanges.operationId(db,getChangeTableName(),change);
                com.nextgis.maplib.util.UploadOperationJournal.Entry receipt=identity==null?null:
                        com.nextgis.maplib.util.UploadOperationJournal.metadata(db,mPath.getName(),identity);
                if(receipt==null||!com.nextgis.maplib.util.UploadOperationJournal.RETRY_ALLOWED.equals(receipt.state)
                        ||!uploadTarget(account).equals(receipt.target)||!reviewable(db,change,identity,feature,attachment,operation))return false;
            }
        }
        long count=com.nextgis.maplib.util.UploadOperationJournal.historyCount(db,mPath.getName(),getChangeTableName());
        for(long offset=0;offset<count;offset+=200)
            for(com.nextgis.maplib.util.UploadOperationJournal.Entry receipt:
                    com.nextgis.maplib.util.UploadOperationJournal.historyPage(db,mPath.getName(),getChangeTableName(),200,offset))
                if(receipt.needsReconciliation()||com.nextgis.maplib.util.UploadOperationJournal.LOCAL_MISSING.equals(receipt.state)
                        ||com.nextgis.maplib.util.UploadOperationJournal.READ_FAILED.equals(receipt.state))return false;
        return true;
    }

    private LegacyUploadRecovery transactionSchema(AccountUtil.AccountData account) throws JSONException {
        return transactionSchema(account, readResourceMetadataForHistory(account));
    }

    private LegacyUploadRecovery transactionSchema(AccountUtil.AccountData account, JSONObject meta)
            throws JSONException {
        verifyLisaHistoryMetadata(meta,account.url);
        LegacyUploadRecovery schema = new LegacyUploadRecovery(meta,mRemoteId,mCRS,mAccountName,account.url);
        String cls = meta.getJSONObject("resource").getString("cls");
        if (schema.transactionTypes == null
                || !("vector_layer".equals(cls) && mNGWLayerType == Connection.NGWResourceTypeVectorLayer
                || "postgis_layer".equals(cls) && mNGWLayerType == NGWResourceTypePostgisLayer))
            throw new JSONException("Transaction schema unavailable or resource class changed");
        return schema;
    }

    private FeaturePushResult sendReviewedFeatureTransaction(
            com.nextgis.maplib.util.UploadOperationJournal.Entry receipt,
            SyncResult result) {
        SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
        try {
            AccountUtil.AccountData account = AccountUtil.getAccountData(mContext, mAccountName);
            if (!uploadTarget(account).equals(receipt.target)) {
                result.stats.numConflictDetectedExceptions++;
                return FeaturePushResult.failed();
            }
            if (com.nextgis.maplib.util.UploadOperationJournal.ACCEPTED.equals(receipt.state))
                return finishCreatedFeature(receipt, result);
            if (com.nextgis.maplib.util.FeatureSaveJournal.isUploadHeld(db, mPath.getName(), receipt.featureId)
                    || FeatureChanges.hasFeatureTempFlag(db, getChangeTableName(), receipt.featureId)
                    || FeatureChanges.hasFeatureNotSyncFlag(db, getChangeTableName(), receipt.featureId)) {
                result.stats.numConflictDetectedExceptions++;
                return FeaturePushResult.failed();
            }
            if (!mNet.isNetworkAvailable()) {
                SyncResultUtil.markNetworkUnavailable(result);
                return FeaturePushResult.failed();
            }
            com.nextgis.maplib.util.UploadTransactionJournal.Entry transaction =
                    com.nextgis.maplib.util.UploadTransactionJournal.find(db, mPath.getName(), receipt.id);
            if (transaction == null) throw new SQLiteException("Missing reviewed transaction");
            String allocationBody = "{}";
            if (!transaction.commitStarted) {
                final JSONObject metadata;
                final JSONObject currentTypes;
                final int currentSrs;
                if (mNgwVersionMajor == 5 && mNgwVersionMinor >= 7) {
                    metadata = readResourceMetadataForHistory(account);
                    LegacyUploadRecovery schema = transactionSchema(account, metadata);
                    currentSrs = schema.srs;
                    currentTypes = new JSONObject(schema.transactionTypes);
                } else {
                    metadata = refreshLisaHistoryFromServer(account);
                    if (!hasVerifiedLisaHistorySource()) {
                        result.stats.numConflictDetectedExceptions++;
                        return FeaturePushResult.failed();
                    }
                    currentSrs = mVerifiedLisaHistory.resourceSrs();
                    currentTypes = new JSONObject(mVerifiedLisaHistory.fieldTypesJson());
                }
                allocationBody = com.nextgis.maplib.util.NgwFeatureTransaction.allocationBody(metadata);
                if (currentSrs != transaction.resourceSrs) {
                    result.stats.numConflictDetectedExceptions++;
                    return FeaturePushResult.failed();
                }
                JSONObject frozenTypes = new JSONObject(transaction.fieldTypesJson);
                JSONObject fields = new JSONObject(receipt.payload).optJSONObject("fields");
                if (fields != null) {
                    java.util.Iterator<String> names = fields.keys();
                    while (names.hasNext()) {
                        String name = names.next();
                        if (!frozenTypes.has(name) || !frozenTypes.get(name).equals(currentTypes.opt(name))) {
                            result.stats.numConflictDetectedExceptions++;
                            return FeaturePushResult.failed();
                        }
                    }
                }
            }
            try (com.nextgis.maplib.util.UploadOperationJournal.Flight flight =
                         com.nextgis.maplib.util.UploadOperationJournal.sending(db, receipt)) {
                com.nextgis.maplib.util.NgwFeatureTransaction.Result uploaded =
                        com.nextgis.maplib.util.NgwFeatureTransaction.execute(db, receipt, uploadTarget(account),
                                mRemoteId, account, this::requestFeatureTransaction, allocationBody);
                // After an earlier commit an external PostGIS write can exist
                // even when NGW still reports TransactionNotCommitted. Keep the
                // flight until the state change, or close it before a read-only lookup.
                boolean lookup = transaction.commitStarted && uploaded.uncertain && uploaded.response != null
                        && uploaded.response.getResponseCode() == 409
                        && uploaded.response.getResponseBody() != null
                        && "TransactionNotCommitted".equals(new JSONObject(
                                uploaded.response.getResponseBody()).optString("exception"));
                if (!lookup) {
                    if (uploaded.accepted) {
                        com.nextgis.maplib.util.UploadOperationJournal.state(db, receipt,
                                com.nextgis.maplib.util.UploadOperationJournal.ACCEPTED,
                                uploaded.remoteId, "server_transaction_confirmed");
                        return finishCreatedFeature(com.nextgis.maplib.util.UploadOperationJournal.find(
                                db, mPath.getName(), receipt.id), result);
                    }
                    String state = uploaded.retryable ? com.nextgis.maplib.util.UploadOperationJournal.RETRY_PENDING
                            : uploaded.rejected ? com.nextgis.maplib.util.UploadOperationJournal.REJECTED
                            : com.nextgis.maplib.util.UploadOperationJournal.UNCERTAIN;
                    com.nextgis.maplib.util.UploadOperationJournal.state(db, receipt, state, -1, uploaded.reason);
                    if (uploaded.response != null && !uploaded.response.isOk())
                        reportSyncHttpFailure("addFeature", receipt.featureId, -1, result, uploaded.response);
                    else if (uploaded.retryable) result.stats.numIoExceptions++;
                    else result.stats.numConflictDetectedExceptions++;
                    return FeaturePushResult.failed();
                }
            }
            UploadOperationJournal.Entry matched = resolveFieldCreate(db, receipt, account, result,
                    transaction.transactionId);
            return matched != null && UploadOperationJournal.ACCEPTED.equals(matched.state)
                    ? finishCreatedFeature(matched, result) : FeaturePushResult.failed();
        } catch (JSONException | IllegalStateException error) {
            result.stats.numConflictDetectedExceptions++;
            return FeaturePushResult.failed();
        }
    }

    protected int reviewedServerMajor(AccountUtil.AccountData account) {
        if (mNgwVersionMajor >= 5) return mNgwVersionMajor;
        try {
            Pair<Integer, Integer> version = NGWUtil.getNgwVersion(account.url, account.login, account.password);
            return version == null ? -1 : version.first;
        } catch (IOException | JSONException | NumberFormatException error) {
            return -1;
        }
    }

    protected HttpResponse requestFeatureTransaction(String method, String url, String body,
            AccountUtil.AccountData account) throws IOException {
        if (!"GET".equals(method) && !"POST".equals(method) && !"PUT".equals(method))
            throw new IOException("Unsupported transaction request");
        java.net.HttpURLConnection connection = NetworkUtil.getHttpConnection(method, url, account.login, account.password);
        if (connection == null) throw new IOException("Cannot connect for transaction");
        connection.setInstanceFollowRedirects(false);
        boolean read = "GET".equals(method);
        if (read) NgwSyncIo.registerReadConnection(connection);
        try {
            if (!read) {
                byte[] bytes = (body == null ? "{}" : body).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (java.io.OutputStream output = connection.getOutputStream()) { output.write(bytes); }
            }
            int code = connection.getResponseCode();
            java.io.InputStream stream = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
            java.io.ByteArrayOutputStream response = new java.io.ByteArrayOutputStream();
            if (stream != null) try (java.io.InputStream input = stream) {
                byte[] bytes = new byte[16384]; int count;
                while ((count = input.read(bytes)) != -1) {
                    if (read) NgwSyncIo.checkInterrupted();
                    if (response.size() + (long) count > 16L * 1024 * 1024)
                        throw new IOException("Transaction response exceeds the bounded budget");
                    response.write(bytes, 0, count);
                }
            }
            HttpResponse result = new HttpResponse(code, connection.getResponseMessage(), response.toString("UTF-8"));
            result.setOk(code >= 200 && code < 300);
            return result;
        } finally {
            if (read) NgwSyncIo.unregisterReadConnection(connection);
            connection.disconnect();
        }
    }

    protected boolean deleteFeatureOnServer(
            long featureId,
            SyncResult syncResult)
    {
        if (!mNet.isNetworkAvailable()) {
            HyperLog.v(Constants.TAG, "deleteFeatureOnServer !mNet.isNetworkAvailable()");
            SyncResultUtil.markNetworkUnavailable(syncResult);
            return false;
        }

        try {
            HttpResponse response = deleteFeatureOnServer(featureId);
            if (!response.isOk()) {
                reportSyncHttpFailure("deleteFeature", featureId, -1, syncResult, response);
                return false;
            }
            return true;
        } catch (IOException e) {
            HyperLog.v(Constants.TAG, "deleteFeatureOnServer  IOException: " + e.getMessage());
            log(e, "deleteFeatureOnServer IOException");
            SyncResultUtil.markConnectFailed(syncResult);
            syncResult.stats.numDeletes++;
            return false;
        } catch (IllegalStateException e) {
            HyperLog.v(Constants.TAG, "deleteFeatureOnServer  IllegalStateException: " + e.getMessage());
            log(e, "deleteFeatureOnServer IllegalStateException");
            syncResult.stats.numAuthExceptions++;
            return false;
        }
    }

    protected HttpResponse deleteFeatureOnServer(long featureId) throws IOException {
        AccountUtil.AccountData accountData = AccountUtil.getAccountData(mContext, mAccountName);

        return NetworkUtil.delete(NGWUtil.getFeatureUrl(accountData.url, mRemoteId, featureId),
                accountData.login, accountData.password, false);
    }

    protected boolean changeFeatureOnServer(long featureId,SyncResult syncResult,AccountUtil.AccountData accountData) {
        if(!mNet.isNetworkAvailable()) {SyncResultUtil.markNetworkUnavailable(syncResult);return false;}
        try {
            String payload;
            QueuedMutation mutation=mQueuedMutation.get();
            if(mutation!=null&&"update".equals(mutation.receipt.operation))payload=mutation.receipt.payload;
            else {
                Uri uri=ContentUris.withAppendedId(getContentUri(),featureId).buildUpon().fragment(NO_SYNC).build();
                try(Cursor cursor=query(uri,null,null,null,null,null)) {
                    if(cursor==null||!cursor.moveToFirst()) {syncResult.databaseError=true;return false;}
                    payload=cursorToJson(cursor);
                }
            }
            HttpResponse response=changeFeatureOnServer(featureId,payload,accountData);
            if(!response.isOk()) {reportSyncHttpFailure("changeFeature",featureId,-1,syncResult,response);return false;}
            return true;
        }catch(IOException error) {
            SyncResultUtil.markConnectFailed(syncResult);syncResult.stats.numUpdates++;return false;
        }catch(JSONException error) {
            syncResult.stats.numParseExceptions++;return false;
        }catch(IllegalStateException error) {
            syncResult.stats.numAuthExceptions++;return false;
        }
    }


    protected HttpResponse changeFeatureOnServer(long featureId, String payload,
                                                 AccountUtil.AccountData accountData) throws IOException {
//        AccountUtil.AccountData accountData = AccountUtil.getAccountData(mContext, mAccountName);

        // change on server
        String url = NGWUtil.getFeatureUrl(accountData.url, mRemoteId, featureId);
        return NetworkUtil.put(url, payload, accountData.login, accountData.password, false);
    }

    private void refreshFeatureFromServerAfterPush(
            long featureId,
            AccountUtil.AccountData accountData,
            String sourceOperation)
    {
        if (featureId == Constants.NOT_FOUND) {
            return;
        }

        String changeTableName = getChangeTableName();
        if (hasPendingFeatureDataChanges(changeTableName, featureId)) {
            HyperLog.d(Constants.TAG, "NGW post-push refresh skip: pending local data changes layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100)
                    + "\" res=" + mRemoteId
                    + " fid=" + featureId
                    + " op=" + sourceOperation);
            return;
        }

        try {
            final String expectedTarget = uploadTarget(accountData);
            long remoteId = uploadLinks(DatabaseContext.getDatabaseForLayer(this,true)).server(featureId);
            Feature serverFeature = getFeatureFromServer(remoteId, accountData);
            if (serverFeature == null) {
                return;
            }

            if (serverFeature.getId() != remoteId) {
                HyperLog.w(Constants.TAG, "NGW post-push refresh id mismatch layer=\""
                        + ProdLogUtil.truncateForLog(getName(), 100)
                        + "\" res=" + mRemoteId
                        + " requestedFid=" + featureId
                        + " responseFid=" + serverFeature.getId());
                return;
            }

            if (hasPendingFeatureDataChanges(changeTableName, featureId)) {
                HyperLog.d(Constants.TAG, "NGW post-push refresh skip after fetch: pending local data changes layer=\""
                        + ProdLogUtil.truncateForLog(getName(), 100)
                        + "\" res=" + mRemoteId
                        + " fid=" + featureId
                        + " op=" + sourceOperation);
                return;
            }

            SQLiteDatabase db = DatabaseContext.getDatabaseForLayer(this, false);
            int updated = LayerDatabaseTransaction.run(db, () -> {
                // A form may have saved between the HTTP read and the write.
                if (com.nextgis.maplib.util.FeatureSaveJournal.isUploadHeld(db, mPath.getName(), featureId)
                        || hasPendingFeatureDataChanges(changeTableName, featureId)
                        || !expectedTarget.equals(uploadTarget(
                                AccountUtil.getAccountData(mContext, mAccountName)))
                        || uploadLinks(db).server(featureId) != remoteId) return 0;
                serverFeature.setId(featureId);
                return applyServerFeatureDataOnly(serverFeature);
            });
            HyperLog.d(Constants.TAG, "NGW post-push refresh layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100)
                    + "\" res=" + mRemoteId
                    + " fid=" + featureId
                    + " op=" + sourceOperation
                    + " updated=" + updated);
        } catch (IOException e) {
            HyperLog.w(Constants.TAG, "NGW post-push refresh IOException layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100)
                    + "\" res=" + mRemoteId
                    + " fid=" + featureId
                    + " op=" + sourceOperation
                    + (e.getMessage() == null ? "" : " " + ProdLogUtil.truncateForLog(e.getMessage(), 180)), e);
        } catch (JSONException | NGException | IllegalStateException | NumberFormatException e) {
            HyperLog.w(Constants.TAG, "NGW post-push refresh failed layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100)
                    + "\" res=" + mRemoteId
                    + " fid=" + featureId
                    + " op=" + sourceOperation
                    + (e.getMessage() == null ? "" : " " + ProdLogUtil.truncateForLog(e.getMessage(), 180)), e);
        } catch (SQLiteException e) {
            HyperLog.w(Constants.TAG, "NGW post-push refresh SQLite failed layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100)
                    + "\" res=" + mRemoteId
                    + " fid=" + featureId
                    + " op=" + sourceOperation
                    + (e.getMessage() == null ? "" : " " + ProdLogUtil.truncateForLog(e.getMessage(), 180)), e);
        } catch (OutOfMemoryError e) {
            HyperLog.w(Constants.TAG, "NGW post-push refresh OOM layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100)
                    + "\" res=" + mRemoteId
                    + " fid=" + featureId
                    + " op=" + sourceOperation);
        }
    }

    protected Feature getFeatureFromServer(
            long featureId,
            AccountUtil.AccountData accountData)
            throws IOException, JSONException, NGException
    {
        String url = NGWUtil.getFeatureUrl(accountData.url, mRemoteId, featureId);
        HttpResponse response = NetworkUtil.get(
                url, accountData.login, accountData.password, true);
        if (!response.isOk() || response.getResponseCode() != 200) {
            HyperLog.w(Constants.TAG, ProdLogUtil.ngwHttpFailure(
                    "postPushFeatureRefresh", getName(), mRemoteId, featureId, -1, response)
                    + " url=" + ProdLogUtil.scrubUrlForLog(url));
            return null;
        }

        if (TextUtils.isEmpty(response.getResponseBody())) {
            HyperLog.w(Constants.TAG, "NGW post-push refresh empty response layer=\""
                    + ProdLogUtil.truncateForLog(getName(), 100)
                    + "\" res=" + mRemoteId
                    + " fid=" + featureId
                    + " url=" + ProdLogUtil.scrubUrlForLog(url));
            return null;
        }

        // Feature.getContentValues writes missing columns as NULL. A partial
        // echo (for example without the trigger-maintained history) is not a
        // full replacement. An explicit JSON null remains a valid field value.
        JSONObject data = new JSONObject(response.getResponseBody()).optJSONObject("fields");
        for (Field field : getFields()) {
            String name = unNormalizeName(field.getName());
            if (Constants.FIELD_ID.equals(name) || Constants.FIELD_GEOM.equals(name)) continue;
            if (data == null || !data.has(name)) return null;
        }
        JsonReader reader = new JsonReader(new StringReader(response.getResponseBody()));
        try {
            Feature feature = NGWUtil.readNGWFeature(reader, getFields(), mCRS);
            if (!NgwFeatureGeometryValidator.isValid(feature.getGeometry())) {
                HyperLog.w(Constants.TAG, "NGW post-push refresh invalid geometry layer=\""
                        + ProdLogUtil.truncateForLog(getName(), 100)
                        + "\" res=" + mRemoteId
                        + " fid=" + featureId);
                return null;
            }
            return feature;
        } finally {
            reader.close();
        }
    }

    private boolean hasPendingFeatureDataChanges(String changeTableName, long featureId) {
        if (FeatureChanges.hasFeatureFlags(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, featureId)) {
            return true;
        }

        Cursor cursor = FeatureChanges.getChanges(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, featureId);
        if (cursor == null) {
            return true;
        }

        try {
            int operationColumn = cursor.getColumnIndex(Constants.FIELD_OPERATION);
            while (cursor.moveToNext()) {
                int operation = cursor.getInt(operationColumn);
                if (0 == (operation & Constants.CHANGE_OPERATION_ATTACH)) {
                    return true;
                }
            }
            return false;
        } finally {
            cursor.close();
        }
    }

    private int applyServerFeatureDataOnly(Feature serverFeature) {
        ContentValues values = serverFeature.getContentValues(false);
        Uri uri = Uri.parse("content://" + mAuthority + "/" + getPath().getName());
        Uri updateUri = ContentUris.withAppendedId(uri, serverFeature.getId())
                .buildUpon()
                .fragment(NO_SYNC)
                .build();
        int updated = updateInTransaction(updateUri, values, null, null);
        if (updated > 0) {
            VectorLayerRenderCache.invalidateOnDataChange(this);
        }
        return updated;
    }

    private String unNormalizeName(String name){
        if (!TextUtils.isEmpty(name)  && name.length() > 2 ){
            if (name.charAt(0) == '\"' && name.charAt(name.length()-1) == '\"'){
                name = name.substring(1, name.length()-1);
                return name;
            }
        }
        return name;
    }

    /** SQLite originals are Mercator; Tx payloads keep that explicit source CRS until server preparation. */
    private String cursorToTransactionJson(Cursor cursor) throws JSONException, IOException {
        return cursorToTransactionJson(cursor, false);
    }

    private String cursorToTransactionJson(Cursor cursor, boolean legacyReceipt) throws JSONException, IOException {
        JSONObject body = new JSONObject(cursorToJson(cursor, false, legacyReceipt));
        if (body.has(NGWUtil.NGWKEY_GEOM)) {
            GeoGeometry geometry = GeoGeometryFactory.fromBlob(cursor.getBlob(cursor.getColumnIndexOrThrow(Constants.FIELD_GEOM)));
            geometry.setCRS(GeoConstants.CRS_WEB_MERCATOR);
            body.put(NGWUtil.NGWKEY_GEOM, geometry.toWKT(true));
        }
        return body.toString();
    }

    protected String cursorToJson(Cursor cursor)
            throws JSONException, IOException
    {
        return cursorToJson(cursor, false);
    }

    private String cursorToJson(Cursor cursor, boolean preserveOriginal)
            throws JSONException, IOException
    {
        return cursorToJson(cursor, preserveOriginal, false);
    }

    // legacyReceipt is true only when reconstructing bytes for comparison with an
    // already submitted request. Never use the lossy projection to send a new edit.
    private String cursorToJson(Cursor cursor, boolean preserveOriginal, boolean legacyReceipt)
            throws JSONException, IOException
    {
        JSONObject rootObject = new JSONObject();
        if (0 != (mSyncType & Constants.SYNC_ATTRIBUTES)) {
            JSONObject valueObject = new JSONObject();
            boolean omitServerHistory = !preserveOriginal && hasVerifiedLisaHistorySource();

            for (int i = 0; i < cursor.getColumnCount(); i++) {
                String columnName = cursor.getColumnName(i);
                if (columnName.equals(Constants.FIELD_ID) || columnName.equals(Constants.FIELD_GEOM)) {
                    continue;
                }

                String fieldName = unNormalizeName(columnName);
                if (omitServerHistory && LisaHistoryFields.isServerManaged(fieldName)) {
                    continue;
                }

                Field field = mFields.get(columnName);
                if (null == field) {
                    continue;
                }

                int type = field.getType();

                // A missing column was never selected. A selected SQL NULL is an explicit
                // value on both create and update, including transaction and retry payloads.
                if (!legacyReceipt && cursor.isNull(i) && (preserveOriginal || type == GeoConstants.FTInteger
                        || type == GeoConstants.FTLong || type == GeoConstants.FTReal
                        || type == GeoConstants.FTString)) {
                    valueObject.put(fieldName, JSONObject.NULL);
                    continue;
                }
                switch (type) {
                    case GeoConstants.FTReal:
                        valueObject.put(fieldName, cursor.getDouble(i));
                        break;

                    case GeoConstants.FTInteger:
                        valueObject.put(fieldName, cursor.getInt(i));
                        break;

                    case GeoConstants.FTLong:
                        valueObject.put(fieldName, cursor.getLong(i));
                        break;

                    case GeoConstants.FTString:
                        String text = cursor.getString(i);
                        if (!legacyReceipt || text != null && !"null".equals(text)) valueObject.put(fieldName, text);
                        break;

                    case GeoConstants.FTDateTime:
                    case GeoConstants.FTDate:
                    case GeoConstants.FTTime:
                        if (cursor.isNull(i)) {
                            valueObject.put(fieldName, JSONObject.NULL);
                            break;
                        }

                        long millis = cursor.getLong(i);
                        String ngwString = millisToNGWString(millis, type);

                        if (ngwString != null) {
                            valueObject.put(fieldName, ngwString);
                        } else {
                            valueObject.put(fieldName, JSONObject.NULL);
                        }
                        break;

                    default:
                        break;
                }
            }

            rootObject.put(NGWUtil.NGWKEY_FIELDS, valueObject);
        }

        if (0 != (mSyncType & Constants.SYNC_GEOMETRY)) {
            //may be found geometry in cache by id is faster
            int geomCol = cursor.getColumnIndexOrThrow(Constants.FIELD_GEOM);
            GeoGeometry geometry = GeoGeometryFactory.fromBlob(cursor.getBlob(geomCol));

            geometry.setCRS(GeoConstants.CRS_WEB_MERCATOR);
            if (mCRS != GeoConstants.CRS_WEB_MERCATOR)
                geometry.project(mCRS);

            rootObject.put(NGWUtil.NGWKEY_GEOM, geometry.toWKT(true));
            //rootObject.put("id", cursor.getLong(cursor.getColumnIndex(FIELD_ID)));
        }

        return rootObject.toString();
    }

    /**
     * Преобразует millis (хранится в UTC) в строку, которую принимает NextGIS NGW
     */
    private String millisToNGWString(long millis, int fieldType) {
        if (millis == 0) {
            return "";
        }

        SimpleDateFormat sdf;

        switch (fieldType) {
            case GeoConstants.FTDate:
                sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault());
                break;

            case GeoConstants.FTTime:
                sdf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
                break;

            case GeoConstants.FTDateTime:
                //  RFC 3339 datetime
                sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.getDefault());
                break;

            default:
                return null;
        }

        // time on device
        Date currentTime = new Date(millis);

        TimeZone timeZoneT = TimeZone.getDefault();
        TimeZone timeZoneUTC = TimeZone.getDefault();
        timeZoneUTC.setRawOffset(0); // set to UTC

        // convert time to UTC zone time
        Date targetTime = convertTime(currentTime, timeZoneT, timeZoneUTC);
        return sdf.format(targetTime);
    }


    /**
     * get synchronization type
     *
     * @return the synchronization type - the OR of this values: SYNC_NONE - no synchronization
     * SYNC_DATA - synchronize only data SYNC_ATTACH - synchronize only attachments SYNC_ALL -
     * synchronize everything
     */
    @Override
    public int getSyncType()
    {
        return mSyncType;
    }


    protected synchronized void applySync(int syncType)
    {
        if (syncType == Constants.SYNC_NONE) {
            FeatureChanges.removeAllChanges(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName());
        } else {
            if (mTracked)
                return;

            for (Long featureId : queryAllFeatureIdsFromDb()) {
                addChange(featureId, Constants.CHANGE_OPERATION_NEW);
                //add attach
                File attacheFolder = new File(mPath, "" + featureId);
                if (attacheFolder.isDirectory()) {
                    for (File attach : attacheFolder.listFiles()) {
                        String attachId = attach.getName();
                        if (attachId.equals(META)) {
                            continue;
                        }
                        Long attachIdL = Long.parseLong(attachId);
                        if (attachIdL >= Constants.MIN_LOCAL_FEATURE_ID) {
                            addChange(featureId, attachIdL, Constants.CHANGE_OPERATION_NEW);
                        }
                    }
                }
            }
        }
    }


    @Override
    public void setSyncType(int syncType)
    {
        if (!isSyncable() || mSyncRequired) {
            return;
        }

        if (mSyncType == syncType) {
            return;
        }

        mSyncType = syncType;
        // Commented due to useless changes addition/removing. We lose the history if someone changes the sync type and then return previous setting.
//        if (syncType == Constants.SYNC_NONE) {
//            new Thread(new Runnable()
//            {
//                public void run()
//                {
//                    android.os.Process.setThreadPriority(
//                            android.os.Process.THREAD_PRIORITY_BACKGROUND);
//                    applySync(Constants.SYNC_NONE);
//                }
//            }).start();
//        } else if (mSyncType == Constants.SYNC_NONE && 0 != (syncType & Constants.SYNC_DATA)) {
//            new Thread(new Runnable()
//            {
//                public void run()
//                {
//                    android.os.Process.setThreadPriority(
//                            android.os.Process.THREAD_PRIORITY_BACKGROUND);
//                    applySync(Constants.SYNC_ALL);
//                }
//            }).start();
//        }
    }


    @Override
    protected void dropLayerTables(SQLiteDatabase db) {
        LegacyUploadLinks.forgetLayer(db,mPath.getName());
        FeatureChanges.delete(db, getChangeTableName());
        FeatureAttachments.delete(db, getAttachmentsTableName());
        super.dropLayerTables(db);
    }


    /**
     * Indicate if layer can sync data with remote server
     *
     * @return true if layer can sync or false
     */
    public boolean isSyncable()
    {
        return true;
    }


    /**
     * Whether the layer has no writable remote destination. Local editing has its own policy.
     */
    public boolean isRemoteReadOnly()
    {
        return TextUtils.isEmpty(mAccountName)
                || !(mNGWLayerType == Connection.NGWResourceTypeVectorLayer || mNGWLayerType == NGWResourceTypePostgisLayer);
    }


    @Override
    protected Cursor queryInternal(
            Uri uri,
            int uriType,
            String[] projection,
            String selection,
            String[] selectionArgs,
            String sortOrder,
            String limit)
    {
        String featureId;
        String attachId;
        List<String> pathSegments;

        String changeTableName = getChangeTableName();

        switch (uriType) {
            case TYPE_CHANGES_TABLE: {
                return FeatureChanges.query(DatabaseContext.getDatabaseForLayer(this, false),
                        changeTableName, projection, selection, selectionArgs, sortOrder, limit);
            }

            case TYPE_CHANGES_FEATURE: {
                featureId = uri.getLastPathSegment();

                String changeSel = FIELD_FEATURE_ID + " = " + featureId;

                if (TextUtils.isEmpty(selection)) {
                    selection = changeSel;
                } else {
                    selection += " AND " + changeSel;
                }

                return FeatureChanges.query(DatabaseContext.getDatabaseForLayer(this, false),
                        changeTableName, projection, selection, selectionArgs, sortOrder, limit);
            }

            case TYPE_CHANGES_ATTACH: {
                pathSegments = uri.getPathSegments();
                featureId = pathSegments.get(pathSegments.size() - 2);

                String changeSel = FIELD_FEATURE_ID + " = " + featureId + " AND " + "( 0 != ( "
                        + FIELD_OPERATION + " & " + CHANGE_OPERATION_ATTACH + " ) )";

                if (TextUtils.isEmpty(selection)) {
                    selection = changeSel;
                } else {
                    selection += " AND " + changeSel;
                }

                return FeatureChanges.query(DatabaseContext.getDatabaseForLayer(this, false),
                        changeTableName, projection, selection, selectionArgs, sortOrder, limit);
            }

            case TYPE_CHANGES_ATTACH_ID: {
                pathSegments = uri.getPathSegments();
                featureId = pathSegments.get(pathSegments.size() - 3);
                attachId = uri.getLastPathSegment();

                String changeSel = FIELD_FEATURE_ID + " = " + featureId + " AND " + "( 0 != ( "
                        + FIELD_OPERATION + " & " + CHANGE_OPERATION_ATTACH + " ) ) AND "
                        + FIELD_ATTACH_ID + " = " + attachId;

                if (TextUtils.isEmpty(selection)) {
                    selection = changeSel;
                } else {
                    selection += " AND " + changeSel;
                }

                return FeatureChanges.query(DatabaseContext.getDatabaseForLayer(this, false),
                        changeTableName, projection, selection, selectionArgs, sortOrder, limit);
            }

            default: {
                return super.queryInternal(
                        uri, uriType, projection, selection, selectionArgs, sortOrder, limit);
            }
        }
    }


    @Override
    protected int deleteInternal(
            Uri uri,
            int uriType,
            String selection,
            String[] selectionArgs)
    {
        String featureId;
        String attachId;
        List<String> pathSegments;

        String changeTableName = getChangeTableName();

        switch (uriType) {

            case TYPE_CHANGES_TABLE: {
                return FeatureChanges.delete(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, selection, selectionArgs);
            }

            case TYPE_CHANGES_FEATURE: {
                featureId = uri.getLastPathSegment();

                String changeSel = FIELD_FEATURE_ID + " = " + featureId;

                if (TextUtils.isEmpty(selection)) {
                    selection = changeSel;
                } else {
                    selection += " AND " + changeSel;
                }

                return FeatureChanges.delete(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, selection, selectionArgs);
            }

            case TYPE_CHANGES_ATTACH: {
                pathSegments = uri.getPathSegments();
                featureId = pathSegments.get(pathSegments.size() - 2);

                String changeSel = FIELD_FEATURE_ID + " = " + featureId + " AND " + "( 0 != ( "
                        + FIELD_OPERATION + " & " + CHANGE_OPERATION_ATTACH + " ) )";

                if (TextUtils.isEmpty(selection)) {
                    selection = changeSel;
                } else {
                    selection += " AND " + changeSel;
                }

                return FeatureChanges.delete(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, selection, selectionArgs);
            }

            case TYPE_CHANGES_ATTACH_ID: {
                pathSegments = uri.getPathSegments();
                featureId = pathSegments.get(pathSegments.size() - 3);
                attachId = uri.getLastPathSegment();

                String changeSel = FIELD_FEATURE_ID + " = " + featureId + " AND " + "( 0 != ( "
                        + FIELD_OPERATION + " & " + CHANGE_OPERATION_ATTACH + " ) ) AND "
                        + FIELD_ATTACH_ID + " = " + attachId;

                if (TextUtils.isEmpty(selection)) {
                    selection = changeSel;
                } else {
                    selection += " AND " + changeSel;
                }

                return FeatureChanges.delete(DatabaseContext.getDatabaseForLayer(this, false), changeTableName, selection, selectionArgs);
            }

            default: {
                return super.deleteInternal(uri, uriType, selection, selectionArgs);
            }
        }
    }


    @Override
    public boolean isChanges()
    {
        try {
            return hasUnqueuedFieldWork() || hasPendingQueue();
        } catch (RuntimeException error) {
            Log.w(Constants.TAG, "Cannot determine pending layer changes", error);
            return true; // fail closed for UI/deletion gates
        }
    }


    @Override
    protected boolean haveFeaturesNotSyncFlag()
    {
        return FeatureChanges.haveFeaturesNotSyncFlag(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName());
    }


    @Override
    protected boolean hasFeatureChanges(long featureId)
    {
        return FeatureChanges.isChanges(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId);
    }


    @Override
    protected boolean hasAttachChanges(
            long featureId,
            long attachId)
    {
        return FeatureChanges.isAttachChanges(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId, attachId);
    }


    @Override
    public Cursor queryFirstTempFeatureFlags()
    {
        // TODO: move work with temp features into VectorLayer
        String selection = "( 0 != ( " + FIELD_OPERATION + " & " + CHANGE_OPERATION_TEMP + " ) )";

        Cursor cursor =
                FeatureChanges.query(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), selection, FIELD_ID + " ASC", "1");

        if (null != cursor) {

            if (cursor.moveToFirst()) {
                return cursor;
            }

            cursor.close();
        }

        return null;
    }


    @Override
    public Cursor queryFirstTempAttachFlags()
    {
        // TODO: move work with temp features into VectorLayer
        String selection = "( 0 != ( " + FIELD_OPERATION + " & " + CHANGE_OPERATION_ATTACH +
                " ) ) AND " +
                "( 0 != ( " + FIELD_ATTACH_OPERATION + " & " + CHANGE_OPERATION_TEMP + " ) )";

        Cursor cursor =
                FeatureChanges.query(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), selection, FIELD_ID + " ASC", "1");

        if (null != cursor) {

            if (cursor.moveToFirst()) {
                return cursor;
            }

            cursor.close();
        }

        return null;
    }


    @Override
    public boolean hasFeatureTempFlag(long featureId)
    {
        // TODO: move work with temp features into VectorLayer
        return FeatureChanges.hasFeatureTempFlag(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId);
    }


    @Override
    public boolean hasFeatureNotSyncFlag(long featureId)
    {
        return FeatureChanges.hasFeatureNotSyncFlag(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId);
    }


    @Override
    public boolean hasAttachTempFlag(
            long featureId,
            long attachId)
    {
        // TODO: move work with temp features into VectorLayer
        return FeatureChanges.hasAttachTempFlag(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId, attachId);
    }


    @Override
    public boolean hasAttachNotSyncFlag(
            long featureId,
            long attachId)
    {
        return FeatureChanges.hasAttachNotSyncFlag(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId, attachId);
    }


    @Override
    public long setFeatureTempFlag(
            long featureId,
            boolean flag)
    {
        // TODO: move work with temp features into VectorLayer
        if (flag) {
            return FeatureChanges.setFeatureTempFlag(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId);
        } else {
            long changed = FeatureChanges.deleteFeatureTempFlag(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId);
            if (changed > 0) notifyLocalChangesCommitted();
            return changed;
        }
    }


    @Override
    public long setFeatureNotSyncFlag(
            long featureId,
            boolean flag)
    {
        if (flag) {
            return FeatureChanges.setFeatureNotSyncFlag(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId);
        } else {
            long changed = FeatureChanges.deleteFeatureNotSyncFlag(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId);
            if (changed > 0) notifyLocalChangesCommitted();
            return changed;
        }
    }


    @Override
    public long setAttachTempFlag(
            long featureId,
            long attachId,
            boolean flag)
    {
        // TODO: move work with temp features into VectorLayer
        if (flag) {
            return FeatureChanges.setAttachTempFlag(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId, attachId);
        } else {
            long changed = FeatureChanges.deleteAttachTempFlag(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId, attachId);
            if (changed > 0) notifyLocalChangesCommitted();
            return changed;
        }
    }


    @Override
    public long setAttachNotSyncFlag(
            long featureId,
            long attachId,
            boolean flag)
    {
        if (flag) {
            return FeatureChanges.setAttachNotSyncFlag(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), featureId, attachId);
        } else {
            long changed = FeatureChanges.deleteAttachNotSyncFlag(DatabaseContext.getDatabaseForLayer(this, false),
                    getChangeTableName(), featureId, attachId);
            if (changed > 0) notifyLocalChangesCommitted();
            return changed;
        }
    }


    @Override
    public int deleteAllTempFeaturesFlags()
    {
        // TODO: move work with temp features into VectorLayer
        String selection = "( 0 != ( " + FIELD_OPERATION + " & " + CHANGE_OPERATION_TEMP + " ) )";

        return FeatureChanges.delete(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), selection);
    }


    @Override
    public int deleteAllTempAttachesFlags()
    {
        // TODO: move work with temp features into VectorLayer
        String selection = "( 0 != ( " + FIELD_OPERATION + " & " + CHANGE_OPERATION_ATTACH +
                " ) ) AND " +
                "( 0 != ( " + FIELD_ATTACH_OPERATION + " & " + CHANGE_OPERATION_TEMP + " ) )";

        return FeatureChanges.delete(DatabaseContext.getDatabaseForLayer(this, false), getChangeTableName(), selection);
    }
}
