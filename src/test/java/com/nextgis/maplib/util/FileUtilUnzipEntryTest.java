package com.nextgis.maplib.util;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FileUtilUnzipEntryTest {
    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test public void shortInflaterReadsWriteWholeBlocksAndPreserveEveryByte() throws Exception {
        byte[] source = new byte[2 * Constants.IO_BUFFER_SIZE + 713];
        new java.util.Random(230).nextBytes(source);
        ByteArrayInputStream chunks = new ByteArrayInputStream(source) {
            @Override public synchronized int read(byte[] data, int start, int count) {
                return super.read(data, start, Math.min(97, count));
            }
        };
        int[] writes = {0};
        ByteArrayOutputStream target = new ByteArrayOutputStream() {
            @Override public synchronized void write(byte[] data, int start, int count) {
                writes[0]++;
                super.write(data,start,count);
            }
        };
        FileUtil.copyArchiveEntry(chunks,target,new byte[Constants.IO_BUFFER_SIZE]);
        assertEquals(3,writes[0]);
        org.junit.Assert.assertArrayEquals(source,target.toByteArray());
    }

    @Test public void emptyAndExactBlockEntriesNeverShareTailBytes() throws Exception {
        File directory = temporaryFolder.newFolder("separate");
        byte[] buffer = new byte[1024];
        for (int count : new int[]{1024, 1025, 0, 1}) {
            String data = "x".repeat(count);
            String name = "mapnik/1/0/" + count + ".png";
            try (ZipInputStream input = entryStream(name,data)) {
                FileUtil.unzipEntry(input,input.getNextEntry(),buffer,directory);
            }
            org.junit.Assert.assertArrayEquals(data.getBytes(StandardCharsets.UTF_8),
                    Files.readAllBytes(new File(directory,"1/0/"+count+".tile").toPath()));
        }
    }

    @Test
    public void stripsLegacyRootAndKeepsOutputInsideDestination() throws Exception {
        File output = temporaryFolder.newFolder("tiles");
        ZipInputStream input = entryStream("mapnik/0/1/2.png", "tile");
        ZipEntry entry = input.getNextEntry();

        FileUtil.unzipEntry(input, entry, new byte[1024], output);

        File tile = new File(output, "0/1/2.tile");
        assertTrue(tile.isFile());
        assertEquals("tile", new String(
                Files.readAllBytes(tile.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void rejectsParentTraversal() throws Exception {
        File output = temporaryFolder.newFolder("safe");
        File escaped = new File(output.getParentFile(), "escape.txt");
        ZipInputStream input = entryStream("../escape.txt", "bad");
        ZipEntry entry = input.getNextEntry();

        boolean rejected = false;
        try {
            FileUtil.unzipEntry(input, entry, new byte[1024], output);
        } catch (IOException expected) {
            rejected = true;
        }

        assertTrue(rejected);
        assertFalse(escaped.exists());
    }

    private static ZipInputStream entryStream(String name, String value) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream output = new ZipOutputStream(bytes)) {
            output.putNextEntry(new ZipEntry(name));
            output.write(value.getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        return new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()));
    }
}
