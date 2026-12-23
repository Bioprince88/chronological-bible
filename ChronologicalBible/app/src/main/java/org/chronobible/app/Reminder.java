package org.chronobible.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

/** Daily reminder: a notification at the chosen time on reading days that aren't done yet. */
public class Reminder extends BroadcastReceiver {
    private static final String CHANNEL = "reminder";
    private static final int NOTE_ID = 9;

    /** Sets or clears the daily alarm to match the settings. */
    static void schedule(Context c) {
        Prefs prefs = new Prefs(c);
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent pi = PendingIntent.getBroadcast(c, 30, new Intent(c, Reminder.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        am.cancel(pi);
        if (!prefs.reminder()) return;
        int m = prefs.reminderMinutes();
        LocalDateTime next = LocalDate.now().atStartOfDay().plusMinutes(m);
        if (!next.isAfter(LocalDateTime.now())) next = next.plusDays(1);
        long at = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, at, AlarmManager.INTERVAL_DAY, pi);
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        String act = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(act) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)) {
            schedule(c);
            return;
        }
        Prefs prefs = new Prefs(c);
        if (!prefs.reminder()) return;
        Data data = Data.get(c);
        List<Data.Session> ss = data.sessions;
        int fo = prefs.firstOpen(ss);
        if (fo < 0) return;
        LocalDate today = LocalDate.now();
        if (!prefs.days().contains(today.getDayOfWeek().getValue())) return;
        List<LocalDate> dates = prefs.dates(ss.size());
        if (dates.get(fo).isAfter(today)) return; // nothing due yet
        Data.Session s = ss.get(fo);

        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Daily reminder", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(c, 31, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Day " + (fo + 1) + ": " + s.eventsText())
                .setContentText(s.readingsText() + " · about " + s.minutes + " min")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build();
        nm.notify(NOTE_ID, n);
    }
}
