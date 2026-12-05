/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.ghost;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.NotificationCenter;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.tgnet.tl.TL_stories;

/**
 * Ghost mode: the account stays "offline", read receipts, listened voice messages, story views and
 * typing are not sent. Everything still updates on this device; only the requests to the server are
 * skipped, at the places that send them (MessagesController, StoriesController).
 *
 * Sending a message still marks the chat as read on the server: Telegram does that by itself.
 */
public final class GhostMode {

    private static final String PREFS = "vibe_ghost_mode";
    private static volatile Boolean enabled;

    private GhostMode() {
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled() {
        Boolean value = enabled;
        if (value == null) {
            try {
                value = prefs().getBoolean("enabled", false);
            } catch (Throwable t) {
                FileLog.e(t);
                value = false;
            }
            enabled = value;
        }
        return value;
    }

    /** The last time this account told the server it is online/offline: what others see as "last seen". */
    public static void noteStatusSent(int account, int time) {
        if (time <= 0) {
            return;
        }
        try {
            prefs().edit().putInt("seen_" + account, time).apply();
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }

    /** Your own status in ghost mode: the "last seen" others get, e.g. "был(а) в 18:05 (режим призрака)". */
    public static String selfStatus(int account) {
        int seen = lastSeen(account);
        if (seen <= 0) {
            return org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.VgGhostSelfOffline);
        }
        return org.telegram.messenger.LocaleController.formatString(org.telegram.messenger.R.string.VgGhostSelfLastSeen,
                org.telegram.messenger.LocaleController.formatDateOnline(seen, null));
    }

    public static int lastSeen(int account) {
        try {
            return prefs().getInt("seen_" + account, 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static void setEnabled(boolean value) {
        enabled = value;
        try {
            prefs().edit().putBoolean("enabled", value).apply();
        } catch (Throwable t) {
            FileLog.e(t);
        }
        if (value) {
            // go offline right now on every logged-in account, not at the next status tick
            for (int a = 0; a < org.telegram.messenger.UserConfig.MAX_ACCOUNT_COUNT; a++) {
                if (!org.telegram.messenger.UserConfig.getInstance(a).isClientActivated()) {
                    continue;
                }
                TL_account.updateStatus req = new TL_account.updateStatus();
                req.offline = true;
                org.telegram.tgnet.ConnectionsManager.getInstance(a).sendRequest(req, (org.telegram.tgnet.RequestDelegate) null);
            }
        }
        AndroidUtilities.runOnUIThread(() -> NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.vibeGhostModeChanged));
    }

    /**
     * The one gate every request passes (ConnectionsManager.sendRequestInternal): in ghost mode the requests
     * that would tell others you are here are dropped, whichever screen, notification action or plugin sends them.
     */
    public static boolean shouldBlock(TLObject request) {
        if (request == null || !isEnabled()) {
            return false;
        }
        if (request instanceof TL_account.updateStatus) {
            return !((TL_account.updateStatus) request).offline;
        }
        return request instanceof TLRPC.TL_messages_setTyping
                || request instanceof TLRPC.TL_messages_setEncryptedTyping
                || request instanceof TLRPC.TL_messages_readHistory
                || request instanceof TLRPC.TL_channels_readHistory
                || request instanceof TLRPC.TL_messages_readDiscussion
                || request instanceof TLRPC.TL_messages_readEncryptedHistory
                || request instanceof TLRPC.TL_messages_readMessageContents
                || request instanceof TLRPC.TL_channels_readMessageContents
                || request instanceof TL_stories.TL_stories_readStories
                || request instanceof TL_stories.TL_stories_incrementStoryViews;
    }

    /** Sending something makes the server show you online: in ghost mode go back offline right after. */
    public static boolean needsOfflineAfter(TLObject request) {
        return isEnabled() && (request instanceof TLRPC.TL_messages_sendMessage
                || request instanceof TLRPC.TL_messages_sendMedia
                || request instanceof TLRPC.TL_messages_sendMultiMedia
                || request instanceof TLRPC.TL_messages_forwardMessages
                || request instanceof TLRPC.TL_messages_sendInlineBotResult
                || request instanceof TLRPC.TL_messages_sendReaction);
    }

    public static void toggle() {
        setEnabled(!isEnabled());
    }
}
