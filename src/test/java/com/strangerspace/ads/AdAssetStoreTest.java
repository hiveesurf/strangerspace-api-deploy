package com.strangerspace.ads;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.strangerspace.common.ApiException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AdAssetStoreTest {

    @TempDir
    Path dir;

    @Test
    void readsDimensionsFromEachSupportedFormat() {
        assertEquals(new AdAssetStore.ImageInfo("png", "image/png", 1200, 300), AdAssetStore.inspect(png(1200, 300)));
        assertEquals(new AdAssetStore.ImageInfo("gif", "image/gif", 640, 160), AdAssetStore.inspect(gif(640, 160)));
        assertEquals(new AdAssetStore.ImageInfo("jpg", "image/jpeg", 800, 200), AdAssetStore.inspect(jpeg(800, 200)));
        assertEquals(new AdAssetStore.ImageInfo("webp", "image/webp", 1000, 250), AdAssetStore.inspect(webpExtended(1000, 250)));
    }

    @Test
    void rejectsFilesThatAreNotImagesWhateverTheyClaimToBe() {
        assertThrows(ApiException.class, () -> AdAssetStore.inspect("<svg onload=alert(1)>".getBytes(StandardCharsets.UTF_8)));
        assertThrows(ApiException.class, () -> AdAssetStore.inspect("GIF89a".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(ApiException.class, () -> AdAssetStore.inspect(png(0, 10)), "zero-sized images are invalid");
        assertThrows(ApiException.class, () -> AdAssetStore.inspect(png(20_000, 10)), "absurd dimensions are rejected");
    }

    @Test
    void storesUnderARandomNameAndEnforcesTheSizeLimit() {
        AdsProperties properties = new AdsProperties();
        properties.setStorageDir(dir.toString());
        properties.setMaxUploadBytes(4096);
        AdAssetStore store = new AdAssetStore(properties);

        byte[] image = png(400, 100);
        AdAssetStore.StoredImage stored = store.store(new ByteArrayInputStream(image));
        assertTrue(stored.key().matches("^[a-f0-9]{32}\\.png$"));
        assertArrayEquals(image, store.read(stored.key()));

        ApiException tooLarge = assertThrows(ApiException.class, () -> store.store(new ByteArrayInputStream(new byte[5000])));
        assertEquals(413, tooLarge.status().value());
        assertThrows(ApiException.class, () -> store.read("../../etc/passwd"), "keys outside the generated pattern are refused");

        store.delete(stored.key());
        assertTrue(Files.notExists(dir.resolve(stored.key())));
    }

    static byte[] png(int width, int height) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'});
        byte[] ihdr = ByteBuffer.allocate(13).putInt(width).putInt(height).put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0).array();
        writeChunk(out, "IHDR", ihdr);
        writeChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void writeChunk(ByteArrayOutputStream out, String type, byte[] data) {
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        out.writeBytes(ByteBuffer.allocate(4).putInt(data.length).array());
        out.writeBytes(typeBytes);
        out.writeBytes(data);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        out.writeBytes(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
    }

    private static byte[] gif(int width, int height) {
        return new byte[]{'G', 'I', 'F', '8', '9', 'a', (byte) width, (byte) (width >> 8), (byte) height, (byte) (height >> 8), 0, 0, 0};
    }

    private static byte[] jpeg(int width, int height) {
        return new byte[]{
                (byte) 0xFF, (byte) 0xD8,
                (byte) 0xFF, (byte) 0xE0, 0x00, 0x04, 0x00, 0x00,
                (byte) 0xFF, (byte) 0xC0, 0x00, 0x11, 0x08,
                (byte) (height >> 8), (byte) height, (byte) (width >> 8), (byte) width,
                0x03, 0x01, 0x22, 0x00, 0x02, 0x11, 0x01, 0x03, 0x11, 0x01,
                (byte) 0xFF, (byte) 0xD9
        };
    }

    private static byte[] webpExtended(int width, int height) {
        byte[] bytes = new byte[30];
        System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, bytes, 0, 4);
        System.arraycopy("WEBP".getBytes(StandardCharsets.US_ASCII), 0, bytes, 8, 4);
        System.arraycopy("VP8X".getBytes(StandardCharsets.US_ASCII), 0, bytes, 12, 4);
        int w = width - 1;
        int h = height - 1;
        bytes[24] = (byte) w;
        bytes[25] = (byte) (w >> 8);
        bytes[26] = (byte) (w >> 16);
        bytes[27] = (byte) h;
        bytes[28] = (byte) (h >> 8);
        bytes[29] = (byte) (h >> 16);
        return bytes;
    }
}
