/*
 * This is the source code of VibeGram for Android.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.streak;

import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.vibegram.messenger.VibeConfig;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.LaunchActivity;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * "Огонёк с Лизой сгорит через 3 часа": at 21:00 Moscow time (streak days are Moscow days) a notification lists the
 * chats whose flame goes out at midnight unless someone writes today. One alarm a day, inexact (no extra
 * permission), set again every time it fires and every time the app starts.
 */
public class StreakReminder extends BroadcastReceiver {

    public static final String ACTION = "com.vibegram.messenger.STREAK_REMINDER";
    private static final String CHANNEL = "vibe_streaks";
    private static final int REMIND_AT_MSK_HOUR = 21;
    private static final int MSK_OFFSET = 3 * 3600;
    private static final int REQUEST_CODE = 47021;
    private static final int NOTIFICATION_ID = 47021;
    private static final int MAX_LINES = 5;

    static boolean isWanted() {
        try {
            return StreakController.isEnabled() && VibeConfig.getStreakReminders();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Next 21:00 Moscow time after {@code nowMillis} (at least a minute away). */
    static long nextFireTime(long nowMillis) {
        long nowSec = nowMillis / 1000;
        long mskDay = Math.floorDiv(nowSec + MSK_OFFSET, 86400L);
        long at = mskDay * 86400L - MSK_OFFSET + REMIND_AT_MSK_HOUR * 3600L;
        if (at <= nowSec + 60) {
            at += 86400L;
        }
        return at * 1000L;
    }

    private static PendingIntent pendingIntent(Context context) {
        Intent intent = new Intent(context, StreakReminder.class);
        intent.setAction(ACTION);
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Sets (or, when turned off, removes) tonight's alarm. Safe to call often. */
    public static void schedule(Context context) {
        if (context == null) {
            return;
        }
        try {
            AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (alarms == null) {
                return;
            }
            PendingIntent pi = pendingIntent(context);
            alarms.cancel(pi);
            if (isWanted()) {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextFireTime(System.currentTimeMillis()), pi);
            }
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) {
            return;
        }
        schedule(context); // tomorrow
        if (!isWanted()) {
            return;
        }
        final PendingResult pending = goAsync();
        final AtomicBoolean finished = new AtomicBoolean();
        final Runnable finish = () -> {
            if (finished.compareAndSet(false, true)) {
                try {
                    pending.finish();
                } catch (Throwable ignore) {
                }
            }
        };
        AndroidUtilities.runOnUIThread(finish, 9000); // a receiver has about 10 seconds
        try {
            ArrayList<Integer> accounts = new ArrayList<>();
            for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                if (UserConfig.getInstance(a).isClientActivated()) {
                    accounts.add(a);
                }
            }
            if (accounts.isEmpty()) {
                finish.run();
                return;
            }
            AtomicInteger left = new AtomicInteger(accounts.size());
            for (int account : accounts) {
                StreakController.getInstance(account).collectAtRisk(list -> Utilities.globalQueue.postRunnable(() -> {
                    try {
                        notify(context, account, list);
                    } catch (Throwable t) {
                        FileLog.e(t);
                    }
                    if (left.decrementAndGet() == 0) {
                        AndroidUtilities.runOnUIThread(finish);
                    }
                }));
            }
        } catch (Throwable t) {
            FileLog.e(t);
            finish.run();
        }
    }

    /** Background thread: names may have to be read from the database. */
    private static void notify(Context context, int account, ArrayList<long[]> atRisk) {
        ArrayList<long[]> people = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        for (long[] item : atRisk) {
            TLRPC.User user = MessagesController.getInstance(account).getUser(item[0]);
            if (user == null) {
                user = MessagesStorage.getInstance(account).getUserSync(item[0]);
            }
            if (user != null && (user.bot || user.self || UserObject.isDeleted(user) || MessagesController.isSupportUser(user))) {
                continue;
            }
            people.add(item);
            names.add(user != null ? UserObject.getFirstName(user) : LocaleController.getString(R.string.VgStreakReminderSomeone));
        }
        if (people.isEmpty()) {
            return;
        }
        int hoursLeft = 24 - REMIND_AT_MSK_HOUR;
        String title;
        String text;
        long[] first = people.get(0);
        if (people.size() == 1) {
            title = LocaleController.formatString(R.string.VgStreakReminderTitle, names.get(0), hoursLeft);
            text = line(first, names.get(0));
        } else {
            title = LocaleController.formatPluralString("VgStreakReminderMany", people.size(), hoursLeft);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(people.size(), 2); i++) {
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(names.get(i)).append(" 🔥").append(people.get(i)[1]);
            }
            if (people.size() > 2) {
                sb.append(" …");
            }
            text = sb.toString();
        }

        createChannel(context);
        Intent open = new Intent(context, LaunchActivity.class);
        if (people.size() == 1) {
            // straight into the chat
            open.setAction("com.tmessages.openchat" + Math.random() + Integer.MAX_VALUE);
            open.putExtra("userId", first[0]);
            open.putExtra("currentAccount", account);
        } else {
            open.setAction(Intent.ACTION_MAIN);
        }
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent content = PendingIntent.getActivity(context, NOTIFICATION_ID + account, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.notification)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(content)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT);
        if (people.size() > 1) {
            NotificationCompat.InboxStyle inbox = new NotificationCompat.InboxStyle().setBigContentTitle(title);
            for (int i = 0; i < Math.min(people.size(), MAX_LINES); i++) {
                inbox.addLine(line(people.get(i), names.get(i)));
            }
            if (people.size() > MAX_LINES) {
                inbox.setSummaryText(LocaleController.formatPluralString("VgStreakReminderMore", people.size() - MAX_LINES));
            }
            builder.setStyle(inbox);
        } else {
            builder.setStyle(new NotificationCompat.BigTextStyle().bigText(text));
        }
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID + account, builder.build());
        } catch (SecurityException e) {
            FileLog.e(e); // notifications are not allowed: nothing to do
        }
    }

    /** "🔥12 — ты ещё не писал(а) сегодня" / "— Лиза ещё не написала сегодня" / "— никто ещё не писал сегодня". */
    private static String line(long[] item, String name) {
        boolean me = item[2] != 0, peer = item[3] != 0;
        String who;
        if (!me && !peer) {
            who = LocaleController.getString(R.string.VgStreakReminderNobody);
        } else if (!me) {
            who = LocaleController.getString(R.string.VgStreakReminderYou);
        } else {
            who = LocaleController.formatString(R.string.VgStreakReminderPeer, name);
        }
        return name + " 🔥" + item[1] + " — " + who;
    }

    private static void createChannel(Context context) {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null || manager.getNotificationChannel(CHANNEL) != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL, LocaleController.getString(R.string.VgStreakReminderChannel), NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription(LocaleController.getString(R.string.VgStreakRemindersInfo));
        manager.createNotificationChannel(channel);
    }
}
