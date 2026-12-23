package org.chronobible.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * All Bible text and the chronological chapter list, loaded once into memory.
 * The day-by-day plan is built on the phone from the settings (reading days, minutes a day,
 * extra books on or off), so it can be changed at any time without losing progress.
 */
public final class Data {

    /** One chapter in chronological order. index is its fixed position in that order. */
    public static final class Unit {
        public final int index;
        public final String book;
        public final int chapter;
        public final String era;
        public final String event;
        public final double minutes;
        public final boolean extra;
        Unit(int index, String book, int chapter, String era, String event, double minutes, boolean extra) {
            this.index = index; this.book = book; this.chapter = chapter; this.era = era;
            this.event = event; this.minutes = minutes; this.extra = extra;
        }
    }

    /** One reading day of the current plan. */
    public static final class Session {
        public final int index;
        public final List<String> events = new ArrayList<>();
        public String era;
        public int minutes;
        public final List<Unit> units = new ArrayList<>();
        Session(int index) { this.index = index; }

        public String eventsText() { return String.join(" · ", events); }

        /** Readings as short ranges, e.g. "Genesis 1–5, Jubilees 1–4". */
        public String readingsText() {
            StringBuilder sb = new StringBuilder();
            int i = 0;
            while (i < units.size()) {
                Unit a = units.get(i);
                int j = i;
                while (j + 1 < units.size() && units.get(j + 1).book.equals(a.book)
                        && units.get(j + 1).chapter == units.get(j).chapter + 1) j++;
                if (sb.length() > 0) sb.append(", ");
                Book b = INSTANCE.books.get(a.book);
                boolean single = b != null && b.chapters.size() == 1;
                sb.append(a.book);
                if (!single) {
                    sb.append(' ').append(a.chapter);
                    if (j > i) sb.append('–').append(units.get(j).chapter);
                }
                i = j + 1;
            }
            return sb.toString();
        }
    }

    public static final class Book {
        public final String name;
        public final boolean extra;
        public boolean placeholder;
        public List<List<String>> chapters = new ArrayList<>();
        Book(String name, boolean extra) { this.name = name; this.extra = extra; }

        public List<String> chapter(int c) {
            if (c < 1 || c > chapters.size()) return new ArrayList<>();
            return chapters.get(c - 1);
        }
    }

    private static Data INSTANCE;

    public final List<Unit> units = new ArrayList<>();
    public final Map<String, Book> books = new HashMap<>();
    public final List<String> bookOrder = new ArrayList<>();
    /** The current plan. Replaced (not edited) by rebuildPlan, so readers can hold on to a list safely. */
    public volatile List<Session> sessions = new ArrayList<>();
    /** Where each chapter sits in the current plan: session index by unit index (-1 = not in plan). */
    public volatile int[] sessionOfUnit = new int[0];

    public static synchronized boolean isLoaded() { return INSTANCE != null; }

    public static synchronized Data get(Context ctx) {
        if (INSTANCE == null) {
            try {
                Data d = new Data();
                INSTANCE = d;
                d.load(ctx.getApplicationContext());
                d.rebuildPlan(new Prefs(ctx));
            } catch (Exception e) {
                INSTANCE = null;
                throw new RuntimeException("Could not load Bible data", e);
            }
        }
        return INSTANCE;
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString(StandardCharsets.UTF_8.name());
    }

    private void load(Context ctx) throws Exception {
        JSONObject bible = new JSONObject(readAll(ctx.getAssets().open("bible.json")));
        JSONArray order = bible.getJSONArray("order");
        JSONObject bs = bible.getJSONObject("books");
        for (int i = 0; i < order.length(); i++) {
            String name = order.getString(i);
            JSONObject o = bs.getJSONObject(name);
            Book b = new Book(name, "extra".equals(o.getString("c")));
            b.placeholder = o.optInt("p", 0) == 1;
            JSONArray chs = o.getJSONArray("ch");
            for (int c = 0; c < chs.length(); c++) {
                JSONArray vs = chs.getJSONArray(c);
                List<String> list = new ArrayList<>(vs.length());
                for (int v = 0; v < vs.length(); v++) list.add(vs.getString(v));
                b.chapters.add(list);
            }
            books.put(name, b);
            bookOrder.add(name);
            applyImport(ctx, b);
        }
        JSONArray us = new JSONArray(readAll(ctx.getAssets().open("units.json")));
        for (int i = 0; i < us.length(); i++) {
            JSONObject o = us.getJSONObject(i);
            units.add(new Unit(i, o.getString("b"), o.getInt("c"), o.getString("e"), o.getString("v"),
                    o.getDouble("m"), o.optInt("x", 0) == 1));
        }
    }

    // ---- building the plan ----

    /** Rebuilds the day-by-day plan from the settings. Progress is kept per chapter, so nothing is lost. */
    public synchronized void rebuildPlan(Prefs prefs) {
        List<Unit> list = new ArrayList<>();
        boolean extras = prefs.includeExtras();
        for (Unit u : units) if (extras || !u.extra) list.add(u);
        double total = 0;
        for (Unit u : list) total += u.minutes;
        double goal = Math.max(5, prefs.goalMinutes());
        int n = Math.max(1, (int) Math.round(total / goal));

        List<Session> out = new ArrayList<>(n);
        int[] map = new int[units.size()];
        java.util.Arrays.fill(map, -1);
        int i = 0;
        double remaining = total;
        for (int s = 0; s < n && i < list.size(); s++) {
            int left = n - s;
            double target = remaining / left;
            Session ses = new Session(s);
            double m = 0;
            while (i < list.size()) {
                double next = list.get(i).minutes;
                if (!ses.units.isEmpty() && left > 1 && Math.abs(m + next - target) > Math.abs(m - target)) break;
                Unit u = list.get(i);
                ses.units.add(u);
                map[u.index] = s;
                m += next;
                i++;
            }
            remaining -= m;
            finish(ses, m);
            out.add(ses);
        }
        // Anything left (rounding) goes on the last day.
        if (i < list.size() && !out.isEmpty()) {
            Session last = out.get(out.size() - 1);
            double m = last.minutes;
            while (i < list.size()) { Unit u = list.get(i++); last.units.add(u); map[u.index] = last.index; m += u.minutes; }
            last.events.clear();
            finish(last, m);
        }
        sessionOfUnit = map;
        sessions = out;
    }

    private static void finish(Session ses, double minutes) {
        ses.minutes = (int) Math.round(minutes);
        for (Unit u : ses.units) if (!ses.events.contains(u.event)) ses.events.add(u.event);
        ses.era = ses.units.isEmpty() ? "" : ses.units.get(0).era;
    }

    /** Session index of a chapter in the current plan, or -1. */
    public int sessionOf(int unitIndex) {
        int[] m = sessionOfUnit;
        return unitIndex >= 0 && unitIndex < m.length ? m[unitIndex] : -1;
    }

    // ---- imported texts (for books shipped without text) ----

    static File importFile(Context ctx, String book) {
        return new File(ctx.getFilesDir(), "import_" + book.replaceAll("[^A-Za-z0-9]", "_") + ".json");
    }

    private void applyImport(Context ctx, Book b) {
        File f = importFile(ctx, b.name);
        if (!f.exists()) return;
        try {
            JSONArray chs = new JSONArray(readAll(new FileInputStream(f)));
            List<List<String>> list = new ArrayList<>();
            for (int c = 0; c < chs.length(); c++) {
                JSONArray vs = chs.getJSONArray(c);
                List<String> l = new ArrayList<>();
                for (int v = 0; v < vs.length(); v++) l.add(vs.getString(v));
                list.add(l);
            }
            if (!list.isEmpty()) {
                b.chapters = list;
                b.placeholder = false;
            }
        } catch (Exception ignored) {
        }
    }

    /** Saves imported chapters for a book and puts them into memory. */
    public void saveImport(Context ctx, String book, List<List<String>> chapters) throws Exception {
        JSONArray arr = new JSONArray();
        for (List<String> ch : chapters) {
            JSONArray vs = new JSONArray();
            for (String v : ch) vs.put(v);
            arr.put(vs);
        }
        try (FileOutputStream out = new FileOutputStream(importFile(ctx, book))) {
            out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
        }
        Book b = books.get(book);
        if (b != null) {
            b.chapters = chapters;
            b.placeholder = false;
        }
    }

    public List<String> extraBooks() {
        List<String> out = new ArrayList<>();
        for (String n : bookOrder) if (books.get(n).extra) out.add(n);
        return out;
    }

    /** File name used for pre-made audio from a computer, e.g. "1_Enoch_001.mp3". */
    public static String audioName(String book, int chapter) {
        return book.replace(' ', '_') + "_" + String.format(Locale.US, "%03d", chapter) + ".mp3";
    }

    /** Short key for an event title, used in audio clip names. Must match tools/cloud_audio.py. */
    public static String slug(String s) {
        return s.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
    }

    /** The date each session falls on, from the start date and reading days. */
    public List<LocalDate> dates(Prefs prefs) {
        return prefs.dates(sessions.size());
    }
}
