/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinme.services;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.Consumer;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.Filter;
import org.twinlife.twinme.TwinmeContext;
import org.twinlife.twinme.models.Authenticator;
import org.twinlife.twinme.models.AuthenticatorProtocol;
import org.twinlife.twinme.ui.TwinmeActivity;

import java.util.List;
import java.util.UUID;

/**
 * Service used by the AuthenticateActivity to accept or decline an authenticator bind or auth
 * request received from a service with the `auth::invite` or `auth::request` invocation.
 * <p>
 * When the user accepts, the challenge code entered by the user is passed to the twinme context
 * which verifies the service challenge signature, creates the authenticator and sends the
 * `auth::bind` invocation to the service.
 * <p>
 * The authenticate workflow is similar but relies on the `Authenticator` object that was
 * established and triggers the sending of `auth::response` invocation to the service.
 */
public class AuthenticateService extends AbstractTwinmeService {
    private static final String LOG_TAG = "AuthenticateService";
    private static final boolean DEBUG = false;

    private static final int CREATE_AUTHENTICATOR = 1 << 3;
    private static final int CREATE_AUTHENTICATOR_DONE = 1 << 4;
    private static final int AUTHENTICATE = 1 << 5;
    private static final int AUTHENTICATE_DONE = 1 << 6;

    public interface Observer extends AbstractTwinmeService.Observer {

        /**
         * The authenticator was created and the service was notified.
         *
         * @param authenticator the authenticator.
         */
        void onCreateAuthenticator(@NonNull Authenticator authenticator);

        /**
         * The authenticator was not created.
         *
         * @param errorCode BAD_SIGNATURE when the challenge code is wrong, ITEM_NOT_FOUND when the
         *                  bind request is unknown or has expired.
         */
        void onCreateAuthenticatorError(@NonNull ErrorCode errorCode);
    }

    @Nullable
    private Observer mObserver;
    @Nullable
    private String mChallengeCode;
    @Nullable
    private final String mAuthRequestId;
    private int mState = 0;
    private int mWork = 0;

    public AuthenticateService(@NonNull TwinmeActivity activity, @NonNull TwinmeContext twinmeContext, @NonNull Observer observer, @Nullable String authRequestId) {
        super(LOG_TAG, activity, twinmeContext, observer);
        if (DEBUG) {
            Log.d(LOG_TAG, "AuthenticateService: activity=" + activity + " twinmeContext=" + twinmeContext + " observer=" + observer);
        }

        mObserver = observer;
        mAuthRequestId = authRequestId;
        mTwinmeContextObserver = new TwinmeContextObserver();

        mTwinmeContext.setObserver(mTwinmeContextObserver);
    }

    @Override
    public void dispose() {
        if (DEBUG) {
            Log.d(LOG_TAG, "dispose");
        }

        mObserver = null;
        mChallengeCode = null;

        super.dispose();
    }

    /**
     * Get the pending bind request for the invitation.
     *
     * @param invitationId the invitation id.
     * @return the pending bind request, or null if there is none or it has expired.
     */
    @Nullable
    public AuthenticatorProtocol.Request getAuthenticateRequest(@NonNull String invitationId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getAuthenticateRequest: invitationId=" + invitationId);
        }

        return mTwinmeContext.getAuthenticateRequest(invitationId);
    }

    /**
     * Accept the bind request with the challenge code entered by the user.
     *
     * @param challengeCode the challenge code entered by the user.
     */
    public void acceptBindRequest(@NonNull String challengeCode) {
        if (DEBUG) {
            Log.d(LOG_TAG, "acceptBindRequest: challengeCode=" + challengeCode);
        }

        mChallengeCode = challengeCode;
        mState &= ~(CREATE_AUTHENTICATOR | CREATE_AUTHENTICATOR_DONE);
        mWork |= CREATE_AUTHENTICATOR;

        showProgressIndicator();
        startOperation();
    }

    /**
     * Decline the bind request.
     */
    public void declineBindRequest() {
        if (DEBUG) {
            Log.d(LOG_TAG, "declineBindRequest: mAuthRequestId=" + mAuthRequestId);
        }

        mTwinmeContext.declineAuthenticator(mAuthRequestId);
    }

    public void listAuthenticators(@NonNull Consumer<List<Authenticator>> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "listAuthenticators: complete=" + complete);
        }

        mTwinmeContext.findAuthenticators(new Filter<>(null), (List<Authenticator> list) -> {
            runOnUiThread(() -> {
                complete.onGet(ErrorCode.SUCCESS, list);
            });
        });
    }

    /**
     * Accept the authenticate request with the challenge code entered by the user.
     *
     * @param challengeCode the challenge code entered by the user.
     */
    public void acceptAuthenticateRequest(@NonNull String challengeCode) {
        if (DEBUG) {
            Log.d(LOG_TAG, "acceptAuthenticateRequest: challengeCode=" + challengeCode);
        }

        mChallengeCode = challengeCode;
        mState &= ~(AUTHENTICATE | AUTHENTICATE_DONE);
        mWork |= AUTHENTICATE;

        showProgressIndicator();
        startOperation();
    }

    //
    // Override AbstractTwinmeService methods
    //

    @Override
    protected void onOperation() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onOperation");
        }

        if (!mIsTwinlifeReady) {
            return;
        }

        final String authRequestId = mAuthRequestId;
        final String challengeCode = mChallengeCode;
        if (authRequestId == null || challengeCode == null) {
            return;
        }

        if ((mWork & CREATE_AUTHENTICATOR) != 0) {
            if ((mState & CREATE_AUTHENTICATOR) == 0) {
                mState |= CREATE_AUTHENTICATOR;

                mTwinmeContext.createAuthenticator(authRequestId, challengeCode, this::onCreateAuthenticator);
                return;
            }
            if ((mState & CREATE_AUTHENTICATOR_DONE) == 0) {
                return;
            }
        }

        if ((mWork & AUTHENTICATE) != 0) {
            if ((mState & AUTHENTICATE) == 0) {
                mState |= AUTHENTICATE;

                mTwinmeContext.authenticate(authRequestId, challengeCode, this::onCreateAuthenticator);
                return;
            }
            if ((mState & AUTHENTICATE_DONE) == 0) {
                return;
            }
        }

        hideProgressIndicator();
    }

    //
    // Private methods
    //

    private void onCreateAuthenticator(@NonNull ErrorCode errorCode, @Nullable Authenticator authenticator) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onCreateAuthenticator: errorCode=" + errorCode + " authenticator=" + authenticator);
        }

        mState |= CREATE_AUTHENTICATOR_DONE;
        mChallengeCode = null;

        // A wrong challenge code or an expired request are expected errors: they are reported to the observer only.
        if (errorCode != ErrorCode.SUCCESS || authenticator == null) {
            runOnUiThread(() -> {
                if (mObserver != null) {
                    mObserver.onCreateAuthenticatorError(errorCode);
                }
            });
            onOperation();
            return;
        }

        runOnUiThread(() -> {
            if (mObserver != null) {
                mObserver.onCreateAuthenticator(authenticator);
            }
        });
        onOperation();
    }
}
