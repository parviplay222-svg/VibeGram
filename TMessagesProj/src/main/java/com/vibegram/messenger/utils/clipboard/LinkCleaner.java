package com.vibegram.messenger.utils.clipboard;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;

public final class LinkCleaner {
    private LinkCleaner() {}

    public static String clean(String text) {
        if (text == null || text.isEmpty() || !text.equals(text.trim())) {
            return text;
        }
        try {
            URI uri = new URI(text);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            String query = uri.getRawQuery();
            if (scheme == null || host == null || query == null ||
                    !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                return text;
            }
            String domain = host.toLowerCase(Locale.ROOT);
            if (domain.equals("t.me") || domain.equals("telegram.me") || domain.equals("telegram.org") ||
                    domain.endsWith(".telegram.org")) {
                return text;
            }
            boolean youtube = domain.equals("youtube.com") || domain.endsWith(".youtube.com") ||
                    domain.equals("youtu.be");
            ArrayList<String> kept = new ArrayList<>();
            boolean removed = false;
            for (String part : query.split("&", -1)) {
                String rawKey = part.split("=", 2)[0];
                String key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8.name()).toLowerCase(Locale.ROOT);
                boolean tracking = key.startsWith("utm_") || key.equals("fbclid") || key.equals("gclid") ||
                        key.equals("dclid") || key.equals("igshid") || key.equals("yclid") ||
                        key.equals("mc_cid") || key.equals("mc_eid") ||
                        (youtube && (key.equals("si") || key.equals("feature")));
                if (tracking) {
                    removed = true;
                } else {
                    kept.add(part);
                }
            }
            if (!removed) {
                return text;
            }
            int question = text.indexOf('?');
            int fragment = text.indexOf('#', question);
            String suffix = fragment < 0 ? "" : text.substring(fragment);
            return text.substring(0, question) + (kept.isEmpty() ? "" : "?" + String.join("&", kept)) + suffix;
        } catch (Exception ignored) {
            return text;
        }
    }
}
