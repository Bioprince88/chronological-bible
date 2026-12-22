package org.chronobible.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.DocumentsContract;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Reads a day's chapters aloud in the background, with the phone's voices or pre-made audio files. */
public class PlaybackService extends Service implements TextToSpeech.OnInitListener,
        AudioManager.OnAudioFocusChangeListener {

    public interface Listener { void onPlaybackChanged(); }

    public static final String ACT_PLAY = "org.chronobible.app.PLAY";
    public static final String ACT_TOGGLE = "org.chronobible.app.TOGGLE";
    public static final String ACT_NEXT = "org.chronobible.app.NEXT";
    public static final String ACT_PREV = "org.chronobible.app.PREV";
    public static final String ACT_STOP = "org.chronobible.app.STOP";
    public static final String EX_SESSION = "session";
    public static final String EX_UNIT = "unit";

    private static final String CHANNEL = "playback";
    private static final int NOTE_ID = 7;

    private static PlaybackService inst;
    private static Listener listener;
    private static boolean audioIndexStale = true;

    public static PlaybackService get() { return inst; }
    public static void setListener(Listener l) { listener = l; }
    public static void invalidateAudioIndex() { audioIndexStale = true; }
    public static void notifyListeners() {
        Listener l = listener;
        if (l != null) l.onPlaybackChanged();
    }

    private Handler main;
    private Prefs prefs;
    private Data data;
    private TextToSpeech tts;
    private boolean ttsReady;
    private boolean pendingStart;
    private MediaPlayer mp;
    private String mpKey;
    private boolean mpPrepared;
    private final Map<String, Uri> audioFiles = new HashMap<>();
    private PowerManager.WakeLock wakeLock;
    private AudioFocusRequest focusRequest;
    private AudioAttributes attrs;

    private int session = -1;
    private int unit = 0;
    private int verse = 0;
    private boolean playing;
    private boolean announced;
    private boolean finishedDay;
    private int gen = 0;
    private String lastId = "";
    private String autoExtraVoice;
    private boolean waiting;
    private long[] verseTimes;
    private final Runnable poll = new Runnable() {
        @Override public void run() { pollPosition(); }
    };

    // ---- public state for the screens ----
    public int session() { return session; }
    public int unit() { return unit; }
    public int verse() { return verse; }
    public boolean isPlaying() { return playing; }
    public boolean usingFile() { return mp != null; }
    /** True while waiting for this chapter's audio to be prepared. */
    public boolean isWaiting() { return waiting; }

    public Data.Unit currentUnit() {
        if (session < 0) return null;
        List<Data.Unit> us = data.sessions.get(session).units;
        if (unit < 0 || unit >= us.size()) return null;
        return us.get(unit);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        main = new Handler(Looper.getMainLooper());
        prefs = new Prefs(this);
        data = Data.get(this);
        attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(ch);
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "chronobible:play");
        wakeLock.setReferenceCounted(false);
        tts = new TextToSpeech(this, this);
    }

    @Override
    public void onInit(int status) {
        ttsReady = status == TextToSpeech.SUCCESS;
        if (!ttsReady) return;
        tts.setAudioAttributes(attrs);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {
                main.post(() -> {
                    if (id.startsWith("v:")) {
                        String[] p = id.split(":");
                        if (p.length == 3 && Integer.parseInt(p[1]) == gen) {
                            verse = Integer.parseInt(p[2]);
                            notifyUi();
                        }
                    }
                });
            }
            @Override public void onDone(String id) { main.post(() -> utteranceFinished(id)); }
            @Override public void onError(String id) { main.post(() -> utteranceFinished(id)); }
        });
        if (pendingStart) {
            pendingStart = false;
            if (playing) startUnit();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startInForeground();
        String act = intent == null ? null : intent.getAction();
        if (ACT_PLAY.equals(act)) {
            int s = intent.getIntExtra(EX_SESSION, -1);
            boolean hasUnit = intent.hasExtra(EX_UNIT);
            int u = intent.getIntExtra(EX_UNIT, 0);
            if (s < 0) s = prefs.posSession();
            if (s < 0) s = Math.max(0, prefs.firstOpen(data.sessions.size()));
            if (s != session || hasUnit) {
                stopOutput();
                session = s;
                if (hasUnit) { unit = u; verse = 0; }
                else if (prefs.posSession() == s) { unit = prefs.posUnit(); verse = prefs.posVerse(); }
                else { unit = 0; verse = 0; }
                announced = false;
            }
            finishedDay = false;
            play();
        } else if (ACT_TOGGLE.equals(act)) {
            if (playing) pause(); else play();
        } else if (ACT_NEXT.equals(act)) {
            skip(1);
        } else if (ACT_PREV.equals(act)) {
            skip(-1);
        } else if (ACT_STOP.equals(act)) {
            pause();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    // ---- playback control ----

    public void play() {
        if (session < 0) return;
        if (finishedDay) {
            // Day already finished: start the next one.
            if (session + 1 >= data.sessions.size()) return;
            session++; unit = 0; verse = 0; announced = false; finishedDay = false;
        }
        requestFocus();
        playing = true;
        wakeLock.acquire(3 * 60 * 60 * 1000L);
        if (mp != null && mpPrepared && unitKey().equals(mpKey)) {
            mp.start();
            applySpeed(mp);
            main.post(poll);
        } else {
            startUnit();
        }
        updateNotification();
        notifyUi();
    }

    public void pause() {
        playing = false;
        waiting = false;
        gen++;
        if (ttsReady) tts.stop();
        if (mp != null && mpPrepared && mp.isPlaying()) mp.pause();
        savePos();
        if (wakeLock.isHeld()) wakeLock.release();
        updateNotification();
        notifyUi();
    }

    public void toggle() { if (playing) pause(); else play(); }

    public void skip(int dir) {
        if (session < 0) return;
        int size = data.sessions.get(session).units.size();
        if (dir < 0 && verse > 2 && mp == null) {
            verse = 0; // restart this chapter
        } else {
            int nu = unit + dir;
            if (nu < 0 || nu >= size) return;
            unit = nu;
            verse = 0;
        }
        announced = false;
        finishedDay = false;
        stopOutput();
        if (playing) startUnit();
        savePos();
        updateNotification();
        notifyUi();
    }

    public void jump(int s, int u) {
        stopOutput();
        session = s; unit = u; verse = 0; announced = false; finishedDay = false;
        play();
    }

    private void stopOutput() {
        waiting = false;
        gen++;
        if (ttsReady) tts.stop();
        releasePlayer();
    }

    private void releasePlayer() {
        if (mp != null) {
            try { mp.release(); } catch (Exception ignored) { }
            mp = null;
            mpKey = null;
            mpPrepared = false;
        }
        verseTimes = null;
        main.removeCallbacks(poll);
    }

    private String unitKey() { return session + "/" + unit; }

    private void startUnit() {
        Data.Unit u = currentUnit();
        if (u == null) return;
        Data.Book b = data.books.get(u.book);
        releasePlayer();

        waiting = false;
        if (AudioStore.unitReady(this, session, unit)) {
            verseTimes = AudioStore.readTimes(this, session, unit);
            long[] keep = verseTimes;
            playFile(Uri.fromFile(AudioStore.unitFile(this, session, unit)));
            verseTimes = keep;
            return;
        }
        Uri file = audioFile(u);
        if (file != null) {
            playFile(file);
            return;
        }
        if (!prefs.phoneFallback() && GeneratorService.lastError().isEmpty()) {
            // Wait for the neural voice to finish this chapter.
            waiting = true;
            GeneratorService.kick(this, session);
            updateNotification();
            notifyUi();
            return;
        }
        if (!ttsReady) { pendingStart = true; return; }

        applyVoice(b != null && b.extra);
        int g = ++gen;
        boolean first = true;
        if (!announced) {
            StringBuilder a = new StringBuilder();
            if (unit == 0 && verse == 0) {
                Data.Session s = data.sessions.get(session);
                a.append("Day ").append(session + 1).append(". ").append(s.eventsText().replace(" · ", ". ")).append(". ");
            }
            a.append(announcement(u, b));
            speak(a.toString(), true, "a:" + g);
            first = false;
            announced = true;
        }
        List<String> verses = b == null ? new ArrayList<>() : b.chapter(u.chapter);
        if (b == null || b.placeholder || verses.isEmpty()) {
            lastId = "e:" + g;
            speak("The text of " + spokenBook(u.book) + " is not loaded yet. You can import it in Settings.", first, lastId);
            return;
        }
        if (verse >= verses.size()) verse = 0;
        lastId = "v:" + g + ":" + (verses.size() - 1);
        for (int i = verse; i < verses.size(); i++) {
            speak(verses.get(i), first, "v:" + g + ":" + i);
            first = false;
        }
    }

    private void speak(String text, boolean flush, String id) {
        Bundle params = new Bundle();
        tts.speak(text, flush ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, params, id);
    }

    private void utteranceFinished(String id) {
        if (!playing) return;
        if (!id.equals(lastId)) return;
        String[] p = id.split(":");
        if (p.length < 2 || Integer.parseInt(p[1]) != gen) return;
        advance();
    }

    private void advance() {
        if (session < 0) return;
        Data.Session s = data.sessions.get(session);
        if (unit + 1 < s.units.size()) {
            unit++;
            verse = 0;
            announced = false;
            savePos();
            startUnit();
            updateNotification();
            notifyUi();
            return;
        }
        // Day finished.
        prefs.setDone(session, true);
        finishedDay = true;
        playing = false;
        releasePlayer();
        if (ttsReady) {
            gen++;
            lastId = "";
            tts.speak("End of day " + (session + 1) + ".", TextToSpeech.QUEUE_FLUSH, new Bundle(), "end");
        }
        if (session + 1 < data.sessions.size()) prefs.setPos(session + 1, 0, 0);
        GeneratorService.kick(this, -1); // make the next day and clear out old ones
        if (wakeLock.isHeld()) wakeLock.release();
        updateNotification();
        notifyUi();
    }

    // ---- pre-made audio files ----

    private Uri audioFile(Data.Unit u) {
        String tree = prefs.audioTree();
        if (tree.isEmpty()) return null;
        if (audioIndexStale) buildAudioIndex(tree);
        return audioFiles.get(Data.audioName(u.book, u.chapter).toLowerCase(Locale.US));
    }

    private void buildAudioIndex(String tree) {
        audioFiles.clear();
        audioIndexStale = false;
        try {
            Uri treeUri = Uri.parse(tree);
            scanFolder(treeUri, DocumentsContract.getTreeDocumentId(treeUri), 0);
        } catch (Exception ignored) { }
    }

    private void scanFolder(Uri treeUri, String docId, int depth) {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor c = getContentResolver().query(children, cols, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String id = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    if (depth < 2) scanFolder(treeUri, id, depth + 1);
                } else if (name != null && name.toLowerCase(Locale.US).endsWith(".mp3")) {
                    audioFiles.put(name.toLowerCase(Locale.US), DocumentsContract.buildDocumentUriUsingTree(treeUri, id));
                }
            }
        } catch (Exception ignored) { }
    }

    private void playFile(Uri uri) {
        if (ttsReady) { gen++; tts.stop(); }
        try {
            mp = new MediaPlayer();
            mp.setAudioAttributes(attrs);
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            mp.setDataSource(this, uri);
            mpKey = unitKey();
            mpPrepared = false;
            final MediaPlayer me = mp;
            mp.setOnPreparedListener(m -> {
                if (m != mp) return;
                mpPrepared = true;
                if (playing) { m.start(); applySpeed(m); main.post(poll); }
            });
            mp.setOnCompletionListener(m -> { if (m == mp && playing) advance(); });
            mp.setOnErrorListener((m, w, e) -> {
                if (m == me) { releasePlayer(); if (playing) startTtsOnly(); }
                return true;
            });
            mp.prepareAsync();
            announced = true;
        } catch (Exception e) {
            releasePlayer();
            startTtsOnly();
        }
    }

    /** A file failed to play: read this chapter with the phone's voice instead. */
    private void startTtsOnly() {
        Data.Unit u = currentUnit();
        if (AudioStore.unitReady(this, session, unit)) {
            // A prepared file is damaged: delete it so it gets made again.
            AudioStore.timesFile(this, session, unit).delete();
            AudioStore.unitFile(this, session, unit).delete();
        } else if (u != null) {
            audioFiles.remove(Data.audioName(u.book, u.chapter).toLowerCase(Locale.US));
        }
        announced = false;
        startUnit();
    }

    // ---- prepared audio ----

    /** Called by the generator each time a chapter's audio is ready. */
    public void onAudioReady(int s, int u) {
        if (waiting && playing && s == session && u == unit) {
            waiting = false;
            startUnit();
            updateNotification();
            notifyUi();
        }
    }

    private void applySpeed(MediaPlayer m) {
        float r = prefs.rate();
        if (Math.abs(r - 1f) < 0.01f) return;
        try { m.setPlaybackParams(m.getPlaybackParams().setSpeed(r)); } catch (Exception ignored) { }
    }

    /** Follows the file's position to highlight the verse being read. */
    private void pollPosition() {
        main.removeCallbacks(poll);
        if (mp == null || !mpPrepared || !playing) return;
        long[] t = verseTimes;
        if (t != null && t.length > 0) {
            long pos;
            try { pos = mp.getCurrentPosition(); } catch (Exception e) { return; }
            int v = 0;
            for (int i = 0; i < t.length; i++) if (t[i] <= pos) v = i;
            if (pos < t[0]) v = 0;
            if (v != verse) { verse = v; notifyUi(); }
        }
        main.postDelayed(poll, 300);
    }

    // ---- voices ----

    private Voice findVoice(String name) {
        if (name == null || name.isEmpty()) return null;
        try {
            Set<Voice> vs = tts.getVoices();
            if (vs == null) return null;
            for (Voice v : vs) if (v.getName().equals(name)) return v;
        } catch (Exception ignored) { }
        return null;
    }

    /** Picks an installed offline voice in the same language that differs from the Bible voice. */
    private String pickAutoExtra(Voice bible) {
        if (autoExtraVoice != null) return autoExtraVoice;
        autoExtraVoice = "";
        try {
            Set<Voice> vs = tts.getVoices();
            if (vs == null || bible == null) return autoExtraVoice;
            String lang = bible.getLocale().getLanguage();
            List<Voice> cands = new ArrayList<>();
            for (Voice v : vs) {
                if (v.isNetworkConnectionRequired()) continue;
                if (!v.getLocale().getLanguage().equals(lang)) continue;
                if (v.getName().equals(bible.getName())) continue;
                Set<String> f = v.getFeatures();
                if (f != null && f.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
                cands.add(v);
            }
            cands.sort((a, c) -> a.getName().compareTo(c.getName()));
            for (Voice v : cands) {
                if (v.getLocale().getCountry().equals(bible.getLocale().getCountry())) { autoExtraVoice = v.getName(); return autoExtraVoice; }
            }
            if (!cands.isEmpty()) autoExtraVoice = cands.get(0).getName();
        } catch (Exception ignored) { }
        return autoExtraVoice;
    }

    private void applyVoice(boolean extra) {
        Voice bible = findVoice(prefs.bibleVoice());
        if (bible == null) {
            try { bible = tts.getDefaultVoice(); } catch (Exception ignored) { }
        }
        Voice use = bible;
        float pitch = 1.0f;
        if (extra) {
            Voice ex = findVoice(prefs.extraVoice());
            if (ex == null) ex = findVoice(pickAutoExtra(bible));
            if (ex == null || (bible != null && ex.getName().equals(bible.getName()))) {
                pitch = 0.82f; // same voice: lower pitch so it still sounds different
            } else {
                use = ex;
            }
        }
        if (use != null) {
            try { tts.setVoice(use); } catch (Exception ignored) { }
        }
        tts.setPitch(pitch);
        tts.setSpeechRate(prefs.rate());
    }

    public void voicesChanged() { autoExtraVoice = null; }

    // ---- words ----

    static String spokenBook(String book) {
        String[] ord = {"", "First", "Second", "Third", "Fourth"};
        if (book.length() > 2 && Character.isDigit(book.charAt(0)) && book.charAt(1) == ' ') {
            int n = book.charAt(0) - '0';
            if (n >= 1 && n <= 4) return ord[n] + " " + book.substring(2);
        }
        return book;
    }

    static String announcement(Data.Unit u, Data.Book b) {
        if (b != null && b.chapters.size() == 1) return spokenBook(u.book) + ".";
        if (u.book.equals("Psalms")) return "Psalm " + u.chapter + ".";
        return spokenBook(u.book) + ", chapter " + u.chapter + ".";
    }

    // ---- focus, notification, ui ----

    private void requestFocus() {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (focusRequest == null) {
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(this, main)
                    .build();
        }
        am.requestAudioFocus(focusRequest);
    }

    @Override
    public void onAudioFocusChange(int change) {
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            if (playing) pause();
        }
    }

    private PendingIntent action(String act, int code) {
        Intent i = new Intent(this, PlaybackService.class).setAction(act);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification buildNotification() {
        String title = "Chronological Bible";
        String text = "Ready";
        if (session >= 0) {
            Data.Session s = data.sessions.get(session);
            title = "Day " + (session + 1) + " · " + s.eventsText();
            Data.Unit u = currentUnit();
            if (finishedDay) text = "Day finished";
            else if (waiting) text = "Preparing audio…";
            else if (u != null) text = announcement(u, data.books.get(u.book)).replace(".", "");
        }
        Intent open = new Intent(this, PlayerActivity.class);
        if (session >= 0) open.putExtra(EX_SESSION, session);
        PendingIntent content = PendingIntent.getActivity(this, 10, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Action prev = new Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_media_previous), "Previous", action(ACT_PREV, 1)).build();
        Notification.Action tog = new Notification.Action.Builder(
                Icon.createWithResource(this, playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play),
                playing ? "Pause" : "Play", action(ACT_TOGGLE, 2)).build();
        Notification.Action next = new Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_media_next), "Next", action(ACT_NEXT, 3)).build();
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(content)
                .setDeleteIntent(action(ACT_STOP, 4))
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .addAction(prev).addAction(tog).addAction(next)
                .setStyle(new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .build();
    }

    private void startInForeground() {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTE_ID, n);
        }
    }

    private void updateNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.notify(NOTE_ID, buildNotification());
    }

    private void savePos() {
        if (session >= 0) prefs.setPos(session, unit, verse);
    }

    private void notifyUi() {
        Listener l = listener;
        if (l != null) l.onPlaybackChanged();
    }

    @Override
    public void onDestroy() {
        savePos();
        inst = null;
        gen++;
        if (tts != null) { try { tts.stop(); tts.shutdown(); } catch (Exception ignored) { } }
        releasePlayer();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (focusRequest != null) {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            am.abandonAudioFocusRequest(focusRequest);
        }
        notifyUi();
        super.onDestroy();
    }
}
