package com.campusgrid.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Fast, lightweight Blender binary file header prober.
 * <p>
 * A .blend file is a structured binary file with its engine version stamped
 * plainly in the first 12 bytes:
 * <ul>
 *   <li>Bytes 0-6: ASCII "BLENDER"</li>
 *   <li>Byte 7: Pointer size ('-' = 64-bit, '_' = 32-bit)</li>
 *   <li>Byte 8: Endianness ('v' = little-endian, 'V' = big-endian)</li>
 *   <li>Bytes 9-11: 3-character version number (e.g. "340" -> 3.4.0, "420" -> 4.2.0, "404" -> 4.0.4, "521" -> 5.2.1)</li>
 * </ul>
 * Also supports extended modern format headers (e.g. "BLENDER17-01v0501" -> 5.1.0)
 * and gzip-compressed headers without spawning Blender processes.
 */
public class BlenderVersionDetector {

    private static final byte[] BLENDER_MAGIC = "BLENDER".getBytes(StandardCharsets.US_ASCII);
    private static final Pattern EXTENDED_VER_PATTERN = Pattern.compile("[vV](\\d{2})(\\d{2})");

    /**
     * Detects the Blender version from a local .blend file.
     * Reads only the first 12 to 24 bytes of the file for near-instant execution.
     *
     * @param blendFile The .blend file to probe.
     * @return Formatted version string (e.g. "4.2.0", "4.0.4", "3.4.0"), or "Unknown".
     */
    public static String detectVersion(File blendFile) {
        if (blendFile == null || !blendFile.exists() || blendFile.length() < 12) {
            return "Unknown";
        }
        try (FileInputStream fis = new FileInputStream(blendFile)) {
            return detectVersion(fis);
        } catch (Exception e) {
            return "Unknown";
        }
    }

    /**
     * Detects the Blender version from raw in-memory .blend file bytes.
     *
     * @param blendFileBytes The binary file content.
     * @return Formatted version string, or "Unknown".
     */
    public static String detectVersion(byte[] blendFileBytes) {
        if (blendFileBytes == null || blendFileBytes.length < 12) {
            return "Unknown";
        }
        try (ByteArrayInputStream bais = new ByteArrayInputStream(blendFileBytes)) {
            return detectVersion(bais);
        } catch (Exception e) {
            return "Unknown";
        }
    }

    /**
     * Reads and parses the first 12 to 24 bytes from an input stream.
     *
     * @param in InputStream containing .blend file data.
     * @return Formatted version string (e.g. "4.2.0", "3.4.0"), or "Unknown".
     */
    public static String detectVersion(InputStream in) {
        if (in == null) return "Unknown";
        try {
            byte[] header = new byte[24];
            int read = readFully(in, header);
            if (read < 12) return "Unknown";

            // Check if GZIP compressed (.blend files can optionally be gzip-compressed)
            if (header[0] == (byte) 0x1F && header[1] == (byte) 0x8B) {
                ByteArrayOutputStream decompressed = new ByteArrayOutputStream(24);
                try (ByteArrayInputStream bais = new ByteArrayInputStream(header);
                     GZIPInputStream gzis = new GZIPInputStream(bais)) {
                    byte[] buf = new byte[24];
                    int gzRead = gzis.read(buf);
                    if (gzRead >= 12) {
                        return parseHeaderBytes(buf, gzRead);
                    }
                } catch (Exception ignored) {}
            }

            return parseHeaderBytes(header, read);
        } catch (Exception e) {
            return "Unknown";
        }
    }

    private static String parseHeaderBytes(byte[] header, int length) {
        if (length < 12) return "Unknown";

        // Check magic "BLENDER" (bytes 0-6)
        boolean hasMagic = true;
        for (int i = 0; i < BLENDER_MAGIC.length; i++) {
            if (header[i] != BLENDER_MAGIC[i]) {
                hasMagic = false;
                break;
            }
        }

        if (!hasMagic) {
            return "Unknown";
        }

        // Case 1: Standard 12-byte header (Bytes 0-6: BLENDER, 7: pointer, 8: endian, 9-11: 3-digit version)
        char b9 = (char) header[9];
        char b10 = (char) header[10];
        char b11 = (char) header[11];

        if (Character.isDigit(b9) && Character.isDigit(b10) && Character.isDigit(b11)) {
            int major = b9 - '0';
            int minor = b10 - '0';
            int patch = b11 - '0';
            return String.format("%d.%d.%d", major, minor, patch);
        }

        // Case 2: Extended header format (e.g. "BLENDER17-01v0501" -> 5.1.0)
        String headerStr = new String(header, 0, length, StandardCharsets.US_ASCII);
        Matcher matcher = EXTENDED_VER_PATTERN.matcher(headerStr);
        if (matcher.find()) {
            try {
                int maj = Integer.parseInt(matcher.group(1));
                int min = Integer.parseInt(matcher.group(2));
                return String.format("%d.%d.0", maj, min);
            } catch (Exception ignored) {}
        }

        return "Unknown";
    }

    /**
     * Helper to reliably read required bytes from stream.
     */
    private static int readFully(InputStream in, byte[] buffer) throws IOException {
        int total = 0;
        while (total < buffer.length) {
            int count = in.read(buffer, total, buffer.length - total);
            if (count < 0) break;
            total += count;
        }
        return total;
    }

    /**
     * Compares installed Blender version against required Blender version.
     * Blender files are forward/backward compatible between matching major releases,
     * and newer Blender versions can always open older .blend files.
     *
     * @param installedVersion e.g. "5.2.1", "4.2.0"
     * @param requiredVersion e.g. "4.0.4", "4.2.0"
     * @return true if compatible, false if incompatible or uninstalled.
     */
    public static boolean isCompatible(String installedVersion, String requiredVersion) {
        if (installedVersion == null || installedVersion.isEmpty() || "Unknown".equalsIgnoreCase(installedVersion)) {
            return false;
        }
        if (requiredVersion == null || requiredVersion.isEmpty() || "Unknown".equalsIgnoreCase(requiredVersion)) {
            return true; // No specific constraint
        }

        int[] inst = parseVersionNumbers(installedVersion);
        int[] req = parseVersionNumbers(requiredVersion);

        if (inst == null || req == null) {
            // Fallback to major string prefix check
            return installedVersion.startsWith(requiredVersion.substring(0, Math.min(2, requiredVersion.length())));
        }

        // Rule: Installed version must be >= Required version, OR within the same major version family
        if (inst[0] > req[0]) {
            return true; // Newer major version can open older files
        } else if (inst[0] == req[0]) {
            return inst[1] >= req[1]; // Within same major version, minor must be >= required
        } else {
            return false; // Older major version cannot reliably render files from newer major version
        }
    }

    private static int[] parseVersionNumbers(String ver) {
        try {
            String[] parts = ver.replaceAll("[^0-9.]", "").split("\\.");
            int major = parts.length > 0 ? Integer.parseInt(parts[0]) : 0;
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            int patch = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
            return new int[]{major, minor, patch};
        } catch (Exception e) {
            return null;
        }
    }
}
