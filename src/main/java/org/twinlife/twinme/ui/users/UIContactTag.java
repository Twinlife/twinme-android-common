/*
 *  Copyright (c) 2023-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Fabrice Trescartes (Fabrice.Trescartes@twin.life)
 */

package org.twinlife.twinme.ui.users;

import android.content.Context;
import android.graphics.Color;

import org.twinlife.twinme.android.R;

public class UIContactTag {

    public enum ContactTag {
        PENDING,
        REVOKED
    }

    private final ContactTag mContactTag;
    private String mTitle;
    private int mBackgroundColor;
    private int mForegroundColor;

    public UIContactTag(Context context, ContactTag contactTag) {

        mContactTag = contactTag;

        initTagInfo(context);
    }

    public String getTitle() {

        return mTitle;
    }

    public int getBackgroundColor() {

        return mBackgroundColor;
    }

    public int getForegroundColor() {

        return mForegroundColor;
    }

    private void initTagInfo(Context context) {

        switch (mContactTag) {
            case PENDING:
                mTitle = context.getString(R.string.show_contact_view_pending);
                mBackgroundColor = Color.argb(30, 255, 147, 0);
                mForegroundColor = Color.argb(255, 255, 147, 0);
                break;

            case REVOKED:
                mTitle = context.getString(R.string.show_contact_view_revoked);
                mBackgroundColor = Color.argb(30, 253, 96, 93);
                mForegroundColor = Color.argb(255, 253, 96, 93);
                break;

            default:
                mTitle = "";
                mBackgroundColor = 0;
                mForegroundColor = 0;
                break;
        }
    }
}
