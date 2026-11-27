/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *  Fabrice Trescartes (Fabrice.Trescartes@twin.life)
 */

package org.twinlife.twinme.ui.viewHolders;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;

import androidx.annotation.ColorInt;
import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import org.twinlife.twinme.skin.Design;

public abstract class AbstractViewHolder extends RecyclerView.ViewHolder {
    private static final String LOG_TAG = "AbstractViewHolder";
    private static final boolean DEBUG = false;

    private static final int DESIGN_CONTAINER_WIDTH_INSET = 24;
    private static final int DESIGN_CONTAINER_RADIUS = 16;

    public enum ContainerPosition {
        NONE, TOP, MIDDLE, BOTTOM, ALL
    }

    public enum DisplayMode {
        INSET, FULL_WIDTH
    }

    @NonNull
    private final View mContainerView;
    @Nullable
    private final View mSeparatorView;
    @NonNull
    private final GradientDrawable mBackgroundDrawable;
    private final int mInitialSeparatorVisibility;
    private final int mInitialStartMargin;
    private final int mInitialTopMargin;
    private final int mInitialEndMargin;
    private final int mInitialBottomMargin;
    private final int mHorizontalInset;
    private final int mVerticalInset;

    @NonNull
    private DisplayMode mDisplayMode = DisplayMode.FULL_WIDTH;

    @NonNull
    private ContainerPosition mCornerPosition = ContainerPosition.NONE;

    protected AbstractViewHolder(@NonNull final View itemView, @IdRes final int containerViewId) {

        this(itemView, containerViewId, 0);
    }

    protected AbstractViewHolder(@NonNull final View itemView, @IdRes final int containerViewId, @IdRes final int separatorViewId) {

        this(itemView, containerViewId == 0 ? itemView : itemView.findViewById(containerViewId), separatorViewId);
    }

    private AbstractViewHolder(@NonNull final View itemView, @NonNull final View containerView, @IdRes final int separatorViewId) {

        super(itemView);

        itemView.setBackgroundColor(Color.TRANSPARENT);

        mContainerView = containerView;

        mSeparatorView = separatorViewId == 0 ? null : itemView.findViewById(separatorViewId);
        mInitialSeparatorVisibility = mSeparatorView == null ? View.GONE : mSeparatorView.getVisibility();

        final ViewGroup.MarginLayoutParams layoutParams = (ViewGroup.MarginLayoutParams) containerView.getLayoutParams();
        mInitialStartMargin = layoutParams.getMarginStart();
        mInitialTopMargin = layoutParams.topMargin;
        mInitialEndMargin = layoutParams.getMarginEnd();
        mInitialBottomMargin = layoutParams.bottomMargin;

        mHorizontalInset = (int) (DESIGN_CONTAINER_WIDTH_INSET * Design.WIDTH_RATIO);
        mVerticalInset = 0;

        mBackgroundDrawable = new GradientDrawable();
        mBackgroundDrawable.setShape(GradientDrawable.RECTANGLE);

        mContainerView.setBackground(mBackgroundDrawable);
        mContainerView.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        mContainerView.setClipToOutline(true);
        setContainerBackgroundColor(Design.WHITE_COLOR);
        setCornerPosition(ContainerPosition.NONE);
    }

    @NonNull
    protected View getContainerView() {
        if (DEBUG) {
            Log.d(LOG_TAG, "getContainerView");
        }

        return mContainerView;
    }

    protected int getContainerWidth() {
        if (DEBUG) {
            Log.d(LOG_TAG, "getContainerWidth");
        }

        return Design.DISPLAY_WIDTH - (mDisplayMode == DisplayMode.INSET ? 2 * mHorizontalInset : 0);
    }

    protected DisplayMode getDisplayMode() {
        if (DEBUG) {
            Log.d(LOG_TAG, "getDisplayMode");
        }

        return mDisplayMode;
    }

    public void setContainerBackgroundColor(@ColorInt final int color) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setContainerBackgroundColor: color=" + color);
        }

        mBackgroundDrawable.setColor(color);
    }

    public void setCornerPosition(@NonNull final ContainerPosition position) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setCornerPosition: position=" + position);
        }

        mCornerPosition = position;
        mBackgroundDrawable.setCornerRadii(getCornerRadii());
        if (mSeparatorView != null) {
            if (position == ContainerPosition.NONE) {
                mSeparatorView.setVisibility(mInitialSeparatorVisibility);
            } else {
                mSeparatorView.setVisibility(position == ContainerPosition.TOP || position == ContainerPosition.MIDDLE ? View.VISIBLE : View.GONE);
            }
        }
    }

    public void configureContainer(@ColorInt final int color, @NonNull final DisplayMode displayMode, final boolean hasPrevious, final boolean hasNext) {
        if (DEBUG) {
            Log.d(LOG_TAG, "configureContainer: previous=" + hasPrevious + " next=" + hasNext);
        }

        final ContainerPosition position;
        if (displayMode == DisplayMode.FULL_WIDTH) {
            position = ContainerPosition.NONE;
        } else if (hasPrevious && hasNext) {
            position = ContainerPosition.MIDDLE;
        } else if (hasPrevious) {
            position = ContainerPosition.BOTTOM;
        } else if (hasNext) {
            position = ContainerPosition.TOP;
        } else {
            position = ContainerPosition.ALL;
        }



        setContainerBackgroundColor(color);
        setCornerPosition(position);
        setDisplayMode(displayMode);
    }

    @NonNull
    private float[] getCornerRadii() {

        final float radius = DESIGN_CONTAINER_RADIUS * mContainerView.getResources().getDisplayMetrics().density;
        final float top = mCornerPosition == ContainerPosition.TOP || mCornerPosition == ContainerPosition.ALL ? radius : 0;
        final float bottom = mCornerPosition == ContainerPosition.BOTTOM || mCornerPosition == ContainerPosition.ALL ? radius : 0;
        return new float[]{top, top, top, top, bottom, bottom, bottom, bottom};
    }

    public void setDisplayMode(@NonNull final DisplayMode displayMode) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setDisplayMode: displayMode=" + displayMode);
        }

        mDisplayMode = displayMode;
        applyDisplayMode();
    }

    private void applyDisplayMode() {
        if (DEBUG) {
            Log.d(LOG_TAG, "applyDisplayMode: displayMode=" + mDisplayMode);
        }

        final int horizontalInset = mDisplayMode == DisplayMode.INSET ? mHorizontalInset : 0;
        final int verticalInset = mDisplayMode == DisplayMode.INSET ? mVerticalInset : 0;

        final ViewGroup.MarginLayoutParams layoutParams = (ViewGroup.MarginLayoutParams) mContainerView.getLayoutParams();
        layoutParams.setMarginStart(mInitialStartMargin + horizontalInset);
        layoutParams.setMarginEnd(mInitialEndMargin + horizontalInset);
        layoutParams.topMargin = mInitialTopMargin + verticalInset;
        layoutParams.bottomMargin = mInitialBottomMargin + verticalInset;
        mContainerView.setLayoutParams(layoutParams);
    }
}
