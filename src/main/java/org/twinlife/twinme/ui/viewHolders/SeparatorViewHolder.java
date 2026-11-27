/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Fabrice Trescartes (Fabrice.Trescartes@twin.life)
 */

package org.twinlife.twinme.ui.viewHolders;

import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import org.twinlife.twinme.skin.Design;

public class SeparatorViewHolder extends RecyclerView.ViewHolder {

    private static final float DESIGN_SEPARATOR_LARGE = 80;
    private static final float DESIGN_SEPARATOR_NORMAL = 40;

    public SeparatorViewHolder(@NonNull View view, boolean large) {

        super(view);

        ViewGroup.LayoutParams layoutParams = view.getLayoutParams();
        layoutParams.height = (int) ((large ? DESIGN_SEPARATOR_LARGE : DESIGN_SEPARATOR_NORMAL) * Design.HEIGHT_RATIO);
        view.setLayoutParams(layoutParams);
        view.setBackgroundColor(Color.TRANSPARENT);
    }
}