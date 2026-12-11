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
    private static final int DELETE_AUTHENTICATOR = 1 << 7;
    private static final int DELETE_AUTHENTICATOR_DONE = 1 << 8;
    private static final int GET_AUTHENTICATORS = 1 << 9;
    private static final int GET_AUTHENTICATORS_DONE = 1 << 10;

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

        default void onDeleteAuthenticator(@NonNull UUID authenticatorId) {
        }

        /**
         * The authenticators were retrieved.
         *
         * @param authenticators list authenticator.
         */
        default void onGetAuthenticators(@NonNull List<Authenticator> authenticators) {
        }
    }

    @Nullable
    private Observer mObserver;
    @Nullable
    private String mChallengeCode;
    @Nullable
    private final String mAuthRequestId;
    @Nullable
    private Authenticator mAuthenticatorToDelete;
    private int mState = 0;
    private int mWork = 0;

    private class TwinmeContextObserver extends AbstractTwinmeService.TwinmeContextObserver {

        @Override
        public void onDeleteAuthenticator(long requestId, @NonNull UUID authenticatorId) {
            if (DEBUG) {
                Log.d(LOG_TAG, "onDeleteAuthenticator: requestId=" + requestId + " authenticatorId=" + authenticatorId);
            }

            final Integer operation = getOperation(requestId);
            if (operation != null && operation == DELETE_AUTHENTICATOR) {
                AuthenticateService.this.onDeleteAuthenticator(authenticatorId);
            }
        }
    }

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
        mAuthenticatorToDelete = null;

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

    public void getAuthenticators() {
        if (DEBUG) {
            Log.d(LOG_TAG, "getAuthenticators");
        }

        mState &= ~(GET_AUTHENTICATORS | GET_AUTHENTICATORS_DONE);
        mWork |= GET_AUTHENTICATORS;
        startOperation();
    }

    public void deleteAuthenticator(@NonNull Authenticator authenticator) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteAuthenticator: authenticator=" + authenticator);
        }

        mAuthenticatorToDelete = authenticator;
        mState &= ~(DELETE_AUTHENTICATOR | DELETE_AUTHENTICATOR_DONE);
        mWork |= DELETE_AUTHENTICATOR;
        startOperation();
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

        final Authenticator authenticatorToDelete = mAuthenticatorToDelete;
        final String authRequestId = mAuthRequestId;
        final String challengeCode = mChallengeCode;

        if ((mWork & CREATE_AUTHENTICATOR) != 0 && authRequestId != null && challengeCode != null) {
            if ((mState & CREATE_AUTHENTICATOR) == 0) {
                mState |= CREATE_AUTHENTICATOR;

                mTwinmeContext.createAuthenticator(authRequestId, challengeCode, this::onCreateAuthenticator);
                return;
            }
            if ((mState & CREATE_AUTHENTICATOR_DONE) == 0) {
                return;
            }
        }

        if ((mWork & AUTHENTICATE) != 0 && authRequestId != null && challengeCode != null) {
            if ((mState & AUTHENTICATE) == 0) {
                mState |= AUTHENTICATE;

                mTwinmeContext.authenticate(authRequestId, challengeCode, this::onCreateAuthenticator);
                return;
            }
            if ((mState & AUTHENTICATE_DONE) == 0) {
                return;
            }
        }

        if ((mWork & GET_AUTHENTICATORS) != 0) {
            if ((mState & GET_AUTHENTICATORS) == 0) {
                mState |= GET_AUTHENTICATORS;
                mTwinmeContext.findAuthenticators(new Filter<>(null), this::onGetAuthenticators);
                return;
            }
            if ((mState & GET_AUTHENTICATORS_DONE) == 0) {
                return;
            }
        }

        if ((mWork & DELETE_AUTHENTICATOR) != 0 && authenticatorToDelete != null) {
            if ((mState & DELETE_AUTHENTICATOR) == 0) {
                mState |= DELETE_AUTHENTICATOR;

                mTwinmeContext.deleteAuthenticator(newOperation(DELETE_AUTHENTICATOR), authenticatorToDelete);
                return;
            }
            if ((mState & DELETE_AUTHENTICATOR_DONE) == 0) {
                return;
            }
            mWork &= ~DELETE_AUTHENTICATOR;
        }

        hideProgressIndicator();
    }

    @Override
    protected void onError(int operationId, ErrorCode errorCode, @Nullable String errorParameter) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onError: operationId=" + operationId + " errorCode=" + errorCode);
        }

        if (operationId == DELETE_AUTHENTICATOR) {
            mState |= DELETE_AUTHENTICATOR_DONE;
            mAuthenticatorToDelete = null;
        }

        super.onError(operationId, errorCode, errorParameter);
    }

    //
    // Private methods
    //

    private void onGetAuthenticators(@NonNull List<Authenticator> authenticators) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onGetAuthenticators: authenticators=" + authenticators);
        }

        mState |= GET_AUTHENTICATORS_DONE;
        mWork &= ~GET_AUTHENTICATORS;

        runOnUiThread(() -> {
            if (mObserver != null) {
                mObserver.onGetAuthenticators(authenticators);
            }
        });
        onOperation();
    }

    private void onDeleteAuthenticator(@NonNull UUID authenticatorId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onDeleteAuthenticator: authenticatorId=" + authenticatorId);
        }

        mState |= DELETE_AUTHENTICATOR_DONE;
        mAuthenticatorToDelete = null;

        runOnUiThread(() -> {
            if (mObserver != null) {
                mObserver.onDeleteAuthenticator(authenticatorId);
            }
        });

        onOperation();
    }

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
