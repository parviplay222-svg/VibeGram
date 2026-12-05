/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.badges;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stars;
import org.telegram.ui.Components.AnimatedEmojiDrawable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Random;

/**
 * Telegram collectible gifts (t.me/nft/…) used as pictures: the model sticker of a collectible, looked up through
 * payments.getUniqueStarGift and kept in memory. The model is also handed to the custom-emoji cache, so it can be
 * shown as a badge after a name the way Telegram shows collectible emoji statuses.
 */
public final class Collectibles {

    /** Well-known collectibles for the random picture while exporting (number 1 of each exists). */
    private static final String[] SHOWCASE = {
            "MiniOscar-1", "MiniOscar-2", "MiniOscar-3", "DurovsCap-1", "DurovsCap-2", "PlushPepe-1", "SignetRing-1", "PreciousPeach-1", "HeartLocket-1", "LootBag-1",
            "SwissWatch-1", "ToyBear-1", "LolPop-1", "AstralShard-1", "KissedFrog-1", "IonGem-1", "MiniOscar-1",
            "ScaredCat-1", "VintageCigar-1", "JellyBunny-1", "EternalRose-1", "NekoHelmet-1", "GenieLamp-1",
            "ResistanceDog-7241",
    };

    public static final class Model {
        public final String slug;
        public final String title;
        public final TLRPC.Document document;
        /** The whole collectible: model, backdrop (its own background colours) and pattern. */
        public final TL_stars.StarGift gift;

        Model(String slug, String title, TLRPC.Document document, TL_stars.StarGift gift) {
            this.slug = slug;
            this.title = title;
            this.document = document;
            this.gift = gift;
        }
    }

    private static final HashMap<String, Model> cache = new HashMap<>();
    private static final HashMap<String, ArrayList<Utilities.Callback<Model>>> waiting = new HashMap<>();
    private static final Random random = new Random();

    private Collectibles() {
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("vibe_collectibles", Context.MODE_PRIVATE);
    }

    /** Document id of a collectible's model seen before (0 if never): lets a badge show before the network answers. */
    public static long rememberedDocumentId(String slug) {
        try {
            return prefs().getLong(slug, 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Loads a collectible's model; the callback runs on the UI thread with null when it is not available. */
    public static void load(String slug, Utilities.Callback<Model> callback) {
        AndroidUtilities.runOnUIThread(() -> {
            Model known = cache.get(slug);
            if (known != null) {
                callback.run(known);
                return;
            }
            ArrayList<Utilities.Callback<Model>> list = waiting.get(slug);
            if (list != null) {
                list.add(callback);
                return;
            }
            list = new ArrayList<>();
            list.add(callback);
            waiting.put(slug, list);
            final int account = UserConfig.selectedAccount;
            TL_stars.getUniqueStarGift req = new TL_stars.getUniqueStarGift();
            req.slug = slug;
            ConnectionsManager.getInstance(account).sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
                Model model = null;
                try {
                    if (res instanceof TL_stars.TL_payments_uniqueStarGift) {
                        TL_stars.StarGift gift = ((TL_stars.TL_payments_uniqueStarGift) res).gift;
                        if (gift != null && gift.attributes != null) {
                            for (TL_stars.StarGiftAttribute attribute : gift.attributes) {
                                if (attribute instanceof TL_stars.starGiftAttributeModel && ((TL_stars.starGiftAttributeModel) attribute).document != null) {
                                    String title = gift.title != null ? gift.title + (gift.num > 0 ? " #" + gift.num : "") : slug;
                                    model = new Model(slug, title, ((TL_stars.starGiftAttributeModel) attribute).document, gift);
                                    break;
                                }
                            }
                        }
                    }
                    if (model != null) {
                        cache.put(slug, model);
                        prefs().edit().putLong(slug, model.document.id).apply();
                        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                            if (UserConfig.getInstance(a).isClientActivated()) {
                                AnimatedEmojiDrawable.getDocumentFetcher(a).putDocument(model.document);
                            }
                        }
                    }
                } catch (Throwable t) {
                    FileLog.e(t);
                    model = null;
                }
                ArrayList<Utilities.Callback<Model>> callbacks = waiting.remove(slug);
                if (callbacks != null) {
                    for (Utilities.Callback<Model> c : callbacks) {
                        try {
                            c.run(model);
                        } catch (Throwable t) {
                            FileLog.e(t);
                        }
                    }
                }
            }));
        });
    }

    /** A random well-known collectible; tries up to three before giving up (callback gets null). UI thread. */
    public static void random(Utilities.Callback<Model> callback) {
        tryRandom(callback, 3);
    }

    private static void tryRandom(Utilities.Callback<Model> callback, int attempts) {
        String slug = SHOWCASE[random.nextInt(SHOWCASE.length)];
        load(slug, model -> {
            if (model != null || attempts <= 1) {
                callback.run(model);
            } else {
                tryRandom(callback, attempts - 1);
            }
        });
    }
}
