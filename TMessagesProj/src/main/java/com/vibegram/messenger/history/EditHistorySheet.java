/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.history;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StrikethroughSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * Every version of an edited message, oldest first, ending with the text it has now. Each version shows what changed
 * against the one before it: removed words struck through in red, added words on green. Long press copies a version.
 */
public class EditHistorySheet extends BottomSheet {

    public static void show(BaseFragment fragment, ArrayList<MessageHistory.Version> versions, String current, int currentDate) {
        if (fragment == null || fragment.getParentActivity() == null) {
            return;
        }
        fragment.showDialog(new EditHistorySheet(fragment, versions, current, currentDate));
    }

    private EditHistorySheet(BaseFragment fragment, ArrayList<MessageHistory.Version> versions, String current, int currentDate) {
        super(fragment.getParentActivity(), false);
        Context context = fragment.getParentActivity();
        fixNavigationBar();

        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16), dp(4), dp(16), dp(16));

        TextView title = new TextView(context);
        title.setText(LocaleController.getString(R.string.VgEditHistory));
        title.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        title.setTypeface(AndroidUtilities.bold());
        list.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 6, 8, 6, 2));

        TextView subtitle = new TextView(context);
        subtitle.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        list.addView(subtitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 6, 0, 6, 12));

        if (versions == null || versions.isEmpty()) {
            subtitle.setText(LocaleController.getString(R.string.VgEditHistoryEmpty));
        } else {
            subtitle.setText(LocaleController.formatPluralString("VgEditHistoryCount", versions.size()));
            String previous = null;
            for (int i = 0; i < versions.size(); i++) {
                MessageHistory.Version v = versions.get(i);
                String label = LocaleController.formatString(R.string.VgEditHistoryVersion, i + 1, LocaleController.formatDateTime(v.date, true));
                list.addView(card(context, fragment, label, previous, v.text, false), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));
                previous = v.text;
            }
            String nowLabel = currentDate > 0
                    ? LocaleController.getString(R.string.VgEditHistoryNow) + " · " + LocaleController.formatDateTime(currentDate, true)
                    : LocaleController.getString(R.string.VgEditHistoryNow);
            list.addView(card(context, fragment, nowLabel, previous, current, true), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        ScrollView scroll = new ScrollView(context);
        scroll.addView(list);
        setCustomView(scroll);
    }

    private LinearLayout card(Context context, BaseFragment fragment, String label, String before, String text, boolean now) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(10), dp(14), dp(12));
        int accent = Theme.getColor(Theme.key_featuredStickers_addButton);
        int base = Theme.getColor(Theme.key_dialogTextBlack);
        card.setBackground(Theme.createRoundRectDrawable(dp(14), now ? Theme.multAlpha(accent, 0.10f) : Theme.multAlpha(base, 0.05f)));

        TextView labelView = new TextView(context);
        labelView.setText(label);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        labelView.setTypeface(AndroidUtilities.bold());
        labelView.setTextColor(now ? accent : Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        card.addView(labelView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));

        TextView textView = new TextView(context);
        textView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        textView.setTextColor(base);
        textView.setLineSpacing(dp(2), 1f);
        textView.setGravity(Gravity.START);
        textView.setText(before == null ? (text == null ? "" : text) : highlighted(before, text));
        card.addView(textView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        final String plain = text == null ? "" : text;
        card.setOnLongClickListener(v -> {
            if (AndroidUtilities.addToClipboard(plain)) {
                BulletinFactory.of(fragment).createCopyBulletin(LocaleController.getString(R.string.TextCopied)).show();
            }
            return true;
        });
        return card;
    }

    static CharSequence highlighted(String before, String after) {
        int red = Theme.getColor(Theme.key_text_RedRegular);
        int green = Theme.getColor(Theme.key_windowBackgroundWhiteGreenText);
        SpannableStringBuilder sb = new SpannableStringBuilder();
        List<WordDiff.Piece> pieces = WordDiff.diff(before, after);
        for (WordDiff.Piece piece : pieces) {
            int start = sb.length();
            sb.append(piece.text);
            int end = sb.length();
            if (start == end) {
                continue;
            }
            if (piece.kind == WordDiff.REMOVED) {
                sb.setSpan(new StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(red), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(Theme.multAlpha(red, 0.12f)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (piece.kind == WordDiff.ADDED) {
                sb.setSpan(new ForegroundColorSpan(green), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(Theme.multAlpha(green, 0.16f)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return sb;
    }
}
