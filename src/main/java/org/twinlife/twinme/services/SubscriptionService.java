/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Fabrice Trescartes (Fabrice.Trescartes@twin.life)
 */

package org.twinlife.twinme.services;

import android.graphics.Bitmap;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.AccountService;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.ImageId;
import org.twinlife.twinlife.ImageService;
import org.twinlife.twinlife.TwincodeOutbound;
import org.twinlife.twinme.TwinmeContext;
import org.twinlife.twinme.ui.TwinmeActivity;

import java.util.UUID;

public class SubscriptionService extends AbstractTwinmeService {
    private static final String LOG_TAG = "SubscriptionService";
    private static final boolean DEBUG = false;

    private static final int GET_CURRENT_SUBSCRIPTION = 1;
    private static final int GET_CURRENT_SUBSCRIPTION_DONE = 1 << 1;
    private static final int GET_SUBSCRIPTION_TWINCODE = 1 << 2;
    private static final int GET_SUBSCRIPTION_TWINCODE_DONE = 1 << 3;
    private static final int GET_SUBSCRIPTION_IMAGE = 1 << 4;
    private static final int GET_SUBSCRIPTION_IMAGE_DONE = 1 << 5;
    private static final int CANCEL_SUBSCRIPTION = 1 << 6;
    private static final int CANCEL_SUBSCRIPTION_DONE = 1 << 7;

    public interface Observer extends AbstractTwinmeService.Observer {

        void onGetCurrentSubscription(@NonNull ErrorCode errorCode, @Nullable AccountService.Subscription subscription);

        void onCancelSubscription(@NonNull ErrorCode errorCode, @Nullable AccountService.Subscription subscription);

        void onGetSubscriptionImage(@NonNull Bitmap image);
    }

    @Nullable
    private Observer mObserver;
    private int mState = 0;
    private int mWork = 0;
    @Nullable
    private UUID mSubscriptionTwincodeId;
    @Nullable
    private ImageId mSubscriptionImageId;
    @Nullable
    private String mPurchaseToken;

    public SubscriptionService(@NonNull TwinmeActivity activity, @NonNull TwinmeContext twinmeContext, @NonNull Observer observer) {
        super(LOG_TAG, activity, twinmeContext, observer);
        if (DEBUG) {
            Log.d(LOG_TAG, "SubscriptionService: activity=" + activity + " twinmeContext=" + twinmeContext + " observer=" + observer);
        }

        mObserver = observer;
        mTwinmeContextObserver = new TwinmeContextObserver();
        mTwinmeContext.setObserver(mTwinmeContextObserver);
    }

    public void getCurrentSubscription() {
        if (DEBUG) {
            Log.d(LOG_TAG, "getCurrentSubscription");
        }

        mWork = GET_CURRENT_SUBSCRIPTION;
        mState &= ~(GET_CURRENT_SUBSCRIPTION | GET_CURRENT_SUBSCRIPTION_DONE);
        showProgressIndicator();
        startOperation();
    }

    public void getSubscriptionImage(@NonNull final UUID twincodeId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getSubscriptionImage: twincodeId=" + twincodeId);
        }

        mSubscriptionTwincodeId = twincodeId;
        mSubscriptionImageId = null;
        mState &= ~(GET_SUBSCRIPTION_TWINCODE | GET_SUBSCRIPTION_TWINCODE_DONE | GET_SUBSCRIPTION_IMAGE | GET_SUBSCRIPTION_IMAGE_DONE);
        startOperation();
    }

    public void cancelFeature(@NonNull final String purchaseToken) {
        if (DEBUG) {
            Log.d(LOG_TAG, "cancelFeature: purchaseToken=" + purchaseToken);
        }

        mPurchaseToken = purchaseToken;
        mWork = CANCEL_SUBSCRIPTION;
        mState &= ~(CANCEL_SUBSCRIPTION | CANCEL_SUBSCRIPTION_DONE);
        showProgressIndicator();
        startOperation();
    }

    @Override
    public void dispose() {
        if (DEBUG) {
            Log.d(LOG_TAG, "dispose");
        }

        mObserver = null;
        super.dispose();
    }

    //
    // Private methods
    //

    @Override
    protected void onTwinlifeReady() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onTwinlifeReady");
        }

        super.onTwinlifeReady();
    }

    @Override
    protected void onTwinlifeOnline() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onTwinlifeOnline");
        }

        if (mRestarted) {
            if ((mState & GET_SUBSCRIPTION_TWINCODE_DONE) == 0 && (mState & GET_SUBSCRIPTION_TWINCODE) != 0) {
                mState &= ~GET_SUBSCRIPTION_TWINCODE;
            }
            if ((mState & GET_SUBSCRIPTION_IMAGE_DONE) == 0 && (mState & GET_SUBSCRIPTION_IMAGE) != 0) {
                mState &= ~GET_SUBSCRIPTION_IMAGE;
            }
            if ((mState & GET_CURRENT_SUBSCRIPTION_DONE) == 0 && (mState & GET_CURRENT_SUBSCRIPTION) != 0) {
                mState &= ~GET_CURRENT_SUBSCRIPTION;
            }
            if ((mState & CANCEL_SUBSCRIPTION_DONE) == 0 && (mState & CANCEL_SUBSCRIPTION) != 0) {
                mState &= ~CANCEL_SUBSCRIPTION;
            }
        }
        super.onTwinlifeOnline();
    }

    @Override
    protected void onOperation() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onOperation");
        }

        if (!mIsTwinlifeReady) {
            return;
        }

        if (mSubscriptionTwincodeId != null) {
            if ((mState & GET_SUBSCRIPTION_TWINCODE) == 0) {
                mState |= GET_SUBSCRIPTION_TWINCODE;
                mTwinmeContext.getTwincodeOutboundService().getTwincode(mSubscriptionTwincodeId, 0, this::onGetSubscriptionTwincode);
                return;
            }
            if ((mState & GET_SUBSCRIPTION_TWINCODE_DONE) == 0) {
                return;
            }
        }

        if (mSubscriptionImageId != null) {
            if ((mState & GET_SUBSCRIPTION_IMAGE) == 0) {
                mState |= GET_SUBSCRIPTION_IMAGE;
                mTwinmeContext.getImageService().getImageFromServer(mSubscriptionImageId, ImageService.Kind.THUMBNAIL, this::onGetSubscriptionImage);
                return;
            }
            if ((mState & GET_SUBSCRIPTION_IMAGE_DONE) == 0) {
                return;
            }
        }

        if ((mWork & GET_CURRENT_SUBSCRIPTION) != 0) {
            if ((mState & GET_CURRENT_SUBSCRIPTION) == 0) {
                mState |= GET_CURRENT_SUBSCRIPTION;
                mTwinmeContext.getAccountService().getCurrentSubscription(this::onGetCurrentSubscription);
                return;
            }

            if ((mState & GET_CURRENT_SUBSCRIPTION_DONE) == 0) {
                return;
            }
        }

        if ((mWork & CANCEL_SUBSCRIPTION) != 0 && mPurchaseToken != null) {
            if ((mState & CANCEL_SUBSCRIPTION) == 0) {
                mState |= CANCEL_SUBSCRIPTION;
                mTwinmeContext.getAccountService().cancelFeature(AccountService.MerchantIdentification.MERCHANT_EXTERNAL, mPurchaseToken, "", this::onCancelFeature);
                return;
            }
            if ((mState & CANCEL_SUBSCRIPTION_DONE) == 0) {
                return;
            }
        }

        // Nothing more to do, we can hide the progress indicator.
        hideProgressIndicator();
    }

    private void onGetSubscriptionTwincode(@NonNull final ErrorCode errorCode,
                                           @Nullable final TwincodeOutbound twincode) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onGetSubscriptionTwincode: errorCode=" + errorCode + " twincode=" + twincode);
        }

        if (errorCode == ErrorCode.TWINLIFE_OFFLINE) {
            mRestarted = true;
            return;
        }

        mState |= GET_SUBSCRIPTION_TWINCODE_DONE;
        if (twincode != null && twincode.getAvatarId() != null) {
            mSubscriptionImageId = twincode.getAvatarId();
            final Bitmap cachedImage = mTwinmeContext.getImageService().getCachedImage(mSubscriptionImageId, ImageService.Kind.THUMBNAIL);
            if (cachedImage != null) {
                mState |= GET_SUBSCRIPTION_IMAGE | GET_SUBSCRIPTION_IMAGE_DONE;
                runOnUiThread(() -> {
                    if (mObserver != null) {
                        mObserver.onGetSubscriptionImage(cachedImage);
                    }
                });
            }
        }
        onOperation();
    }

    private void onGetSubscriptionImage(@NonNull final ErrorCode errorCode, @Nullable final Bitmap image) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onGetSubscriptionImage: errorCode=" + errorCode + " image=" + image);
        }

        if (errorCode == ErrorCode.TWINLIFE_OFFLINE) {
            mRestarted = true;
            return;
        }

        mState |= GET_SUBSCRIPTION_IMAGE_DONE;
        if (image != null) {
            runOnUiThread(() -> {
                if (mObserver != null) {
                    mObserver.onGetSubscriptionImage(image);
                }
            });
        }
        onOperation();
    }

    private void onGetCurrentSubscription(@NonNull ErrorCode errorCode, @Nullable AccountService.Subscription subscription) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onGetCurrentSubscription errorCode=" + errorCode + " subscription=" + subscription);
        }

        if (errorCode == ErrorCode.TWINLIFE_OFFLINE) {
            mRestarted = true;
            return;
        }

        mState |= GET_CURRENT_SUBSCRIPTION_DONE;
        runOnUiThread(() -> {
            if (mObserver != null) {
                mObserver.onGetCurrentSubscription(errorCode, subscription);
            }
        });
        onOperation();
    }

    private void onCancelFeature(@NonNull ErrorCode errorCode, @Nullable AccountService.Subscription subscription) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onCancelFeature errorCode=" + errorCode + " subscription=" + subscription);
        }

        if (errorCode == ErrorCode.TWINLIFE_OFFLINE) {
            mRestarted = true;
            return;
        }

        mState |= CANCEL_SUBSCRIPTION_DONE;
        runOnUiThread(() -> {
            if (mObserver != null) {
                mObserver.onCancelSubscription(errorCode, subscription);
            }
        });
        onOperation();
    }

    @Override
    protected void onError(int operationId, ErrorCode errorCode, @Nullable String errorParameter) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onError: operationId=" + operationId + " errorCode=" + errorCode + " errorParameter=" + errorParameter);
        }

        // Wait for reconnection
        if (errorCode == ErrorCode.TWINLIFE_OFFLINE) {
            mRestarted = true;

            return;
        }

        super.onError(operationId, errorCode, errorParameter);
    }
}
