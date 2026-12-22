package org.chronobible.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class MainActivity extends Activity implements PlaybackService.Listener {
    private static final int REQ_TREE = 11;
    private static final int REQ_IMPORT = 12;

    private Prefs prefs;
    private Data data;
    private List<LocalDate> dates = new ArrayList<>();
    private ListView list;
    private PlanAdapter adapter;
    private TextView tCount, tStatus, tLabel, tEvents, tReads, tNow, tAudio;
    private Button bListen, bDone;
    private TextToSpeech pickerTts;
    private String importBook;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        TextView loading = Ui.text(this, 18, true, Ui.RED);
        loading.setText("Loading the Bible…");
        loading.setGravity(Gravity.CENTER);
        setContentView(loading);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        new Thread(() -> {
            Data.get(this);
            runOnUiThread(this::build);
        }).start();
    }

    private void build() {
        prefs = new Prefs(this);
        data = Data.get(this);
        dates = prefs.dates(data.sessions.size());

        LinearLayout header = Ui.col(this);
        LinearLayout band = Ui.col(this);
        band.setBackgroundColor(Ui.RED);
        int p = Ui.dp(this, 18);
        band.setPadding(p, Ui.dp(this, 28), p, p);
        TextView title = Ui.text(this, 30, true, Color.WHITE);
        title.setText("Chronological Bible");
        band.addView(title);
        TextView sub = Ui.text(this, 14, false, Color.rgb(0xf0, 0xd9, 0xb0));
        sub.setText(data.sessions.size() + " readings · about 30 minutes · in order of events");
        band.addView(sub);
        tCount = Ui.text(this, 40, true, Ui.GOLD);
        tCount.setPadding(0, Ui.dp(this, 14), 0, 0);
        band.addView(tCount);
        tStatus = Ui.text(this, 15, false, Color.WHITE);
        band.addView(tStatus);
        header.addView(band);

        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.card(this));
        card.setPadding(p, p, p, p);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.setMargins(p, p, p, Ui.dp(this, 6));
        tLabel = Ui.text(this, 14, false, Ui.MUTE);
        tEvents = Ui.text(this, 24, true, Ui.INK);
        tReads = Ui.text(this, 15, false, Ui.INK);
        tReads.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 12));
        card.addView(tLabel);
        card.addView(tEvents);
        card.addView(tReads);
        LinearLayout btns = Ui.row(this);
        bListen = Ui.button(this, "Listen", true);
        bDone = Ui.button(this, "Mark done", false);
        btns.addView(bListen, Ui.weight(this, 0));
        View gap = new View(this);
        btns.addView(gap, new LinearLayout.LayoutParams(Ui.dp(this, 10), 1));
        btns.addView(bDone, Ui.weight(this, 0));
        card.addView(btns);
        header.addView(card, clp);

        tNow = Ui.text(this, 15, false, Ui.RED);
        tNow.setPadding(p, Ui.dp(this, 8), p, Ui.dp(this, 8));
        tNow.setOnClickListener(v -> openPlayer(PlaybackService.get() != null ? PlaybackService.get().session() : firstOpenOrLast()));
        header.addView(tNow);

        tAudio = Ui.text(this, 14, false, Ui.MUTE);
        tAudio.setPadding(p, 0, p, Ui.dp(this, 8));
        header.addView(tAudio);

        LinearLayout tools = Ui.row(this);
        tools.setPadding(p, 0, p, Ui.dp(this, 8));
        Button bToday = Ui.button(this, "Jump to today", false);
        Button bSet = Ui.button(this, "Settings", false);
        tools.addView(bToday, Ui.weight(this, 0));
        View gap2 = new View(this);
        tools.addView(gap2, new LinearLayout.LayoutParams(Ui.dp(this, 10), 1));
        tools.addView(bSet, Ui.weight(this, 0));
        header.addView(tools);

        list = new ListView(this);
        list.setDivider(null);
        list.addHeaderView(header, null, false);
        adapter = new PlanAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, pos, id) -> {
            int i = pos - list.getHeaderViewsCount();
            if (i >= 0) openPlayer(i);
        });
        setContentView(list);

        bListen.setOnClickListener(v -> {
            int i = firstOpenOrLast();
            Intent s = new Intent(this, PlaybackService.class).setAction(PlaybackService.ACT_PLAY)
                    .putExtra(PlaybackService.EX_SESSION, i);
            startForegroundService(s);
            openPlayer(i);
        });
        bDone.setOnClickListener(v -> {
            int i = firstOpenOrLast();
            prefs.setDone(i, !prefs.isDone(i));
            refresh();
            GeneratorService.kick(this, -1);
        });
        bToday.setOnClickListener(v -> list.setSelection(list.getHeaderViewsCount() + todayIndex()));
        bSet.setOnClickListener(v -> showSettings());
        refresh();
        GeneratorService.kick(this, -1);
    }

    private int firstOpenOrLast() {
        int i = prefs.firstOpen(data.sessions.size());
        return i < 0 ? data.sessions.size() - 1 : i;
    }

    private int todayIndex() {
        LocalDate t = LocalDate.now();
        int fo = prefs.firstOpen(data.sessions.size());
        int i = 0;
        while (i < dates.size() && dates.get(i).isBefore(t)) i++;
        if (fo >= 0 && fo < i) i = fo;
        return Math.min(i, data.sessions.size() - 1);
    }

    private void openPlayer(int i) {
        startActivity(new Intent(this, PlayerActivity.class).putExtra(PlaybackService.EX_SESSION, i));
    }

    private void refresh() {
        if (data == null) return;
        int n = data.sessions.size();
        int done = prefs.doneCount(n);
        tCount.setText(done + " of " + n + " done");
        LocalDate t = LocalDate.now();
        int due = 0;
        for (LocalDate d : dates) if (!d.isAfter(t)) due++;
        int late = 0;
        for (int i = 0; i < Math.min(due, n); i++) if (!prefs.isDone(i)) late++;
        if (t.isBefore(dates.get(0))) tStatus.setText("Starts " + Ui.date(dates.get(0)));
        else if (done == n) tStatus.setText("Finished. Well done.");
        else if (late == 0) tStatus.setText(done > due ? "Ahead by " + (done - due) : "On track");
        else tStatus.setText("Behind by " + late + (late == 1 ? " reading" : " readings") + ". Use an off day to catch up.");

        int fo = prefs.firstOpen(n);
        if (fo < 0) {
            tLabel.setText("Complete");
            tEvents.setText("You finished the whole plan");
            tReads.setText("");
            bListen.setVisibility(View.GONE);
            bDone.setText("Undo last");
        } else {
            Data.Session s = data.sessions.get(fo);
            LocalDate d = dates.get(fo);
            String lab = "Day " + (fo + 1) + " · " + Ui.date(d);
            if (d.equals(t)) lab = "Today · " + lab;
            else if (d.isBefore(t)) lab += " · catching up";
            else lab = "Next · " + lab;
            tLabel.setText(lab + " · " + s.era);
            tEvents.setText(s.eventsText());
            tReads.setText(s.readingsText() + "  ·  about " + s.minutes + " min");
            bListen.setVisibility(View.VISIBLE);
            bDone.setText("Mark done");
        }
        PlaybackService ps = PlaybackService.get();
        if (ps != null && ps.session() >= 0 && ps.currentUnit() != null) {
            Data.Unit u = ps.currentUnit();
            tNow.setText((ps.isPlaying() ? "Now playing: " : "Paused: ") + "Day " + (ps.session() + 1) + ", "
                    + PlaybackService.announcement(u, data.books.get(u.book)).replace(".", "") + "  ›");
            tNow.setVisibility(View.VISIBLE);
        } else {
            tNow.setVisibility(View.GONE);
        }
        refreshAudio();
        adapter.notifyDataSetChanged();
    }

    private void refreshAudio() {
        int n = data.sessions.size();
        int fo = prefs.firstOpen(n);
        if (!GeneratorService.lastError().isEmpty()) {
            tAudio.setText(GeneratorService.lastError() + " The phone's voice will be used.");
            return;
        }
        if (GeneratorService.isRunning() && !GeneratorService.status().isEmpty()) {
            tAudio.setText(GeneratorService.status());
            return;
        }
        if (fo < 0) { tAudio.setText(""); return; }
        int ready = 0;
        for (int s = fo; s < Math.min(n, fo + AudioStore.DAYS_AHEAD); s++) {
            if (AudioStore.dayReady(this, data, s)) ready++; else break;
        }
        long mb = AudioStore.usedBytes(this) / (1024 * 1024);
        if (ready == 0) tAudio.setText("Audio for day " + (fo + 1) + " is being prepared");
        else tAudio.setText("Audio ready: day " + (fo + 1) + (ready > 1 ? "–" + (fo + ready) : "") + "  ·  " + mb + " MB stored");
    }

    @Override
    protected void onResume() {
        super.onResume();
        PlaybackService.setListener(this);
        if (data != null) {
            dates = prefs.dates(data.sessions.size());
            refresh();
            GeneratorService.kick(this, -1);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        PlaybackService.setListener(null);
    }

    @Override
    public void onPlaybackChanged() { runOnUiThread(this::refresh); }

    @Override
    protected void onDestroy() {
        if (pickerTts != null) pickerTts.shutdown();
        super.onDestroy();
    }

    // ---- plan list ----

    private class PlanAdapter extends BaseAdapter {
        @Override public int getCount() { return data.sessions.size(); }
        @Override public Object getItem(int i) { return data.sessions.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View convert, ViewGroup parent) {
            Holder h;
            if (convert == null) {
                h = new Holder();
                LinearLayout r = Ui.row(MainActivity.this);
                int p = Ui.dp(MainActivity.this, 14);
                r.setPadding(p, Ui.dp(MainActivity.this, 10), p, Ui.dp(MainActivity.this, 10));
                h.check = new CheckBox(MainActivity.this);
                h.check.setScaleX(1.2f);
                h.check.setScaleY(1.2f);
                r.addView(h.check);
                LinearLayout c = Ui.col(MainActivity.this);
                c.setPadding(Ui.dp(MainActivity.this, 8), 0, 0, 0);
                h.month = Ui.text(MainActivity.this, 13, false, Ui.MUTE);
                h.events = Ui.text(MainActivity.this, 18, true, Ui.INK);
                h.reads = Ui.text(MainActivity.this, 14, false, Ui.INK);
                c.addView(h.month);
                c.addView(h.events);
                c.addView(h.reads);
                r.addView(c, new LinearLayout.LayoutParams(0, -2, 1f));
                h.min = Ui.text(MainActivity.this, 13, false, Ui.MUTE);
                r.addView(h.min);
                r.setTag(h);
                convert = r;
            } else {
                h = (Holder) convert.getTag();
            }
            Data.Session s = data.sessions.get(i);
            boolean done = prefs.isDone(i);
            LocalDate d = dates.get(i);
            boolean late = !done && d.isBefore(LocalDate.now());
            h.month.setText("Day " + (i + 1) + " · " + Ui.date(d) + (late ? " · missed" : ""));
            h.month.setTextColor(late ? Ui.RED : Ui.MUTE);
            h.events.setText(s.eventsText());
            h.events.setTextColor(done ? Ui.MUTE : Ui.INK);
            h.reads.setText(s.readingsText());
            h.min.setText(s.minutes + " min");
            h.check.setOnCheckedChangeListener(null);
            h.check.setChecked(done);
            final int idx = i;
            h.check.setOnCheckedChangeListener((btn, on) -> { prefs.setDone(idx, on); refresh(); });
            convert.setBackgroundColor(i == prefs.firstOpen(data.sessions.size()) ? Ui.CARD : Color.TRANSPARENT);
            return convert;
        }
    }

    private static class Holder {
        CheckBox check;
        TextView month, events, reads, min;
    }

    // ---- settings ----

    private void showSettings() {
        String audio = prefs.audioTree().isEmpty() ? "Not set" : "Set";
        NeuralVoice nv = new NeuralVoice(this);
        String bibleName = nv.voiceName(prefs.swapVoices() ? "extra" : "bible");
        String extraName = nv.voiceName(prefs.swapVoices() ? "bible" : "extra");
        String[] items = {
                "Start date: " + Ui.date(prefs.start()),
                "Reading days: " + daysText(),
                "Voices: Bible = " + bibleName + ", extra books = " + extraName + " (tap to swap)",
                "Playback speed: " + prefs.rate() + "×",
                "If audio isn't ready: " + (prefs.phoneFallback() ? "use the phone's voice" : "wait for it"),
                "Phone backup voices",
                "Make prepared audio again",
                "Pre-made audio folder: " + audio,
                "Import text for a book",
                "Clear all progress",
                "About the texts"
        };
        new AlertDialog.Builder(this).setTitle("Settings").setItems(items, (d, w) -> {
            switch (w) {
                case 0: pickStart(); break;
                case 1: pickDays(); break;
                case 2: confirmSwap(); break;
                case 3: pickRate(); break;
                case 4: prefs.setPhoneFallback(!prefs.phoneFallback()); toast(prefs.phoneFallback()
                        ? "Unprepared chapters will use the phone's voice" : "Playback will wait for prepared audio"); break;
                case 5: pickBackupVoice(); break;
                case 6: confirmRemake(); break;
                case 7: pickAudioFolder(); break;
                case 8: pickImportBook(); break;
                case 9: confirmClear(); break;
                default: showAbout();
            }
        }).show();
    }

    private void confirmSwap() {
        new AlertDialog.Builder(this).setTitle("Swap voices?")
                .setMessage("The Bible and extra-biblical books will switch voices. Days not yet finished will be prepared again.")
                .setPositiveButton("Swap", (d, w) -> {
                    prefs.setSwapVoices(!prefs.swapVoices());
                    remake();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void confirmRemake() {
        new AlertDialog.Builder(this).setTitle("Make audio again?")
                .setMessage("Deletes prepared audio for days you haven't finished and makes it again.")
                .setPositiveButton("Make again", (d, w) -> remake())
                .setNegativeButton("Cancel", null).show();
    }

    private void remake() {
        PlaybackService ps = PlaybackService.get();
        if (ps != null && ps.isPlaying()) ps.pause();
        AudioStore.deleteUnfinished(this, data, prefs);
        GeneratorService.kick(this, -1);
        refresh();
    }

    private void pickBackupVoice() {
        new AlertDialog.Builder(this).setTitle("Phone backup voices")
                .setMessage("Only used when a chapter's audio isn't ready and Settings says to use the phone's voice.")
                .setPositiveButton("Bible voice", (d, w) -> pickVoice(false))
                .setNeutralButton("Extra-books voice", (d, w) -> pickVoice(true))
                .setNegativeButton("Close", null).show();
    }

    private String daysText() {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 7; i++) if (prefs.days().contains(i)) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(Prefs.dayName(i));
        }
        return sb.toString();
    }

    private void pickStart() {
        LocalDate s = prefs.start();
        new DatePickerDialog(this, (v, y, m, d) -> {
            prefs.setStart(LocalDate.of(y, m + 1, d));
            dates = prefs.dates(data.sessions.size());
            refresh();
        }, s.getYear(), s.getMonthValue() - 1, s.getDayOfMonth()).show();
    }

    private void pickDays() {
        String[] names = new String[7];
        boolean[] on = new boolean[7];
        Set<Integer> cur = prefs.days();
        for (int i = 0; i < 7; i++) { names[i] = Prefs.dayName(i + 1); on[i] = cur.contains(i + 1); }
        new AlertDialog.Builder(this).setTitle("Reading days")
                .setMultiChoiceItems(names, on, (d, w, c) -> on[w] = c)
                .setPositiveButton("Save", (d, w) -> {
                    Set<Integer> s = new HashSet<>();
                    for (int i = 0; i < 7; i++) if (on[i]) s.add(i + 1);
                    if (s.isEmpty()) { toast("Pick at least one day"); return; }
                    prefs.setDays(s);
                    dates = prefs.dates(data.sessions.size());
                    refresh();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void pickRate() {
        float[] rates = {0.8f, 0.9f, 1.0f, 1.1f, 1.25f, 1.5f};
        String[] names = new String[rates.length];
        int sel = 2;
        for (int i = 0; i < rates.length; i++) {
            names[i] = rates[i] + "×";
            if (Math.abs(rates[i] - prefs.rate()) < 0.01) sel = i;
        }
        new AlertDialog.Builder(this).setTitle("Playback speed")
                .setSingleChoiceItems(names, sel, (d, w) -> { prefs.setRate(rates[w]); d.dismiss(); })
                .show();
    }

    private void pickVoice(boolean extra) {
        toast("Loading voices…");
        if (pickerTts != null) { pickerTts.shutdown(); pickerTts = null; }
        pickerTts = new TextToSpeech(this, status -> runOnUiThread(() -> showVoices(extra, status)));
    }

    private void showVoices(boolean extra, int status) {
        if (status != TextToSpeech.SUCCESS || pickerTts == null) { toast("No text-to-speech engine found"); return; }
        Set<Voice> all = pickerTts.getVoices();
        List<Voice> vs = new ArrayList<>();
        if (all != null) for (Voice v : all) {
            if (v.isNetworkConnectionRequired()) continue;
            Set<String> f = v.getFeatures();
            if (f != null && f.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
            vs.add(v);
        }
        vs.sort((a, b) -> {
            boolean ea = a.getLocale().getLanguage().equals("en"), eb = b.getLocale().getLanguage().equals("en");
            if (ea != eb) return ea ? -1 : 1;
            return a.getName().compareTo(b.getName());
        });
        String[] names = new String[vs.size() + 1];
        names[0] = extra ? "Automatic (a different voice from the Bible)" : "Automatic (phone default)";
        String current = extra ? prefs.extraVoice() : prefs.bibleVoice();
        int sel = 0;
        for (int i = 0; i < vs.size(); i++) {
            Voice v = vs.get(i);
            names[i + 1] = v.getName() + "  (" + v.getLocale().getDisplayName() + ")";
            if (v.getName().equals(current)) sel = i + 1;
        }
        new AlertDialog.Builder(this).setTitle(extra ? "Extra-biblical voice" : "Bible voice")
                .setSingleChoiceItems(names, sel, (d, w) -> {
                    String name = w == 0 ? "" : vs.get(w - 1).getName();
                    if (extra) prefs.setExtraVoice(name); else prefs.setBibleVoice(name);
                    PlaybackService ps = PlaybackService.get();
                    if (ps != null) ps.voicesChanged();
                    if (w > 0) {
                        pickerTts.setVoice(vs.get(w - 1));
                        pickerTts.setSpeechRate(prefs.rate());
                        pickerTts.speak(extra ? "The words of the blessing of Enoch." : "In the beginning God created the heaven and the earth.",
                                TextToSpeech.QUEUE_FLUSH, null, "preview");
                    }
                })
                .setPositiveButton("Done", null)
                .setNeutralButton("Get more voices", (d, w) -> {
                    try { startActivity(new Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)); }
                    catch (Exception e) { toast("Open your phone's text-to-speech settings to add voices"); }
                })
                .show();
    }

    private void pickAudioFolder() {
        String cur = prefs.audioTree();
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Pre-made audio folder")
                .setMessage("Choose the folder with MP3 files made by the audio script (named like Genesis_001.mp3). "
                        + "Chapters with a file play the file. Others are read by the phone's voice.")
                .setPositiveButton("Choose folder", (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    startActivityForResult(i, REQ_TREE);
                })
                .setNegativeButton("Cancel", null);
        if (!cur.isEmpty()) b.setNeutralButton("Stop using files", (d, w) -> {
            prefs.setAudioTree("");
            PlaybackService.invalidateAudioIndex();
        });
        b.show();
    }

    private void pickImportBook() {
        List<String> books = data.extraBooks();
        String[] names = new String[books.size()];
        for (int i = 0; i < books.size(); i++) {
            Data.Book bk = data.books.get(books.get(i));
            names[i] = books.get(i) + (bk.placeholder ? "  (not loaded)" : "");
        }
        new AlertDialog.Builder(this).setTitle("Import text for which book?")
                .setItems(names, (d, w) -> {
                    importBook = books.get(w);
                    new AlertDialog.Builder(this).setTitle("Import " + importBook)
                            .setMessage("Pick a plain text (.txt) file. Use \"Chapter 1\" headings with numbered verses, "
                                    + "or lines like \"1:1 text\". The text is stored on this phone for offline use.")
                            .setPositiveButton("Pick file", (d2, w2) -> {
                                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                                i.addCategory(Intent.CATEGORY_OPENABLE);
                                i.setType("text/*");
                                startActivityForResult(i, REQ_IMPORT);
                            })
                            .setNegativeButton("Cancel", null).show();
                }).show();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this).setTitle("Clear all progress?")
                .setMessage("This clears every check mark.")
                .setPositiveButton("Clear", (d, w) -> { prefs.clearProgress(data.sessions.size()); refresh(); })
                .setNegativeButton("Cancel", null).show();
    }

    private void showAbout() {
        StringBuilder missing = new StringBuilder();
        for (String n : data.bookOrder) if (data.books.get(n).placeholder) {
            if (missing.length() > 0) missing.append(", ");
            missing.append(n);
        }
        String msg = "Text: World English Bible, British Edition (WEBBE), a modern-English public-domain translation, including the deuterocanonical books and Psalm 151.\n\n"
                + "Voices: Piper neural voices, run offline on this phone by sherpa-onnx. The Bible is read in one voice, and books outside the 66 in another.\n\n"
                + "Audio is prepared for the current day and the 4 after it. Finished days are deleted 2 days after you mark them done.\n\n"
                + (missing.length() > 0 ? "Not loaded yet: " + missing + ". Import them from Settings with a text file." : "All books are loaded.");
        new AlertDialog.Builder(this).setTitle("About the texts").setMessage(msg).setPositiveButton("OK", null).show();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent intent) {
        super.onActivityResult(req, res, intent);
        if (res != RESULT_OK || intent == null || intent.getData() == null) return;
        Uri uri = intent.getData();
        if (req == REQ_TREE) {
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) { }
            prefs.setAudioTree(uri.toString());
            PlaybackService.invalidateAudioIndex();
            toast("Audio folder set");
        } else if (req == REQ_IMPORT && importBook != null) {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                List<List<String>> chs = Importer.parse(out.toString(StandardCharsets.UTF_8.name()));
                int verses = 0;
                for (List<String> c : chs) verses += c.size();
                if (chs.isEmpty() || verses == 0) { toast("Couldn't find chapters in that file"); return; }
                data.saveImport(this, importBook, chs);
                AudioStore.deleteBook(this, data, importBook);
                GeneratorService.kick(this, -1);
                toast(String.format(Locale.US, "Imported %s: %d chapters, %d verses", importBook, chs.size(), verses));
                refresh();
            } catch (Exception e) {
                toast("Import failed: " + e.getMessage());
            }
        }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
