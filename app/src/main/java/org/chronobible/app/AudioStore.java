package org.chronobible.app;

import android.content.Context;

import org.json.JSONArray;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Prepared audio on the phone:
 *   files/audio/u_0123.m4a + u_0123.json  one chapter (by its place in the chronological order),
 *                                          the .json holds the start time (ms) of each verse
 *   files/audio/clip_day_12.m4a            spoken "Day 12."
 *   files/audio/clip_ev_<event>.m4a        spoken event title, e.g. "David and Goliath."
 * A chapter counts as ready only once its .json exists.
 */
final class AudioStore {
    static final int DAYS_AHEAD = 5;
    static final long KEEP_AFTER_DONE_MS = 48L * 60 * 60 * 1000;

    static File root(Context c) {
        File f = new File(c.getFilesDir(), "audio");
        if (!f.exists()) f.mkdirs();
        return f;
    }

    static String unitName(int idx) { return String.format(Locale.US, "u_%04d", idx); }

    static File unitFile(Context c, int idx) { return new File(root(c), unitName(idx) + ".m4a"); }
    static File timesFile(Context c, int idx) { return new File(root(c), unitName(idx) + ".json"); }

    static boolean unitReady(Context c, int idx) {
        return timesFile(c, idx).exists() && unitFile(c, idx).exists();
    }

    static File dayClip(Context c, int dayNumber) { return new File(root(c), "clip_day_" + dayNumber + ".m4a"); }
    static File eventClip(Context c, String event) { return new File(root(c), "clip_ev_" + Data.slug(event) + ".m4a"); }

    static boolean introReady(Context c, Data.Session s) {
        if (!dayClip(c, s.index + 1).exists()) return false;
        for (String e : s.events) if (!eventClip(c, e).exists()) return false;
        return true;
    }

    static boolean dayReady(Context c, Data.Session s) {
        for (Data.Unit u : s.units) if (!unitReady(c, u.index)) return false;
        return true;
    }

    static int readyUnits(Context c, Data.Session s) {
        int k = 0;
        for (Data.Unit u : s.units) if (unitReady(c, u.index)) k++;
        return k;
    }

    static void writeTimes(Context c, int idx, long[] ms) throws Exception {
        JSONArray a = new JSONArray();
        for (long m : ms) a.put(m);
        File tmp = new File(root(c), "times.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(a.toString().getBytes(StandardCharsets.UTF_8));
        }
        File dest = timesFile(c, idx);
        dest.delete();
        if (!tmp.renameTo(dest)) throw new Exception("Could not save timings");
    }

    static long[] readTimes(Context c, int idx) {
        File f = timesFile(c, idx);
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            JSONArray a = new JSONArray(new String(b, StandardCharsets.UTF_8));
            long[] out = new long[a.length()];
            for (int i = 0; i < out.length; i++) out[i] = a.getLong(i);
            return out;
        } catch (Exception e) {
            return new long[0];
        }
    }

    static void deleteUnit(Context c, int idx) {
        timesFile(c, idx).delete();
        unitFile(c, idx).delete();
    }

    /** Removes prepared audio for every chapter of a book (after its text changes). */
    static void deleteBook(Context c, Data data, String book) {
        for (Data.Unit u : data.units) if (u.book.equals(book)) deleteUnit(c, u.index);
    }

    /** Removes all prepared chapter audio not yet listened to (after a voice change). */
    static void deleteUnfinished(Context c, Data data, Prefs prefs) {
        for (Data.Unit u : data.units) if (!prefs.unitDone(u.index)) deleteUnit(c, u.index);
        File[] fs = root(c).listFiles();
        if (fs != null) for (File f : fs) if (f.getName().startsWith("clip_")) f.delete();
    }

    /**
     * Keeps audio for the days ahead and for days finished in the last two days; deletes the rest.
     */
    static void cleanup(Context c, Data data, Prefs prefs) {
        List<Data.Session> ses = data.sessions;
        long now = System.currentTimeMillis();
        int fo = prefs.firstOpen(ses);
        Set<String> keep = new HashSet<>();
        for (Data.Session s : ses) {
            boolean ahead = fo >= 0 && s.index >= fo && s.index < fo + DAYS_AHEAD + 2;
            boolean recent = false;
            if (prefs.isDone(s)) {
                long at = prefs.doneAt(s);
                if (at == 0) { prefs.markDoneTime(s, now); at = now; }
                recent = now - at <= KEEP_AFTER_DONE_MS;
            }
            if (!ahead && !recent) continue;
            for (Data.Unit u : s.units) keep.add(unitName(u.index));
        }
        int pu = prefs.posUnit();
        if (pu >= 0) keep.add(unitName(pu));
        File[] fs = root(c).listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String n = f.getName();
            if (!n.startsWith("u_")) continue;
            int dot = n.indexOf('.');
            String base = dot > 0 ? n.substring(0, dot) : n;
            if (!keep.contains(base)) f.delete();
        }
    }

    static long usedBytes(Context c) {
        long total = 0;
        File[] fs = root(c).listFiles();
        if (fs != null) for (File f : fs) total += f.length();
        return total;
    }
}
