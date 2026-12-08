package com.strangerspace.ads;

import com.strangerspace.common.ApiException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Poster files on local disk. The format is decided from the file's leading bytes, never from its name or the
 * client-declared content type, and only the image header is parsed (no decoding of untrusted pixel data).
 */
@Service
public class AdAssetStore {

    private static final Pattern KEY = Pattern.compile("^[a-f0-9]{32}\\.(png|jpg|gif|webp)$");
    private static final int MAX_DIMENSION = 8000;

    private final Path root;
    private final long maxBytes;
    private final SecureRandom random = new SecureRandom();

    public AdAssetStore(AdsProperties properties) {
        this.root = Path.of(properties.getStorageDir()).toAbsolutePath().normalize();
        this.maxBytes = properties.getMaxUploadBytes();
    }

    public record StoredImage(String key, String contentType, int width, int height) {
    }

    record ImageInfo(String extension, String contentType, int width, int height) {
    }

    public StoredImage store(InputStream body) {
        byte[] bytes = readBounded(body);
        ImageInfo info = inspect(bytes);
        byte[] name = new byte[16];
        random.nextBytes(name);
        String key = HexFormat.of().formatHex(name) + "." + info.extension();
        try {
            Files.createDirectories(root);
            Files.write(root.resolve(key), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        return new StoredImage(key, info.contentType(), info.width(), info.height());
    }

    public byte[] read(String key) {
        Path path = resolve(key);
        try {
            return Files.readAllBytes(path);
        } catch (IOException exception) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "This poster is not available.");
        }
    }

    public void delete(String key) {
        if (key == null) {
            return;
        }
        try {
            Files.deleteIfExists(resolve(key));
        } catch (IOException | ApiException ignored) {
            // best effort; an orphaned file is harmless
        }
    }

    public static String contentTypeOf(String key) {
        if (key.endsWith(".png")) {
            return "image/png";
        }
        if (key.endsWith(".gif")) {
            return "image/gif";
        }
        if (key.endsWith(".webp")) {
            return "image/webp";
        }
        return "image/jpeg";
    }

    private Path resolve(String key) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "This poster is not available.");
        }
        return root.resolve(key);
    }

    private byte[] readBounded(InputStream body) {
        try (body) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            long total = 0;
            int read;
            while ((read = body.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "IMAGE_TOO_LARGE",
                            "Posters must be " + (maxBytes / (1024 * 1024)) + " MB or smaller.");
                }
                out.write(buffer, 0, read);
            }
            if (total == 0) {
                throw invalid();
            }
            return out.toByteArray();
        } catch (IOException exception) {
            throw invalid();
        }
    }

    static ImageInfo inspect(byte[] b) {
        ImageInfo info;
        if (b.length >= 24 && u8(b, 0) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'
                && b[12] == 'I' && b[13] == 'H' && b[14] == 'D' && b[15] == 'R') {
            info = new ImageInfo("png", "image/png", be32(b, 16), be32(b, 20));
        } else if (b.length >= 10 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8'
                && (b[4] == '7' || b[4] == '9') && b[5] == 'a') {
            info = new ImageInfo("gif", "image/gif", le16(b, 6), le16(b, 8));
        } else if (b.length >= 30 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            info = webp(b);
        } else if (b.length >= 4 && u8(b, 0) == 0xFF && u8(b, 1) == 0xD8 && u8(b, 2) == 0xFF) {
            info = jpeg(b);
        } else {
            throw invalid();
        }
        if (info.width() < 1 || info.height() < 1 || info.width() > MAX_DIMENSION || info.height() > MAX_DIMENSION) {
            throw invalid();
        }
        return info;
    }

    private static ImageInfo webp(byte[] b) {
        String chunk = new String(b, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
        return switch (chunk) {
            case "VP8 " -> new ImageInfo("webp", "image/webp", le16(b, 26) & 0x3FFF, le16(b, 28) & 0x3FFF);
            case "VP8L" -> {
                int bits = u8(b, 21) | (u8(b, 22) << 8) | (u8(b, 23) << 16) | (u8(b, 24) << 24);
                yield new ImageInfo("webp", "image/webp", (bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1);
            }
            case "VP8X" -> new ImageInfo("webp", "image/webp", le24(b, 24) + 1, le24(b, 27) + 1);
            default -> throw invalid();
        };
    }

    private static ImageInfo jpeg(byte[] b) {
        int i = 2;
        while (i + 9 < b.length) {
            if (u8(b, i) != 0xFF) {
                i++;
                continue;
            }
            int marker = u8(b, i + 1);
            if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7) || marker == 0xFF) {
                i++;
                continue;
            }
            int length = (u8(b, i + 2) << 8) | u8(b, i + 3);
            boolean frame = marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
            if (frame) {
                int height = (u8(b, i + 5) << 8) | u8(b, i + 6);
                int width = (u8(b, i + 7) << 8) | u8(b, i + 8);
                return new ImageInfo("jpg", "image/jpeg", width, height);
            }
            if (length < 2) {
                break;
            }
            i += 2 + length;
        }
        throw invalid();
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "Upload a PNG, JPEG, WebP or GIF image.");
    }

    private static int u8(byte[] b, int i) {
        return b[i] & 0xFF;
    }

    private static int be32(byte[] b, int i) {
        return (u8(b, i) << 24) | (u8(b, i + 1) << 16) | (u8(b, i + 2) << 8) | u8(b, i + 3);
    }

    private static int le16(byte[] b, int i) {
        return u8(b, i) | (u8(b, i + 1) << 8);
    }

    private static int le24(byte[] b, int i) {
        return u8(b, i) | (u8(b, i + 1) << 8) | (u8(b, i + 2) << 16);
    }
}
