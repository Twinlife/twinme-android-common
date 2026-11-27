/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinme.utils;

import android.annotation.SuppressLint;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Verify the signing certificate of an installed package against a list of pinned SHA-256 digests.
 * <p>
 * Used when the peer application is not signed with our own key (Twinme and Twinme+), so that
 * PackageManager.checkSignatures() cannot be used.
 */
public final class SigningCertificates {
    private static final String LOG_TAG = "SigningCertificates";
    private static final boolean DEBUG = false;

    private static final int SHA256_LENGTH = 32;

    private SigningCertificates() {
    }

    /**
     * Check that the package is installed and signed by exactly one certificate whose SHA-256 digest
     * is in the pinned list.  Any PackageManager failure is treated as a mismatch.
     *
     * @param packageManager the package manager.
     * @param packageName the package to check.
     * @param pinnedSha256Hex the SHA-256 digests of the accepted certificates, hex encoded without separators.
     * @return true if the package is signed by one of the pinned certificates.
     */
    public static boolean isTrustedPackage(@NonNull PackageManager packageManager, @NonNull String packageName,
                                           @NonNull String[] pinnedSha256Hex) {
        if (DEBUG) {
            Log.d(LOG_TAG, "isTrustedPackage packageName=" + packageName);
        }

        return isTrustedSigner(getSigningCertificates(packageManager, packageName), pinnedSha256Hex);
    }

    /**
     * Compare the DER encoded signing certificates with the pinned SHA-256 digests.
     * <p>
     * Only a single signer is accepted: a second certificate is the "fake ID" trick, and a rotated
     * key must be added to the pinned list.  A pinned value that is not a valid SHA-256 hex digest
     * (for example a placeholder) never matches.
     *
     * @param signerCertificates the DER encoded certificates of the package, null if the package is not found.
     * @param pinnedSha256Hex the SHA-256 digests of the accepted certificates, hex encoded without separators.
     * @return true if the single signer certificate matches one of the pinned digests.
     */
    public static boolean isTrustedSigner(@Nullable byte[][] signerCertificates, @NonNull String[] pinnedSha256Hex) {
        if (DEBUG) {
            Log.d(LOG_TAG, "isTrustedSigner signers=" + (signerCertificates == null ? 0 : signerCertificates.length));
        }

        if (signerCertificates == null || signerCertificates.length != 1 || signerCertificates[0] == null) {
            return false;
        }

        final byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256").digest(signerCertificates[0]);
        } catch (NoSuchAlgorithmException exception) {
            return false;
        }

        for (String hex : pinnedSha256Hex) {
            final byte[] pinned = hexToBytes(hex);
            if (pinned != null && MessageDigest.isEqual(digest, pinned)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Get the DER encoded signing certificates of an installed package.
     *
     * @param packageManager the package manager.
     * @param packageName the package to look at.
     * @return the certificates, or null if the package is not installed or the lookup failed.
     */
    @SuppressLint("PackageManagerGetSignatures")
    @Nullable
    static byte[][] getSigningCertificates(@NonNull PackageManager packageManager, @NonNull String packageName) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getSigningCertificates packageName=" + packageName);
        }

        final Signature[] signatures;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                final PackageInfo packageInfo = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES);
                final SigningInfo signingInfo = packageInfo.signingInfo;
                if (signingInfo == null) {

                    return null;
                }
                // With several signers, every certificate is returned and the caller rejects the package.
                signatures = signingInfo.getApkContentsSigners();
            } else {
                //noinspection deprecation
                final PackageInfo packageInfo = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES);
                //noinspection deprecation
                signatures = packageInfo.signatures;
            }
        } catch (PackageManager.NameNotFoundException | RuntimeException exception) {
            Log.e(LOG_TAG, "getSigningCertificates exception=" + exception);

            return null;
        }

        if (signatures == null) {

            return null;
        }
        final byte[][] result = new byte[signatures.length][];
        for (int i = 0; i < signatures.length; i++) {
            final Signature signature = signatures[i];
            result[i] = signature == null ? null : signature.toByteArray();
        }
        return result;
    }

    /**
     * Decode an SHA-256 digest from its hex representation.
     *
     * @param hex the digest, 64 hex characters without separators.
     * @return the digest bytes, or null if the string is not a valid SHA-256 hex digest.
     */
    @Nullable
    static byte[] hexToBytes(@Nullable String hex) {
        if (hex == null || hex.length() != 2 * SHA256_LENGTH) {

            return null;
        }

        final byte[] result = new byte[SHA256_LENGTH];
        for (int i = 0; i < SHA256_LENGTH; i++) {
            final int high = Character.digit(hex.charAt(2 * i), 16);
            final int low = Character.digit(hex.charAt(2 * i + 1), 16);
            if (high < 0 || low < 0) {

                return null;
            }
            result[i] = (byte) ((high << 4) | low);
        }
        return result;
    }
}
