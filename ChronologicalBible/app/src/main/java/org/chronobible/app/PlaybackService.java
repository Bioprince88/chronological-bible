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
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Plays a day's reading in the background, hands-free: the spoken introduction ("Day 12. David and
 * Goliath."), then every chapter in turn. Uses prepared neural-voice audio; the phone's own voice
 * is only a backup when Settings allows it.
 */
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
    private boolean introDone;
    private boolean inIntro;
    private boolean finishedDay;
    private boolean waiting;
    private int gen = 0;
    private String lastId = "";
    private String autoExtraVoice;
    private long[] verseTimes;
    private int pendingSeekMs;
    private long sleepAt = 0;          // elapsedRealtime to stop at, 0 = off
    private boolean sleepAfterChapter;

    private final Runnable poll = this::pollPosition;
    private final Runnable sleepCheck = this::checkSleep;

    // ---- state for the screens ----
    public int session() { return session; }
    public int unit() { return unit; }
    public int verse() { return verse; }
    public boolean isPlaying() { return playing; }
    public boolean isWaiting() { return waiting; }
    public boolean inIntro() { return inIntro; }
    public boolean finishedDay() { return finishedDay; }

    public Data.Session currentSession() {
        List<Data.Session> ss = data.sessions;
        return session >= 0 && session < ss.size() ? ss.get(session) : null;
    }

    public Data.Unit currentUnit() {
        Data.Session s = currentSession();
        if (s == null || unit < 0 || unit >= s.units.size()) return null;
        return s.units.get(unit);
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
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW));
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
            List<Data.Session> ss = data.sessions;
            int posS = data.sessionOf(prefs.posUnit());
            if (s < 0) s = posS >= 0 ? posS : Math.max(0, prefs.firstOpen(ss));
            if (s >= ss.size()) s = ss.size() - 1;
            if (s != session || hasUnit || finishedDay) {
                stopOutput();
                session = s;
                if (hasUnit) { unit = u; verse = 0; }
                else if (posS == s) { unit = indexInSession(ss.get(s), prefs.posUnit()); verse = prefs.posVerse(); }
                else { unit = 0; verse = 0; }
                announced = false;
                introDone = unit > 0 || verse > 0;
                finishedDay = false;
            }
            play();
        } else if (ACT_TOGGLE.equals(act)) {
            toggle();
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

    private static int indexInSession(Data.Session s, int unitIndex) {
        for (int i = 0; i < s.units.size(); i++) if (s.units.get(i).index == unitIndex) return i;
        return 0;
    }

    // ---- control ----

    public void play() {
        if (session < 0 || currentSession() == null) return;
        if (finishedDay) {
            if (session + 1 >= data.sessions.size()) return;
            session++; unit = 0; verse = 0; announced = false; introDone = false; finishedDay = false;
        }
        requestFocus();
        playing = true;
        wakeLock.acquire(3 * 60 * 60 * 1000L);
        if (mp != null && mpPrepared && playKey().equals(mpKey)) {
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
        Data.Session s = currentSession();
        if (s == null) return;
        if (dir < 0 && (verse > 2 || inIntro)) {
            verse = 0;
        } else {
            int nu = unit + dir;
            if (nu < 0 || nu >= s.units.size()) return;
            unit = nu;
            verse = 0;
        }
        introDone = true;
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
        introDone = u > 0;
        play();
    }

    /** The plan was rebuilt: stop, and pick up from the same chapter in the new plan. */
    public void planChanged() {
        Data.Unit cur = currentUnit();
        pause();
        stopOutput();
        if (cur != null) {
            int s = data.sessionOf(cur.index);
            if (s >= 0) { session = s; unit = indexInSession(data.sessions.get(s), cur.index); return; }
        }
        session = -1; unit = 0; verse = 0;
        notifyUi();
    }

    /** Sleep timer: minutes > 0 stops after that long, -1 stops at the end of this chapter, 0 turns it off. */
    public void setSleep(int minutes) {
        main.removeCallbacks(sleepCheck);
        sleepAfterChapter = minutes == -1;
        sleepAt = minutes > 0 ? SystemClock.elapsedRealtime() + minutes * 60_000L : 0;
        if (sleepAt > 0) main.postDelayed(sleepCheck, 1000);
        notifyUi();
    }

    public String sleepLabel() {
        if (sleepAfterChapter) return "Sleep: end of chapter";
        if (sleepAt == 0) return "";
        long left = Math.max(0, sleepAt - SystemClock.elapsedRealtime());
        return "Sleep in " + ((left + 59_999) / 60_000) + " min";
    }

    private void checkSleep() {
        if (sleepAt == 0) return;
        if (SystemClock.elapsedRealtime() >= sleepAt) {
            sleepAt = 0;
            if (playing) pause();
            return;
        }
        notifyUi();
        main.postDelayed(sleepCheck, 15_000);
    }

    private void stopOutput() {
        waiting = false;
        inIntro = false;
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

    private String playKey() { return session + "/" + unit + (inIntro ? "/intro" : ""); }

    // ---- what to play next ----

    private void startUnit() {
        Data.Session s = currentSession();
        Data.Unit u = currentUnit();
        if (s == null || u == null) return;
        Data.Book b = data.books.get(u.book);
        releasePlayer();
        waiting = false;
        inIntro = false;

        if (unit == 0 && verse == 0 && !introDone) {
            List<File> clips = introClips(s);
            if (!clips.isEmpty()) { playIntro(clips, 0); return; }
            introDone = true; // no clips yet: go straight to the reading
        }
        if (AudioStore.unitReady(this, u.index)) {
            long[] times = AudioStore.readTimes(this, u.index);
            pendingSeekMs = verse > 0 && verse < times.length ? (int) times[verse] : 0;
            playFile(Uri.fromFile(AudioStore.unitFile(this, u.index)), playKey());
            verseTimes = times;
            return;
        }
        Uri file = externalFile(u);
        if (file != null) { playFile(file, playKey()); return; }

        if (!prefs.phoneFallback() && GeneratorService.lastError().isEmpty()) {
            waiting = true;
            GeneratorService.kick(this, session);
            updateNotification();
            notifyUi();
            return;
        }
        speakWithPhoneVoice(s, u, b);
    }

    private List<File> introClips(Data.Session s) {
        List<File> out = new ArrayList<>();
        File d = AudioStore.dayClip(this, s.index + 1);
        if (!d.exists()) return out;
        out.add(d);
        for (String e : s.events) {
            File f = AudioStore.eventClip(this, e);
            if (f.exists()) out.add(f);
        }
        return out;
    }

    private void playIntro(List<File> clips, int i) {
        inIntro = true;
        notifyUi();
        playFile(Uri.fromFile(clips.get(i)), playKey());
        final MediaPlayer me = mp;
        if (me == null) return;
        me.setOnCompletionListener(m -> {
            if (m != mp || !playing) return;
            if (i + 1 < clips.size()) {
                releasePlayer();
                playIntro(clips, i + 1);
            } else {
                inIntro = false;
                introDone = true;
                startUnit();
            }
        });
    }

    /** Called by the generator whenever new audio is ready. */
    public void onAudioReady() {
        if (!waiting || !playing) return;
        Data.Unit u = currentUnit();
        if (u != null && AudioStore.unitReady(this, u.index)) {
            waiting = false;
            startUnit();
            updateNotification();
            notifyUi();
        }
    }

    /** A chapter finished. Hands-free goes on to the next one; otherwise it stops here. */
    private void chapterFinished() {
        Data.Session s = currentSession();
        Data.Unit u = currentUnit();
        if (s == null || u == null) return;
        markUnitDone(u);
        if (sleepAfterChapter) {
            sleepAfterChapter = false;
            moveToNextChapterOrDayEnd(s);
            pause();
            return;
        }
        if (unit + 1 < s.units.size()) {
            unit++;
            verse = 0;
            announced = false;
            savePos();
            if (prefs.handsFree()) startUnit();
            else pause();
            updateNotification();
            notifyUi();
            return;
        }
        dayFinished(s);
    }

    private void moveToNextChapterOrDayEnd(Data.Session s) {
        if (unit + 1 < s.units.size()) { unit++; verse = 0; announced = false; savePos(); }
        else dayFinished(s);
    }

    private void markUnitDone(Data.Unit u) {
        Data.Session one = new Data.Session(-1);
        one.units.add(u);
        prefs.setDone(one, true);
    }

    private void dayFinished(Data.Session s) {
        prefs.setDone(s, true);
        releasePlayer();
        GeneratorService.kick(this, -1); // make the next days and clear out old ones
        if (prefs.continueNextDay() && prefs.handsFree() && session + 1 < data.sessions.size() && playing) {
            session++; unit = 0; verse = 0; announced = false; introDone = false; finishedDay = false;
            savePos();
            startUnit();
            updateNotification();
            notifyUi();
            return;
        }
        finishedDay = true;
        playing = false;
        if (session + 1 < data.sessions.size()) {
            Data.Session next = data.sessions.get(session + 1);
            if (!next.units.isEmpty()) prefs.setPos(next.units.get(0).index, 0);
        }
        if (wakeLock.isHeld()) wakeLock.release();
        updateNotification();
        notifyUi();
    }

    // ---- playing files ----

    private void playFile(Uri uri, String key) {
        if (ttsReady) { gen++; tts.stop(); }
        try {
            mp = new MediaPlayer();
            mp.setAudioAttributes(attrs);
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            mp.setDataSource(this, uri);
            mpKey = key;
            mpPrepared = false;
            final MediaPlayer me = mp;
            mp.setOnPreparedListener(m -> {
                if (m != mp) return;
                mpPrepared = true;
                if (pendingSeekMs > 0) { m.seekTo(pendingSeekMs); pendingSeekMs = 0; }
                if (playing) { m.start(); applySpeed(m); main.post(poll); }
            });
            mp.setOnCompletionListener(m -> { if (m == mp && playing) chapterFinished(); });
            mp.setOnErrorListener((m, w, e) -> {
                if (m == me) { releasePlayer(); if (playing) fileFailed(); }
                return true;
            });
            mp.prepareAsync();
            announced = true;
        } catch (Exception e) {
            releasePlayer();
            fileFailed();
        }
    }

    /** A file wouldn't play: delete it so it is made again, and wait for it. */
    private void fileFailed() {
        if (inIntro) { inIntro = false; introDone = true; startUnit(); return; }
        Data.Unit u = currentUnit();
        if (u != null && AudioStore.unitReady(this, u.index)) AudioStore.deleteUnit(this, u.index);
        else if (u != null) audioFiles.remove(Data.audioName(u.book, u.chapter).toLowerCase(Locale.US));
        announced = false;
        startUnit();
    }

    private void applySpeed(MediaPlayer m) {
        float r = prefs.rate();
        if (Math.abs(r - 1f) < 0.01f) return;
        try { m.setPlaybackParams(m.getPlaybackParams().setSpeed(r)); } catch (Exception ignored) { }
    }

    /** Applies a new speed straight away. */
    public void speedChanged() {
        if (mp != null && mpPrepared && playing) {
            try { mp.setPlaybackParams(mp.getPlaybackParams().setSpeed(prefs.rate())); } catch (Exception ignored) { }
        }
        if (ttsReady) tts.setSpeechRate(prefs.rate());
    }

    private void pollPosition() {
        main.removeCallbacks(poll);
        if (mp == null || !mpPrepared || !playing) return;
        long[] t = verseTimes;
        if (t != null && t.length > 0 && !inIntro) {
            long pos;
            try { pos = mp.getCurrentPosition(); } catch (Exception e) { return; }
            int v = 0;
            for (int i = 0; i < t.length; i++) if (t[i] <= pos) v = i;
            if (v != verse) { verse = v; notifyUi(); }
        }
        main.postDelayed(poll, 300);
    }

    // ---- MP3s made on a computer (optional) ----

    private Uri externalFile(Data.Unit u) {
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

    // ---- the phone's own voice (backup only) ----

    private void speakWithPhoneVoice(Data.Session s, Data.Unit u, Data.Book b) {
        if (!ttsReady) { pendingStart = true; return; }
        applyVoice(b != null && b.extra);
        int g = ++gen;
        boolean first = true;
        if (!announced) {
            StringBuilder a = new StringBuilder();
            if (unit == 0 && verse == 0 && !introDone) {
                a.append("Day ").append(s.index + 1).append(". ").append(s.eventsText().replace(" · ", ". ")).append(". ");
                introDone = true;
            }
            a.append(announcement(u, b));
            speak(a.toString(), true, "a:" + g);
            first = false;
            announced = true;
        }
        List<String> verses = b == null ? new ArrayList<>() : b.chapter(u.chapter);
        if (b == null || b.placeholder || verses.isEmpty()) {
            lastId = "e:" + g;
            speak("The text of " + spokenBook(u.book) + " is not loaded yet.", first, lastId);
            return;
        }
        if (verse >= verses.size()) verse = 0;
        lastId = "v:" + g + ":" + (verses.size() - 1);
        for (int i = verse; i < verses.size(); i++) {
            speak(GeneratorService.speakable(verses.get(i)), first, "v:" + g + ":" + i);
            first = false;
        }
    }

    private void speak(String text, boolean flush, String id) {
        tts.speak(text, flush ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, new Bundle(), id);
    }

    private void utteranceFinished(String id) {
        if (!playing || !id.equals(lastId)) return;
        String[] p = id.split(":");
        if (p.length < 2 || Integer.parseInt(p[1]) != gen) return;
        chapterFinished();
    }

    private Voice findVoice(String name) {
        if (name == null || name.isEmpty()) return null;
        try {
            Set<Voice> vs = tts.getVoices();
            if (vs == null) return null;
            for (Voice v : vs) if (v.getName().equals(name)) return v;
        } catch (Exception ignored) { }
        return null;
    }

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
            if (ex == null || (bible != null && ex.getName().equals(bible.getName()))) pitch = 0.82f;
            else use = ex;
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

    // ---- focus, notification ----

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
        Data.Session s = currentSession();
        if (s != null) {
            title = "Day " + (s.index + 1) + " · " + s.eventsText();
            Data.Unit u = currentUnit();
            if (finishedDay) text = "Day finished";
            else if (waiting) text = "Preparing audio…";
            else if (inIntro) text = "Introduction";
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
        getSystemService(NotificationManager.class).notify(NOTE_ID, buildNotification());
    }

    private void savePos() {
        Data.Unit u = currentUnit();
        if (u != null) prefs.setPos(u.index, verse);
    }

    private void notifyUi() { notifyListeners(); }

    @Override
    public void onDestroy() {
        savePos();
        inst = null;
        gen++;
        main.removeCallbacks(sleepCheck);
        if (tts != null) { try { tts.stop(); tts.shutdown(); } catch (Exception ignored) { } }
        releasePlayer();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (focusRequest != null) {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            am.abandonAudioFocusRequest(focusRequest);
        }
        notifyListeners();
        super.onDestroy();
    }
}
