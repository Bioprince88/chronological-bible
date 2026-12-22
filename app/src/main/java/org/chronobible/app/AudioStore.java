package org.chronobible.app;

import android.content.Context;

import org.json.JSONArray;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Where prepared audio lives: files/audio/day_001/u00.m4a plus u00.json with the start time
 * (ms) of each verse. A chapter counts as ready only once its .json exists.
 */
final class AudioStore {
    static final int DAYS_AHEAD = 5;
    static final long KEEP_AFTER_DONE_MS = 48L * 60 * 60 * 1000;

    static File root(Context c) {
        File f = new File(c.getFilesDir(), "audio");
        if (!f.exists()) f.mkdirs();
        return f;
    }

    static File dayDir(Context c, int s) {
        return new File(root(c), String.format(Locale.US, "day_%03d", s + 1));
    }

    static File unitFile(Context c, int s, int u) {
        return new File(dayDir(c, s), String.format(Locale.US, "u%02d.m4a", u));
    }

    static File timesFile(Context c, int s, int u) {
        return new File(dayDir(c, s), String.format(Locale.US, "u%02d.json", u));
    }

    static boolean unitReady(Context c, int s, int u) {
        return timesFile(c, s, u).exists() && unitFile(c, s, u).exists();
    }

    static boolean dayReady(Context c, Data data, int s) {
        int n = data.sessions.get(s).units.size();
        for (int u = 0; u < n; u++) if (!unitReady(c, s, u)) return false;
        return true;
    }

    static int readyUnits(Context c, Data data, int s) {
        int n = data.sessions.get(s).units.size(), k = 0;
        for (int u = 0; u < n; u++) if (unitReady(c, s, u)) k++;
        return k;
    }

    static void writeTimes(Context c, int s, int u, long[] ms) throws Exception {
        JSONArray a = new JSONArray();
        for (long m : ms) a.put(m);
        File tmp = new File(dayDir(c, s), "times.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(a.toString().getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(timesFile(c, s, u))) throw new Exception("Could not save timings");
    }

    static long[] readTimes(Context c, int s, int u) {
        try (FileInputStream in = new FileInputStream(timesFile(c, s, u))) {
            byte[] b = new byte[(int) timesFile(c, s, u).length()];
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

    static void deleteDay(Context c, int s) {
        File d = dayDir(c, s);
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) f.delete();
        d.delete();
    }

    /** Removes prepared audio for every chapter of a book (after its text changes). */
    static void deleteBook(Context c, Data data, String book) {
        for (Data.Session s : data.sessions) {
            for (int u = 0; u < s.units.size(); u++) {
                if (s.units.get(u).book.equals(book)) {
                    timesFile(c, s.index, u).delete();
                    unitFile(c, s.index, u).delete();
                }
            }
        }
    }

    /** Removes prepared audio for every day not yet finished (after a voice change). */
    static void deleteUnfinished(Context c, Data data, Prefs prefs) {
        for (int s = 0; s < data.sessions.size(); s++) if (!prefs.isDone(s)) deleteDay(c, s);
    }

    /** Deletes days that were finished more than two days ago, and days far outside the window. */
    static void cleanup(Context c, Data data, Prefs prefs) {
        File[] days = root(c).listFiles();
        if (days == null) return;
        long now = System.currentTimeMillis();
        int fo = prefs.firstOpen(data.sessions.size());
        for (File d : days) {
            String n = d.getName();
            if (!n.startsWith("day_")) continue;
            int s;
            try { s = Integer.parseInt(n.substring(4)) - 1; } catch (Exception e) { continue; }
            if (s < 0 || s >= data.sessions.size()) { deleteDay(c, Math.max(0, s)); continue; }
            if (prefs.isDone(s)) {
                long at = prefs.doneAt(s);
                if (at == 0) { prefs.markDoneTime(s, now); continue; }
                if (now - at > KEEP_AFTER_DONE_MS) deleteDay(c, s);
            } else if (fo >= 0 && s > fo + DAYS_AHEAD + 2) {
                deleteDay(c, s); // made ahead, but the plan moved back (a day was unchecked)
            }
        }
    }

    static long usedBytes(Context c) {
        long total = 0;
        File[] days = root(c).listFiles();
        if (days == null) return 0;
        for (File d : days) {
            File[] fs = d.listFiles();
            if (fs != null) for (File f : fs) total += f.length();
        }
        return total;
    }
}
