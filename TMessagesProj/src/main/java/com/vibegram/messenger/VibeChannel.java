/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger;

/**
 * The VibeGram channel. The app reads from it: remote settings, app and plugin-SDK updates, the plugin catalog and
 * the proxy list. Only posts from this channel are trusted for that.
 *
 * USERNAME lets people who are not subscribed reach the channel (public @username without the @). While it is
 * empty, the channel works for everyone who has it in their chat list.
 */
public final class VibeChannel {

    public static final long ID = 6090913966L;
    public static final String USERNAME = "vibe_grammm";

    /** Where the source code is published (GPL: everyone who gets the app can get its source). Empty = not yet. */
    public static final String SOURCE_URL = "https://github.com/parviplay222-svg/VibeGram";

    private VibeChannel() {
    }

    /**
     * Whether a channel found by {@link #USERNAME} is the VibeGram channel: same id, or (if the id written here
     * is not the channel's real id) the same public @username. With USERNAME empty only the id counts.
     */
    public static boolean matches(org.telegram.tgnet.TLRPC.Chat chat) {
        if (chat == null) {
            return false;
        }
        if (ID != 0 && chat.id == ID) {
            resolvedId = chat.id;
            return true;
        }
        if (USERNAME.isEmpty() || !org.telegram.messenger.ChatObject.isChannelAndNotMegaGroup(chat)) {
            return false;
        }
        String name = org.telegram.messenger.ChatObject.getPublicUsername(chat);
        if (name != null && name.equalsIgnoreCase(USERNAME)) {
            resolvedId = chat.id;
            return true;
        }
        return false;
    }

    private static volatile long resolvedId;

    /** The channel id to look up in the local cache: the real one once @USERNAME was resolved, else {@link #ID}. */
    public static long peerId() {
        long id = resolvedId;
        return id != 0 ? id : ID;
    }
}
