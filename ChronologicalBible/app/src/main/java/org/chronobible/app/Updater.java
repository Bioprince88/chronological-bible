package org.chronobible.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Checks the GitHub repo, when there is internet, for:
 *  - book texts in content/manifest.json and content/books/*.json (downloaded and kept offline), and
 *  - a newer app build in the "latest" release.
 * Everything still works offline; a failed check changes nothing.
 */
final class Updater {

    interface Callback {
        /** booksUpdated: names of books whose text changed; apkUrl: newer app to download, or null. */
        void done(List<String> booksUpdated, String apkUrl, String error);
    }

    private static final String RAW = "https://raw.githubusercontent.com/" + BuildConfig.REPO + "/main/content/";
    private static final String API = "https://api.github.com/repos/" + BuildConfig.REPO + "/releases/latest";
    private static volatile boolean running;

    static void check(Context ctx, Callback cb) {
        if (running) return;
        running = true;
        Context app = ctx.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            List<String> books = new ArrayList<>();
            String apk = null;
            String err = null;
            try {
                books = updateBooks(app);
            } catch (Exception e) {
                err = e.getMessage();
            }
            try {
                apk = newerApk();
            } catch (Exception e) {
                if (err == null) err = e.getMessage();
            }
            final List<String> fb = books;
            final String fa = apk, fe = err;
            running = false;
            main.post(() -> cb.done(fb, fa, fe));
        }, "updater").start();
    }

    private static List<String> updateBooks(Context ctx) throws Exception {
        List<String> changed = new ArrayList<>();
        JSONObject manifest = new JSONObject(get(RAW + "manifest.json"));
        JSONObject list = manifest.optJSONObject("books");
        if (list == null) return changed;
        SharedPreferences sp = ctx.getSharedPreferences("content", Context.MODE_PRIVATE);
        Data data = Data.get(ctx);
        Iterator<String> it = list.keys();
        while (it.hasNext()) {
            String book = it.next();
            int ver = list.optInt(book, 0);
            if (ver <= sp.getInt("v_" + book, 0)) continue;
            if (!data.books.containsKey(book)) continue;
            String file = URLEncoder.encode(book.replace(' ', '_'), "UTF-8") + ".json";
            JSONArray chs = new JSONArray(get(RAW + "books/" + file));
            List<List<String>> chapters = new ArrayList<>();
            int verses = 0;
            for (int c = 0; c < chs.length(); c++) {
                JSONArray vs = chs.getJSONArray(c);
                List<String> l = new ArrayList<>();
                for (int v = 0; v < vs.length(); v++) l.add(vs.getString(v));
                verses += l.size();
                chapters.add(l);
            }
            if (verses == 0) continue;
            data.saveImport(ctx, book, chapters);
            AudioStore.deleteBook(ctx, data, book);
            sp.edit().putInt("v_" + book, ver).apply();
            changed.add(book);
        }
        return changed;
    }

    /** The download link of the latest build if it is newer than this app, else null. */
    private static String newerApk() throws Exception {
        JSONObject rel = new JSONObject(get(API));
        JSONArray assets = rel.optJSONArray("assets");
        if (assets == null) return null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            if (!a.optString("name").endsWith(".apk")) continue;
            long t = Instant.parse(a.getString("updated_at")).toEpochMilli();
            // The APK is uploaded a few minutes after it was built.
            if (t > BuildConfig.BUILD_TIME + 30L * 60 * 1000) return a.getString("browser_download_url");
        }
        return null;
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "ChronologicalBible");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toString(StandardCharsets.UTF_8.name());
            }
        } finally {
            c.disconnect();
        }
    }
}
