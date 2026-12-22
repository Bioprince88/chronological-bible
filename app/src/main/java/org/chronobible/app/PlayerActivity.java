package org.chronobible.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** One day's reading: the text with the current verse highlighted, and playback controls. */
public class PlayerActivity extends Activity implements PlaybackService.Listener {
    private Data data;
    private Prefs prefs;
    private int session;
    private int viewUnit;
    private TextView tDay, tEvents, tNow, tBody;
    private ScrollView scroll;
    private Button bPlay, bDone, bExtra;
    private final List<Integer> verseStarts = new ArrayList<>();
    private String renderedKey = "";
    private int lastScrolledVerse = -1;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        data = Data.get(this);
        prefs = new Prefs(this);
        session = getIntent().getIntExtra(PlaybackService.EX_SESSION, 0);
        session = Math.max(0, Math.min(session, data.sessions.size() - 1));
        viewUnit = prefs.posSession() == session ? prefs.posUnit() : 0;

        LinearLayout root = Ui.col(this);
        int p = Ui.dp(this, 18);
        LinearLayout band = Ui.col(this);
        band.setBackgroundColor(Ui.RED);
        band.setPadding(p, Ui.dp(this, 24), p, Ui.dp(this, 14));
        tDay = Ui.text(this, 14, false, Color.rgb(0xf0, 0xd9, 0xb0));
        tEvents = Ui.text(this, 24, true, Color.WHITE);
        band.addView(tDay);
        band.addView(tEvents);
        root.addView(band);

        tNow = Ui.text(this, 20, true, Ui.RED);
        tNow.setPadding(p, Ui.dp(this, 12), p, Ui.dp(this, 4));
        root.addView(tNow);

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
        Button bPrev = Ui.button(this, "⏮  Chapter", false);
        bPlay = Ui.button(this, "▶  Play", true);
        Button bNext = Ui.button(this, "Chapter  ⏭", false);
        r1.addView(bPrev, Ui.weight(this, 3));
        r1.addView(bPlay, Ui.weight(this, 3));
        r1.addView(bNext, Ui.weight(this, 3));
        controls.addView(r1);
        LinearLayout r2 = Ui.row(this);
        r2.setPadding(0, Ui.dp(this, 8), 0, 0);
        bExtra = Ui.button(this, "Chapters…", false);
        bDone = Ui.button(this, "Mark done", false);
        r2.addView(bExtra, Ui.weight(this, 3));
        r2.addView(bDone, Ui.weight(this, 3));
        controls.addView(r2);
        root.addView(controls);
        setContentView(root);

        bPlay.setOnClickListener(v -> {
            PlaybackService ps = mine();
            if (ps != null) ps.toggle();
            else start(viewUnit, prefs.posSession() == session && prefs.posUnit() == viewUnit);
        });
        bPrev.setOnClickListener(v -> step(-1));
        bNext.setOnClickListener(v -> step(1));
        bExtra.setOnClickListener(v -> pickChapter());
        bDone.setOnClickListener(v -> { prefs.setDone(session, !prefs.isDone(session)); update(); });
        update();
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
            names[i] = PlaybackService.announcement(u, data.books.get(u.book)).replace(".", "");
        }
        new AlertDialog.Builder(this).setTitle("Chapters in this day").setItems(names, (d, w) -> {
            PlaybackService ps = mine();
            if (ps != null) ps.jump(session, w);
            else { viewUnit = w; update(); }
        }).show();
    }

    private void update() {
        Data.Session s = data.sessions.get(session);
        List<LocalDate> dates = prefs.dates(data.sessions.size());
        tDay.setText("Day " + (session + 1) + " · " + Ui.date(dates.get(session)) + " · " + s.era + " · about " + s.minutes + " min");
        tEvents.setText(s.eventsText());

        PlaybackService ps = mine();
        int unit = ps != null ? ps.unit() : viewUnit;
        int verse = ps != null ? ps.verse() : -1;
        if (ps != null) viewUnit = unit;
        unit = Math.max(0, Math.min(unit, s.units.size() - 1));
        Data.Unit u = s.units.get(unit);
        Data.Book book = data.books.get(u.book);

        String now = PlaybackService.announcement(u, book).replace(".", "");
        now += "   (" + (unit + 1) + " of " + s.units.size() + ")";
        if (book != null && book.extra) now += "  · Ethiopian / extra-biblical";
        if (ps != null && ps.isWaiting()) now += "\nPreparing this chapter's audio… " + GeneratorService.status();
        tNow.setText(now);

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
        bDone.setText(prefs.isDone(session) ? "✓ Done" : "Mark done");
    }

    private void renderBody(Data.Book book, Data.Unit u) {
        verseStarts.clear();
        SpannableStringBuilder sb = new SpannableStringBuilder();
        List<String> vs = book == null ? new ArrayList<>() : book.chapter(u.chapter);
        if (book == null || book.placeholder || vs.isEmpty()) {
            sb.append("The text of ").append(u.book).append(" isn't loaded yet.\n\nOpen Settings on the main screen and choose \"Import text for a book\" to add it from a text file. It will then be read aloud like the rest.");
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

    private BackgroundColorSpan hl;

    private void highlight(int verse) {
        CharSequence cs = tBody.getText();
        if (!(cs instanceof android.text.Spannable)) return;
        android.text.Spannable sp = (android.text.Spannable) cs;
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
        PlaybackService ps = PlaybackService.get();
        // If something else is playing and we were opened from the notification, follow it.
        if (ps != null && ps.session() >= 0 && getIntent().getIntExtra(PlaybackService.EX_SESSION, -1) == ps.session()) {
            session = ps.session();
        }
        renderedKey = "";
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
