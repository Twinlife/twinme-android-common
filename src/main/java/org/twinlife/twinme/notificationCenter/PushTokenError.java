/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinme.notificationCenter;

/**
 * Result of a push token request.
 * The code is reported with the PUSH_TOKEN assertion: values must never be changed or re-used.
 * A transient error means the push provider could not answer now (network, provider service not ready, ...),
 * the token previously registered on the server is still expected to be valid and no assertion is raised.
 */
public enum PushTokenError {
    SUCCESS(0, false),

    // Transient errors.
    SERVICE_NOT_AVAILABLE(1, true),
    TIMEOUT(2, true),
    INTERNAL_SERVER_ERROR(3, true),
    IO_ERROR(4, true),
    TOKEN_PENDING(5, true),
    INSTANCE_ID_RESET(6, true),
    FIS_UNAVAILABLE(7, true),

    // Definitive errors.
    TOO_MANY_REGISTRATIONS(10, false),
    AUTHENTICATION_FAILED(11, false),
    MISSING_INSTANCEID_SERVICE(12, false),
    FIS_AUTH_ERROR(13, false),
    EMPTY_TOKEN(14, false),
    PROVIDER_ERROR(15, false),
    UNKNOWN_ERROR(16, false),
    FIS_BAD_CONFIG(17, false),
    UNKNOWN_FCM_ERROR(18, false);

    private final int mCode;
    private final boolean mTransient;

    PushTokenError(int code, boolean isTransient) {

        mCode = code;
        mTransient = isTransient;
    }

    public int getCode() {

        return mCode;
    }

    public boolean isTransient() {

        return mTransient;
    }
}
