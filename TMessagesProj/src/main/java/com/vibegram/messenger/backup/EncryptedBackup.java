/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.backup;

import android.content.Context;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.collection.LongSparseArray;

import com.vibegram.messenger.deleted.DeletedMessages;
import com.vibegram.messenger.history.MessageHistory;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DispatchQueue;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.ShareAlert;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypted local backup: VibeGram settings and the local message archive (edit history, saved deleted marks)
 * in one .vgbak file, locked with a password.
 *
 * File: "VGBK" | version 1 | PBKDF2 iterations (int) | salt (16) | IV (16) | AES-256-CTR(zip) | HMAC-SHA256 (32).
 * The keys come from PBKDF2-HMAC-SHA1 (available on every Android version VibeGram runs on); the HMAC covers
 * everything before it and is checked before a single byte is decrypted, so a wrong password or a damaged file
 * changes nothing. Both directions stream: the archive never has to fit in memory.
 */
public final class EncryptedBackup {

    public static final String EXTENSION = ".vgbak";
    private static final byte[] MAGIC = {'V', 'G', 'B', 'K'};
    private static final int VERSION = 1;
    private static final int ITERATIONS = 120_000;
    private static final int HEADER = 4 + 1 + 4 + 16 + 16;
    private static final int MAC_LEN = 32;
    private static final int MIN_PASSWORD = 6;
    private static final long MAX_SETTINGS = 4 * 1024 * 1024;
    private static final Pattern DB_ENTRY = Pattern.compile("^db/vibe_(history|deleted|streaks)_\\d{1,2}\\.db$");
    private static final DispatchQueue worker = new DispatchQueue("vibeBackup");
    private static volatile boolean busy;

    private EncryptedBackup() {
    }

    public static boolean isEncryptedBackup(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).endsWith(EXTENSION);
    }

    // ---------------------------------------------------------------- UI

    /** Asks for a password (twice), builds the file and opens the share sheet (e.g. to Saved Messages). */
    public static void create(BaseFragment fragment) {
        if (fragment == null || fragment.getParentActivity() == null) {
            return;
        }
        if (busy) {
            BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error, LocaleController.getString(R.string.VgBackupBusy)).show();
            return;
        }
        Context context = fragment.getParentActivity();
        EditTextBoldCursor first = passwordField(context, fragment, LocaleController.getString(R.string.VgBackupPassword));
        EditTextBoldCursor second = passwordField(context, fragment, LocaleController.getString(R.string.VgBackupPasswordRepeat));
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(first, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 40, 24, 4, 24, 0));
        box.addView(second, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 40, 24, 8, 24, 0));

        AlertDialog.Builder builder = new AlertDialog.Builder(context, fragment.getResourceProvider());
        builder.setTitle(LocaleController.getString(R.string.VgBackupCreate));
        builder.setMessage(LocaleController.getString(R.string.VgBackupCreateInfo));
        builder.setView(box);
        builder.setPositiveButton(LocaleController.getString(R.string.VgBackupCreateButton), null);
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        AlertDialog dialog = builder.create();
        fragment.showDialog(dialog);
        android.view.View positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (positive != null) {
            positive.setOnClickListener(v -> {
                String a = first.getText().toString();
                String b = second.getText().toString();
                if (a.length() < MIN_PASSWORD) {
                    AndroidUtilities.shakeViewSpring(first, -6);
                    BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error, LocaleController.formatString(R.string.VgBackupPasswordShort, MIN_PASSWORD)).show();
                    return;
                }
                if (!a.equals(b)) {
                    AndroidUtilities.shakeViewSpring(second, -6);
                    BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error, LocaleController.getString(R.string.VgBackupPasswordMismatch)).show();
                    return;
                }
                dialog.dismiss();
                runCreate(fragment, a.toCharArray());
            });
        }
    }

    /** Opened from a .vgbak file in a chat: asks for the password and restores. */
    public static void restore(BaseFragment fragment, File file) {
        if (fragment == null || fragment.getParentActivity() == null || file == null || !file.exists()) {
            return;
        }
        if (busy) {
            BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error, LocaleController.getString(R.string.VgBackupBusy)).show();
            return;
        }
        Context context = fragment.getParentActivity();
        EditTextBoldCursor field = passwordField(context, fragment, LocaleController.getString(R.string.VgBackupPassword));
        FrameLayout box = new FrameLayout(context);
        box.addView(field, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 40, Gravity.TOP, 24, 4, 24, 0));

        AlertDialog.Builder builder = new AlertDialog.Builder(context, fragment.getResourceProvider());
        builder.setTitle(LocaleController.getString(R.string.VgBackupRestore));
        builder.setMessage(LocaleController.getString(R.string.VgBackupRestoreInfo));
        builder.setView(box);
        builder.setPositiveButton(LocaleController.getString(R.string.VgBackupRestoreButton), (d, w) -> {
            String password = field.getText().toString();
            if (password.isEmpty()) {
                return;
            }
            runRestore(fragment, file, password.toCharArray());
        });
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        fragment.showDialog(builder.create());
    }

    private static EditTextBoldCursor passwordField(Context context, BaseFragment fragment, String hint) {
        EditTextBoldCursor field = new EditTextBoldCursor(context);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        field.setSingleLine(true);
        field.setHint(hint);
        field.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, fragment.getResourceProvider()));
        field.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint, fragment.getResourceProvider()));
        field.setCursorColor(Theme.getColor(Theme.key_dialogTextBlack, fragment.getResourceProvider()));
        field.setLineColors(Theme.getColor(Theme.key_dialogInputField, fragment.getResourceProvider()), Theme.getColor(Theme.key_dialogInputFieldActivated, fragment.getResourceProvider()), Theme.getColor(Theme.key_text_RedBold, fragment.getResourceProvider()));
        return field;
    }

    private static AlertDialog progress(BaseFragment fragment) {
        AlertDialog progress = new AlertDialog(fragment.getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
        progress.setCanCancel(false);
        progress.show();
        return progress;
    }

    private static void dismiss(AlertDialog dialog) {
        try {
            dialog.dismiss();
        } catch (Exception ignore) {
        }
    }

    private static void runCreate(BaseFragment fragment, char[] password) {
        busy = true;
        AlertDialog progress = progress(fragment);
        worker.postRunnable(() -> {
            File out = null;
            Throwable error = null;
            try {
                out = build(password);
            } catch (Throwable t) {
                FileLog.e(t);
                error = t;
            } finally {
                Arrays.fill(password, '\0');
                busy = false;
            }
            final File result = out;
            final boolean failed = error != null || out == null;
            AndroidUtilities.runOnUIThread(() -> {
                dismiss(progress);
                if (fragment.getParentActivity() == null) {
                    return;
                }
                if (failed) {
                    BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error, LocaleController.getString(R.string.VgBackupFailed)).show();
                    return;
                }
                fragment.showDialog(new ShareAlert(fragment.getParentActivity(), null, null, result.getAbsolutePath(), null, null, false, null, null, false, false, false, null, null) {
                    @Override
                    protected void onSend(LongSparseArray<TLRPC.Dialog> dids, int count, TLRPC.TL_forumTopic topic, boolean showToast) {
                        if (showToast) {
                            AndroidUtilities.runOnUIThread(() -> BulletinFactory.of(fragment).createSimpleBulletin(R.raw.contact_check, LocaleController.getString(R.string.VgBackupSaved)).show(), 250);
                        }
                    }
                });
            });
        });
    }

    private static void runRestore(BaseFragment fragment, File file, char[] password) {
        busy = true;
        AlertDialog progress = progress(fragment);
        worker.postRunnable(() -> {
            String settings = null;
            int error = 0;
            try {
                settings = unpack(file, password);
            } catch (WrongPasswordException e) {
                error = R.string.VgBackupWrongPassword;
            } catch (Throwable t) {
                FileLog.e(t);
                error = R.string.VgBackupFailed;
            } finally {
                Arrays.fill(password, '\0');
                busy = false;
            }
            final String json = settings;
            final int errorText = error;
            AndroidUtilities.runOnUIThread(() -> {
                dismiss(progress);
                if (fragment.getParentActivity() == null) {
                    return;
                }
                if (errorText != 0) {
                    BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error, LocaleController.getString(errorText)).show();
                    return;
                }
                if (!TextUtils.isEmpty(json)) {
                    try {
                        File tmp = new File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE), PreferencesUtils.generateBackupName("restore"));
                        try (FileOutputStream os = new FileOutputStream(tmp)) {
                            os.write(json.getBytes(StandardCharsets.UTF_8));
                        }
                        PreferencesUtils.getInstance().importSettings(tmp, fragment.getParentActivity(), fragment.getParentLayout());
                        tmp.delete();
                    } catch (Throwable t) {
                        FileLog.e(t);
                    }
                }
                BulletinFactory.of(fragment).createSimpleBulletin(R.raw.contact_check, LocaleController.getString(R.string.VgBackupRestored)).show();
            });
        });
    }

    // ---------------------------------------------------------------- work (background)

    private static File databaseFile(String name) {
        return ApplicationLoader.applicationContext.getDatabasePath(name);
    }

    /** Runs a task on a queue and waits for it (the archive's own queues, so nothing writes while files are copied). */
    private static void runOn(DispatchQueue queue, Runnable task) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        Throwable[] error = new Throwable[1];
        queue.postRunnable(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                error[0] = t;
            } finally {
                latch.countDown();
            }
        });
        latch.await();
        if (error[0] != null) {
            FileLog.e(error[0]);
        }
    }

    private static void copy(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
        }
    }

    private static File build(char[] password) throws Exception {
        File dir = new File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE), "vibe_backup_tmp");
        deleteDir(dir);
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("no temp dir");
        }
        try {
            // snapshot the archive: closing folds the WAL into the .db file
            runOn(MessageHistory.getQueue(), () -> {
                MessageHistory.closeAll();
                snapshot(dir, "vibe_history_");
            });
            runOn(DeletedMessages.getQueue(), () -> {
                DeletedMessages.closeAll();
                snapshot(dir, "vibe_deleted_");
            });
            runOn(com.vibegram.messenger.streak.StreakController.getQueue(), () -> {
                com.vibegram.messenger.streak.StreakController.closeAll();
                snapshot(dir, "vibe_streaks_");
            });
            String settings = PreferencesUtils.getInstance().getBackup(false);

            String date = new SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(new Date());
            File out = new File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE), "VibeGram-backup-" + date + EXTENSION);
            if (out.exists()) {
                out.delete();
            }

            SecureRandom random = new SecureRandom();
            byte[] salt = new byte[16];
            byte[] iv = new byte[16];
            random.nextBytes(salt);
            random.nextBytes(iv);
            byte[][] keys = deriveKeys(password, salt, ITERATIONS);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keys[1], "HmacSHA256"));

            byte[] header = header(salt, iv, ITERATIONS);
            try (FileOutputStream file = new FileOutputStream(out)) {
                file.write(header);
                mac.update(header);
                MacOutputStream macStream = new MacOutputStream(file, mac);
                Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keys[0], "AES"), new IvParameterSpec(iv));
                CipherOutputStream cipherStream = new CipherOutputStream(new NonClosingOutputStream(macStream), cipher);
                try (ZipOutputStream zip = new ZipOutputStream(cipherStream)) {
                    zip.putNextEntry(new ZipEntry("settings.json"));
                    zip.write(settings.getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                    File[] files = dir.listFiles();
                    if (files != null) {
                        byte[] buffer = new byte[64 * 1024];
                        for (File f : files) {
                            zip.putNextEntry(new ZipEntry("db/" + f.getName()));
                            try (InputStream in = new FileInputStream(f)) {
                                int n;
                                while ((n = in.read(buffer)) > 0) {
                                    zip.write(buffer, 0, n);
                                }
                            }
                            zip.closeEntry();
                        }
                    }
                }
                file.write(mac.doFinal());
            }
            Arrays.fill(keys[0], (byte) 0);
            Arrays.fill(keys[1], (byte) 0);
            return out;
        } finally {
            deleteDir(dir);
        }
    }

    private static void snapshot(File dir, String prefix) {
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            File db = databaseFile(prefix + a + ".db");
            if (db.exists() && db.length() > 0) {
                try {
                    copy(db, new File(dir, db.getName()));
                } catch (IOException e) {
                    FileLog.e(e);
                }
            }
        }
    }

    /** Checks and decrypts the file; database files are put in place, the settings JSON is returned. */
    private static String unpack(File file, char[] password) throws Exception {
        long length = file.length();
        if (length < HEADER + MAC_LEN) {
            throw new WrongPasswordException();
        }
        byte[] header = new byte[HEADER];
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            in.readFully(header);
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (header[i] != MAGIC[i]) {
                throw new WrongPasswordException();
            }
        }
        if (header[4] != VERSION) {
            throw new IOException("unknown backup version " + header[4]);
        }
        int iterations = ((header[5] & 0xff) << 24) | ((header[6] & 0xff) << 16) | ((header[7] & 0xff) << 8) | (header[8] & 0xff);
        if (iterations < 1000 || iterations > 10_000_000) {
            throw new WrongPasswordException();
        }
        byte[] salt = Arrays.copyOfRange(header, 9, 25);
        byte[] iv = Arrays.copyOfRange(header, 25, 41);
        byte[][] keys = deriveKeys(password, salt, iterations);

        // 1. authenticate everything before touching anything
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(keys[1], "HmacSHA256"));
        byte[] expected = new byte[MAC_LEN];
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] buffer = new byte[64 * 1024];
            long left = length - MAC_LEN;
            while (left > 0) {
                int n = raf.read(buffer, 0, (int) Math.min(buffer.length, left));
                if (n <= 0) {
                    throw new IOException("short read");
                }
                mac.update(buffer, 0, n);
                left -= n;
            }
            raf.readFully(expected);
        }
        if (!MessageDigest.isEqual(mac.doFinal(), expected)) {
            throw new WrongPasswordException();
        }

        // 2. decrypt into a staging folder, then swap the databases in on their own queues
        File staging = new File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE), "vibe_restore_tmp");
        deleteDir(staging);
        if (!staging.mkdirs() && !staging.isDirectory()) {
            throw new IOException("no temp dir");
        }
        String settings = null;
        try {
            Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keys[0], "AES"), new IvParameterSpec(iv));
            FileInputStream fileIn = new FileInputStream(file);
            try (ZipInputStream zip = new ZipInputStream(new CipherInputStream(new BoundedInputStream(fileIn, HEADER, length - MAC_LEN - HEADER), cipher))) {
                ZipEntry entry;
                byte[] buffer = new byte[64 * 1024];
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName();
                    if ("settings.json".equals(name)) {
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        int n;
                        while ((n = zip.read(buffer)) > 0) {
                            bytes.write(buffer, 0, n);
                            if (bytes.size() > MAX_SETTINGS) {
                                throw new IOException("settings too large");
                            }
                        }
                        settings = bytes.toString("UTF-8");
                    } else if (DB_ENTRY.matcher(name).matches()) {
                        File target = new File(staging, name.substring(3));
                        try (OutputStream out = new FileOutputStream(target)) {
                            int n;
                            while ((n = zip.read(buffer)) > 0) {
                                out.write(buffer, 0, n);
                            }
                        }
                    }
                    zip.closeEntry();
                }
            }
            Arrays.fill(keys[0], (byte) 0);
            Arrays.fill(keys[1], (byte) 0);

            runOn(MessageHistory.getQueue(), () -> {
                MessageHistory.closeAll();
                install(staging, "vibe_history_");
            });
            runOn(DeletedMessages.getQueue(), () -> {
                DeletedMessages.closeAll();
                install(staging, "vibe_deleted_");
            });
            runOn(com.vibegram.messenger.streak.StreakController.getQueue(), () -> {
                com.vibegram.messenger.streak.StreakController.closeAll();
                install(staging, "vibe_streaks_");
            });
        } finally {
            deleteDir(staging);
        }
        return settings;
    }

    private static void install(File staging, String prefix) {
        File[] files = staging.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            if (!f.getName().startsWith(prefix)) {
                continue;
            }
            File target = databaseFile(f.getName());
            File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            new File(target.getPath() + "-wal").delete();
            new File(target.getPath() + "-shm").delete();
            new File(target.getPath() + "-journal").delete();
            try {
                File part = new File(target.getPath() + ".restore");
                copy(f, part);
                if (!part.renameTo(target)) {
                    target.delete();
                    if (!part.renameTo(target)) {
                        copy(part, target);
                        part.delete();
                    }
                }
            } catch (IOException e) {
                FileLog.e(e);
            }
        }
    }

    private static byte[] header(byte[] salt, byte[] iv, int iterations) {
        byte[] header = new byte[HEADER];
        System.arraycopy(MAGIC, 0, header, 0, 4);
        header[4] = VERSION;
        header[5] = (byte) (iterations >>> 24);
        header[6] = (byte) (iterations >>> 16);
        header[7] = (byte) (iterations >>> 8);
        header[8] = (byte) iterations;
        System.arraycopy(salt, 0, header, 9, 16);
        System.arraycopy(iv, 0, header, 25, 16);
        return header;
    }

    private static byte[][] deriveKeys(char[] password, byte[] salt, int iterations) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, 512);
        try {
            byte[] material = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).getEncoded();
            byte[][] keys = {Arrays.copyOfRange(material, 0, 32), Arrays.copyOfRange(material, 32, 64)};
            Arrays.fill(material, (byte) 0);
            return keys;
        } finally {
            spec.clearPassword();
        }
    }

    private static void deleteDir(File dir) {
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) {
                    deleteDir(f);
                } else {
                    f.delete();
                }
            }
        }
        dir.delete();
    }

    private static final class WrongPasswordException extends Exception {
    }

    private static final class MacOutputStream extends FilterOutputStream {
        private final Mac mac;

        MacOutputStream(OutputStream out, Mac mac) {
            super(out);
            this.mac = mac;
        }

        @Override
        public void write(int b) throws IOException {
            mac.update((byte) b);
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            mac.update(b, off, len);
            out.write(b, off, len);
        }
    }

    /** Lets the zip/cipher streams finish without closing the file, so the MAC can still be appended. */
    private static final class NonClosingOutputStream extends FilterOutputStream {
        NonClosingOutputStream(OutputStream out) {
            super(out);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void close() throws IOException {
            out.flush();
        }
    }

    /** Reads [offset, offset + length) of a stream. */
    private static final class BoundedInputStream extends FilterInputStream {
        private long left;

        BoundedInputStream(InputStream in, long offset, long length) throws IOException {
            super(in);
            long skipped = 0;
            while (skipped < offset) {
                long n = in.skip(offset - skipped);
                if (n <= 0) {
                    throw new IOException("short skip");
                }
                skipped += n;
            }
            left = length;
        }

        @Override
        public int read() throws IOException {
            if (left <= 0) {
                return -1;
            }
            int b = in.read();
            if (b >= 0) {
                left--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) {
                return -1;
            }
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n > 0) {
                left -= n;
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long s = in.skip(Math.min(n, left));
            left -= s;
            return s;
        }

        @Override
        public int available() throws IOException {
            return (int) Math.min(in.available(), left);
        }
    }
}
