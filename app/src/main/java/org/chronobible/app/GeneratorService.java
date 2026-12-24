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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Gets audio ready for the current day and the 4 after it: first by downloading what GitHub
 * already made, then by making anything still missing on the phone. Runs when the app opens
 * and when a day is finished, then stops itself.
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

    /** Starts getting audio ready. prioritySession (or -1) goes first, e.g. a day someone pressed Play on. */
    public static void kick(Context c, int prioritySession) {
        if (prioritySession >= 0) priority = prioritySession;
        try {
            c.startForegroundService(new Intent(c, GeneratorService.class));
        } catch (Exception e) {
            // Android can refuse to start from the background; it runs next time the app opens.
        }
    }

    private Handler main;
    private PowerManager.WakeLock wakeLock;
    private long lastFetchTry;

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

    private void readyNow() {
        main.post(() -> {
            PlaybackService ps = PlaybackService.get();
            if (ps != null) ps.onAudioReady();
            PlaybackService.notifyListeners();
        });
    }

    private void work() {
        NeuralVoice voice = null;
        try {
            Data data = Data.get(this);
            Prefs prefs = new Prefs(this);
            List<Data.Session> window;

            // 1. Day 1 ships inside the app; download what GitHub already made for the rest.
            Prefetch.downloadWindow(this, priority, new Prefetch.Progress() {
                @Override public void status(String text) { setStatus(text); }
                @Override public void ready() { readyNow(); }
            });
            lastFetchTry = System.currentTimeMillis();
            window = windowDays(data.sessions, prefs);

            // 2. Make anything still missing on the phone (offline, or not made online yet).
            voice = new NeuralVoice(this);
            if (!anythingMissing(window)) { status = ""; return; }
            if (!voice.available()) {
                // One-time download of the voices, only needed for this backup.
                setStatus("Downloading the voices (one time)");
                if (!voice.ensure()) {
                    error = "The voices need internet the first time. The phone's own voice reads until then.";
                    return;
                }
            }
            error = "";
            for (Data.Session s : window) {
                if (!AudioStore.introReady(this, s)) {
                    setStatus("Preparing day " + (s.index + 1) + " introduction");
                    makeIntro(voice, s);
                }
                PlaybackService ps = PlaybackService.get();
                List<Data.Unit> order = new ArrayList<>(s.units);
                // When this day is playing, start from the chapter being played.
                if (ps != null && ps.session() == s.index) {
                    int k = Math.max(0, Math.min(ps.unit(), order.size() - 1));
                    List<Data.Unit> rot = new ArrayList<>(order.subList(k, order.size()));
                    rot.addAll(order.subList(0, k));
                    order = rot;
                }
                for (Data.Unit u : order) {
                    if (AudioStore.unitReady(this, u.index)) continue;
                    // GitHub may have finished making it meanwhile: look again every few minutes.
                    if (System.currentTimeMillis() - lastFetchTry > 3 * 60 * 1000L) {
                        lastFetchTry = System.currentTimeMillis();
                        if (!AudioStore.introReady(this, s)) Fetcher.fetchClips(this);
                        if (Fetcher.fetchBundle(this, data, Fetcher.bundleOf(u.index))) {
                            readyNow();
                            if (AudioStore.unitReady(this, u.index)) continue;
                        }
                    }
                    int pos = s.units.indexOf(u);
                    setStatus(String.format(Locale.US, "Preparing day %d: chapter %d of %d",
                            s.index + 1, pos + 1, s.units.size()));
                    makeUnit(data, voice, u);
                    readyNow();
                }
            }
            if (priority >= 0) priority = -1;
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

    private boolean anythingMissing(List<Data.Session> window) {
        for (Data.Session s : window) {
            if (!AudioStore.introReady(this, s)) return true;
            for (Data.Unit u : s.units) if (!AudioStore.unitReady(this, u.index)) return true;
        }
        return false;
    }

    /** Days to have ready, most urgent first: the one playing, a requested one, then today and the 4 after it. */
    private List<Data.Session> windowDays(List<Data.Session> sessions, Prefs prefs) {
        List<Data.Session> days = new ArrayList<>();
        int n = sessions.size();
        PlaybackService ps = PlaybackService.get();
        if (ps != null && ps.session() >= 0 && ps.session() < n) days.add(sessions.get(ps.session()));
        if (priority >= 0 && priority < n && !days.contains(sessions.get(priority))) days.add(sessions.get(priority));
        int fo = prefs.firstOpen(sessions);
        if (fo >= 0) {
            for (int s = fo; s < Math.min(n, fo + AudioStore.DAYS_AHEAD); s++) {
                if (!days.contains(sessions.get(s))) days.add(sessions.get(s));
            }
        }
        return days;
    }

    private void makeIntro(NeuralVoice voice, Data.Session s) throws Exception {
        File day = AudioStore.dayClip(this, s.index + 1);
        if (!day.exists()) makeClip(voice, "Day " + (s.index + 1) + ".", day);
        for (String e : s.events) {
            File f = AudioStore.eventClip(this, e);
            if (!f.exists()) makeClip(voice, e + ".", f);
        }
    }

    private void makeClip(NeuralVoice voice, String text, File out) throws Exception {
        File tmp = new File(AudioStore.root(this), "making_clip.m4a");
        tmp.delete();
        AacWriter w = new AacWriter(tmp, voice.sampleRate(false));
        try {
            say(w, voice, text, false);
            w.silence(400);
            w.finish();
            out.delete();
            if (!tmp.renameTo(out)) throw new Exception("Could not save audio");
        } catch (Exception e) {
            w.release();
            tmp.delete();
            throw e;
        }
    }

    private void makeUnit(Data data, NeuralVoice voice, Data.Unit unit) throws Exception {
        Data.Book book = data.books.get(unit.book);
        boolean extra = book != null && book.extra;
        File tmp = new File(AudioStore.root(this), "making.m4a");
        tmp.delete();
        // The narrator (Bible voice) announces; the book's own voice reads.
        AacWriter w = new AacWriter(tmp, voice.sampleRate(false));
        try {
            say(w, voice, PlaybackService.announcement(unit, book), false);
            w.silence(600);
            List<String> verses = book == null ? new ArrayList<>() : book.chapter(unit.chapter);
            long[] times;
            if (book == null || book.placeholder || verses.isEmpty()) {
                times = new long[0];
                say(w, voice, "The text of " + PlaybackService.spokenBook(unit.book)
                        + " is not loaded yet.", false);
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
            File out = AudioStore.unitFile(this, unit.index);
            out.delete();
            if (!tmp.renameTo(out)) throw new Exception("Could not save audio");
            AudioStore.writeTimes(this, unit.index, times);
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
