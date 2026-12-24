package org.chronobible.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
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

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Home: progress, today's reading with a Listen button, and the whole plan as a checklist. */
public class MainActivity extends Activity implements PlaybackService.Listener {
    private Prefs prefs;
    private Data data;
    private List<Data.Session> sessions = new ArrayList<>();
    private List<LocalDate> dates = new ArrayList<>();
    private ListView list;
    private PlanAdapter adapter;
    private TextView tCanon, tCount, tStatus, tLabel, tEvents, tReads, tNow, tAudio;
    private Button bListen, bDone;
    private boolean darkAtCreate;
    private boolean checkedUpdates;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.applyTheme(this);
        darkAtCreate = Ui.dark;
        TextView loading = Ui.text(this, 18, true, Ui.PRIMARY);
        loading.setText("Loading the Bible…");
        loading.setGravity(Gravity.CENTER);
        setContentView(loading);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        new Thread(() -> {
            Data.get(this);
            Prefetch.installSeed(this); // day 1 audio that ships inside the app
            runOnUiThread(this::build);
        }).start();
    }

    private void build() {
        prefs = new Prefs(this);
        data = Data.get(this);
        Reminder.schedule(this);
        DownloadJob.schedule(this);

        LinearLayout root = Ui.col(this);
        Button settings = Ui.barButton(this, "⚙ Settings");
        settings.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        root.addView(Ui.topBar(this, "Chronological Bible", false, settings));

        LinearLayout header = Ui.col(this);
        LinearLayout band = Ui.col(this);
        band.setBackgroundColor(Ui.BAND);
        int p = Ui.dp(this, 18);
        band.setPadding(p, 0, p, p);
        tCanon = Ui.text(this, 15, false, Ui.BAND_SUB);
        band.addView(tCanon);
        tCount = Ui.text(this, 36, true, Ui.GOLD);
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
        bListen = Ui.button(this, "▶  Listen", true);
        bDone = Ui.button(this, "Mark done", false);
        btns.addView(bListen, Ui.weight(this, 0));
        btns.addView(Ui.gap(this, 10));
        btns.addView(bDone, Ui.weight(this, 0));
        card.addView(btns);
        header.addView(card, clp);

        tNow = Ui.text(this, 15, false, Ui.PRIMARY);
        if (Ui.dark) tNow.setTextColor(Ui.GOLD);
        tNow.setPadding(p, Ui.dp(this, 8), p, Ui.dp(this, 4));
        tNow.setOnClickListener(v -> {
            PlaybackService ps = PlaybackService.get();
            openPlayer(ps != null && ps.session() >= 0 ? ps.session() : firstOpenOrLast());
        });
        header.addView(tNow);

        tAudio = Ui.text(this, 14, false, Ui.MUTE);
        tAudio.setPadding(p, Ui.dp(this, 4), p, Ui.dp(this, 8));
        header.addView(tAudio);

        LinearLayout tools = Ui.row(this);
        tools.setPadding(p, 0, p, Ui.dp(this, 8));
        Button bToday = Ui.button(this, "Jump to today", false);
        tools.addView(bToday, Ui.weight(this, 0));
        header.addView(tools);

        list = new ListView(this);
        list.setDivider(null);
        list.setBackgroundColor(Ui.BG);
        list.addHeaderView(header, null, false);
        adapter = new PlanAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, pos, id) -> {
            int i = pos - list.getHeaderViewsCount();
            if (i >= 0) openPlayer(i);
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);

        bListen.setOnClickListener(v -> {
            int i = firstOpenOrLast();
            Intent s = new Intent(this, PlaybackService.class).setAction(PlaybackService.ACT_PLAY)
                    .putExtra(PlaybackService.EX_SESSION, i);
            startForegroundService(s);
            openPlayer(i);
        });
        bDone.setOnClickListener(v -> {
            int fo = prefs.firstOpen(sessions);
            if (fo >= 0) prefs.setDone(sessions.get(fo), true);
            else if (!sessions.isEmpty()) prefs.setDone(sessions.get(sessions.size() - 1), false);
            refresh();
            GeneratorService.kick(this, -1);
        });
        bToday.setOnClickListener(v -> list.setSelection(list.getHeaderViewsCount() + todayIndex()));
        refresh();
        GeneratorService.kick(this, -1);
        if (!checkedUpdates) { checkedUpdates = true; checkUpdates(); }
    }

    private int firstOpenOrLast() {
        int i = prefs.firstOpen(sessions);
        return i < 0 ? sessions.size() - 1 : i;
    }

    private int todayIndex() {
        LocalDate t = LocalDate.now();
        int fo = prefs.firstOpen(sessions);
        int i = 0;
        while (i < dates.size() && dates.get(i).isBefore(t)) i++;
        if (fo >= 0 && fo < i) i = fo;
        return Math.max(0, Math.min(i, sessions.size() - 1));
    }

    private void openPlayer(int i) {
        startActivity(new Intent(this, PlayerActivity.class).putExtra(PlaybackService.EX_SESSION, i));
    }

    private void refresh() {
        if (data == null) return;
        sessions = data.sessions;
        dates = prefs.dates(sessions.size());
        tCanon.setText(prefs.includeExtras() ? "Ethiopian canon · in order of events" : "66 books · in order of events");
        int n = sessions.size();
        int done = prefs.doneCount(sessions);
        tCount.setText(done + " of " + n + " days done");
        LocalDate t = LocalDate.now();
        int due = 0;
        for (LocalDate d : dates) if (!d.isAfter(t)) due++;
        int late = 0;
        for (int i = 0; i < Math.min(due, n); i++) if (!prefs.isDone(sessions.get(i))) late++;
        LocalDate end = dates.isEmpty() ? null : dates.get(dates.size() - 1);
        String finish = end == null ? "" : " · finishes " + Ui.date(end);
        if (n == 0) tStatus.setText("No readings in the plan");
        else if (t.isBefore(dates.get(0))) tStatus.setText("Starts " + Ui.date(dates.get(0)) + finish);
        else if (done == n) tStatus.setText("Finished. Well done.");
        else if (late == 0) tStatus.setText((done > due ? "Ahead by " + (done - due) : "On track") + finish);
        else tStatus.setText("Behind by " + late + (late == 1 ? " day" : " days") + ". Use an off day to catch up.");

        int fo = prefs.firstOpen(sessions);
        if (fo < 0) {
            tLabel.setText("Complete");
            tEvents.setText("You finished the whole plan");
            tReads.setText("");
            bListen.setVisibility(View.GONE);
            bDone.setText("Undo last");
        } else {
            Data.Session s = sessions.get(fo);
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
        Data.Unit u = ps == null ? null : ps.currentUnit();
        if (u != null) {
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
        int fo = prefs.firstOpen(sessions);
        if (!GeneratorService.lastError().isEmpty()) { tAudio.setText(GeneratorService.lastError()); return; }
        if (GeneratorService.isRunning() && !GeneratorService.status().isEmpty()) {
            tAudio.setText(GeneratorService.status());
            return;
        }
        if (fo < 0) { tAudio.setText(""); return; }
        int ready = 0;
        for (int s = fo; s < Math.min(sessions.size(), fo + AudioStore.DAYS_AHEAD); s++) {
            if (AudioStore.dayReady(this, sessions.get(s))) ready++; else break;
        }
        long mb = AudioStore.usedBytes(this) / (1024 * 1024);
        if (ready == 0) tAudio.setText("Audio for day " + (fo + 1) + " is being prepared");
        else tAudio.setText("Audio ready: day " + (fo + 1) + (ready > 1 ? "–" + (fo + ready) : "") + "  ·  " + mb + " MB stored");
    }

    /** Looks online, quietly, for new book texts and a newer app. */
    private void checkUpdates() {
        Updater.check(this, (books, apkUrl, error) -> {
            if (isFinishing()) return;
            if (!books.isEmpty()) {
                toast("Added or updated: " + String.join(", ", books));
                GeneratorService.kick(this, -1);
                refresh();
            }
            if (apkUrl != null) showUpdate(this, apkUrl);
        });
    }

    static void showUpdate(Activity a, String apkUrl) {
        new AlertDialog.Builder(a).setTitle("New version available")
                .setMessage("Download it, then open the file to install. It updates this app and keeps your progress.")
                .setPositiveButton("Download", (d, w) -> {
                    try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl))); }
                    catch (Exception e) { Toast.makeText(a, "Couldn't open the download link", Toast.LENGTH_LONG).show(); }
                })
                .setNegativeButton("Later", null).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.applyTheme(this);
        if (Ui.dark != darkAtCreate) { recreate(); return; }
        PlaybackService.setListener(this);
        if (data != null) {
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

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---- plan list ----

    private class PlanAdapter extends BaseAdapter {
        @Override public int getCount() { return sessions.size(); }
        @Override public Object getItem(int i) { return sessions.get(i); }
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
            Data.Session s = sessions.get(i);
            boolean done = prefs.isDone(s);
            LocalDate d = dates.get(i);
            boolean late = !done && d.isBefore(LocalDate.now());
            h.month.setText("Day " + (i + 1) + " · " + Ui.date(d) + (late ? " · missed" : ""));
            h.month.setTextColor(late ? (Ui.dark ? Ui.GOLD : Ui.PRIMARY) : Ui.MUTE);
            h.events.setText(s.eventsText());
            h.events.setTextColor(done ? Ui.MUTE : Ui.INK);
            h.reads.setText(s.readingsText());
            h.min.setText(s.minutes + " min");
            h.check.setOnCheckedChangeListener(null);
            h.check.setChecked(done);
            final Data.Session fs = s;
            h.check.setOnCheckedChangeListener((btn, on) -> { prefs.setDone(fs, on); refresh(); });
            convert.setBackgroundColor(i == prefs.firstOpen(sessions) ? Ui.CARD : Ui.BG);
            return convert;
        }
    }

    private static class Holder {
        CheckBox check;
        TextView month, events, reads, min;
    }
}
