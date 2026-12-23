package org.chronobible.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** One day's reading: the text with the current verse highlighted, and the playback controls. */
public class PlayerActivity extends Activity implements PlaybackService.Listener {
    private Data data;
    private Prefs prefs;
    private int session;
    private int viewUnit;
    private TextView tDay, tEvents, tNow, tBody, tSleep;
    private ScrollView scroll;
    private Button bPlay, bDone, bSpeed;
    private final List<Integer> verseStarts = new ArrayList<>();
    private String renderedKey = "";
    private int lastScrolledVerse = -1;
    private BackgroundColorSpan hl;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.applyTheme(this);
        data = Data.get(this);
        prefs = new Prefs(this);
        session = clampSession(getIntent().getIntExtra(PlaybackService.EX_SESSION, 0));
        viewUnit = 0;
        int posS = data.sessionOf(prefs.posUnit());
        if (posS == session) viewUnit = indexInSession(data.sessions.get(session), prefs.posUnit());

        LinearLayout root = Ui.col(this);
        bSpeed = Ui.barButton(this, speedLabel());
        bSpeed.setOnClickListener(v -> pickSpeed());
        root.addView(Ui.topBar(this, "Listening", true, bSpeed));

        int p = Ui.dp(this, 18);
        LinearLayout band = Ui.col(this);
        band.setBackgroundColor(Ui.BAND);
        band.setPadding(p, Ui.dp(this, 2), p, Ui.dp(this, 14));
        tDay = Ui.text(this, 14, false, Ui.BAND_SUB);
        tEvents = Ui.text(this, 24, true, Color.WHITE);
        band.addView(tDay);
        band.addView(tEvents);
        root.addView(band);

        tNow = Ui.text(this, 19, true, Ui.dark ? Ui.GOLD : Ui.PRIMARY);
        tNow.setPadding(p, Ui.dp(this, 12), p, Ui.dp(this, 2));
        root.addView(tNow);
        tSleep = Ui.text(this, 14, false, Ui.MUTE);
        tSleep.setPadding(p, 0, p, Ui.dp(this, 4));
        root.addView(tSleep);

        scroll = new ScrollView(this);
        tBody = Ui.text(this, 18, false, Ui.INK);
        tBody.setTypeface(android.graphics.Typeface.SERIF);
        tBody.setLineSpacing(0, 1.25f);
        tBody.setPadding(p, Ui.dp(this, 6), p, Ui.dp(this, 120));
        scroll.addView(tBody);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout controls = Ui.col(this);
        controls.setBackgroundColor(Ui.CARD);
        controls.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 14));
        LinearLayout r1 = Ui.row(this);
        Button bPrev = Ui.button(this, "⏮", false);
        bPlay = Ui.button(this, "▶  Play", true);
        Button bNext = Ui.button(this, "⏭", false);
        r1.addView(bPrev, Ui.weight(this, 3));
        r1.addView(bPlay, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f));
        r1.addView(bNext, Ui.weight(this, 3));
        controls.addView(r1);
        LinearLayout r2 = Ui.row(this);
        r2.setPadding(0, Ui.dp(this, 8), 0, 0);
        Button bChapters = Ui.button(this, "Chapters", false);
        Button bTimer = Ui.button(this, "Sleep timer", false);
        bDone = Ui.button(this, "Mark done", false);
        r2.addView(bChapters, Ui.weight(this, 3));
        r2.addView(bTimer, Ui.weight(this, 3));
        r2.addView(bDone, Ui.weight(this, 3));
        controls.addView(r2);
        root.addView(controls);
        setContentView(root);

        bPlay.setOnClickListener(v -> {
            PlaybackService ps = mine();
            if (ps != null) ps.toggle();
            else start(viewUnit, data.sessionOf(prefs.posUnit()) == session);
        });
        bPrev.setOnClickListener(v -> step(-1));
        bNext.setOnClickListener(v -> step(1));
        bChapters.setOnClickListener(v -> pickChapter());
        bTimer.setOnClickListener(v -> pickSleep());
        bDone.setOnClickListener(v -> {
            Data.Session s = data.sessions.get(session);
            prefs.setDone(s, !prefs.isDone(s));
            update();
        });
        update();
    }

    private int clampSession(int s) { return Math.max(0, Math.min(s, data.sessions.size() - 1)); }

    private static int indexInSession(Data.Session s, int unitIndex) {
        for (int i = 0; i < s.units.size(); i++) if (s.units.get(i).index == unitIndex) return i;
        return 0;
    }

    /** The service, if it is on this day. */
    private PlaybackService mine() {
        PlaybackService ps = PlaybackService.get();
        return ps != null && ps.session() == session ? ps : null;
    }

    private void start(int unit, boolean resume) {
        Intent i = new Intent(this, PlaybackService.class).setAction(PlaybackService.ACT_PLAY)
                .putExtra(PlaybackService.EX_SESSION, session);
        if (!resume) i.putExtra(PlaybackService.EX_UNIT, unit);
        startForegroundService(i);
    }

    private void step(int dir) {
        PlaybackService ps = mine();
        if (ps != null) { ps.skip(dir); return; }
        int size = data.sessions.get(session).units.size();
        viewUnit = Math.max(0, Math.min(size - 1, viewUnit + dir));
        update();
    }

    private void pickChapter() {
        List<Data.Unit> us = data.sessions.get(session).units;
        String[] names = new String[us.size()];
        for (int i = 0; i < us.size(); i++) {
            Data.Unit u = us.get(i);
            names[i] = PlaybackService.announcement(u, data.books.get(u.book)).replace(".", "")
                    + (prefs.unitDone(u.index) ? "  ✓" : "");
        }
        new AlertDialog.Builder(this).setTitle("Chapters in this day").setItems(names, (d, w) -> {
            PlaybackService ps = mine();
            if (ps != null) ps.jump(session, w);
            else { viewUnit = w; update(); }
        }).show();
    }

    private String speedLabel() { return SettingsActivity.rateText(prefs.rate()); }

    private void pickSpeed() {
        float[] rates = SettingsActivity.RATES;
        String[] names = new String[rates.length];
        int sel = 0;
        for (int i = 0; i < rates.length; i++) {
            names[i] = SettingsActivity.rateText(rates[i]);
            if (Math.abs(rates[i] - prefs.rate()) < 0.01) sel = i;
        }
        new AlertDialog.Builder(this).setTitle("Playback speed")
                .setSingleChoiceItems(names, sel, (d, w) -> {
                    prefs.setRate(rates[w]);
                    PlaybackService ps = PlaybackService.get();
                    if (ps != null) ps.speedChanged();
                    bSpeed.setText(speedLabel());
                    d.dismiss();
                }).show();
    }

    private void pickSleep() {
        String[] names = {"Off", "End of this chapter", "15 minutes", "30 minutes", "45 minutes", "60 minutes"};
        int[] mins = {0, -1, 15, 30, 45, 60};
        new AlertDialog.Builder(this).setTitle("Sleep timer").setItems(names, (d, w) -> {
            PlaybackService ps = PlaybackService.get();
            if (ps == null) { Toast.makeText(this, "Start playing first, then set the timer", Toast.LENGTH_LONG).show(); return; }
            ps.setSleep(mins[w]);
            update();
        }).show();
    }

    private void update() {
        if (data.sessions.isEmpty()) return;
        session = clampSession(session);
        Data.Session s = data.sessions.get(session);
        List<LocalDate> dates = prefs.dates(data.sessions.size());
        tDay.setText("Day " + (session + 1) + " · " + Ui.date(dates.get(session)) + " · " + s.era + " · about " + s.minutes + " min");
        tEvents.setText(s.eventsText());

        PlaybackService ps = mine();
        int unit = ps != null ? ps.unit() : viewUnit;
        int verse = ps != null && !ps.inIntro() ? ps.verse() : -1;
        if (ps != null) viewUnit = unit;
        unit = Math.max(0, Math.min(unit, s.units.size() - 1));
        Data.Unit u = s.units.get(unit);
        Data.Book book = data.books.get(u.book);

        String now = PlaybackService.announcement(u, book).replace(".", "");
        now += "   (" + (unit + 1) + " of " + s.units.size() + ")";
        if (book != null && book.extra) now += "  · extra-biblical";
        if (ps != null && ps.inIntro()) now = "Introduction: day " + (session + 1);
        if (ps != null && ps.isWaiting()) now += "\nPreparing this chapter's audio… " + GeneratorService.status();
        if (ps != null && ps.finishedDay()) now = "Day " + (session + 1) + " finished. Press Play for the next day.";
        tNow.setText(now);

        String sl = PlaybackService.get() == null ? "" : PlaybackService.get().sleepLabel();
        String mode = prefs.handsFree() ? "Hands-free: plays the whole day" : "Stops after each chapter";
        tSleep.setText(sl.isEmpty() ? mode : sl + "  ·  " + mode);

        String key = session + "/" + unit;
        if (!key.equals(renderedKey)) {
            renderBody(book, u);
            renderedKey = key;
            lastScrolledVerse = -1;
            scroll.scrollTo(0, 0);
        }
        highlight(verse);

        boolean playing = ps != null && ps.isPlaying();
        bPlay.setText(playing ? "⏸  Pause" : "▶  Play");
        bDone.setText(prefs.isDone(s) ? "✓ Done" : "Mark done");
    }

    private void renderBody(Data.Book book, Data.Unit u) {
        verseStarts.clear();
        hl = null;
        SpannableStringBuilder sb = new SpannableStringBuilder();
        List<String> vs = book == null ? new ArrayList<>() : book.chapter(u.chapter);
        if (book == null || book.placeholder || vs.isEmpty()) {
            sb.append("The text of ").append(u.book).append(" isn't loaded yet. It will be added in an update, "
                    + "or you can add it yourself in Settings → Import text for a book.");
        } else {
            for (int i = 0; i < vs.size(); i++) {
                verseStarts.add(sb.length());
                int ns = sb.length();
                sb.append(String.valueOf(i + 1)).append(' ');
                sb.setSpan(new ForegroundColorSpan(Ui.MUTE), ns, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new RelativeSizeSpan(0.7f), ns, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.append(vs.get(i)).append("  ");
            }
            verseStarts.add(sb.length());
        }
        tBody.setText(sb, TextView.BufferType.SPANNABLE);
    }

    private void highlight(int verse) {
        CharSequence cs = tBody.getText();
        if (!(cs instanceof Spannable)) return;
        Spannable sp = (Spannable) cs;
        if (hl != null) sp.removeSpan(hl);
        hl = null;
        if (verse < 0 || verse + 1 >= verseStarts.size()) return;
        hl = new BackgroundColorSpan(Ui.HILITE);
        sp.setSpan(hl, verseStarts.get(verse), verseStarts.get(verse + 1), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (verse != lastScrolledVerse) {
            lastScrolledVerse = verse;
            final int off = verseStarts.get(verse);
            tBody.post(() -> {
                Layout l = tBody.getLayout();
                if (l == null) return;
                int y = l.getLineTop(l.getLineForOffset(off)) + tBody.getPaddingTop();
                scroll.smoothScrollTo(0, Math.max(0, y - scroll.getHeight() / 3));
            });
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        PlaybackService.setListener(this);
        renderedKey = "";
        bSpeed.setText(speedLabel());
        update();
    }

    @Override
    protected void onPause() {
        super.onPause();
        PlaybackService.setListener(null);
    }

    @Override
    public void onPlaybackChanged() {
        runOnUiThread(() -> {
            PlaybackService ps = PlaybackService.get();
            if (ps != null && ps.session() >= 0 && ps.session() != session && ps.isPlaying()) {
                session = ps.session(); // playback moved on to the next day
                renderedKey = "";
            }
            update();
        });
    }
}
