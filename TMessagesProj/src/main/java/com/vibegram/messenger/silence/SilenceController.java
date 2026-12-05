/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.silence;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserConfig;

import java.util.ArrayList;
import java.util.Map;

/**
 * "Silence" a person in a private chat: while it lasts, every message they send there is deleted for both sides
 * right after it arrives. The start and the end time are stored on disk, so nothing resets when the app restarts;
 * it ends by itself when the time is up, or when the user lifts it.
 */
public final class SilenceController {

    public static final long FOREVER = Long.MAX_VALUE;
    /** The choices offered in the chat menu, in minutes; 0 = forever. */
    public static final int[] DURATIONS_MIN = {5, 10, 30, 120, 24 * 60, 0};

    private SilenceController() {
    }

    private static SharedPreferences prefs(int account) {
        return ApplicationLoader.applicationContext.getSharedPreferences("vibe_silence_" + account, Context.MODE_PRIVATE);
    }

    /** minutes == 0 silences forever. */
    public static void silence(int account, long dialogId, int minutes) {
        long now = System.currentTimeMillis();
        long until = minutes <= 0 ? FOREVER : now + minutes * 60_000L;
        prefs(account).edit()
                .putLong("until_" + dialogId, until)
                .putLong("since_" + dialogId, now)
                .apply();
    }

    public static void lift(int account, long dialogId) {
        prefs(account).edit().remove("until_" + dialogId).remove("since_" + dialogId).apply();
    }

    /** The end time in ms, FOREVER, or 0 when this chat is not silenced (an expired entry is removed here). */
    public static long until(int account, long dialogId) {
        if (dialogId <= 0 || DialogObject.isEncryptedDialog(dialogId)) {
            return 0;
        }
        SharedPreferences prefs = prefs(account);
        long until = prefs.getLong("until_" + dialogId, 0);
        if (until != 0 && until != FOREVER && until <= System.currentTimeMillis()) {
            lift(account, dialogId);
            return 0;
        }
        return until;
    }

    public static boolean isSilenced(int account, long dialogId) {
        return until(account, dialogId) != 0;
    }

    public static boolean hasAny(int account) {
        for (Map.Entry<String, ?> entry : prefs(account).getAll().entrySet()) {
            if (entry.getKey().startsWith("until_")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Called with the messages that just arrived in a dialog (MessagesController.updateInterfaceWithMessages):
     * deletes the ones the silenced person sent, for both sides.
     */
    public static void onNewMessages(int account, long dialogId, ArrayList<MessageObject> messages) {
        try {
            if (messages == null || messages.isEmpty() || !isSilenced(account, dialogId)) {
                return;
            }
            long self = UserConfig.getInstance(account).getClientUserId();
            ArrayList<Integer> ids = new ArrayList<>();
            for (MessageObject message : messages) {
                if (message == null || message.messageOwner == null || message.isOut() || message.getId() <= 0) {
                    continue;
                }
                if (message.getFromChatId() == self) {
                    continue;
                }
                ids.add(message.getId());
            }
            if (ids.isEmpty()) {
                return;
            }
            AndroidUtilities.runOnUIThread(() ->
                    MessagesController.getInstance(account).deleteMessages(ids, null, null, dialogId, 0, true, 0));
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }
}
