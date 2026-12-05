package com.vibegram.messenger.utils.clipboard;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;

import com.vibegram.messenger.VibeConfig;

import java.util.concurrent.atomic.AtomicLong;

public final class ClipboardPrivacy {
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static final AtomicLong sequence = new AtomicLong();
    private static Runnable pending;

    private ClipboardPrivacy() {}

    public static void copy(ClipboardManager clipboard, CharSequence text, String html) {
        CharSequence original = text == null ? "" : text;
        String cleaned = VibeConfig.getCleanCopiedLinks() ? LinkCleaner.clean(original.toString()) : original.toString();
        boolean changed = !cleaned.contentEquals(original);
        CharSequence copied = changed || VibeConfig.getCopyPlainText() ? cleaned : original;
        String label = "VibeGram-" + sequence.incrementAndGet();
        ClipData clip = html != null && !changed && !VibeConfig.getCopyPlainText()
                ? ClipData.newHtmlText(label, copied, html)
                : ClipData.newPlainText(label, copied);
        if (VibeConfig.getHideClipboardPreview() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        clipboard.setPrimaryClip(clip);
        synchronized (ClipboardPrivacy.class) {
            if (pending != null) {
                handler.removeCallbacks(pending);
                pending = null;
            }
            int seconds = VibeConfig.getClipboardClearSeconds();
            if (seconds <= 0) {
                return;
            }
            pending = () -> {
                synchronized (ClipboardPrivacy.class) {
                    pending = null;
                }
                try {
                    if (VibeConfig.getClipboardClearSeconds() <= 0 || !clipboard.hasPrimaryClip()) {
                        return;
                    }
                    ClipData current = clipboard.getPrimaryClip();
                    if (current == null || current.getItemCount() != 1 ||
                            !label.contentEquals(current.getDescription().getLabel()) ||
                            current.getItemAt(0).getText() == null ||
                            !copied.toString().contentEquals(current.getItemAt(0).getText())) {
                        return;
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        clipboard.clearPrimaryClip();
                    } else {
                        clipboard.setPrimaryClip(ClipData.newPlainText("", ""));
                    }
                } catch (RuntimeException ignored) {
                }
            };
            handler.postDelayed(pending, seconds * 1000L);
        }
    }
}
