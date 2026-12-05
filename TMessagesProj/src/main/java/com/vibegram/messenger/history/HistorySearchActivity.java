/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.history;

import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

import java.util.ArrayList;

/** Search through VibeGram's own message archive, without internet. Tap a result to open the message. */
public class HistorySearchActivity extends BaseFragment {

    private final ArrayList<MessageHistory.Entry> results = new ArrayList<>();
    private RecyclerListView listView;
    private TextView emptyView;
    private Adapter adapter;
    private int searchToken;

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(LocaleController.getString(R.string.VgHistorySearch));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        com.vibegram.messenger.ui.VibeGlass.applyBackground(root, Theme.key_windowBackgroundGray);

        EditTextBoldCursor field = new EditTextBoldCursor(context);
        field.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        field.setHint(LocaleController.getString(R.string.VgHistorySearchHint));
        field.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        field.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteHintText));
        field.setCursorColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        field.setBackground(Theme.createRoundRectDrawable(AndroidUtilities.dp(22), Theme.getColor(Theme.key_windowBackgroundWhite)));
        field.setPadding(AndroidUtilities.dp(18), 0, AndroidUtilities.dp(18), 0);
        field.setSingleLine(true);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                runSearch(s.toString());
            }
        });
        root.addView(field, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 16, 12, 16, 8));

        FrameLayout frame = new FrameLayout(context);
        listView = new RecyclerListView(context);
        listView.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false));
        listView.setAdapter(adapter = new Adapter());
        listView.setOnItemClickListener((view, position) -> open(position));
        frame.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        emptyView = new TextView(context);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        emptyView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(AndroidUtilities.dp(32), 0, AndroidUtilities.dp(32), 0);
        emptyView.setText(LocaleController.getString(R.string.VgHistorySearchInfo));
        frame.addView(emptyView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        root.addView(frame, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));

        AndroidUtilities.runOnUIThread(() -> {
            field.requestFocus();
            AndroidUtilities.showKeyboard(field);
        }, 300);
        return fragmentView = root;
    }

    private void runSearch(String query) {
        final int token = ++searchToken;
        if (query.trim().length() < 2) {
            results.clear();
            adapter.notifyDataSetChanged();
            emptyView.setText(LocaleController.getString(R.string.VgHistorySearchInfo));
            emptyView.setVisibility(View.VISIBLE);
            return;
        }
        MessageHistory.search(currentAccount, query, 300, entries -> {
            if (token != searchToken || fragmentView == null) {
                return;
            }
            results.clear();
            results.addAll(entries);
            adapter.notifyDataSetChanged();
            emptyView.setText(LocaleController.getString(R.string.VgHistorySearchNothing));
            emptyView.setVisibility(results.isEmpty() ? View.VISIBLE : View.GONE);
        });
    }

    private String dialogName(long dialogId) {
        if (DialogObject.isUserDialog(dialogId)) {
            TLRPC.User user = getMessagesController().getUser(dialogId);
            if (user != null) {
                return UserObject.isUserSelf(user) ? LocaleController.getString(R.string.SavedMessages) : UserObject.getUserName(user);
            }
        } else {
            TLRPC.Chat chat = getMessagesController().getChat(-dialogId);
            if (chat != null) {
                return chat.title;
            }
        }
        return String.valueOf(dialogId);
    }

    private void open(int position) {
        if (position < 0 || position >= results.size()) {
            return;
        }
        MessageHistory.Entry e = results.get(position);
        Bundle args = new Bundle();
        if (DialogObject.isUserDialog(e.dialogId)) {
            args.putLong("user_id", e.dialogId);
        } else {
            TLRPC.Chat chat = getMessagesController().getChat(-e.dialogId);
            if (chat == null) {
                return;
            }
            args.putLong("chat_id", -e.dialogId);
        }
        args.putInt("message_id", e.messageId);
        presentFragment(new ChatActivity(args));
    }

    private class Adapter extends RecyclerListView.SelectionAdapter {
        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return true;
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            Context context = parent.getContext();
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(10), AndroidUtilities.dp(18), AndroidUtilities.dp(10));
            row.setBackground(Theme.getSelectorDrawable(false));
            TextView title = new TextView(context);
            title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            title.setTypeface(AndroidUtilities.bold());
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            TextView text = new TextView(context);
            text.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            text.setMaxLines(3);
            text.setEllipsize(TextUtils.TruncateAt.END);
            text.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            row.addView(title);
            row.addView(text, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
            row.setLayoutParams(new RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT));
            return new RecyclerListView.Holder(row);
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            MessageHistory.Entry e = results.get(position);
            LinearLayout row = (LinearLayout) holder.itemView;
            ((TextView) row.getChildAt(0)).setText(dialogName(e.dialogId) + " · " + LocaleController.formatDateTime(e.date, true));
            ((TextView) row.getChildAt(1)).setText(e.text);
        }

        @Override
        public int getItemCount() {
            return results.size();
        }
    }
}
