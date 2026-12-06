/*
 * This is the source code of VibeGram for Android.
 */

package com.vibegram.messenger.updater;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Base64;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.LaunchActivity;

import java.io.File;
import java.util.ArrayList;

/**
 * Updates from the VibeGram updates channel (t.me/vibegram_app).
 * <p>
 * Each time the app comes to the screen it reads the last posts of the channel, picks the newest APK that fits this
 * phone (same flavor, an ABI it runs) and that is newer than the running build ({@link ChannelRelease}), and asks the
 * user to update ("Обновить" / "Позже"). The download runs in FileLoader, so it goes on when the window is closed;
 * the button in the chat list shows the progress, and installing hands the file to {@link UpdaterUtils#installUpdate}.
 * <p>
 * Everything here runs on the UI thread.
 */
public final class VibeUpdater implements NotificationCenter.NotificationCenterDelegate {

    public static final String CHANNEL_USERNAME = "vibegram_app";
    public static final long CHANNEL_ID = 5671874763L;

    private static final String PREFS = "vibe_updater";
    private static final long CHECK_INTERVAL_MS = 60_000L;
    private static final long LATER_PAUSE_MS = 20 * 60_000L;
    private static final long REQUEST_TIMEOUT_MS = 30_000L;
    private static final int HISTORY_LIMIT = 40;

    public static final int STATE_NONE = 0, STATE_AVAILABLE = 1, STATE_DOWNLOADING = 2, STATE_READY = 3;

    public interface Listener {
        void onUpdateStateChanged();
    }

    private static VibeUpdater instance;

    public static VibeUpdater getInstance() {
        if (instance == null) {
            instance = new VibeUpdater();
        }
        return instance;
    }

    private final ArrayList<Listener> listeners = new ArrayList<>();
    private final SharedPreferences prefs;
    private final ChannelRelease installed;

    private TLRPC.Message message;
    private TLRPC.Document document;
    private ChannelRelease release;
    private MessageObject parentObject;
    private int account = -1;

    private boolean downloading;
    private boolean ready;
    private long loadedBytes;
    private long totalBytes;
    private int observedAccount = -1;

    private boolean checking;
    private int checkGeneration;
    private long lastCheckTime;
    private long retryAfter;
    private long lastPromptTime;
    private boolean installAfterPermission;
    private boolean announcedReady;

    private VibeUpdater() {
        Context context = ApplicationLoader.applicationContext;
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        installed = ChannelRelease.installed(BuildVars.BUILD_VERSION_STRING, BuildConfig.VIBE_HOOK_EMBEDDED ? "full" : "lite", null, buildStamp(context));
        restore();
    }

    private static String buildStamp(Context context) {
        try {
            return context.getResources().getString(R.string.vibe_build_stamp);
        } catch (Throwable t) {
            return "";
        }
    }

    // ------------------------------------------------------------------ state

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void notifyListeners() {
        for (Listener l : new ArrayList<>(listeners)) {
            try {
                l.onUpdateStateChanged();
            } catch (Throwable t) {
                FileLog.e(t);
            }
        }
    }

    public boolean hasUpdate() {
        return document != null && release != null;
    }

    public int getState() {
        if (!hasUpdate()) {
            return STATE_NONE;
        }
        if (ready) {
            return STATE_READY;
        }
        return downloading ? STATE_DOWNLOADING : STATE_AVAILABLE;
    }

    /** 0..1 while downloading. */
    public float getProgress() {
        if (ready) {
            return 1f;
        }
        long total = totalBytes > 0 ? totalBytes : (document != null ? document.size : 0);
        return total > 0 ? Math.max(0f, Math.min(1f, loadedBytes / (float) total)) : 0f;
    }

    public long getLoadedBytes() {
        return ready && document != null ? document.size : loadedBytes;
    }

    public long getTotalBytes() {
        return totalBytes > 0 ? totalBytes : (document != null ? document.size : 0);
    }

    public String getVersionName() {
        if (release == null) {
            return "";
        }
        String v = release.versionName();
        return TextUtils.isEmpty(v) ? BuildVars.BUILD_VERSION_STRING : v;
    }

    /** "6 дек., 14:32" from the build stamp, or the post date when the name has no time. */
    public String getBuildDate() {
        long ms = 0;
        if (release != null && release.stamp > 0) {
            long s = release.stamp;
            long date = s / 10000, hhmm = s % 10000;
            boolean hasTime = hhmm >= 0 && hhmm < 2400 && s % 10000 != 9999;
            if (!hasTime) {
                date = (s + 1) / 10000;
            }
            java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
            c.clear();
            c.set((int) (date / 10000), (int) (date / 100 % 100) - 1, (int) (date % 100), hasTime ? (int) (hhmm / 100) : 12, hasTime ? (int) (hhmm % 100) : 0);
            ms = c.getTimeInMillis();
            if (!hasTime) {
                return LocaleController.getInstance().getFormatterDayMonth().format(ms);
            }
        } else if (message != null) {
            ms = message.date * 1000L;
        }
        if (ms == 0) {
            return "";
        }
        return LocaleController.formatString(R.string.formatDateAtTime,
                LocaleController.getInstance().getFormatterDayMonth().format(ms),
                LocaleController.getInstance().getFormatterDay().format(ms));
    }

    /** The text of the channel post, if it has one (the changelog). */
    public String getNotes() {
        return message != null && message.message != null ? message.message.trim() : "";
    }

    private int account() {
        if (account >= 0 && account < UserConfig.MAX_ACCOUNT_COUNT && UserConfig.getInstance(account).isClientActivated()) {
            return account;
        }
        return UserConfig.selectedAccount;
    }

    // ------------------------------------------------------------------ storing

    private void restore() {
        try {
            String raw = prefs.getString("message", null);
            if (raw == null) {
                return;
            }
            byte[] bytes = Base64.decode(raw, Base64.DEFAULT);
            SerializedData data = new SerializedData(bytes);
            TLRPC.Message stored = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false);
            data.cleanup();
            ChannelRelease r = stored != null ? releaseOf(stored) : null;
            if (r == null || !r.isNewerThan(installed) || !r.fits(installed, Build.SUPPORTED_ABIS)) {
                // the update was installed (or does not apply any more): forget it and drop the downloaded file
                TLRPC.Document old = stored != null ? documentOf(stored) : null;
                clearStored();
                deleteFileLater(old);
                return;
            }
            message = stored;
            document = documentOf(stored);
            release = r;
            account = prefs.getInt("account", UserConfig.selectedAccount);
            ready = isFileComplete();
        } catch (Throwable t) {
            FileLog.e(t);
            clearStored();
        }
    }

    private void store() {
        if (message == null) {
            clearStored();
            return;
        }
        try {
            SerializedData data = new SerializedData(message.getObjectSize());
            message.serializeToStream(data);
            String raw = Base64.encodeToString(data.toByteArray(), Base64.NO_WRAP);
            data.cleanup();
            prefs.edit().putString("message", raw).putInt("account", account).apply();
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }

    private void clearStored() {
        prefs.edit().remove("message").remove("account").apply();
    }

    private static TLRPC.Document documentOf(TLRPC.Message m) {
        if (m == null || !(m.media instanceof TLRPC.TL_messageMediaDocument) || m.media.document == null) {
            return null;
        }
        return m.media.document instanceof TLRPC.TL_document ? m.media.document : null;
    }

    private static ChannelRelease releaseOf(TLRPC.Message m) {
        TLRPC.Document d = documentOf(m);
        if (d == null) {
            return null;
        }
        return ChannelRelease.parse(FileLoader.getDocumentFileName(d), d.mime_type);
    }

    private File apkFile() {
        if (document == null) {
            return null;
        }
        try {
            return FileLoader.getInstance(account()).getPathToAttach(document, true);
        } catch (Throwable t) {
            FileLog.e(t);
            return null;
        }
    }

    private boolean isFileComplete() {
        File f = apkFile();
        return f != null && f.exists() && f.length() > 0 && (document.size <= 0 || f.length() == document.size);
    }

    private void deleteFileLater(TLRPC.Document old) {
        if (old == null) {
            return;
        }
        final int acc = UserConfig.selectedAccount;
        Utilities.globalQueue.postRunnable(() -> {
            try {
                File f = FileLoader.getInstance(acc).getPathToAttach(old, true);
                if (f != null && f.exists() && !f.delete()) {
                    f.deleteOnExit();
                }
            } catch (Throwable t) {
                FileLog.e(t);
            }
        });
    }

    // ------------------------------------------------------------------ checking

    /** Called from LaunchActivity each time the app is opened or comes back; {@code force} from "check for updates". */
    public void check(LaunchActivity activity, boolean force, Browser.Progress progress) {
        if (!force) {
            maybePrompt(activity, false);
        }
        long now = System.currentTimeMillis();
        if (checking || (!force && (now - lastCheckTime < CHECK_INTERVAL_MS || now < retryAfter))) {
            if (progress != null) {
                progress.end();
            }
            return;
        }
        final int acc = UserConfig.selectedAccount;
        if (!UserConfig.getInstance(acc).isClientActivated()) {
            if (progress != null) {
                progress.end();
            }
            return;
        }
        checking = true;
        lastCheckTime = now;
        final int generation = ++checkGeneration;
        if (progress != null) {
            progress.init();
        }
        Runnable timeout = () -> finishCheck(generation, acc, null, force, progress, true);
        AndroidUtilities.runOnUIThread(timeout, REQUEST_TIMEOUT_MS);
        Utilities.Callback<TLRPC.InputPeer> withPeer = peer -> {
            if (peer == null) {
                AndroidUtilities.cancelRunOnUIThread(timeout);
                finishCheck(generation, acc, null, force, progress, true);
                return;
            }
            TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
            req.peer = peer;
            req.limit = HISTORY_LIMIT;
            ConnectionsManager.getInstance(acc).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
                AndroidUtilities.cancelRunOnUIThread(timeout);
                if (error != null || !(response instanceof TLRPC.messages_Messages)) {
                    finishCheck(generation, acc, null, force, progress, true);
                } else {
                    finishCheck(generation, acc, (TLRPC.messages_Messages) response, force, progress, false);
                }
            }));
        };
        resolvePeer(acc, withPeer);
    }

    private void resolvePeer(int acc, Utilities.Callback<TLRPC.InputPeer> callback) {
        MessagesController controller = MessagesController.getInstance(acc);
        TLRPC.Chat known = controller.getChat(CHANNEL_ID);
        if (known == null || known.access_hash == 0) {
            long resolvedId = prefs.getLong("channelId", 0);
            known = resolvedId != 0 ? controller.getChat(resolvedId) : null;
        }
        if (known != null && known.access_hash != 0) {
            callback.run(inputPeer(known));
            return;
        }
        controller.getUserNameResolver().resolve(CHANNEL_USERNAME, peerId -> {
            TLRPC.Chat chat = peerId != null && peerId < 0 && peerId != Long.MIN_VALUE ? controller.getChat(-peerId) : null;
            if (chat != null && chat.access_hash != 0 && (chat.id == CHANNEL_ID || ChatObject.isChannelAndNotMegaGroup(chat))) {
                prefs.edit().putLong("channelId", chat.id).apply();
                callback.run(inputPeer(chat));
            } else {
                callback.run(null);
            }
        });
    }

    private static TLRPC.InputPeer inputPeer(TLRPC.Chat chat) {
        TLRPC.TL_inputPeerChannel peer = new TLRPC.TL_inputPeerChannel();
        peer.channel_id = chat.id;
        peer.access_hash = chat.access_hash;
        return peer;
    }

    private void finishCheck(int generation, int acc, TLRPC.messages_Messages res, boolean force, Browser.Progress progress, boolean failed) {
        if (generation != checkGeneration || !checking) {
            return;
        }
        checking = false;
        if (progress != null) {
            progress.end();
        }
        if (!failed) {
            retryAfter = 0;
        }
        if (failed) {
            // no network or the channel did not resolve: try again later, not on every return to the app
            // (username lookups have tight flood limits)
            retryAfter = System.currentTimeMillis() + 10 * 60_000L;
            if (force) {
                bulletin(R.raw.error, LocaleController.getString(R.string.VgUpdateCheckFailed));
            }
            return;
        }
        MessagesController controller = MessagesController.getInstance(acc);
        controller.putUsers(res.users, false);
        controller.putChats(res.chats, false);

        TLRPC.Message best = null;
        ChannelRelease bestRelease = null;
        String[] abis = Build.SUPPORTED_ABIS;
        for (TLRPC.Message m : res.messages) {
            ChannelRelease r = releaseOf(m);
            if (r == null || !r.fits(installed, abis) || !r.isNewerThan(installed)) {
                continue;
            }
            int c = bestRelease == null ? 1 : r.compareTo(bestRelease, abis);
            if (c > 0 || c == 0 && m.date > best.date) {
                best = m;
                bestRelease = r;
            }
        }

        if (best == null) {
            if (hasUpdate()) {
                // the post is gone, or what we offered is no longer newer: stop offering it
                drop();
            }
            if (force) {
                bulletin(R.raw.chats_infotip, LocaleController.getString(R.string.YourVersionIsLatest));
            }
            return;
        }

        TLRPC.Document bestDocument = documentOf(best);
        boolean same = document != null && bestDocument != null && document.id == bestDocument.id;
        if (!same) {
            drop();
        }
        message = best;
        document = bestDocument;
        release = bestRelease;
        account = acc;
        parentObject = null; // rebuilt with the fresh file reference
        if (!downloading) {
            ready = isFileComplete();
        }
        store();
        notifyListeners();
        if (!same) {
            lastPromptTime = 0;
            announcedReady = false;
        }
        LaunchActivity activity = LaunchActivity.instance;
        if (activity != null) {
            maybePrompt(activity, force);
        }
    }

    /** Forget the current update: stop its download and delete its file. */
    private void drop() {
        TLRPC.Document old = document;
        if (downloading && old != null) {
            try {
                FileLoader.getInstance(account()).cancelLoadFile(old);
            } catch (Throwable t) {
                FileLog.e(t);
            }
        }
        stopObserving();
        downloading = false;
        ready = false;
        loadedBytes = 0;
        totalBytes = 0;
        message = null;
        document = null;
        release = null;
        parentObject = null;
        installAfterPermission = false;
        clearStored();
        deleteFileLater(old);
        notifyListeners();
    }

    // ------------------------------------------------------------------ asking

    /** Shows the update window unless the user said "later" a short while ago (or it is already on screen). */
    public void maybePrompt(LaunchActivity activity, boolean force) {
        if (activity == null || activity.isFinishing() || !hasUpdate()) {
            return;
        }
        if (installAfterPermission && canInstallPackages(activity)) {
            installAfterPermission = false;
            install(activity);
            return;
        }
        if (VibeUpdateSheet.isOpen() || SharedConfig.isWaitingForPasscodeEnter) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!force) {
            if (downloading) {
                return; // the button in the chat list already shows it
            }
            if (now < prefs.getLong("laterUntil", 0) || now - lastPromptTime < 60_000L) {
                return;
            }
        }
        BaseFragment fragment = LaunchActivity.getSafeLastFragment();
        if (fragment == null || fragment.getParentActivity() == null) {
            return;
        }
        lastPromptTime = now;
        VibeUpdateSheet.show(fragment.getParentActivity());
    }

    /** "Позже": do not ask again for a while; the button in the chat list stays. */
    public void later() {
        prefs.edit().putLong("laterUntil", System.currentTimeMillis() + LATER_PAUSE_MS).apply();
    }

    // ------------------------------------------------------------------ downloading

    public void startDownload() {
        if (!hasUpdate() || downloading) {
            return;
        }
        if (isFileComplete()) {
            ready = true;
            notifyListeners();
            return;
        }
        int acc = account();
        startObserving(acc);
        if (parentObject == null) {
            try {
                parentObject = new MessageObject(acc, message, false, false);
            } catch (Throwable t) {
                FileLog.e(t);
            }
        }
        downloading = true;
        ready = false;
        announcedReady = false;
        totalBytes = document.size;
        long[] sizes = ImageLoader.getInstance().getFileProgressSizes(FileLoader.getAttachFileName(document));
        loadedBytes = sizes != null && sizes.length > 0 ? sizes[0] : 0;
        try {
            FileLoader.getInstance(acc).loadFile(document, parentObject != null ? parentObject : "update", FileLoader.PRIORITY_HIGH, 1);
        } catch (Throwable t) {
            FileLog.e(t);
            downloading = false;
            stopObserving();
        }
        notifyListeners();
    }

    public void cancelDownload() {
        if (!downloading || document == null) {
            return;
        }
        try {
            FileLoader.getInstance(account()).cancelLoadFile(document);
        } catch (Throwable t) {
            FileLog.e(t);
        }
        downloading = false;
        loadedBytes = 0;
        stopObserving();
        notifyListeners();
    }

    private void startObserving(int acc) {
        if (observedAccount == acc) {
            return;
        }
        stopObserving();
        observedAccount = acc;
        NotificationCenter nc = NotificationCenter.getInstance(acc);
        nc.addObserver(this, NotificationCenter.fileLoadProgressChanged);
        nc.addObserver(this, NotificationCenter.fileLoaded);
        nc.addObserver(this, NotificationCenter.fileLoadFailed);
    }

    private void stopObserving() {
        if (observedAccount < 0) {
            return;
        }
        NotificationCenter nc = NotificationCenter.getInstance(observedAccount);
        nc.removeObserver(this, NotificationCenter.fileLoadProgressChanged);
        nc.removeObserver(this, NotificationCenter.fileLoaded);
        nc.removeObserver(this, NotificationCenter.fileLoadFailed);
        observedAccount = -1;
    }

    @Override
    public void didReceivedNotification(int id, int acc, Object... args) {
        if (document == null || args == null || args.length == 0 || !(args[0] instanceof String)) {
            return;
        }
        String name = FileLoader.getAttachFileName(document);
        if (!name.equals(args[0])) {
            return;
        }
        if (id == NotificationCenter.fileLoadProgressChanged) {
            if (args.length >= 3 && args[1] instanceof Long && args[2] instanceof Long) {
                loadedBytes = (Long) args[1];
                long total = (Long) args[2];
                if (total > 0) {
                    totalBytes = total;
                }
                if (!downloading && !ready) {
                    downloading = true;
                }
                notifyListeners();
            }
        } else if (id == NotificationCenter.fileLoaded) {
            downloading = false;
            stopObserving();
            ready = isFileComplete() || apkFile() != null && apkFile().exists();
            notifyListeners();
            if (ready) {
                announceReady();
            }
        } else if (id == NotificationCenter.fileLoadFailed) {
            downloading = false;
            loadedBytes = 0;
            stopObserving();
            notifyListeners();
            int reason = args.length > 1 && args[1] instanceof Integer ? (Integer) args[1] : 0;
            if (reason != 1) { // 1 = cancelled
                bulletin(R.raw.error, LocaleController.getString(R.string.VgUpdateDownloadFailed));
            }
        }
    }

    /** When the file is ready and the update window is closed, say so with a button to install. */
    private void announceReady() {
        if (announcedReady || VibeUpdateSheet.isOpen()) {
            return;
        }
        announcedReady = true;
        BaseFragment fragment = LaunchActivity.getSafeLastFragment();
        if (fragment == null || fragment.getParentActivity() == null) {
            return;
        }
        BulletinFactory.of(fragment).createSimpleBulletin(R.raw.ic_download, LocaleController.getString(R.string.VgUpdateReadyBulletin),
                LocaleController.getString(R.string.VgUpdateInstall), () -> {
                    Activity a = fragment.getParentActivity();
                    if (a != null) {
                        install(a);
                    }
                }).show();
    }

    // ------------------------------------------------------------------ installing

    public static boolean canInstallPackages(Context context) {
        if (Build.VERSION.SDK_INT < 26) {
            return true;
        }
        try {
            return context.getPackageManager().canRequestPackageInstalls();
        } catch (Throwable t) {
            return true;
        }
    }

    public void install(Activity activity) {
        if (activity == null || !hasUpdate()) {
            return;
        }
        if (!isFileComplete()) {
            ready = false;
            notifyListeners();
            startDownload();
            return;
        }
        if (!canInstallPackages(activity)) {
            // Android asks once: "allow VibeGram to install apps". When the user comes back, installing goes on.
            installAfterPermission = true;
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(intent);
                bulletin(R.raw.permission_request_folder, LocaleController.getString(R.string.VgUpdateAllowInstall));
            } catch (Throwable t) {
                FileLog.e(t);
                installAfterPermission = false;
                UpdaterUtils.installUpdate(activity, document);
            }
            return;
        }
        UpdaterUtils.installUpdate(activity, document);
    }

    private static void bulletin(int raw, String text) {
        BaseFragment fragment = LaunchActivity.getSafeLastFragment();
        if (fragment != null && fragment.getParentActivity() != null) {
            BulletinFactory.of(fragment).createSimpleBulletin(raw, text).show();
        }
    }
}
