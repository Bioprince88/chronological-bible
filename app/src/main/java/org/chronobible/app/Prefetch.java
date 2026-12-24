package org.chronobible.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Getting audio onto the phone without making it here:
 *  - installSeed: unpacks the day 1 audio that ships inside the app (assets/seed/*.zip), once;
 *  - downloadWindow: downloads the current day and the 4 after it from GitHub.
 * Used by the background job, by GeneratorService, and on first start.
 */
final class Prefetch {

    /** Unpacks the audio bundled in the app, once per app version. */
    static synchronized void installSeed(Context c) {
        SharedPreferences sp = c.getSharedPreferences("seed", Context.MODE_PRIVATE);
        int ver = BuildConfig.VERSION_CODE;
        if (sp.getInt("installed", -1) == ver) return;
        try {
            String[] zips = c.getAssets().list("seed");
            if (zips != null) {
                File dir = AudioStore.root(c);
                for (String z : zips) {
                    if (!z.endsWith(".zip")) continue;
                    unzipAsset(c, "seed/" + z, dir);
                }
            }
        } catch (Exception ignored) {
        }
        sp.edit().putInt("installed", ver).apply();
    }

    private static void unzipAsset(Context c, String asset, File dir) throws Exception {
        // Two passes so a chapter's timings (.json) only appear after its audio is in place.
        for (int pass = 0; pass < 2; pass++) {
            try (ZipInputStream zin = new ZipInputStream(c.getAssets().open(asset))) {
                ZipEntry e;
                while ((e = zin.getNextEntry()) != null) {
                    String n = e.getName();
                    boolean audio = n.matches("u_\\d{4}\\.m4a|clip_[a-z0-9_]+\\.m4a");
                    boolean times = n.matches("u_\\d{4}\\.json");
                    if (pass == 0 ? !audio : !times) continue;
                    File dest = new File(dir, n);
                    if (dest.exists()) continue;
                    File tmp = new File(dir, "seed.tmp");
                    try (OutputStream out = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[65536];
                        int k;
                        while ((k = zin.read(buf)) > 0) out.write(buf, 0, k);
                    }
                    if (!tmp.renameTo(dest)) tmp.delete();
                }
            }
        }
    }

    /** Days to have ready, most urgent first: the one playing, a requested one, then today and the 4 after it. */
    static List<Data.Session> window(Data data, Prefs prefs, int priority) {
        List<Data.Session> sessions = data.sessions;
        List<Data.Session> days = new ArrayList<>();
        int n = sessions.size();
        PlaybackService ps = PlaybackService.get();
        if (ps != null && ps.session() >= 0 && ps.session() < n) days.add(sessions.get(ps.session()));
        if (priority >= 0 && priority < n && !days.contains(sessions.get(priority))) days.add(sessions.get(priority));
        int fo = prefs.firstOpen(sessions);
        if (fo >= 0) {
            for (int s = fo; s < Math.min(n, fo + AudioStore.DAYS_AHEAD); s++) {
                if (!days.contains(sessions.get(s))) days.add(sessions.get(s));
            }
        }
        return days;
    }

    interface Progress { void status(String text); void ready(); }

    /** Downloads what GitHub has made for the window. Returns true if anything new arrived. */
    static boolean downloadWindow(Context c, int priority, Progress p) {
        Data data = Data.get(c);
        Prefs prefs = new Prefs(c);
        installSeed(c);
        AudioStore.cleanup(c, data, prefs);
        List<Data.Session> window = window(data, prefs, priority);
        boolean any = false;
        boolean needClips = false;
        for (Data.Session s : window) if (!AudioStore.introReady(c, s)) needClips = true;
        if (needClips) {
            if (p != null) p.status("Downloading audio…");
            if (Fetcher.fetchClips(c)) any = true;
        }
        Set<Integer> tried = new HashSet<>();
        for (Data.Session s : window) {
            for (Data.Unit u : s.units) {
                if (AudioStore.unitReady(c, u.index)) continue;
                int b = Fetcher.bundleOf(u.index);
                if (!tried.add(b)) continue;
                if (p != null) p.status("Downloading audio for day " + (s.index + 1) + "…");
                if (Fetcher.fetchBundle(c, data, b)) {
                    any = true;
                    if (p != null) p.ready();
                }
            }
        }
        return any;
    }
}
