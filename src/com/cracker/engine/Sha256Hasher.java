package com.cracker.engine;

import java.security.DigestException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * Thread-confined, lock-free SHA-256 hasher.
 * IMPORTANT: Each worker thread MUST create and keep its own instance.
 */
public final class Sha256Hasher {

    private final MessageDigest digest;
    private final byte[] hashBuffer;

    public Sha256Hasher() {
        try {
            this.digest = MessageDigest.getInstance("SHA-256");
            this.hashBuffer = new byte[HashUtils.SHA256_BYTES];
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available in JVM", e);
        }
    }

    /**
     * Hashes the candidate bytes and compares directly against targetHash
     * with ZERO heap allocations (reuses internal hashBuffer).
     */
    public boolean hashAndMatch(byte[] candidateBytes, byte[] targetHash) {
        try {
            digest.update(candidateBytes);
            // Writes directly into hashBuffer and automatically resets the digest
            digest.digest(hashBuffer, 0, HashUtils.SHA256_BYTES);
            return Arrays.equals(hashBuffer, targetHash);
        } catch (DigestException e) {
            throw new IllegalStateException("Failed to compute SHA-256 digest", e);
        }
    }

    /**
     * Computes and returns a fresh 32-byte SHA-256 hash (useful for unit tests).
     */
    public byte[] hash(byte[] input) {
        return digest.digest(input);
    }
}