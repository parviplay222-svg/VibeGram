/*
 * This is the source code of VibeGram for Android.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.speech;

import android.text.TextUtils;

import com.vibegram.messenger.VibeConfig;
import com.vibegram.messenger.speech.ui.RecognitionModelDialogs;

import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.TranscribeButton;
import org.telegram.ui.LaunchActivity;

import java.util.List;
import java.util.Locale;

/**
 * Voice and round messages to text for free, the way Premium users have it.
 * <p>
 * VibeGram can already recognise speech on the phone (Vosk, no servers), but it was off until a language model was
 * picked deep in the settings, so most people never found it. Now the "→A" button is on every voice message; the
 * first tap without Premium offers to download the model for the app's language once (≈ 45 МБ), and then
 * transcribes that message right away. Later taps transcribe on the phone, without limits.
 */
public final class FreeTranscription {

    private static final String PROVIDER = "vosk";

    private FreeTranscription() {
    }

    /** The button should be shown to someone without Premium who has not set up recognition yet. */
    public static boolean canOffer(MessageObject message, int account) {
        try {
            return message != null && (message.isVoice() || message.isRoundVideo())
                    && !UserConfig.getInstance(account).isPremium()
                    && !VoiceRecognitionController.isCustomRecognitionEnabled()
                    && modelFor(preferredLanguage()) != null;
        } catch (Throwable t) {
            FileLog.e(t);
            return false;
        }
    }

    /**
     * Called when the button is tapped to open a transcription. Returns true when it took over: recognition is not
     * set up, so it offers the model download instead of asking Telegram (which would answer "Premium only").
     */
    public static boolean interceptTap(MessageObject message) {
        if (message == null || message.messageOwner == null) {
            return false;
        }
        int account = message.currentAccount;
        if (UserConfig.getInstance(account).isPremium() || VoiceRecognitionController.isCustomRecognitionEnabled()) {
            return false;
        }
        if (!TextUtils.isEmpty(message.messageOwner.voiceTranscription) || TranscribeButton.canTranscribeTrial(message)) {
            return false; // already transcribed, or Telegram still gives a free try
        }
        BaseFragment fragment = LaunchActivity.getSafeLastFragment();
        if (fragment == null || fragment.getContext() == null) {
            return false;
        }
        String language = preferredLanguage();
        VoiceRecognitionController.RecognitionModel model;
        try {
            model = modelFor(language);
        } catch (Throwable t) {
            FileLog.e(t);
            return false;
        }
        if (model == null) {
            return false;
        }
        Runnable enableAndTranscribe = () -> {
            VibeConfig.setRecognitionLanguage(language);
            TranscribeButton.transcribeNow(message);
        };
        if (isDownloaded(language)) {
            enableAndTranscribe.run();
        } else {
            RecognitionModelDialogs.showDownloadDialog(fragment, language, model, enableAndTranscribe);
        }
        return true;
    }

    /** The app's language if a model exists for it, else Russian, else English. */
    static String preferredLanguage() {
        String app = LocaleController.getInstance().getCurrentLocale() != null
                ? LocaleController.getInstance().getCurrentLocale().getLanguage().toLowerCase(Locale.ROOT) : "ru";
        for (String candidate : new String[]{app, "ru", "en"}) {
            if (modelFor(candidate) != null) {
                return candidate;
            }
        }
        return app;
    }

    private static VoiceRecognitionController.RecognitionModel modelFor(String language) {
        List<VoiceRecognitionController.RecognitionModel> models = VoiceRecognitionController.getInstance().listAvailableModels(PROVIDER);
        if (models == null) {
            return null;
        }
        for (VoiceRecognitionController.RecognitionModel model : models) {
            if (model != null && language.equalsIgnoreCase(model.getLanguage())) {
                return model;
            }
        }
        return null;
    }

    private static boolean isDownloaded(String language) {
        List<VoiceRecognitionController.RecognitionModel> models = VoiceRecognitionController.getInstance().listDownloadedModels(PROVIDER);
        if (models != null) {
            for (VoiceRecognitionController.RecognitionModel model : models) {
                if (model != null && language.equalsIgnoreCase(model.getLanguage())) {
                    return true;
                }
            }
        }
        return false;
    }
}
