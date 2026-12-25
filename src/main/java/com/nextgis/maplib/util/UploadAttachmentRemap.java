package com.nextgis.maplib.util;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.UUID;

/** An accepted attachment is completed locally without posting it a second time. */
public final class UploadAttachmentRemap {
    private static final int MAX_META=4*1024*1024;
    private UploadAttachmentRemap() { }
    private static void cancelled() throws IOException {
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Attachment upload cancelled");
    }
    private static File child(File root,String name) throws IOException {
        File file=new File(root,name);UnderlayFiles.requireChild(root,file);
        if(Files.isSymbolicLink(file.toPath()))throw new IOException("Attachment path is a link");return file;
    }
    private static File folder(File layer,long feature) throws IOException {
        if(feature<0)throw new IOException("Invalid feature identifier");return child(layer,Long.toString(feature));
    }
    private static JSONArray metadata(File folder) throws IOException,JSONException {
        File meta=child(folder,"meta.json");
        try(InputStream input=new FileInputStream(meta)) {
            return new JSONArray(new String(UnderlayFiles.readBounded(input,MAX_META),StandardCharsets.UTF_8));
        }
    }
    public static String sha256(File file) throws IOException {
        MessageDigest digest=UnderlayFiles.digest();byte[] bytes=new byte[65536];
        try(InputStream input=new FileInputStream(file)) {
            int count;while((count=input.read(bytes))!=-1) {cancelled();digest.update(bytes,0,count);}
        }
        return UnderlayFiles.hex(digest.digest());
    }
    public static String snapshot(File layer,long feature,long attachment,boolean includeFile) throws IOException,JSONException {
        if(attachment<0)throw new IOException("Invalid attachment identifier");
        File directory=folder(layer,feature);if(!child(directory,"meta.json").isFile())return null;
        JSONObject found=null;JSONArray items=metadata(directory);
        for(int i=0;i<items.length();i++) {
            JSONObject item=items.getJSONObject(i);
            if(Long.toString(attachment).equals(item.getString("id"))) {
                if(found!=null)throw new IOException("Duplicate attachment metadata");found=item;
            }
        }
        if(found==null)return null;
        AttachItem checked=new AttachItem();checked.fromJSON(found);
        JSONObject snapshot=new JSONObject().put("metadata",found);
        if(includeFile) {
            File file=child(directory,Long.toString(attachment));if(!file.isFile())return null;
            long length=file.length();String hash=sha256(file);
            if(file.length()!=length)throw new IOException("Attachment changed while taking its snapshot");
            snapshot.put("sha256",hash).put("bytes",length);
        }
        return snapshot.toString();
    }
    public static java.util.List<Long> localFiles(File layer, long feature) throws IOException, JSONException {
        File directory = folder(layer,feature);
        if (!child(directory,"meta.json").exists()) {
            if (!directory.exists()) return java.util.Collections.emptyList();
            File[] files = directory.listFiles();
            if (files == null || files.length > 0) throw new IOException("Attachment metadata unavailable");
            return java.util.Collections.emptyList();
        }
        JSONArray rows = metadata(directory);
        java.util.List<Long> result = new java.util.ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            long file = rows.getJSONObject(i).getLong("id");
            if (file >= 0 && child(directory,Long.toString(file)).isFile()) result.add(file);
        }
        return result;
    }

    private static File stage(File layer,UploadOperationJournal.Entry receipt) throws IOException {
        if(!receipt.id.matches("[a-f0-9-]{36}"))throw new IOException("Invalid attachment operation identity");
        return child(layer,".upload-attachment-"+receipt.id);
    }
    private static void verifyOwner(File stage,UploadOperationJournal.Entry receipt) throws IOException,JSONException {
        JSONObject owner=UnderlayFiles.readJson(child(stage,"owner.json"));
        if(!receipt.id.equals(owner.getString("operation"))||owner.getLong("feature")!=receipt.featureId
                ||owner.getLong("attachment")!=receipt.attachId)throw new IOException("Upload stage belongs to another operation");
    }
    private static void atomic(File destination,byte[] bytes) throws IOException {
        File temporary=child(destination.getParentFile(),".writing-"+UUID.randomUUID());
        try {
            try(FileOutputStream output=new FileOutputStream(temporary)) {output.write(bytes);output.getFD().sync();}
            Files.move(temporary.toPath(),destination.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally {if(temporary.exists()&&!temporary.delete())throw new IOException("Cannot remove upload staging file");}
    }
    /** An unfinished upload may already have its only surviving bytes in the staging
     * directory. Rebind that stage only for a proven remap in this operation's ledger. */
    public static void prepareRecoveredFile(SQLiteDatabase db, File layer, UploadOperationJournal.Entry receipt,
                                            File backupRoot, File workspace, String account, long resource)
            throws IOException, JSONException {
        File stage = stage(layer,receipt);
        File marker = child(stage,"owner.json");
        if (marker.exists()) {
            JSONObject owner = UnderlayFiles.readJson(marker);
            if (owner.getLong("feature") != receipt.featureId) {
                if (!receipt.id.equals(owner.getString("operation")) || owner.getLong("attachment") != receipt.attachId
                        || owner.getLong("feature") != LegacyUploadStore.originalFeature(db,receipt))
                    throw new IOException("Unrelated file owner");
                owner.put("feature",receipt.featureId);
                atomic(marker,owner.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        JSONObject frozen = new JSONObject(receipt.payload);
        if (!frozen.has("sha256")) {
            String local = snapshot(layer,receipt.featureId,receipt.attachId,true);
            if (local == null) throw new IOException("Original attachment unavailable");
            JSONObject full = new JSONObject(local);
            full.put("metadata",frozen.getJSONObject("metadata"));
            LayerDatabaseTransaction.run(db, () -> {
                UploadOperationJournal.completeFileSnapshot(db,receipt,full.toString());
                return null;
            });
        }
        UploadOperationJournal.Entry current=UploadOperationJournal.find(db,receipt.layer,receipt.id);
        try {
            payloadFile(layer,current);
        } catch (InterruptedIOException cancelled) {
            throw cancelled;
        } catch (IOException missing) {
            if (!restoreFrozenPayload(db,layer,current,backupRoot,workspace,account,resource)) throw missing;
            payloadFile(layer,current);
        }
    }

    /** Search only the owning workspace's backup entries. Metadata, path and numeric ID
     * alone are insufficient. A byte count and a previously frozen SHA are mandatory. */
    static boolean restoreFrozenPayload(SQLiteDatabase db,File layer,UploadOperationJournal.Entry receipt,
            File root,File workspace,String account,long resource) throws IOException,JSONException {
        if (root==null || !root.isDirectory() || Files.isSymbolicLink(root.toPath())) return false;
        File[] candidates=root.listFiles(f -> f.isFile() && f.getName().endsWith(".zip") && !Files.isSymbolicLink(f.toPath()));
        if (candidates==null) return false;
        java.util.Arrays.sort(candidates,(a,b)->Long.compare(b.lastModified(),a.lastModified()));
        JSONObject snapshot=new JSONObject(receipt.payload);
        long size=snapshot.getLong("bytes");
        String hash=snapshot.getString("sha256");
        File dest=stage(layer,receipt);
        verifyOwner(dest,receipt);
        if(size<0 || size>dest.getUsableSpace()-16L*1024*1024 || !hash.matches("[0-9a-f]{64}"))return false;
        long original=LegacyUploadStore.originalFeature(db,receipt);
        for (File archive:candidates) {
            cancelled();
            UnderlayFiles.requireChild(root,archive);
            try (java.util.zip.ZipFile zip=new java.util.zip.ZipFile(archive)) {
                java.util.zip.ZipEntry manifest=zip.getEntry("manifest.json");
                if (manifest==null || manifest.getSize()>256*1024) continue;
                JSONObject info;
                try(InputStream input=zip.getInputStream(manifest)) {
                    info=new JSONObject(new String(UnderlayFiles.readBounded(input,256*1024),StandardCharsets.UTF_8));
                }
                if (!"nextgis-mobile-layer-data-backup".equals(info.optString("format"))
                        || info.optInt("format_version")!=2 || !receipt.layer.equals(info.optString("layer_path"))
                        || !workspace.getCanonicalPath().equals(info.optString("map_path"))
                        || !account.equals(info.optString("account_name")) || resource!=info.optLong("remote_id",-1)) continue;
                java.util.zip.ZipEntry photo=zip.getEntry("attachments/"+original+"/"+receipt.attachId);
                if (photo==null || photo.isDirectory() || photo.getSize()!=size) continue;
                File temp=child(dest,".recover-"+UUID.randomUUID());
                try {
                    long count=0;
                    MessageDigest digest=UnderlayFiles.digest();
                    try(InputStream in=zip.getInputStream(photo);FileOutputStream out=new FileOutputStream(temp)) {
                        byte[] buffer=new byte[65536];int read;
                        while ((read=in.read(buffer))!=-1) {
                            cancelled();
                            count+=read;
                            if (count>size) throw new IOException("Backup file size changed");
                            digest.update(buffer,0,read);
                            out.write(buffer,0,read);
                        }
                        out.getFD().sync();
                    }
                    if(count!=size || !hash.equals(UnderlayFiles.hex(digest.digest())))continue;
                    Files.move(temp.toPath(),child(dest,"payload.bin").toPath(),
                            StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                    return true;
                } finally {Files.deleteIfExists(temp.toPath());}
            } catch (InterruptedIOException cancelled) {throw cancelled;}
            catch (JSONException | IOException invalid) { /* Try an earlier, independently hashed copy. */ }
        }
        return false;
    }

    /** Immutable transfer input. The source photograph is never replaced by a retry. */
    public static File payloadFile(File layer,UploadOperationJournal.Entry receipt) throws IOException,JSONException {
        JSONObject snapshot=new JSONObject(receipt.payload);String expected=snapshot.getString("sha256");long length=snapshot.getLong("bytes");
        File stage=stage(layer,receipt);UnderlayFiles.directory(stage);
        File owner=child(stage,"owner.json");
        if(owner.exists())verifyOwner(stage,receipt);
        else UnderlayFiles.writeJson(owner,new JSONObject().put("operation",receipt.id).put("feature",receipt.featureId).put("attachment",receipt.attachId));
        File payload=child(stage,"payload.bin");
        if(payload.isFile()&&payload.length()==length&&expected.equals(sha256(payload)))return payload;
        if(stage.getUsableSpace()<length+16L*1024*1024)throw new IOException("Not enough space for an immutable upload snapshot");
        File original=child(folder(layer,receipt.featureId),Long.toString(receipt.attachId));
        File temporary=child(stage,".payload-"+UUID.randomUUID());
        try {
            long copied=0;MessageDigest digest=UnderlayFiles.digest();byte[] bytes=new byte[65536];
            try(InputStream input=new FileInputStream(original);FileOutputStream output=new FileOutputStream(temporary)) {
                int count;while((count=input.read(bytes))!=-1) {cancelled();copied+=count;
                    if(copied>length)throw new IOException("Attachment changed before upload");
                    output.write(bytes,0,count);digest.update(bytes,0,count);
                }
                output.getFD().sync();
            }
            if(copied!=length||!expected.equals(UnderlayFiles.hex(digest.digest())))throw new IOException("Attachment changed before upload");
            Files.move(temporary.toPath(),payload.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            return payload;
        }finally {if(temporary.exists()&&!temporary.delete())throw new IOException("Cannot remove upload snapshot staging file");}
    }
    public static AttachItem submitted(UploadOperationJournal.Entry receipt) throws JSONException {
        AttachItem item=new AttachItem();item.fromJSON(new JSONObject(receipt.payload).getJSONObject("metadata"));return item;
    }

    /** Files are forward-recoverable if the process dies before SQLite commits its ACK. */
    public static void finish(SQLiteDatabase db,File layer,String changes,String attachments,UploadOperationJournal.Entry receipt)
            throws IOException,JSONException {
        if(!db.inTransaction()||!UploadOperationJournal.ACCEPTED.equals(receipt.state)||receipt.remoteId<0)
            throw new SQLiteException("Attachment completion needs an accepted receipt and a transaction");
        JSONObject snapshot=new JSONObject(receipt.payload);String expected=snapshot.getString("sha256");
        File directory=folder(layer,receipt.featureId),stage=stage(layer,receipt);verifyOwner(stage,receipt);
        File original=child(directory,Long.toString(receipt.attachId)),target=child(directory,Long.toString(receipt.remoteId));
        JSONArray current=metadata(directory),updated=new JSONArray();JSONObject before=null,after=null;
        for(int i=0;i<current.length();i++) {
            JSONObject item=current.getJSONObject(i);String id=item.getString("id");
            if(id.equals(Long.toString(receipt.attachId))) {if(before!=null)throw new IOException("Duplicate local attachment");before=item;}
            else if(id.equals(Long.toString(receipt.remoteId))) {if(after!=null)throw new IOException("Duplicate server attachment");after=item;}
            else updated.put(item);
        }
        boolean recovered=LegacyUploadStore.contains(db,receipt.layer,receipt.id);
        boolean metadataChanged=before!=null && !new AttachItemView(before).matches(submitted(receipt));
        boolean newer=before!=null && receipt.attachId!=receipt.remoteId && original.isFile()
                && (!expected.equals(sha256(original)) || recovered && metadataChanged);
        if (!recovered && !newer && metadataChanged) {
            // A fresh caption edit follows the confirmed attachment ID. Reusing the
            // same bytes must never generate a second upload or a second association.
            java.util.List<String> pending=FeatureChanges.changedAttachmentOperationIds(
                    db,changes,receipt.featureId,receipt.attachId);
            pending.removeAll(receipt.acknowledgedChanges);
            if (pending.isEmpty())
                FeatureChanges.add(db,changes,receipt.featureId,receipt.attachId,Constants.CHANGE_OPERATION_CHANGED);
        }
        if(before!=null&&after!=null && !(newer && new AttachItemView(after).matches(submitted(receipt))))
            throw new IOException("Attachment destination already has metadata");
        if(before==null&&after==null)throw new IOException("Attachment metadata is missing");
        if(!newer && original.exists()&&!expected.equals(sha256(original)))throw new IOException("Local attachment changed after upload");
        if(target.exists()) {
            if(!target.isFile()||!expected.equals(sha256(target)))throw new IOException("Attachment destination differs from the accepted upload");
        } else {
            File immutable=child(stage,"payload.bin");
            if(!immutable.isFile()||!expected.equals(sha256(immutable)))throw new IOException("Accepted upload snapshot is unavailable");
            Files.copy(immutable.toPath(),target.toPath());
            try(RandomAccessFile output=new RandomAccessFile(target,"rw")) {output.getFD().sync();}
            if(!expected.equals(sha256(target)))throw new IOException("Attachment copy differs from the accepted upload");
        }
        JSONObject source=newer?snapshot.getJSONObject("metadata"):before!=null?before:after;
        if (newer) updated.put(before);
        JSONObject retained=new JSONObject(source.toString()).put("id",Long.toString(receipt.remoteId));updated.put(retained);
        byte[] encoded=updated.toString().getBytes(StandardCharsets.UTF_8);if(encoded.length>MAX_META)throw new IOException("Attachment metadata is too large");
        atomic(child(directory,"meta.json"),encoded);
        ContentValues row=new ContentValues();row.put(Constants.FIELD_ATTACH_ID,receipt.remoteId);
        if (newer) {
            // The accepted older file and its metadata now have the remote ID. Keep the
            // newer local file where it is. Its next attempt must use a new identity.
            long next=FeatureChanges.add(db,changes,receipt.featureId,receipt.attachId,Constants.CHANGE_OPERATION_NEW);
            if (recovered) LegacyUploadStore.follow(db,receipt.layer,changes,next,receipt.target);
        } else {
            db.update(changes,row,Constants.FIELD_FEATURE_ID+"=? AND "+Constants.FIELD_ATTACH_ID+"=? AND ("+Constants.FIELD_OPERATION+" & "+Constants.CHANGE_OPERATION_ATTACH+")!=0",
                    new String[]{Long.toString(receipt.featureId),Long.toString(receipt.attachId)});
        }
        FeatureAttachments.initialize(db,attachments);
        db.delete(attachments,Constants.FIELD_FEATURE_ID+"=? AND "+Constants.FIELD_ATTACH_ID+"=?",new String[]{Long.toString(receipt.featureId),Long.toString(receipt.remoteId)});
        AttachItem sent=submitted(receipt);
        if(FeatureAttachments.add(db,attachments,receipt.featureId,receipt.remoteId,sent.getDescription(),sent.getDisplayName(),sent.getMimetype())<0)
            throw new SQLiteException("Cannot persist accepted attachment metadata");
        // Attachment form saves use the same row journal in their own namespace.
        if (!newer) FeatureSaveJournal.changeFeatureId(db,layer.getName()+"/"+receipt.featureId+"/attach",receipt.attachId,receipt.remoteId);
        UploadOperationJournal.acknowledge(db,changes,receipt,receipt.featureId,receipt.remoteId);
    }
    private static final class AttachItemView {
        final AttachItem item=new AttachItem();
        AttachItemView(JSONObject json) throws JSONException {item.fromJSON(json);}
        boolean matches(AttachItem sent) {
            return java.util.Objects.equals(item.getDisplayName(),sent.getDisplayName())
                    && java.util.Objects.equals(item.getDescription(),sent.getDescription())
                    && java.util.Objects.equals(item.getMimetype(),sent.getMimetype());
        }
    }
    public static void complete(SQLiteDatabase db,File layer,UploadOperationJournal.Entry receipt) throws IOException {
        File stage=stage(layer,receipt);if(!stage.exists())return;
        try {
            verifyOwner(stage,receipt);
            LayerDatabaseTransaction.run(db,()->{
                UploadOperationJournal.Entry current=UploadOperationJournal.find(db,layer.getName(),receipt.id);
                if(current==null||!UploadOperationJournal.CONFIRMED.equals(current.state)||current.remoteId!=receipt.remoteId)
                    throw new SQLiteException("Upload cleanup needs a committed acknowledgement");
                try {
                    if(receipt.attachId!=receipt.remoteId) {
                        File directory=folder(layer,receipt.featureId),original=child(directory,Long.toString(receipt.attachId));
                        boolean referenced=false;
                        if(child(directory,"meta.json").isFile()) {
                            JSONArray items=metadata(directory);
                            for(int i=0;i<items.length();i++)if(Long.toString(receipt.attachId).equals(items.getJSONObject(i).getString("id")))referenced=true;
                        }
                        if(!referenced&&original.isFile()&&new JSONObject(receipt.payload).getString("sha256").equals(sha256(original))
                                &&!original.delete())throw new IOException("Cannot remove acknowledged local upload copy");
                    }
                }catch(IOException|JSONException error) {throw new SQLiteException("Upload cleanup deferred",error);}
                return null;
            });
        }catch(JSONException error) {throw new IOException("Invalid completed upload stage",error);}
        UnderlayFiles.deleteChildTree(layer,stage);
    }
}
