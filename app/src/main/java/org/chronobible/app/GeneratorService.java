package org.chronobible.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prepares neural-voice audio in the background: the current day and the 4 after it.
 * Runs when the app opens and when a day is finished, then stops itself.
 */
public class GeneratorService extends Service {
    private static final String CHANNEL = "prepare";
    private static final int NOTE_ID = 8;

    private static volatile boolean running;
    private static volatile int priority = -1;
    private static volatile String status = "";
    private static volatile String error = "";

    public static boolean isRunning() { return running; }
    public static String status() { return status; }
    public static String lastError() { return error; }

    /** Starts preparing audio. prioritySession (or -1) is made first, e.g. a day someone pressed Play on. */
    public static void kick(Context c, int prioritySession) {
        if (prioritySession >= 0) priority = prioritySession;
        try {
            c.startForegroundService(new Intent(c, GeneratorService.class));
        } catch (Exception e) {
            // Android can refuse to start from the background; it will run next time the app opens.
        }
    }

    private Handler main;
    private PowerManager.WakeLock wakeLock;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        main = new Handler(Looper.getMainLooper());
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Preparing audio", NotificationManager.IMPORTANCE_MIN));
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "chronobible:prepare");
        wakeLock.setReferenceCounted(false);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = note("Preparing audio…");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTE_ID, n);
        }
        if (!running) {
            running = true;
            wakeLock.acquire(2 * 60 * 60 * 1000L);
            new Thread(this::work, "prepare-audio").start();
        }
        return START_NOT_STICKY;
    }

    private Notification note(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 20, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Chronological Bible")
                .setContentText(text)
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .build();
    }

    private void setStatus(String s) {
        status = s;
        getSystemService(NotificationManager.class).notify(NOTE_ID, note(s));
        main.post(PlaybackService::notifyListeners);
    }

    private void work() {
        NeuralVoice voice = null;
        try {
            Data data = Data.get(this);
            Prefs prefs = new Prefs(this);
            AudioStore.cleanup(this, data, prefs);
            voice = new NeuralVoice(this);
            if (!voice.available()) {
                error = "Voices are missing from this build.";
                return;
            }
            error = "";
            while (true) {
                int[] next = nextMissing(data, prefs);
                if (next == null) break;
                int s = next[0], u = next[1];
                Data.Session ses = data.sessions.get(s);
                setStatus(String.format(Locale.US, "Preparing day %d: chapter %d of %d",
                        s + 1, u + 1, ses.units.size()));
                makeUnit(data, voice, s, u);
                final int fs = s, fu = u;
                main.post(() -> {
                    PlaybackService ps = PlaybackService.get();
                    if (ps != null) ps.onAudioReady(fs, fu);
                    PlaybackService.notifyListeners();
                });
            }
            if (priority >= 0 && AudioStore.dayReady(this, data, priority)) priority = -1;
            status = "";
        } catch (Throwable t) {
            error = "Audio preparation stopped: " + t.getMessage();
            status = "";
        } finally {
            if (voice != null) voice.release();
            running = false;
            if (wakeLock.isHeld()) wakeLock.release();
            main.post(() -> {
                PlaybackService.notifyListeners();
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            });
        }
    }

    /** The next chapter to make: the priority day first, then the current day and the 4 after it. */
    private int[] nextMissing(Data data, Prefs prefs) {
        List<Integer> days = new ArrayList<>();
        int n = data.sessions.size();
        PlaybackService ps = PlaybackService.get();
        if (ps != null && ps.session() >= 0) days.add(ps.session());
        if (priority >= 0 && priority < n) days.add(priority);
        int fo = prefs.firstOpen(n);
        if (fo >= 0) for (int s = fo; s < Math.min(n, fo + AudioStore.DAYS_AHEAD); s++) days.add(s);
        for (int s : days) {
            if (prefs.isDone(s) && (ps == null || ps.session() != s)) continue;
            int start = 0;
            if (ps != null && ps.session() == s) start = Math.max(0, ps.unit());
            int size = data.sessions.get(s).units.size();
            // From the chapter being played to the end, then any earlier ones.
            for (int k = 0; k < size; k++) {
                int u = (start + k) % size;
                if (!AudioStore.unitReady(this, s, u)) return new int[]{s, u};
            }
        }
        return null;
    }

    private void makeUnit(Data data, NeuralVoice voice, int s, int u) throws Exception {
        Data.Session ses = data.sessions.get(s);
        Data.Unit unit = ses.units.get(u);
        Data.Book book = data.books.get(unit.book);
        boolean extra = book != null && book.extra;

        File dir = AudioStore.dayDir(this, s);
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("No space for audio");
        File tmp = new File(dir, "making.m4a");
        tmp.delete();

        // The narrator (Bible voice) announces; the book's own voice reads.
        int rate = voice.sampleRate(false);
        AacWriter w = new AacWriter(tmp, rate);
        try {
            if (u == 0) {
                say(w, voice, "Day " + (s + 1) + ". " + ses.eventsText().replace(" · ", ". ") + ".", false);
                w.silence(700);
            }
            say(w, voice, PlaybackService.announcement(unit, book), false);
            w.silence(600);
            List<String> verses = book == null ? new ArrayList<>() : book.chapter(unit.chapter);
            long[] times;
            if (book == null || book.placeholder || verses.isEmpty()) {
                times = new long[0];
                say(w, voice, "The text of " + PlaybackService.spokenBook(unit.book)
                        + " is not loaded yet. You can import it in Settings.", false);
            } else {
                times = new long[verses.size()];
                for (int i = 0; i < verses.size(); i++) {
                    times[i] = w.durationMs();
                    say(w, voice, verses.get(i), extra);
                    w.silence(350);
                }
            }
            w.silence(500);
            w.finish();
            File out = AudioStore.unitFile(this, s, u);
            out.delete();
            if (!tmp.renameTo(out)) throw new Exception("Could not save audio");
            AudioStore.writeTimes(this, s, u, times);
        } catch (Exception e) {
            w.release();
            tmp.delete();
            throw e;
        }
    }

    private void say(AacWriter w, NeuralVoice voice, String text, boolean extra) throws Exception {
        String t = speakable(text);
        if (t.isEmpty()) return;
        float[] a = voice.generate(t, extra);
        w.write(a, voice.sampleRate(extra));
    }

    private static final Pattern CAPS = Pattern.compile("\\b([A-Z])([A-Z]+)\\b");

    /** Cleans text for speech: "LORD" → "Lord", drops pilcrows and brackets. */
    static String speakable(String s) {
        s = s.replace("¶", " ").replace("[", "").replace("]", "");
        Matcher m = CAPS.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) m.appendReplacement(sb, m.group(1) + m.group(2).toLowerCase(Locale.US));
        m.appendTail(sb);
        return sb.toString().replaceAll("\\s+", " ").trim();
    }
}
