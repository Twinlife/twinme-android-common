/*
 *  Copyright (c) 2017-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinme.ui.users;

import android.content.Context;
import android.graphics.Bitmap;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinme.TwinmeApplication;
import org.twinlife.twinme.models.CertificationLevel;
import org.twinlife.twinme.models.Contact;
import org.twinlife.twinme.models.Originator;

public class UIContact extends UIOriginator {

    private Object mUIConversation;

    private UIContactTag mUIContactTag;

    public UIContact(@NonNull TwinmeApplication twinmeApplication, @NonNull Originator contact, @Nullable Bitmap avatar) {
        super(twinmeApplication, contact, avatar);

        mUIContactTag = null;
    }

    public Object getUIConversation() {

        return mUIConversation;
    }

    public void setUIConversation(Object uiConversation) {

        mUIConversation = uiConversation;
    }

    @Override
    public UIContactTag getUIContactTag() {

        return mUIContactTag;
    }

    @Override
    public boolean isCertified() {

        if (getContact() instanceof Contact) {
            Contact contact = (Contact) getContact();

            return contact.getCertificationLevel() == CertificationLevel.LEVEL_4;
        }

        return false;
    }

    public void updateContactTag(Context context) {

        if (getContact() instanceof Contact) {
            Contact contact = (Contact) getContact();
            if (!contact.hasPeer()) {
                mUIContactTag = new UIContactTag(context, UIContactTag.ContactTag.REVOKED);
            } else if (!contact.hasPrivatePeer()) {
                mUIContactTag = new UIContactTag(context, UIContactTag.ContactTag.PENDING);
            } else {
                mUIContactTag = null;
            }
        } else {
            mUIContactTag = null;
        }
    }
}
