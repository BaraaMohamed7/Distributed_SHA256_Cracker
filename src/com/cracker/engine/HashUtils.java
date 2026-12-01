package com.cracker.engine;

import java.util.Arrays;
import java.util.HexFormat;

public final class HashUtils {

    private static final HexFormat HEX = HexFormat.of();
    public static final int SHA256_BYTES = 32;
    public static final int SHA256_HEX_LENGTH = 64;

    private HashUtils() {
        // Utility class
    }

    /**
     * Converts a 64-character hex SHA-256 string into a 32-byte array.
     * Call this ONCE before starting the search loop.
     */
    public static byte[] hexToBytes(String hex) {
        if (hex == null || hex.length() != SHA256_HEX_LENGTH) {
            throw new IllegalArgumentException(
                "Invalid SHA-256 hex string: expected " + SHA256_HEX_LENGTH + " characters."
            );
        }
        return HEX.parseHex(hex.trim());
    }

    /**
     * Converts a 32-byte hash back to a lowercase hex string (useful for tests/logging).
     */
    public static String bytesToHex(byte[] bytes) {
        if (bytes == null || bytes.length != SHA256_BYTES) {
            throw new IllegalArgumentException(
                "Invalid SHA-256 byte array: expected " + SHA256_BYTES + " bytes."
            );
        }
        return HEX.formatHex(bytes);
    }

    /**
     * Fast comparison between two hash byte arrays (JVM intrinsified).
     */
    public static boolean matches(byte[] computedHash, byte[] targetHash) {
        return Arrays.equals(computedHash, targetHash);
    }
}