package org.chronobible.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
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

/** All settings on one screen, in sections. */
public class SettingsActivity extends Activity {
    static final float[] RATES = {0.75f, 0.85f, 1.0f, 1.1f, 1.25f, 1.5f, 1.75f, 2.0f};
    static final int[] GOALS = {10, 15, 20, 25, 30, 40, 45, 60, 90};
    private static final int REQ_TREE = 11;
    private static final int REQ_IMPORT = 12;

    private Prefs prefs;
    private Data data;
    private LinearLayout body;
    private TextView sStart, sDays, sGoal, sSummary, sSpeed, sReminder, sVoices, sTheme, sAudioFolder;
    private TextToSpeech pickerTts;
    private String importBook;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.applyTheme(this);
        prefs = new Prefs(this);
        data = Data.get(this);

        LinearLayout root = Ui.col(this);
        root.addView(Ui.topBar(this, "Settings", true, null));
        ScrollView sv = new ScrollView(this);
        body = Ui.col(this);
        body.setPadding(0, 0, 0, Ui.dp(this, 40));
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        build();
    }

    private void build() {
        body.removeAllViews();

        section("Schedule");
        sStart = item("Start date", "", v -> pickStart());
        sDays = item("Reading days", "", v -> pickDays());
        sGoal = item("Daily listening goal", "", v -> pickGoal());
        toggle("Include extra-biblical books", "Enoch, Jubilees, Tobit, Sirach, Meqabyan and the others",
                prefs.includeExtras(), on -> { prefs.setIncludeExtras(on); planChanged(); });
        sSummary = note("");

        section("Listening");
        toggle("Hands-free", "Play the whole day's reading straight through", prefs.handsFree(),
                on -> prefs.setHandsFree(on));
        toggle("Continue into the next day", "After a day ends, start the next one", prefs.continueNextDay(),
                on -> prefs.setContinueNextDay(on));
        sSpeed = item("Playback speed", "", v -> pickSpeed());
        toggle("Daily reminder", "A notification at the time you choose", prefs.reminder(),
                on -> { prefs.setReminder(on); Reminder.schedule(this); refresh(); });
        sReminder = item("Reminder time", "", v -> pickReminderTime());

        section("Voices");
        sVoices = item("Voices", "", v -> confirmSwap());
        toggle("Use the phone's voice if audio isn't ready", "Otherwise playback waits for the neural voice",
                prefs.phoneFallback(), on -> prefs.setPhoneFallback(on));
        item("Phone backup voices", "Only used with the setting above", v -> pickBackupVoice());
        item("Make prepared audio again", "Deletes audio not yet listened to and gets it again", v -> confirmRemake());

        section("Appearance");
        sTheme = item("Theme", "", v -> pickTheme());

        section("Content and updates");
        item("Check for updates", "New app versions and added books", v -> checkUpdates());
        item("Import text for a book", "From a .txt file on this phone", v -> pickImportBook());
        sAudioFolder = item("Pre-made audio folder", "", v -> pickAudioFolder());

        section("Progress");
        item("Reset settings to defaults", "Mon, Tue, Thu, Fri · 30 min · starts Jan 1, 2027 · extras on · hands-free",
                v -> confirmReset());
        item("Clear all progress", "Removes every check mark", v -> confirmClear());

        section("About");
        item("About the texts and voices", "Version " + BuildConfig.VERSION_NAME, v -> showAbout());
        item("Sources and credits", "Translators, sources and licences for every book", v -> showCredits());
        refresh();
    }

    private void refresh() {
        sStart.setText(Ui.date(prefs.start()));
        sDays.setText(daysText());
        sGoal.setText(prefs.goalMinutes() + " minutes a day");
        List<Data.Session> ss = data.sessions;
        List<LocalDate> dates = prefs.dates(ss.size());
        String end = dates.isEmpty() ? "" : Ui.date(dates.get(dates.size() - 1));
        sSummary.setText(ss.size() + " reading days, " + prefs.days().size() + " a week · finishes " + end);
        sSpeed.setText(rateText(prefs.rate()));
        int rm = prefs.reminderMinutes();
        sReminder.setText(prefs.reminder() ? String.format(Locale.US, "%d:%02d %s", ((rm / 60) + 11) % 12 + 1, rm % 60,
                rm < 720 ? "AM" : "PM") : "Off");
        NeuralVoice nv = new NeuralVoice(this);
        String bible = nv.voiceName(prefs.swapVoices() ? "extra" : "bible");
        String extra = nv.voiceName(prefs.swapVoices() ? "bible" : "extra");
        sVoices.setText("Bible: " + bible + " · extra books: " + extra + " (tap to swap)");
        sTheme.setText(new String[]{"Follow the phone", "Light", "Dark"}[Math.max(0, Math.min(2, prefs.theme()))]);
        sAudioFolder.setText(prefs.audioTree().isEmpty() ? "Not set (optional, for MP3s made on a computer)" : "Set");
    }

    static String rateText(float r) {
        return (Math.abs(r - Math.round(r)) < 0.001 ? String.valueOf(Math.round(r)) : String.valueOf(r)) + "×";
    }

    // ---- building blocks ----

    private void section(String title) {
        TextView t = Ui.text(this, 14, true, Ui.dark ? Ui.GOLD : Ui.PRIMARY);
        t.setText(title);
        t.setPadding(Ui.dp(this, 18), Ui.dp(this, 22), Ui.dp(this, 18), Ui.dp(this, 6));
        body.addView(t);
    }

    private TextView note(String text) {
        TextView t = Ui.text(this, 14, false, Ui.MUTE);
        t.setText(text);
        t.setPadding(Ui.dp(this, 18), Ui.dp(this, 4), Ui.dp(this, 18), Ui.dp(this, 8));
        body.addView(t);
        return t;
    }

    /** A tappable row; returns the line under the title so it can show the current value. */
    private TextView item(String title, String sub, View.OnClickListener click) {
        LinearLayout r = Ui.col(this);
        r.setPadding(Ui.dp(this, 18), Ui.dp(this, 12), Ui.dp(this, 18), Ui.dp(this, 12));
        r.setMinimumHeight(Ui.dp(this, 56));
        TextView t = Ui.text(this, 17, false, Ui.INK);
        t.setText(title);
        TextView s = Ui.text(this, 14, false, Ui.MUTE);
        s.setText(sub);
        r.addView(t);
        r.addView(s);
        r.setOnClickListener(click);
        r.setBackgroundResource(android.R.drawable.list_selector_background);
        body.addView(r);
        return s;
    }

    interface OnToggle { void set(boolean on); }

    private void toggle(String title, String sub, boolean on, OnToggle l) {
        LinearLayout r = Ui.row(this);
        r.setPadding(Ui.dp(this, 18), Ui.dp(this, 10), Ui.dp(this, 18), Ui.dp(this, 10));
        r.setMinimumHeight(Ui.dp(this, 56));
        LinearLayout c = Ui.col(this);
        TextView t = Ui.text(this, 17, false, Ui.INK);
        t.setText(title);
        TextView s = Ui.text(this, 14, false, Ui.MUTE);
        s.setText(sub);
        c.addView(t);
        c.addView(s);
        r.addView(c, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(on);
        sw.setOnCheckedChangeListener((b, v) -> l.set(v));
        r.addView(sw);
        r.setOnClickListener(v -> sw.toggle());
        body.addView(r);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---- schedule ----

    /** Rebuilds the plan after a schedule change; listening picks up from the same chapter. */
    private void planChanged() {
        data.rebuildPlan(prefs);
        PlaybackService ps = PlaybackService.get();
        if (ps != null) ps.planChanged();
        GeneratorService.kick(this, -1);
        refresh();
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
                    refresh();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void pickGoal() {
        String[] names = new String[GOALS.length];
        int sel = 0;
        for (int i = 0; i < GOALS.length; i++) {
            names[i] = GOALS[i] + " minutes";
            if (GOALS[i] == prefs.goalMinutes()) sel = i;
        }
        new AlertDialog.Builder(this).setTitle("Daily listening goal")
                .setSingleChoiceItems(names, sel, (d, w) -> {
                    prefs.setGoalMinutes(GOALS[w]);
                    d.dismiss();
                    planChanged();
                }).show();
    }

    // ---- listening ----

    private void pickSpeed() {
        String[] names = new String[RATES.length];
        int sel = 0;
        for (int i = 0; i < RATES.length; i++) {
            names[i] = rateText(RATES[i]);
            if (Math.abs(RATES[i] - prefs.rate()) < 0.01) sel = i;
        }
        new AlertDialog.Builder(this).setTitle("Playback speed")
                .setSingleChoiceItems(names, sel, (d, w) -> {
                    prefs.setRate(RATES[w]);
                    PlaybackService ps = PlaybackService.get();
                    if (ps != null) ps.speedChanged();
                    d.dismiss();
                    refresh();
                }).show();
    }

    private void pickReminderTime() {
        int m = prefs.reminderMinutes();
        new TimePickerDialog(this, (v, h, min) -> {
            prefs.setReminderMinutes(h * 60 + min);
            prefs.setReminder(true);
            Reminder.schedule(this);
            build();
        }, m / 60, m % 60, false).show();
    }

    // ---- voices ----

    private void confirmSwap() {
        new AlertDialog.Builder(this).setTitle("Swap voices?")
                .setMessage("The Bible and extra-biblical books switch voices. Audio not yet listened to is made again.")
                .setPositiveButton("Swap", (d, w) -> { prefs.setSwapVoices(!prefs.swapVoices()); remake(); })
                .setNegativeButton("Cancel", null).show();
    }

    private void confirmRemake() {
        new AlertDialog.Builder(this).setTitle("Make audio again?")
                .setMessage("Deletes audio you haven't listened to yet and gets it again.")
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
                .setPositiveButton("Bible voice", (d, w) -> pickVoice(false))
                .setNeutralButton("Extra-books voice", (d, w) -> pickVoice(true))
                .setNegativeButton("Close", null).show();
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
        vs.sort((a, c) -> {
            boolean ea = a.getLocale().getLanguage().equals("en"), ec = c.getLocale().getLanguage().equals("en");
            if (ea != ec) return ea ? -1 : 1;
            return a.getName().compareTo(c.getName());
        });
        String[] names = new String[vs.size() + 1];
        names[0] = "Automatic";
        String current = extra ? prefs.extraVoice() : prefs.bibleVoice();
        int sel = 0;
        for (int i = 0; i < vs.size(); i++) {
            Voice v = vs.get(i);
            names[i + 1] = v.getName() + "  (" + v.getLocale().getDisplayName() + ")";
            if (v.getName().equals(current)) sel = i + 1;
        }
        new AlertDialog.Builder(this).setTitle(extra ? "Extra-books backup voice" : "Bible backup voice")
                .setSingleChoiceItems(names, sel, (d, w) -> {
                    String name = w == 0 ? "" : vs.get(w - 1).getName();
                    if (extra) prefs.setExtraVoice(name); else prefs.setBibleVoice(name);
                    PlaybackService ps = PlaybackService.get();
                    if (ps != null) ps.voicesChanged();
                    if (w > 0) {
                        pickerTts.setVoice(vs.get(w - 1));
                        pickerTts.speak("In the beginning, God created the heavens and the earth.",
                                TextToSpeech.QUEUE_FLUSH, null, "preview");
                    }
                })
                .setPositiveButton("Done", null).show();
    }

    // ---- appearance ----

    private void pickTheme() {
        String[] names = {"Follow the phone", "Light", "Dark"};
        new AlertDialog.Builder(this).setTitle("Theme")
                .setSingleChoiceItems(names, prefs.theme(), (d, w) -> {
                    prefs.setTheme(w);
                    d.dismiss();
                    recreate();
                }).show();
    }

    // ---- content ----

    private void checkUpdates() {
        toast("Checking for updates…");
        Updater.check(this, (books, apkUrl, error) -> {
            if (isFinishing()) return;
            if (!books.isEmpty()) {
                toast("Added or updated: " + String.join(", ", books));
                GeneratorService.kick(this, -1);
            }
            if (apkUrl != null) MainActivity.showUpdate(this, apkUrl);
            else if (books.isEmpty()) {
                toast(error != null ? "Couldn't check right now (" + error + "). Try again with internet."
                        : "Everything is up to date (version " + BuildConfig.VERSION_NAME + ")");
            }
        });
    }

    private void pickAudioFolder() {
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Pre-made audio folder")
                .setMessage("Optional. Choose a folder of MP3s made with tools/make_audio.py on a computer "
                        + "(named like Genesis_001.mp3). Chapters with a file there play that file.")
                .setPositiveButton("Choose folder", (d, w) ->
                        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_TREE))
                .setNegativeButton("Cancel", null);
        if (!prefs.audioTree().isEmpty()) b.setNeutralButton("Stop using it", (d, w) -> {
            prefs.setAudioTree("");
            PlaybackService.invalidateAudioIndex();
            refresh();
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
                            .setMessage("Pick a plain text (.txt) file with \"Chapter 1\" headings and numbered verses, "
                                    + "or lines like \"1:1 text\". It is kept on this phone.")
                            .setPositiveButton("Pick file", (d2, w2) -> {
                                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                                i.addCategory(Intent.CATEGORY_OPENABLE);
                                i.setType("text/*");
                                startActivityForResult(i, REQ_IMPORT);
                            })
                            .setNegativeButton("Cancel", null).show();
                }).show();
    }

    // ---- progress ----

    private void confirmReset() {
        new AlertDialog.Builder(this).setTitle("Reset settings?")
                .setMessage("Puts every setting back to the defaults. Your progress is kept.")
                .setPositiveButton("Reset", (d, w) -> {
                    prefs.resetSettings();
                    Reminder.schedule(this);
                    data.rebuildPlan(prefs);
                    PlaybackService ps = PlaybackService.get();
                    if (ps != null) ps.planChanged();
                    recreate();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this).setTitle("Clear all progress?")
                .setMessage("This removes every check mark.")
                .setPositiveButton("Clear", (d, w) -> { prefs.clearProgress(data.units.size()); refresh(); })
                .setNegativeButton("Cancel", null).show();
    }

    private void showAbout() {
        StringBuilder missing = new StringBuilder();
        for (String n : data.bookOrder) if (data.books.get(n).placeholder) {
            if (missing.length() > 0) missing.append(", ");
            missing.append(n);
        }
        String msg = "Text: World English Bible, British Edition (WEBBE), a modern-English public-domain translation, "
                + "including the deuterocanonical books and Psalm 151.\n\n"
                + "Voices: Piper neural voices, made on GitHub and downloaded, or made on this phone by sherpa-onnx "
                + "when offline. The Bible is read in one voice, and books outside the 66 in another.\n\n"
                + "Audio is kept for the current day and the 4 after it. Finished days are deleted 2 days after "
                + "they're marked done.\n\n"
                + (missing.length() > 0 ? "Not loaded yet: " + missing + "." : "All books are loaded.");
        new AlertDialog.Builder(this).setTitle("About").setMessage(msg).setPositiveButton("OK", null).show();
    }

    private void showCredits() {
        String msg = "This app is free and non-commercial. Each text is used under its own terms, listed here.\n\n"
                + "BIBLE (66 books, deuterocanon, Psalm 151)\n"
                + "World English Bible, British Edition (WEBBE). Public domain. ebible.org\n\n"
                + "1 ENOCH\n"
                + "R. H. Charles, The Book of Enoch (1917). Public domain. Text from Project Gutenberg (#77935).\n\n"
                + "JUBILEES\n"
                + "R. H. Charles, The Book of Jubilees (1913/1917). Public domain. Text from sacred-texts.com. "
                + "Margin dates and footnotes removed.\n\n"
                + "4 BARUCH (Paraleipomena Jeremiou, longer version)\n"
                + "Translated by Robert A. Kraft and Ann-Elizabeth Purintun (1972). "
                + "Computer Assisted Theological Studies (CCAT), University of Pennsylvania. "
                + "Freely available for non-commercial use with credit. ccat.sas.upenn.edu/rak/publics/pseudepig/ParJer-Eng.html\n\n"
                + "1 MEQABYAN\n"
                + "Based on the English translation by Feqade Selassie, as published at pseudepigrapha.com "
                + "(which presents its Ethiopian Bible texts as public domain). "
                + "Chapters 1 and 8-36 put into plain modern English for this app; chapters 2-7 from the Wikisource "
                + "translation (CC BY-SA 4.0, en.wikisource.org/wiki/Translation:1_Meqabyan).\n\n"
                + "2 AND 3 MEQABYAN\n"
                + "Wikisource community translations, CC BY-SA 4.0. "
                + "en.wikisource.org/wiki/Translation:2_Meqabyan and Translation:3_Meqabyan\n\n"
                + "VOICES AND SPEECH\n"
                + "Piper neural voices (Ryan, Kusal and others) from the Rhasspy project; each voice has its own "
                + "licence listed on its voice card at huggingface.co/rhasspy/piper-voices. "
                + "Speech engine: sherpa-onnx (Apache 2.0).\n\n"
                + "If you hold rights to any text here and want it credited differently or removed, "
                + "please open an issue at github.com/" + BuildConfig.REPO + ".";
        new AlertDialog.Builder(this).setTitle("Sources and credits").setMessage(msg)
                .setPositiveButton("OK", null).show();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent intent) {
        super.onActivityResult(req, res, intent);
        if (res != RESULT_OK || intent == null || intent.getData() == null) return;
        Uri uri = intent.getData();
        if (req == REQ_TREE) {
            try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (Exception ignored) { }
            prefs.setAudioTree(uri.toString());
            PlaybackService.invalidateAudioIndex();
            toast("Audio folder set");
            refresh();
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
            } catch (Exception e) {
                toast("Import failed: " + e.getMessage());
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (pickerTts != null) pickerTts.shutdown();
        super.onDestroy();
    }
}
