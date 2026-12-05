/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.utils.ui;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;

import java.util.List;
import android.content.SharedPreferences;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LiteMode;

/**
 * Keeps a device out of a crash loop caused by the liquid glass (a GPU driver can fail natively on a shader,
 * which no try/catch sees). Each start marks a "pending" run; a run that lasts {@link #STABLE_MS} clears it.
 * If {@link #MAX_STRIKES} starts in a row die before that while the liquid glass is on, it is turned off;
 * the user can turn it on again in the power saving settings.
 */
public final class LiquidGlassGuard {

    private static final String PREFS = "vibe_liquid_glass_guard";
    private static final long STABLE_MS = 12_000;
    private static final int MAX_STRIKES = 3;

    private static boolean started;

    private LiquidGlassGuard() {
    }

    /** Call once from the main activity's onCreate. */
    public static void onAppStart() {
        if (started) {
            return;
        }
        started = true;
        try {
            final SharedPreferences prefs = ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!LiteMode.isEnabledSetting(LiteMode.FLAG_LIQUID_GLASS)) {
                prefs.edit().remove("pending").remove("strikes").apply();
                return;
            }
            // A start that did not reach 12 s counts only if the process really crashed. Swiping the app away or the
            // system killing it in the background (common on MIUI/HyperOS) is not a strike.
            int strikes = prefs.getBoolean("pending", false) && lastExitWasCrash() ? prefs.getInt("strikes", 0) + 1 : 0;
            if (strikes >= MAX_STRIKES) {
                LiteMode.toggleFlag(LiteMode.FLAG_LIQUID_GLASS, false);
                prefs.edit().remove("pending").remove("strikes").putBoolean("turned_off", true).apply();
                FileLog.e("LiquidGlassGuard: the app stopped " + strikes + " times right after start, liquid glass is turned off");
                return;
            }
            // commit, not apply: the mark has to be on disk before a crash
            prefs.edit().putBoolean("pending", true).putInt("strikes", strikes).commit();
            AndroidUtilities.runOnUIThread(() -> prefs.edit().remove("pending").remove("strikes").apply(), STABLE_MS);
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }

    /** The user switched the liquid glass on by hand: forget earlier strikes. */
    public static void reset() {
        try {
            ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }

    private static boolean lastExitWasCrash() {
        if (Build.VERSION.SDK_INT < 30) {
            return true;
        }
        try {
            final ActivityManager am = (ActivityManager) ApplicationLoader.applicationContext.getSystemService(Context.ACTIVITY_SERVICE);
            final List<ApplicationExitInfo> exits = am.getHistoricalProcessExitReasons(null, 0, 1);
            if (exits == null || exits.isEmpty()) {
                return false;
            }
            final int reason = exits.get(0).getReason();
            return reason == ApplicationExitInfo.REASON_CRASH || reason == ApplicationExitInfo.REASON_CRASH_NATIVE;
        } catch (Throwable t) {
            FileLog.e(t);
            return false;
        }
    }

    /** True once if the guard turned the liquid glass off, to tell the user. */
    public static boolean consumeTurnedOff() {
        try {
            final SharedPreferences prefs = ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (prefs.getBoolean("turned_off", false)) {
                prefs.edit().remove("turned_off").apply();
                return true;
            }
        } catch (Throwable t) {
            FileLog.e(t);
        }
        return false;
    }
}
