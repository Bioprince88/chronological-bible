package org.chronobible.app;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The two neural voices are not packed inside the app (that made every update about 200 MB).
 * Daily audio is made online, so the phone only needs a voice as a backup, to make audio itself
 * when a day hasn't downloaded. The first time that happens, the voice is downloaded once from the
 * "audio" release (voice_bible.zip, voice_extra.zip) and kept in the app's private storage.
 */
final class VoicePacks {

    static final String[] ALL = {"bible", "extra"};

    private VoicePacks() {}

    static File dir(Context ctx, String which) {
        return new File(ctx.getFilesDir(), "voices/" + which);
    }

    static boolean ready(Context ctx, String which) {
        File d = dir(ctx, which);
        return new File(d, ".ok").exists() && new File(d, "model.onnx").exists()
                && new File(d, "tokens.txt").exists() && new File(d, "espeak-ng-data").isDirectory();
    }

    static boolean allReady(Context ctx) {
        for (String w : ALL) if (!ready(ctx, w)) return false;
        return true;
    }

    /** Name of the voice, e.g. "en_US-ryan-high", or a default before it has been downloaded. */
    static String name(Context ctx, String which) {
        File f = new File(dir(ctx, which), "name.txt");
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[200];
            int n = in.read(b);
            if (n > 0) return new String(b, 0, n, "UTF-8").trim();
        } catch (Exception ignored) {
        }
        return "bible".equals(which) ? "en_US-ryan-high" : "en_US-kusal-medium";
    }

    /** Downloads any missing voice. Returns true when both voices are ready. */
    static synchronized boolean ensureAll(Context ctx) {
        // Older builds copied the phoneme data out of the app; it now comes with each voice.
        File old = new File(ctx.getFilesDir(), "espeak-ng-data");
        if (old.exists()) deleteTree(old);
        boolean ok = true;
        for (String w : ALL) {
            if (ready(ctx, w)) continue;
            try {
                install(ctx, w);
            } catch (Exception e) {
                ok = false;
            }
        }
        return ok && allReady(ctx);
    }

    private static void install(Context ctx, String which) throws Exception {
        File zip = new File(ctx.getCacheDir(), "voice_" + which + ".zip");
        File tmp = new File(ctx.getFilesDir(), "voices/." + which + "-new");
        try {
            Fetcher.download(Fetcher.BASE + "voice_" + which + ".zip", zip);
            deleteTree(tmp);
            tmp.mkdirs();
            String root = tmp.getCanonicalPath() + File.separator;
            try (ZipFile zf = new ZipFile(zip)) {
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    File out = new File(tmp, e.getName());
                    if (!out.getCanonicalPath().startsWith(root)) continue; // ignore unsafe paths
                    if (e.isDirectory()) { out.mkdirs(); continue; }
                    out.getParentFile().mkdirs();
                    try (InputStream in = zf.getInputStream(e); OutputStream o = new FileOutputStream(out)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                    }
                }
            }
            if (!new File(tmp, "model.onnx").exists()) throw new Exception("Voice download is incomplete");
            new File(tmp, ".ok").createNewFile();
            File dest = dir(ctx, which);
            deleteTree(dest);
            dest.getParentFile().mkdirs();
            if (!tmp.renameTo(dest)) throw new Exception("Couldn't save the voice");
        } finally {
            zip.delete();
            deleteTree(tmp);
        }
    }

    static void deleteTree(File f) {
        if (!f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
