package org.chronobible.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Downloads audio made on GitHub by the "Make audio" workflow:
 *   bundle_NNN.zip  ten chapters in chronological order (u_0000 .. u_0009 is bundle_000)
 *   clips.zip       the spoken "Day N." and event-title clips
 * and unpacks them into the AudioStore layout.
 */
final class Fetcher {
    static final int BUNDLE = 10;
    private static final String BASE = "https://github.com/" + BuildConfig.REPO + "/releases/download/audio/";

    static int bundleOf(int unitIndex) { return unitIndex / BUNDLE; }

    /** Downloads one bundle of chapters. False if offline or not made yet. */
    static boolean fetchBundle(Context c, Data data, int bundle) {
        boolean ok = fetchZip(c, String.format(Locale.US, "bundle_%03d.zip", bundle), "u_\\d{4}\\.(m4a|json)|meta\\.json");
        if (ok) dropStale(c, data, bundle);
        return ok;
    }

    /**
     * meta.json says which version of each book's text the bundle was made from. If the phone has
     * a newer text (a book added or changed through content/ after the audio was made), those
     * chapters are deleted again so the phone makes them itself.
     */
    private static void dropStale(Context c, Data data, int bundle) {
        File meta = new File(AudioStore.root(c), "meta.json");
        try {
            JSONObject made = new JSONObject();
            if (meta.exists()) {
                byte[] b = new byte[(int) meta.length()];
                try (InputStream in = new java.io.FileInputStream(meta)) {
                    int off = 0, n;
                    while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
                }
                made = new JSONObject(new String(b, java.nio.charset.StandardCharsets.UTF_8));
            }
            SharedPreferences sp = c.getSharedPreferences("content", Context.MODE_PRIVATE);
            int from = bundle * BUNDLE, to = Math.min(data.units.size(), from + BUNDLE);
            for (int i = from; i < to; i++) {
                String book = data.units.get(i).book;
                if (sp.getInt("v_" + book, 0) > made.optInt(book, 0)) AudioStore.deleteUnit(c, i);
            }
        } catch (Exception ignored) {
        } finally {
            meta.delete();
        }
    }

    /** Downloads the spoken day numbers and event titles. */
    static boolean fetchClips(Context c) {
        return fetchZip(c, "clips.zip", "clip_[a-z0-9_]+\\.m4a");
    }

    private static boolean fetchZip(Context c, String name, String pattern) {
        File dir = AudioStore.root(c);
        File zip = new File(dir, "download.zip");
        try {
            download(BASE + name, zip);
            try (ZipFile z = new ZipFile(zip)) {
                List<? extends ZipEntry> entries = Collections.list(z.entries());
                // Audio first, timings last: a chapter only counts as ready once its timings exist.
                for (String kind : new String[]{".m4a", "meta.json", ".json"}) {
                    for (ZipEntry e : entries) {
                        String n = e.getName();
                        if (!n.matches(pattern) || !n.endsWith(kind)) continue;
                        if (kind.equals(".json") && n.equals("meta.json")) continue;
                        File tmp = new File(dir, "unpack.tmp");
                        try (InputStream in = z.getInputStream(e); OutputStream out = new FileOutputStream(tmp)) {
                            copy(in, out);
                        }
                        File dest = new File(dir, n);
                        dest.delete();
                        if (!tmp.renameTo(dest)) throw new Exception("Could not save " + n);
                    }
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            zip.delete();
        }
    }

    private static void download(String url, File out) throws Exception {
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "ChronologicalBible");
            try {
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null) throw new Exception("Bad redirect");
                    url = new URL(new URL(url), loc).toString();
                    continue;
                }
                if (code != 200) throw new Exception("HTTP " + code);
                try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(out)) {
                    copy(in, o);
                }
                return;
            } finally {
                c.disconnect();
            }
        }
        throw new Exception("Too many redirects");
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
