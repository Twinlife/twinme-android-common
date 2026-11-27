/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinme.notificationCenter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Functional interface called with the result of a push token request.
 * The token is not null and not empty only when the error is SUCCESS.
 */
public interface PushTokenConsumer {

    void onPushToken(@NonNull PushTokenError error, @Nullable String token);
}
