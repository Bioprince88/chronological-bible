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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** All plan and Bible text, loaded once into memory. */
public final class Data {

    public static final class Unit {
        public final String book;
        public final int chapter;
        Unit(String book, int chapter) { this.book = book; this.chapter = chapter; }
    }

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

    public final List<Session> sessions = new ArrayList<>();
    public final Map<String, Book> books = new HashMap<>();
    public final List<String> bookOrder = new ArrayList<>();

    public static synchronized boolean isLoaded() { return INSTANCE != null; }

    public static synchronized Data get(Context ctx) {
        if (INSTANCE == null) {
            try {
                Data d = new Data();
                d.load(ctx.getApplicationContext());
                INSTANCE = d;
            } catch (Exception e) {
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
        JSONArray plan = new JSONArray(readAll(ctx.getAssets().open("plan.json")));
        for (int i = 0; i < plan.length(); i++) {
            JSONObject o = plan.getJSONObject(i);
            Session s = new Session(i);
            JSONArray ev = o.getJSONArray("v");
            for (int k = 0; k < ev.length(); k++) s.events.add(ev.getString(k));
            s.era = o.getString("e");
            s.minutes = o.getInt("m");
            JSONArray u = o.getJSONArray("u");
            for (int k = 0; k < u.length(); k++) {
                JSONArray p = u.getJSONArray(k);
                s.units.add(new Unit(p.getString(0), p.getInt(1)));
            }
            sessions.add(s);
        }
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

    /** File name used for pre-made audio, e.g. "1_Enoch_001.mp3". */
    public static String audioName(String book, int chapter) {
        return book.replace(' ', '_') + "_" + String.format(java.util.Locale.US, "%03d", chapter) + ".mp3";
    }
}
