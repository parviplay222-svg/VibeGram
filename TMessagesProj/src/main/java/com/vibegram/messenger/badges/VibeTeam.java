/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.badges;

import android.content.Context;
import android.content.SharedPreferences;

import com.vibegram.messenger.api.dto.BadgeDTO;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stars;
import org.telegram.ui.Components.AnimatedEmojiDrawable;

/**
 * The VibeGram team, known to every VibeGram install without a server: these people get a badge next to their name
 * (an animated Plush Pepe — Telegram's collectible gift, its model shown the way Telegram shows collectible emoji
 * statuses) and a tap on it says they are on the team.
 *
 * The badge picture is the model sticker of the collectible t.me/nft/PlushPepe-1, looked up once per app start
 * (payments.getUniqueStarGift) and remembered; until it is known, the generic developer badge is shown.
 */
public final class VibeTeam {

    /** Telegram user ids of the team. */
    private static final long[] MEMBERS = {7526512670L};
    private static final String GIFT_SLUG = "PlushPepe-1";
    private static final long FALLBACK_DOCUMENT = 5359407509327085568L;

    private static volatile long documentId;
    private static volatile boolean requested;

    private VibeTeam() {
    }

    public static boolean isMember(long userId) {
        for (long id : MEMBERS) {
            if (id == userId) {
                return true;
            }
        }
        return false;
    }

    public static boolean isMember(TLRPC.User user) {
        return user != null && isMember(user.id);
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("vibe_team", Context.MODE_PRIVATE);
    }

    /** The badge of a team member (never null). */
    public static BadgeDTO badge() {
        long doc = documentId;
        if (doc == 0) {
            try {
                doc = prefs().getLong("pepe_doc", 0);
                documentId = doc;
            } catch (Throwable t) {
                FileLog.e(t);
            }
        }
        requestOnce();
        return new BadgeDTO(doc != 0 ? doc : FALLBACK_DOCUMENT, org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.VgTeamMemberCompact));
    }

    private static void requestOnce() {
        if (requested) {
            return;
        }
        requested = true;
        AndroidUtilities.runOnUIThread(() -> {
            final int account = UserConfig.selectedAccount;
            if (!UserConfig.getInstance(account).isClientActivated()) {
                requested = false;
                return;
            }
            TL_stars.getUniqueStarGift req = new TL_stars.getUniqueStarGift();
            req.slug = GIFT_SLUG;
            ConnectionsManager.getInstance(account).sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
                if (!(res instanceof TL_stars.TL_payments_uniqueStarGift)) {
                    return; // offline or not available: keep the remembered picture, try again next start
                }
                TL_stars.StarGift gift = ((TL_stars.TL_payments_uniqueStarGift) res).gift;
                TLRPC.Document model = null;
                if (gift != null && gift.attributes != null) {
                    for (TL_stars.StarGiftAttribute attribute : gift.attributes) {
                        if (attribute instanceof TL_stars.starGiftAttributeModel) {
                            model = ((TL_stars.starGiftAttributeModel) attribute).document;
                            break;
                        }
                    }
                }
                if (model == null || model.id == 0) {
                    return;
                }
                for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                    if (UserConfig.getInstance(a).isClientActivated()) {
                        AnimatedEmojiDrawable.getDocumentFetcher(a).putDocument(model);
                    }
                }
                documentId = model.id;
                try {
                    prefs().edit().putLong("pepe_doc", model.id).apply();
                } catch (Throwable t) {
                    FileLog.e(t);
                }
                // redraw names: badges created before the picture was known pick it up now
                for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                    if (UserConfig.getInstance(a).isClientActivated()) {
                        NotificationCenter.getInstance(a).postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_EMOJI_STATUS);
                    }
                }
            }));
        });
    }
}
