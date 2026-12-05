/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.plugins;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.ApplicationLoader;

import java.util.List;
import java.util.Map;

/** Rule storage in SharedPreferences (same file as VibeGram 1.1). */
final class PrefsStore implements VibePlugins.Store {

    private final SharedPreferences preferences;

    private PrefsStore(SharedPreferences preferences) {
        this.preferences = preferences;
    }

    static PrefsStore create() {
        return new PrefsStore(ApplicationLoader.applicationContext.getSharedPreferences("vibegram.plugins.1", Context.MODE_PRIVATE));
    }

    @Override
    public Map<String, ?> all() {
        return preferences.getAll();
    }

    @Override
    public void write(Map<String, Object> put, List<String> remove) {
        SharedPreferences.Editor editor = preferences.edit();
        for (String key : remove) {
            editor.remove(key);
        }
        for (Map.Entry<String, Object> item : put.entrySet()) {
            Object value = item.getValue();
            if (value instanceof Boolean) {
                editor.putBoolean(item.getKey(), (Boolean) value);
            } else if (value instanceof Integer) {
                editor.putInt(item.getKey(), (Integer) value);
            } else {
                editor.putString(item.getKey(), String.valueOf(value));
            }
        }
        editor.apply();
    }
}
