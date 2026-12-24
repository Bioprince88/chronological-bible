package org.chronobible.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Downloads a new version inside the app and opens Android's installer, so updating no longer
 * goes through the browser. The new version installs over this one and keeps all progress.
 * If anything goes wrong, it falls back to opening the download link in the browser.
 */
final class AppUpdate {

    private static volatile boolean busy;

    private AppUpdate() {}

    static void start(Activity a, String apkUrl) {
        if (busy) return;
        busy = true;
        int pad = (int) (20 * a.getResources().getDisplayMetrics().density);
        TextView msg = new TextView(a);
        msg.setPadding(pad, pad, pad, pad);
        msg.setText("Starting download…");
        AlertDialog dlg = new AlertDialog.Builder(a).setTitle("Downloading the update")
                .setView(msg).setCancelable(false).show();
        Handler main = new Handler(Looper.getMainLooper());
        File out = new File(a.getCacheDir(), ApkProvider.FILE);
        new Thread(() -> {
            Exception err = null;
            try {
                download(apkUrl, out, (done, total) -> main.post(() -> msg.setText(total > 0
                        ? (done * 100 / total) + "%  ·  " + (done >> 20) + " of " + (total >> 20) + " MB"
                        : (done >> 20) + " MB")));
            } catch (Exception e) {
                err = e;
            }
            final Exception fe = err;
            main.post(() -> {
                busy = false;
                try { dlg.dismiss(); } catch (Exception ignored) {}
                if (a.isFinishing()) return;
                if (fe == null && install(a)) return;
                Toast.makeText(a, "Couldn't update inside the app. Opening the download in the browser.",
                        Toast.LENGTH_LONG).show();
                try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl))); }
                catch (Exception ignored) {}
            });
        }, "app-update").start();
    }

    /** Opens the installer. The first time, Android asks to allow installs from this app. */
    private static boolean install(Activity a) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(ApkProvider.uri(), "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    interface Progress { void at(long done, long total); }

    private static void download(String url, File out, Progress p) throws Exception {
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
                long total = c.getContentLengthLong(), done = 0, last = 0;
                File tmp = new File(out.getPath() + ".part");
                try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        o.write(buf, 0, n);
                        done += n;
                        if (done - last > 256 * 1024) { last = done; p.at(done, total); }
                    }
                }
                if (total > 0 && done != total) throw new Exception("Download was cut off");
                out.delete();
                if (!tmp.renameTo(out)) throw new Exception("Couldn't save the update");
                return;
            } finally {
                c.disconnect();
            }
        }
        throw new Exception("Too many redirects");
    }
}
