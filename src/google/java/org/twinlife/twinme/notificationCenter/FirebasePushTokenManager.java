/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinme.notificationCenter;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.installations.FirebaseInstallations;
import com.google.firebase.installations.FirebaseInstallationsException;
import com.google.firebase.messaging.FirebaseMessaging;

import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.ManagementService;
import org.twinlife.twinlife.util.Logger;
import org.twinlife.twinme.TwinmeContext;

import java.io.IOException;

public class FirebasePushTokenManager {
    private static final boolean DEBUG = false;
    private static final String LOG_TAG = "FirebasePushTokenManager";

    @NonNull
    public static final FirebasePushTokenManager INSTANCE = new FirebasePushTokenManager();

    private FirebasePushTokenManager() {
    }

    public void createToken(@NonNull Context context, @NonNull PushTokenConsumer consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createToken: context=" + context + " consumer=" + consumer);
        }

        try {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
                if (!task.isSuccessful()) {
                    final Exception exception = task.getException();
                    if (Logger.ERROR) {
                        Log.e(LOG_TAG, "Firebase error while getting token", exception);
                    }
                    consumer.onPushToken(toPushTokenError(exception), null);
                    return;
                }

                // Get new Instance ID token
                final String pushNotificationToken = task.getResult();
                if (pushNotificationToken == null || pushNotificationToken.trim().isEmpty()) {
                    consumer.onPushToken(PushTokenError.EMPTY_TOKEN, null);
                    return;
                }

                consumer.onPushToken(PushTokenError.SUCCESS, pushNotificationToken);
            });
        } catch (Exception exception) {
            // Exceptions can be raised because we cannot trust FCM.
            if (Logger.ERROR) {
                Log.e(LOG_TAG, "Firebase exception while creating token", exception);
            }
            consumer.onPushToken(PushTokenError.PROVIDER_ERROR, null);
        }
    }

    public void deleteToken(@NonNull Context context, @NonNull TwinmeContext.Consumer<ErrorCode> consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteToken: context=" + context + " consumer=" + consumer);
        }

        FirebaseMessaging.getInstance().deleteToken().addOnCompleteListener(task -> {
            ErrorCode errorCode;
            Exception deleteException = task.getException();
            if (!task.isSuccessful() || deleteException != null) {
                Log.e(LOG_TAG, "Firebase error while deleting token", deleteException);
                errorCode = ErrorCode.LIBRARY_ERROR;
            } else {
                if (DEBUG) {
                    Log.d(LOG_TAG, "Firebase token deleted");
                }
                errorCode = ErrorCode.SUCCESS;
            }

            consumer.accept(errorCode);
        });
    }

    public void deleteInstallation(@NonNull TwinmeContext.Consumer<ErrorCode> consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteInstallation: consumer=" + consumer);
        }

        try {
            FirebaseInstallations.getInstance().delete().addOnCompleteListener(task -> {
                if (DEBUG) {
                    Log.d(LOG_TAG, "Firebase installation is deleted");
                }

                consumer.accept(ErrorCode.SUCCESS);
            });

        } catch (Exception exception) {
            // Exceptions can be raised because we cannot trust FCM.
            Log.w(LOG_TAG, "Firebase error while deleting installation", exception);

            consumer.accept(ErrorCode.LIBRARY_ERROR);
        }
    }

    @NonNull
    public String getPushProvider() {
        return ManagementService.PUSH_NOTIFICATION_FIREBASE_VARIANT;
    }

    /**
     * Classify the exception reported by FirebaseMessaging.getToken().
     * FCM reports its errors through an IOException whose message is the error name, and the
     * Firebase Installations errors through a FirebaseInstallationsException.
     * FirebaseMessaging wraps them as IOException(ExecutionException(cause)): the outer IOException
     * only holds the description of its cause, the error name is in the innermost IOException.
     *
     * @param exception the exception reported by the task (may be null).
     * @return the push token error.
     */
    @NonNull
    private static PushTokenError toPushTokenError(@Nullable Throwable exception) {
        if (DEBUG) {
            Log.d(LOG_TAG, "toPushTokenError: exception=" + exception);
        }

        // Look for the innermost IOException, the first FirebaseInstallationsException takes precedence.
        Throwable cause = null;
        for (Throwable throwable = exception; throwable != null; throwable = throwable.getCause()) {
            if (throwable instanceof FirebaseInstallationsException) {
                cause = throwable;
                break;
            }
            if (throwable instanceof IOException) {
                cause = throwable;
            }
        }
        if (cause == null) {

            return PushTokenError.UNKNOWN_ERROR;
        }

        if (cause instanceof FirebaseInstallationsException) {
            // UNAVAILABLE (network) and TOO_MANY_REQUESTS (throttled) are retried by the next request.
            final FirebaseInstallationsException.Status status = ((FirebaseInstallationsException) cause).getStatus();

            return status == FirebaseInstallationsException.Status.BAD_CONFIG
                    ? PushTokenError.FIS_BAD_CONFIG : PushTokenError.FIS_UNAVAILABLE;
        }

        // The FCM error names are always reported with a plain IOException:
        // a subclass (UnknownHostException, SocketTimeoutException, ...) is a real I/O failure.
        final String message = cause.getMessage();
        if (cause.getClass() != IOException.class || message == null) {

            return PushTokenError.IO_ERROR;
        }

        if (cause.getCause() != null) {
            // The FirebaseMessaging wrapper around a failure which is not an IOException.
            return PushTokenError.UNKNOWN_ERROR;
        }

        // Defined by firebase-messaging (GmsRpc) and play-services-cloud-messaging (Rpc).
        switch (message) {
            case "SERVICE_NOT_AVAILABLE":
                return PushTokenError.SERVICE_NOT_AVAILABLE;

            case "TIMEOUT":
                return PushTokenError.TIMEOUT;

            case "INTERNAL_SERVER_ERROR":
            case "InternalServerError":
                return PushTokenError.INTERNAL_SERVER_ERROR;

            case "INSTANCE_ID_RESET":
                return PushTokenError.INSTANCE_ID_RESET;

            case "MISSING_INSTANCEID_SERVICE":
                return PushTokenError.MISSING_INSTANCEID_SERVICE;

            // Forwarded verbatim from GmsCore (not defined by the SDK).
            case "TOO_MANY_REGISTRATIONS":
                return PushTokenError.TOO_MANY_REGISTRATIONS;

            case "AUTHENTICATION_FAILED":
                return PushTokenError.AUTHENTICATION_FAILED;

            case "FIS_AUTH_ERROR":
                return PushTokenError.FIS_AUTH_ERROR;

            default:
                // An error name forwarded by GmsCore that we don't know: report it, it may be permanent.
                return PushTokenError.UNKNOWN_FCM_ERROR;
        }
    }
}
