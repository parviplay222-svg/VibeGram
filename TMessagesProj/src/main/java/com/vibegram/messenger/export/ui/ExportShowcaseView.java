/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.export.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import com.vibegram.messenger.badges.Collectibles;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.tgnet.tl.TL_stars;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RLottieImageView;
import org.telegram.ui.Components.RadialProgressView;
import org.telegram.ui.Stars.StarGiftSheet;

/**
 * What the export sheet shows while a chat is saved: a random Telegram collectible exactly as Telegram draws it —
 * its own backdrop colours and pattern, the animated model in the middle and its name. While it loads a quiet dark
 * card with a spinner; without internet a gift animation.
 */
public class ExportShowcaseView extends FrameLayout {

    private final CardView cardView;
    private final RadialProgressView spinner;
    private final TextView title;
    private boolean finished;

    /** Hosts Telegram's own collectible card drawable (backdrop gradient + pattern + model). */
    private static class CardView extends View {
        StarGiftSheet.StarGiftDrawableIcon icon;
        boolean attached;

        CardView(Context context) {
            super(context);
        }

        void setGift(TL_stars.StarGift gift) {
            if (icon != null && attached) {
                icon.onDetachedToWindow();
            }
            icon = new StarGiftSheet.StarGiftDrawableIcon(this, gift, 240, 0.9f).setRounding(dp(24));
            if (attached) {
                icon.onAttachedToWindow();
            }
            invalidate();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            attached = true;
            if (icon != null) {
                icon.onAttachedToWindow();
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            attached = false;
            if (icon != null) {
                icon.onDetachedToWindow();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (icon != null) {
                icon.setBounds(0, 0, getWidth(), getHeight());
                icon.draw(canvas);
            }
        }
    }

    public ExportShowcaseView(Context context) {
        super(context);

        FrameLayout card = new FrameLayout(context);
        GradientDrawable placeholder = new GradientDrawable();
        placeholder.setColor(0xFF1C1B1F);
        placeholder.setCornerRadius(dp(24));
        card.setBackground(placeholder);
        card.setClipToOutline(true);
        addView(card, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.FILL, 16, 0, 16, 0));

        spinner = new RadialProgressView(context);
        spinner.setProgressColor(0x66FFFFFF);
        spinner.setSize(dp(28));
        card.addView(spinner, LayoutHelper.createFrame(40, 40, Gravity.CENTER));

        cardView = new CardView(context);
        cardView.setAlpha(0f);
        card.addView(cardView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        title = new TextView(context);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        title.setTypeface(AndroidUtilities.bold());
        title.setTextColor(0xCCFFFFFF);
        title.setGravity(Gravity.CENTER);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setAlpha(0f);
        card.addView(title, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM, 16, 0, 16, 10));

        Collectibles.random(model -> {
            spinner.animate().alpha(0f).setDuration(150).start();
            if (model == null || model.gift == null) {
                // offline: a gift animation instead
                RLottieImageView gift = new RLottieImageView(context);
                gift.setAnimation(org.telegram.messenger.R.raw.gift, 120, 120);
                gift.getAnimatedDrawable().setAutoRepeat(1);
                gift.playAnimation();
                card.addView(gift, LayoutHelper.createFrame(120, 120, Gravity.CENTER));
                return;
            }
            cardView.setGift(model.gift);
            TL_stars.starGiftAttributeBackdrop backdrop = org.telegram.ui.Stars.StarsController.findAttribute(model.gift.attributes, TL_stars.starGiftAttributeBackdrop.class);
            if (backdrop != null) {
                title.setTextColor(ColorUtils.setAlphaComponent(backdrop.text_color | 0xFF000000, 220));
            }
            title.setText(model.title);
            cardView.setScaleX(0.92f);
            cardView.setScaleY(0.92f);
            cardView.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(360)
                    .setInterpolator(new android.view.animation.OvershootInterpolator(1.2f)).start();
            title.animate().alpha(1f).setStartDelay(150).setDuration(250).start();
        });
    }

    public void setProgress(float value) {
    }

    public void setFinished(boolean value) {
        if (value && !finished) {
            cardView.animate().scaleX(1.05f).scaleY(1.05f).setDuration(160).withEndAction(() ->
                    cardView.animate().scaleX(1f).scaleY(1f).setDuration(260).start()).start();
        }
        finished = value;
    }
}
