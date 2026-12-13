/*
 * Project:  NextGIS Mobile
 * Purpose:  Mobile GIS for Android.
 * Author:   Dmitry Baryshnikov (aka Bishop), bishop.dev@gmail.com
 * Author:   NikitaFeodonit, nfeodonit@yandex.com
 * Author:   Stanislav Petriakov, becomeglory@gmail.com
 * *****************************************************************************
 * Copyright (c) 2014-2016, 2021 NextGIS, info@nextgis.com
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

package com.nextgis.maplib.util;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Log;
import com.nextgis.maplib.map.TMSLayer;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;


public class FileUtil
{
    public final static String AUTHORITY = ".easypicker.provider";

    public static boolean isIntegerParseInt(String str)
    {
        try {
            Integer.parseInt(str);
            return true;
        } catch (NumberFormatException nfe) {
            return false;
        }
    }


    public static void writeToFile(
            File filePath,
            String sData)
            throws IOException
    {
        writeToFile(filePath, sData, false);
    }

    public static void writeToFile(
            File filePath,
            String sData,
            boolean append)
            throws IOException
    {
        FileOutputStream os = new FileOutputStream(filePath, append);
        OutputStreamWriter outputStreamWriter = new OutputStreamWriter(os);
        outputStreamWriter.write(sData);
        outputStreamWriter.close();
    }


    public static String readFromFile(File filePath)
            throws IOException
    {

        String ret;

        FileInputStream inputStream = new FileInputStream(filePath);
        InputStreamReader inputStreamReader = new InputStreamReader(inputStream);
        BufferedReader bufferedReader = new BufferedReader(inputStreamReader);
        String receiveString;
        StringBuilder stringBuilder = new StringBuilder();

        while ((receiveString = bufferedReader.readLine()) != null) {
            stringBuilder.append(receiveString);
        }

        inputStream.close();
        ret = stringBuilder.toString();

        return ret;
    }


    public static synchronized void createDir(File dir) throws RuntimeException
    {
        if (dir.exists()) {
            return;
        }
        if (!dir.mkdirs()) {
            throw new RuntimeException("Can not create dir " + dir);
        }
    }


    // http://stackoverflow.com/a/30574112
    public static boolean renameAndDelete(File fileOrDirectory)
    {
        File newFile = new File(
                fileOrDirectory.getParent() + File.separator + "_" + fileOrDirectory.getName() +
                "_temp_rename");
        return fileOrDirectory.renameTo(newFile) && deleteRecursive(newFile);
    }


    public static boolean deleteRecursive(File fileOrDirectory)
    {
        boolean isOK = true;

        if (fileOrDirectory.isDirectory()) {
            for (File child : fileOrDirectory.listFiles()) {
                isOK = deleteRecursive(child) && isOK;
            }
        }

        return fileOrDirectory.delete() && isOK;
    }


    public static boolean move(
            File from,
            File to)
    {
        return copyRecursive(from, to) && deleteRecursive(from);
    }


    public static boolean copyRecursive(
            File from,
            File to)
    {
        if (from.isDirectory()) {
            if (!to.exists()) {
                if (!to.mkdir()) {
                    return false;
                }
            }

            for (String path : from.list()) {
                if (!copyRecursive(new File(from, path), new File(to, path))) {
                    return false;
                }
            }
        } else {

            try {
                InputStream in = new FileInputStream(from);
                OutputStream out = new FileOutputStream(to);
                byte[] buf = new byte[Constants.IO_BUFFER_SIZE];
                copyStream(in, out, buf, Constants.IO_BUFFER_SIZE);
                in.close();
                out.close();
            } catch (IOException e) {
                e.printStackTrace();
                return false;
            }
        }
        return true;
    }


    public static void copyStream(
            InputStream is,
            OutputStream os,
            byte[] buffer,
            int bufferSize)
            throws IOException
    {
        int len;
        while ((len = is.read(buffer, 0, bufferSize)) > 0) {
            os.write(buffer, 0, len);
        }
    }


    public static void copy(
            InputStream is,
            OutputStream os)
            throws IOException
    {
        byte[] buffer = new byte[1024];
        int bytesRead;
        while ((bytesRead = is.read(buffer)) != -1) {
            os.write(buffer, 0, bytesRead);
        }
    }


    /**
     * SAF MediaStore document ids such as {@code msf:308} are not human file names.
     */
    public static boolean isUnusableDisplayName(String name) {
        if (name == null) {
            return true;
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            return true;
        }
        return trimmed.matches("(?i)^[a-z]{2,}:\\s*\\d+$");
    }


    public static String getFileNameByUri(
            final Context context,
            Uri uri,
            String defaultName)
    {
        String fileName = defaultName;
        try {
            if (uri != null && "content".equals(uri.getScheme()) && context != null) {
                Cursor cursor = null;
                try {
                    try {
                        cursor = context.getContentResolver().query(
                                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
                    } catch (RuntimeException ignored) {
                        cursor = context.getContentResolver().query(uri, null, null, null, null);
                    }
                    if (cursor != null && cursor.moveToFirst()) {
                        int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        if (column >= 0) {
                            String value = cursor.getString(column);
                            if (!isUnusableDisplayName(value)) {
                                fileName = value;
                            }
                        }
                    }
                } finally {
                    if (cursor != null) {
                        cursor.close();
                    }
                }
            } else if (uri != null && "file".equals(uri.getScheme())) {
                String last = uri.getLastPathSegment();
                if (!isUnusableDisplayName(last)) {
                    fileName = last;
                }
            }
        } catch (Exception e) {
            Log.d(Constants.TAG, e.getLocalizedMessage());
        }
        return isUnusableDisplayName(fileName) ? defaultName : fileName;
    }


    public static String removeExtension(String filePath)
    {
        // These first few lines the same as Justin's
        File f = new File(filePath);

        // if it's a directory, don't remove the extension
        if (f.isDirectory()) {
            return filePath;
        }

        String name = f.getName();

        // Now we know it's a file - don't need to do any special hidden
        // checking or contains() checking because of:
        final int lastPeriodPos = name.lastIndexOf('.');
        if (lastPeriodPos <= 0) {
            // No period after first character - return name as it was passed in
            return filePath;
        } else {
            // Remove the last period and everything after it
            File renamed = new File(f.getParent(), name.substring(0, lastPeriodPos));
            return renamed.getPath();
        }
    }


    public static String getExtension(String filePath)
    {
        File f = new File(filePath);
        if (f.isDirectory()) {
            return "";
        }

        String name = f.getName();

        final int lastPeriodPos = name.lastIndexOf('.');
        if (lastPeriodPos <= 0) {
            return "";
        } else {
            return name.substring(lastPeriodPos + 1);
        }
    }


    public static long getDirectorySize(File dir)
    {
        long size = 0;
        if (dir == null || dir.listFiles() == null)
            return size;

        File[] files = dir.listFiles();

        for (File file : files) {
            if (file.isFile()) {
                size += file.length();
            } else {
                size += getDirectorySize(file);
            }
        }

        return size;
    }


    public static boolean isDirectoryWritable(File directory)
    {
        File toCreate = new File(directory, "hello");
        try {
            toCreate.createNewFile();
            return true;
        } catch (IOException e) {
            // It's expected we'll get a "Permission denied" exception.
        } finally {
            toCreate.delete();
        }
        return false;
    }

    public static String getPathSeparator() {
        return "/";
    }

    public static void unzipEntry(
            ZipInputStream zis,
            ZipEntry entry,
            byte[] buffer,
            File outputDir)
            throws IOException, RuntimeException
    {
        String entryName = entry.getName().replace('\\', '/');
        if (entryName.startsWith("/") || entryName.matches("^[A-Za-z]:/.*")) {
            throw new IOException("Absolute archive entry is not allowed: " + entry.getName());
        }
        String[] rawParts = entryName.split("/");
        for (String part : rawParts) {
            if ("..".equals(part)) {
                throw new IOException("Archive entry contains parent traversal: " + entry.getName());
            }
        }
        int pos = entryName.indexOf('/');

        //for backward capability where the zip has root directory named "mapnik"
        if (pos != Constants.NOT_FOUND) {
            String folderName = entryName.substring(0, pos);
            if (!isDigitsOnly(folderName)) {
                entryName = entryName.substring(pos + 1);
            }
        }

        while (entryName.startsWith("/")) {
            entryName = entryName.substring(1);
        }
        if (entryName.length() == 0) {
            return;
        }

        File outputFile = new File(outputDir, entryName);
        String outputRoot = outputDir.getCanonicalPath();
        String outputPath = outputFile.getCanonicalPath();
        if (!outputPath.startsWith(outputRoot + File.separator)) {
            throw new IOException("Archive entry escapes destination: " + entry.getName());
        }

        if (entry.isDirectory()) {
            FileUtil.createDir(outputFile);
            return;
        }

        //for prevent searching by media library
        entryName = entryName.replace(".png", TMSLayer.TILE_EXT);
        entryName = entryName.replace(".jpg", TMSLayer.TILE_EXT);
        entryName = entryName.replace(".jpeg", TMSLayer.TILE_EXT);

        if (entryName.toLowerCase().equals("mapnik.json"))
            entryName = "config.json";

        outputFile = new File(outputDir, entryName);
        outputPath = outputFile.getCanonicalPath();
        if (!outputPath.startsWith(outputRoot + File.separator)) {
            throw new IOException("Archive entry escapes destination: " + entry.getName());
        }
        if (!outputFile.getParentFile().exists()) {
            FileUtil.createDir(outputFile.getParentFile());
        }
        try (FileOutputStream fout = new FileOutputStream(outputFile)) {
            copyArchiveEntry(zis, fout, buffer);
        }
    }

    /** Inflaters can return a few hundred bytes per read. Use the caller's bounded buffer
     * to avoid thousands of tiny writes through Android external storage on cold startup. */
    static void copyArchiveEntry(InputStream input, OutputStream output, byte[] buffer) throws IOException {
        int capacity = Math.min(buffer.length, Constants.IO_BUFFER_SIZE);
        if (capacity == 0) throw new IOException("Empty archive buffer");
        int used = 0;
        for (;;) {
            int count = input.read(buffer, used, capacity - used);
            if (count < 0) break;
            if (count == 0) throw new IOException("Archive stream made no progress");
            used += count;
            if (used == capacity) {
                output.write(buffer, 0, used);
                used = 0;
            }
        }
        if (used > 0) output.write(buffer, 0, used);
    }

    private static boolean isDigitsOnly(String value) {
        if (value == null || value.length() == 0) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) < '0' || value.charAt(i) > '9') {
                return false;
            }
        }
        return true;
    }
}
