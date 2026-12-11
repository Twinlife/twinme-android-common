/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinme.notificationCenter;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;

import com.huawei.hms.aaid.HmsInstanceId;
import com.huawei.hms.aaid.constant.ErrorEnum;
import com.huawei.hms.common.ApiException;

import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.ManagementService;
import org.twinlife.twinlife.util.Logger;
import org.twinlife.twinme.TwinmeContext;

public class HuaweiPushTokenManager {
    private static final boolean DEBUG = false;
    private static final String LOG_TAG = "HuaweiPushTokenManager";

    private static final String TOKEN_SCOPE = "HCM";

    @NonNull
    public static final HuaweiPushTokenManager INSTANCE = new HuaweiPushTokenManager();

    private HuaweiPushTokenManager() {
    }

    public void createToken(@NonNull Context context, @NonNull PushTokenConsumer consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createToken: context=" + context + " consumer=" + consumer);
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            // HmsInstanceId.getToken() is a blocking call which fails with ERROR_MAIN_THREAD on the main thread:
            // only the HMS call runs on the dedicated thread, the consumer is called back on the main thread.
            final Handler handler = new Handler(Looper.getMainLooper());
            new Thread(() -> createTokenInternal(context,
                    (error, token, failure) -> handler.post(() -> consumer.onPushToken(error, token, failure))), LOG_TAG).start();
        } else {
            createTokenInternal(context, consumer);
        }
    }

    public void deleteToken(@NonNull Context context, @NonNull TwinmeContext.Consumer<ErrorCode> consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteToken: context=" + context + " consumer=" + consumer);
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            // HmsInstanceId.deleteToken() is a blocking call which fails with ERROR_MAIN_THREAD on the main thread:
            // only the HMS call runs on the dedicated thread, the consumer is called back on the main thread.
            final Handler handler = new Handler(Looper.getMainLooper());
            new Thread(() -> deleteTokenInternal(context,
                    (errorCode) -> handler.post(() -> consumer.accept(errorCode))), LOG_TAG).start();
        } else {
            deleteTokenInternal(context, consumer);
        }
    }

    public void deleteInstallation(@NonNull TwinmeContext.Consumer<ErrorCode> consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteInstallation: consumer=" + consumer);
        }
        //NOOP
    }

    @NonNull
    public String getPushProvider() {
        return ManagementService.PUSH_NOTIFICATION_HUAWEI_VARIANT;
    }

    private void createTokenInternal(@NonNull Context context, @NonNull PushTokenConsumer consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createTokenInternal: context=" + context + " consumer=" + consumer);
        }

        try {
            final String pushToken = HmsInstanceId.getInstance(context).getToken(context.getPackageName(), TOKEN_SCOPE);
            if (pushToken == null || pushToken.trim().isEmpty()) {
                // HMS may return an empty token and deliver it later through HuaweiMessagingService.onNewToken().
                consumer.onPushToken(PushTokenError.TOKEN_PENDING, null, null);
                return;
            }

            consumer.onPushToken(PushTokenError.SUCCESS, pushToken, null);
        } catch (ApiException e) {
            if (Logger.ERROR) {
                Log.e(LOG_TAG, "HMS error while getting token", e);
            }
            // The HMS status code tells the failure: it is reported with the assertion.
            consumer.onPushToken(toPushTokenError(e), null,
                    new ManagementService.PushTokenFailure(e.getClass(), null, e.getStatusCode(), 0));
        }
    }

    private void deleteTokenInternal(@NonNull Context context, @NonNull TwinmeContext.Consumer<ErrorCode> consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteTokenInternal: context=" + context + " consumer=" + consumer);
        }

        try {
            HmsInstanceId.getInstance(context).deleteToken(context.getPackageName(), TOKEN_SCOPE);
            consumer.accept(ErrorCode.SUCCESS);
        } catch (ApiException e) {
            if (Logger.ERROR) {
                Log.e(LOG_TAG, "HMS error while deleting token", e);
            }
            consumer.accept(null);
        }
    }

    /**
     * Classify the exception raised by HmsInstanceId.getToken().
     * The status code of the exception is the external code of the HMS ErrorEnum.
     *
     * @param exception the exception raised by HMS.
     * @return the push token error.
     */
    @NonNull
    private static PushTokenError toPushTokenError(@NonNull ApiException exception) {
        if (DEBUG) {
            Log.d(LOG_TAG, "toPushTokenError: exception=" + exception);
        }

        final int statusCode = exception.getStatusCode();
        if (statusCode == ErrorEnum.ERROR_NO_NETWORK.getExternalCode()) {

            return PushTokenError.IO_ERROR;
        }
        if (statusCode == ErrorEnum.ERROR_SERVICE_NOT_AVAILABLE.getExternalCode()) {

            return PushTokenError.SERVICE_NOT_AVAILABLE;
        }
        if (statusCode == ErrorEnum.ERROR_PUSH_SERVER.getExternalCode()) {

            return PushTokenError.INTERNAL_SERVER_ERROR;
        }
        if (statusCode == ErrorEnum.ERROR_EXECUTE_TIMEOUT.getExternalCode()) {

            return PushTokenError.TIMEOUT;
        }

        return PushTokenError.PROVIDER_ERROR;
    }
}
