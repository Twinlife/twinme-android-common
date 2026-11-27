/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinme.utils;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * Pinned certificate comparison used by LocalAccountMigrationActivity to authenticate the Twinme+ caller.
 */
class SigningCertificatesTest {

    private static final byte[] TWINME_PLUS_CERT = "twinme-plus-certificate".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ATTACKER_CERT = "attacker-certificate".getBytes(StandardCharsets.UTF_8);

    private static final String PLACEHOLDER = "TODO-google-play-app-signing-cert-sha256";
    private static final String[] PINNED = { PLACEHOLDER, sha256Hex(TWINME_PLUS_CERT) };

    @Test
    void acceptsPinnedSigner() {
        assertTrue(SigningCertificates.isTrustedSigner(new byte[][] { TWINME_PLUS_CERT }, PINNED));
    }

    @Test
    void acceptsUppercasePin() {
        final String[] pinned = { sha256Hex(TWINME_PLUS_CERT).toUpperCase(Locale.ROOT) };
        assertTrue(SigningCertificates.isTrustedSigner(new byte[][] { TWINME_PLUS_CERT }, pinned));
    }

    @Test
    void rejectsMismatchedSigner() {
        assertFalse(SigningCertificates.isTrustedSigner(new byte[][] { ATTACKER_CERT }, PINNED));
    }

    @Test
    void rejectsMultipleSigners() {
        assertFalse(SigningCertificates.isTrustedSigner(new byte[][] { TWINME_PLUS_CERT, ATTACKER_CERT }, PINNED));
        assertFalse(SigningCertificates.isTrustedSigner(new byte[][] { ATTACKER_CERT, TWINME_PLUS_CERT }, PINNED));
    }

    @Test
    void rejectsMissingPackage() {
        assertFalse(SigningCertificates.isTrustedSigner(null, PINNED));
        assertFalse(SigningCertificates.isTrustedSigner(new byte[0][], PINNED));
        assertFalse(SigningCertificates.isTrustedSigner(new byte[][] { null }, PINNED));
    }

    @Test
    void rejectsWhenNothingIsPinned() {
        assertFalse(SigningCertificates.isTrustedSigner(new byte[][] { TWINME_PLUS_CERT }, new String[0]));
        assertFalse(SigningCertificates.isTrustedSigner(new byte[][] { TWINME_PLUS_CERT }, new String[] { PLACEHOLDER }));
    }

    @Test
    void hexToBytesDecodesDigests() {
        final byte[] digest = sha256(TWINME_PLUS_CERT);
        assertArrayEquals(digest, SigningCertificates.hexToBytes(sha256Hex(TWINME_PLUS_CERT)));
        assertArrayEquals(digest, SigningCertificates.hexToBytes(sha256Hex(TWINME_PLUS_CERT).toUpperCase(Locale.ROOT)));
    }

    @Test
    void hexToBytesRejectsInvalidInput() {
        assertNull(SigningCertificates.hexToBytes(null));
        assertNull(SigningCertificates.hexToBytes(""));
        assertNull(SigningCertificates.hexToBytes(PLACEHOLDER));
        assertNull(SigningCertificates.hexToBytes(sha256Hex(TWINME_PLUS_CERT).substring(2)));
        assertNull(SigningCertificates.hexToBytes(sha256Hex(TWINME_PLUS_CERT).replace('a', 'g').replace('0', 'z')));
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String sha256Hex(byte[] data) {
        final StringBuilder builder = new StringBuilder();
        for (byte b : sha256(data)) {
            builder.append(String.format(Locale.ROOT, "%02x", b));
        }
        return builder.toString();
    }
}
