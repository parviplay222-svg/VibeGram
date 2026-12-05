/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.proxy;

import android.net.Uri;

import com.vibegram.messenger.utils.network.RemoteUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.utils.proxy.ProxySettings;

import java.util.LinkedHashSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Proxies posted in the VibeGram channel: every tg://proxy, tg://socks or t.me/proxy|socks link in its recent posts is
 * added to the proxy list (duplicates are skipped) and proxy rotation is switched on, so the app moves to a working
 * one by itself when the current one stops answering.
 */
public final class ChannelProxies {

    private static final Pattern LINK = Pattern.compile("(tg://(?:proxy|socks)\\?[^\\s]+|https?://(?:t\\.me|telegram\\.me)/(?:proxy|socks)\\?[^\\s]+)", Pattern.CASE_INSENSITIVE);

    private ChannelProxies() {
    }

    /** callback gets how many new proxies were added, or -1 when the channel could not be read. */
    public static void fetch(Utilities.Callback<Integer> callback) {
        RemoteUtils.getMessages((res, error) -> {
            if (res == null) {
                AndroidUtilities.runOnUIThread(() -> callback.run(-1));
                return;
            }
            LinkedHashSet<String> links = new LinkedHashSet<>();
            for (TLRPC.Message message : res.messages) {
                collect(message.message, links);
                if (message.entities != null) {
                    for (TLRPC.MessageEntity entity : message.entities) {
                        if (entity instanceof TLRPC.TL_messageEntityTextUrl) {
                            collect(entity.url, links);
                        }
                    }
                }
            }
            AndroidUtilities.runOnUIThread(() -> {
                int added = 0;
                ProxyController controller = ProxyController.getInstance();
                for (String link : links) {
                    try {
                        ProxySettings settings = ProxySettings.fromUri(Uri.parse(link.replace("&amp;", "&")));
                        if (settings == null) {
                            continue;
                        }
                        int before = controller.getProxyList().size();
                        controller.addProxy(new SharedConfig.ProxyInfo(settings));
                        if (controller.getProxyList().size() > before) {
                            added++;
                        }
                    } catch (Throwable t) {
                        FileLog.e(t);
                    }
                }
                if (added > 0 && !SharedConfig.proxyRotationEnabled) {
                    SharedConfig.proxyRotationEnabled = true;
                    SharedConfig.saveConfig();
                }
                callback.run(added);
            });
        });
    }

    private static void collect(String text, LinkedHashSet<String> out) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Matcher m = LINK.matcher(text);
        while (m.find()) {
            out.add(m.group(1));
        }
    }
}
