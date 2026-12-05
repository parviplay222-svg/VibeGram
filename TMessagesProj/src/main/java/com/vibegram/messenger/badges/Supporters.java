/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.badges;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import com.vibegram.messenger.api.dto.BadgeDTO;
import com.vibegram.messenger.utils.chats.ChatUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.BulletinFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Supported VibeGram" badges without a server. The list of supporters is kept in pinned posts of a separate public
 * channel (nobody needs to join it), each starting with {@link #TAG} followed by Telegram user ids, one per line. Every VibeGram reads the
 * channel's pinned posts (only posts of the channel are trusted) and shows the badge — a collectible Resistance Dog —
 * next to those people. A team member gives or takes the badge from a profile's menu: the app edits (or creates and
 * pins, silently) such a post. Only the channel's admins can do that, Telegram itself checks it.
 */
public final class Supporters {

    public static final String TAG = "#vibegram_supporters";
    /** The channel that only keeps the list (public, so every VibeGram can read it; never shown in the app). */
    private static final long LIST_CHANNEL_ID = 6061337945L;
    private static final String LIST_CHANNEL_USERNAME = "vibe_gram_sub";
    public static final String BADGE_SLUG = "ResistanceDog-7241";
    private static final long FALLBACK_DOCUMENT = 5391059537102927631L; // the generic supporter emoji
    private static final int MAX_POST = 3900;
    private static final long REFRESH_MS = 3 * 60 * 60 * 1000L;
    private static final Pattern ID = Pattern.compile("(?m)^\\s*(\\d{4,15})\\s*$");

    private static volatile Set<Long> ids;
    private static volatile long lastRefresh, lastAttempt;
    private static boolean refreshing;
    private static boolean badgeRequested;

    /** A post of the list: its id and text, kept for editing. */
    private static final class Post {
        final int id;
        final String text;

        Post(int id, String text) {
            this.id = id;
            this.text = text;
        }
    }

    private Supporters() {
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("vibe_supporters", Context.MODE_PRIVATE);
    }

    private static Set<Long> ids() {
        Set<Long> set = ids;
        if (set == null) {
            set = new HashSet<>();
            try {
                for (String s : prefs().getStringSet("ids", new HashSet<>())) {
                    try {
                        set.add(Long.parseLong(s));
                    } catch (NumberFormatException ignore) {
                    }
                }
            } catch (Throwable t) {
                FileLog.e(t);
            }
            ids = set;
        }
        return set;
    }

    public static boolean isSupporter(long userId) {
        long now = System.currentTimeMillis();
        long wait = lastRefresh == 0 ? 10 * 60 * 1000L : REFRESH_MS; // retry sooner while it never worked
        if (now - lastAttempt > wait) {
            lastAttempt = now;
            AndroidUtilities.runOnUIThread(() -> refresh(null));
        }
        return userId != 0 && ids().contains(userId);
    }

    /** The badge of a supporter: the collectible's model, or the generic supporter emoji until it is known. */
    public static BadgeDTO badge() {
        long doc = Collectibles.rememberedDocumentId(BADGE_SLUG);
        if (!badgeRequested) {
            badgeRequested = true;
            Collectibles.load(BADGE_SLUG, model -> {
                if (model != null) {
                    notifyChanged();
                }
            });
        }
        return new BadgeDTO(doc != 0 ? doc : FALLBACK_DOCUMENT, LocaleController.getString(R.string.VgSupporterCompact));
    }

    private static void notifyChanged() {
        AndroidUtilities.runOnUIThread(() -> {
            for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                if (UserConfig.getInstance(a).isClientActivated()) {
                    NotificationCenter.getInstance(a).postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_EMOJI_STATUS);
                }
            }
        });
    }

    // ------------------------------------------------------------------ reading the list

    private static ArrayList<Post> parsePosts(TLRPC.messages_Messages res) {
        ArrayList<Post> posts = new ArrayList<>();
        if (res == null || res.messages == null) {
            return posts;
        }
        for (TLRPC.Message m : res.messages) {
            if (m == null || m.message == null || !m.message.trim().startsWith(TAG)) {
                continue;
            }
            // the search runs inside the VibeGram channel; skip anything that is not a channel post
            if (m.peer_id == null || m.peer_id.channel_id == 0) {
                continue;
            }
            posts.add(new Post(m.id, m.message));
        }
        return posts;
    }

    private static Set<Long> idsOf(ArrayList<Post> posts) {
        HashSet<Long> set = new HashSet<>();
        for (Post p : posts) {
            Matcher matcher = ID.matcher(p.text);
            while (matcher.find()) {
                try {
                    set.add(Long.parseLong(matcher.group(1)));
                } catch (NumberFormatException ignore) {
                }
            }
        }
        return set;
    }

    /** Reads the pinned posts of the channel; callback (UI thread) gets the posts, or null on error. */
    public static void refresh(Utilities.Callback<ArrayList<Post>> callback) {
        if (refreshing && callback == null) {
            return;
        }
        refreshing = true;
        final int account = UserConfig.selectedAccount;
        channelPeer(account, peer -> {
            if (peer == null) {
                refreshing = false;
                if (callback != null) {
                    callback.run(null);
                }
                return;
            }
            TLRPC.TL_messages_search req = new TLRPC.TL_messages_search();
            req.peer = peer;
            req.q = "";
            req.filter = new TLRPC.TL_inputMessagesFilterPinned();
            req.limit = 50;
            ConnectionsManager.getInstance(account).sendRequest(req, (resp, err) -> AndroidUtilities.runOnUIThread(() -> onListLoaded(resp instanceof TLRPC.messages_Messages ? (TLRPC.messages_Messages) resp : null, callback)));
        });
    }

    private static void onListLoaded(TLRPC.messages_Messages res, Utilities.Callback<ArrayList<Post>> callback) {
        {
            refreshing = false;
            if (res == null) {
                if (callback != null) {
                    callback.run(null);
                }
                return;
            }
            lastRefresh = System.currentTimeMillis();
            ArrayList<Post> posts = parsePosts(res);
            Set<Long> now = idsOf(posts);
            boolean changed = !now.equals(ids());
            ids = now;
            HashSet<String> stored = new HashSet<>();
            for (Long id : now) {
                stored.add(String.valueOf(id));
            }
            prefs().edit().putStringSet("ids", stored).apply();
            if (changed) {
                notifyChanged();
            }
            if (callback != null) {
                callback.run(posts);
            }
        }
    }

    // ------------------------------------------------------------------ giving and taking (team only)

    public static boolean canManage(int account) {
        return VibeTeam.isMember(UserConfig.getInstance(account).getClientUserId());
    }

    /** Asks, then gives or takes the badge. UI thread. */
    public static void toggle(BaseFragment fragment, TLRPC.User user) {
        if (fragment == null || user == null || !canManage(fragment.getCurrentAccount()) || fragment.getParentActivity() == null) {
            return;
        }
        final boolean give = !isSupporter(user.id);
        String name = UserObject.getUserName(user);
        AlertDialog.Builder builder = new AlertDialog.Builder(fragment.getParentActivity(), fragment.getResourceProvider());
        builder.setTitle(LocaleController.getString(give ? R.string.VgSupporterGive : R.string.VgSupporterTake));
        builder.setMessage(AndroidUtilities.replaceTags(LocaleController.formatString(give ? R.string.VgSupporterGiveConfirm : R.string.VgSupporterTakeConfirm, name)));
        builder.setPositiveButton(LocaleController.getString(give ? R.string.VgSupporterGiveButton : R.string.VgSupporterTakeButton), (d, w) -> apply(fragment, user, give));
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        AlertDialog dialog = builder.create();
        fragment.showDialog(dialog);
        if (!give) {
            dialog.redPositive();
        }
    }

    private static void fail(BaseFragment fragment, String reason) {
        BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error,
                LocaleController.getString(R.string.VgSupporterFailed),
                reason == null ? "" : reason).show();
    }

    private static void apply(BaseFragment fragment, TLRPC.User user, boolean give) {
        final int account = fragment.getCurrentAccount();
        AlertDialog progress = new AlertDialog(fragment.getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
        progress.setCanCancel(false);
        progress.show();
        refresh(posts -> {
            if (posts == null) {
                dismiss(progress);
                fail(fragment, LocaleController.getString(R.string.VgSupporterNoChannel));
                return;
            }
            channelPeer(account, peer -> {
                if (peer == null) {
                    dismiss(progress);
                    fail(fragment, LocaleController.getString(R.string.VgSupporterNoChannel));
                    return;
                }
                if (give) {
                    giveIn(account, peer, posts, user.id, ok -> finish(fragment, progress, user, give, ok));
                } else {
                    takeIn(account, peer, posts, user.id, ok -> finish(fragment, progress, user, give, ok));
                }
            });
        });
    }

    private static void finish(BaseFragment fragment, AlertDialog progress, TLRPC.User user, boolean give, String error) {
        dismiss(progress);
        if (error != null) {
            fail(fragment, error);
            return;
        }
        Set<Long> set = new HashSet<>(ids());
        if (give) {
            set.add(user.id);
        } else {
            set.remove(user.id);
        }
        ids = set;
        HashSet<String> stored = new HashSet<>();
        for (Long id : set) {
            stored.add(String.valueOf(id));
        }
        prefs().edit().putStringSet("ids", stored).apply();
        notifyChanged();
        BulletinFactory.of(fragment).createSimpleBulletin(R.raw.contact_check,
                LocaleController.formatString(give ? R.string.VgSupporterGiven : R.string.VgSupporterTaken, UserObject.getUserName(user))).show();
    }

    private static void dismiss(AlertDialog dialog) {
        try {
            dialog.dismiss();
        } catch (Exception ignore) {
        }
    }

    private static void channelPeer(int account, Utilities.Callback<TLRPC.InputPeer> callback) {
        TLRPC.InputPeer peer = MessagesController.getInstance(account).getInputPeer(-LIST_CHANNEL_ID);
        if (peer != null && peer.access_hash != 0) {
            callback.run(peer);
            return;
        }
        // the id is checked too: a channel that took over the name would not be trusted
        ChatUtils.getInstance(account).resolveChannel(LIST_CHANNEL_USERNAME, chat -> AndroidUtilities.runOnUIThread(() -> {
            if (chat != null && chat.id == LIST_CHANNEL_ID) {
                callback.run(MessagesController.getInstance(account).getInputPeer(-chat.id));
            } else {
                callback.run(null);
            }
        }));
    }

    /** The text without the line of this id (other lines kept as they are). */
    private static String withoutId(String text, long id) {
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\n")) {
            if (line.trim().equals(String.valueOf(id))) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(line);
        }
        return sb.toString();
    }

    private static void giveIn(int account, TLRPC.InputPeer peer, ArrayList<Post> posts, long userId, Utilities.Callback<String> done) {
        for (Post p : posts) {
            if (idsOf(singleton(p)).contains(userId)) {
                done.run(null); // already there
                return;
            }
        }
        for (Post p : posts) {
            if (p.text.length() + 20 < MAX_POST) {
                edit(account, peer, p.id, p.text.trim() + "\n" + userId, done);
                return;
            }
        }
        // no post yet, or all full: a new one, pinned without a notification
        TLRPC.TL_messages_sendMessage req = new TLRPC.TL_messages_sendMessage();
        req.peer = peer;
        req.message = TAG + "\n" + userId;
        req.random_id = Utilities.random.nextLong();
        req.silent = true;
        req.no_webpage = true;
        ConnectionsManager.getInstance(account).sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
            if (!(res instanceof TLRPC.Updates)) {
                done.run(err != null ? err.text : null);
                return;
            }
            TLRPC.Updates updates = (TLRPC.Updates) res;
            MessagesController.getInstance(account).processUpdates(updates, false);
            int newId = sentMessageId(updates);
            if (newId == 0) {
                done.run("NO_MESSAGE_ID");
                return;
            }
            TLRPC.TL_messages_updatePinnedMessage pin = new TLRPC.TL_messages_updatePinnedMessage();
            pin.peer = peer;
            pin.id = newId;
            pin.silent = true;
            ConnectionsManager.getInstance(account).sendRequest(pin, (res2, err2) -> AndroidUtilities.runOnUIThread(() -> {
                if (res2 instanceof TLRPC.Updates) {
                    MessagesController.getInstance(account).processUpdates((TLRPC.Updates) res2, false);
                }
                done.run(err2 != null ? err2.text : null);
            }));
        }));
    }

    private static void takeIn(int account, TLRPC.InputPeer peer, ArrayList<Post> posts, long userId, Utilities.Callback<String> done) {
        for (Post p : posts) {
            if (idsOf(singleton(p)).contains(userId)) {
                edit(account, peer, p.id, withoutId(p.text, userId), done);
                return;
            }
        }
        done.run(null); // not in the list anyway
    }

    private static ArrayList<Post> singleton(Post p) {
        ArrayList<Post> list = new ArrayList<>();
        list.add(p);
        return list;
    }

    private static void edit(int account, TLRPC.InputPeer peer, int messageId, String text, Utilities.Callback<String> done) {
        TLRPC.TL_messages_editMessage req = new TLRPC.TL_messages_editMessage();
        req.peer = peer;
        req.id = messageId;
        req.message = TextUtils.isEmpty(text) ? TAG : text;
        req.flags |= 2048;
        req.no_webpage = true;
        ConnectionsManager.getInstance(account).sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
            if (res instanceof TLRPC.Updates) {
                MessagesController.getInstance(account).processUpdates((TLRPC.Updates) res, false);
                done.run(null);
            } else {
                done.run(err != null ? err.text : "EDIT_FAILED");
            }
        }));
    }

    private static int sentMessageId(TLRPC.Updates updates) {
        ArrayList<TLRPC.Update> list = updates.updates;
        if (list == null) {
            return updates.id;
        }
        for (TLRPC.Update u : list) {
            if (u instanceof org.telegram.tgnet.tl.TL_update.TL_updateNewChannelMessage && ((org.telegram.tgnet.tl.TL_update.TL_updateNewChannelMessage) u).message != null) {
                return ((org.telegram.tgnet.tl.TL_update.TL_updateNewChannelMessage) u).message.id;
            }
            if (u instanceof org.telegram.tgnet.tl.TL_update.TL_updateMessageID) {
                return ((org.telegram.tgnet.tl.TL_update.TL_updateMessageID) u).id;
            }
        }
        return updates.id;
    }
}
