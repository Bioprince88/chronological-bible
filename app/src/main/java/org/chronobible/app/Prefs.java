package org.chronobible.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Saved settings, progress and the reading-day schedule. */
public final class Prefs {
    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences("chronobible", Context.MODE_PRIVATE);
    }

    // ---- progress ----
    public boolean isDone(int i) { return sp.getBoolean("done_" + i, false); }
    public void setDone(int i, boolean v) {
        SharedPreferences.Editor e = sp.edit().putBoolean("done_" + i, v);
        if (v) e.putLong("doneAt_" + i, System.currentTimeMillis()); else e.remove("doneAt_" + i);
        e.apply();
    }
    /** When a day was marked done (0 if unknown). Its audio is deleted two days later. */
    public long doneAt(int i) { return sp.getLong("doneAt_" + i, 0); }
    public void markDoneTime(int i, long t) { sp.edit().putLong("doneAt_" + i, t).apply(); }

    public int doneCount(int total) {
        int n = 0;
        for (int i = 0; i < total; i++) if (isDone(i)) n++;
        return n;
    }

    public int firstOpen(int total) {
        for (int i = 0; i < total; i++) if (!isDone(i)) return i;
        return -1;
    }

    public void clearProgress(int total) {
        SharedPreferences.Editor e = sp.edit();
        for (int i = 0; i < total; i++) { e.remove("done_" + i); e.remove("doneAt_" + i); }
        e.apply();
    }

    // ---- schedule ----
    public LocalDate start() {
        try { return LocalDate.parse(sp.getString("start", "2027-01-01")); }
        catch (Exception e) { return LocalDate.of(2027, 1, 1); }
    }
    public void setStart(LocalDate d) { sp.edit().putString("start", d.toString()).apply(); }

    /** Reading days as DayOfWeek values 1 (Mon) .. 7 (Sun). Default Mon, Tue, Thu, Fri. */
    public Set<Integer> days() {
        String s = sp.getString("days", "1,2,4,5");
        Set<Integer> out = new HashSet<>();
        for (String p : s.split(",")) {
            try { out.add(Integer.parseInt(p.trim())); } catch (Exception ignored) { }
        }
        if (out.isEmpty()) { out.add(1); out.add(2); out.add(4); out.add(5); }
        return out;
    }
    public void setDays(Set<Integer> d) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 7; i++) if (d.contains(i)) { if (sb.length() > 0) sb.append(','); sb.append(i); }
        sp.edit().putString("days", sb.toString()).apply();
    }

    public List<LocalDate> dates(int count) {
        List<LocalDate> out = new ArrayList<>(count);
        Set<Integer> days = days();
        LocalDate d = start();
        int guard = 0;
        while (out.size() < count && guard < 5000) {
            if (days.contains(d.getDayOfWeek().getValue())) out.add(d);
            d = d.plusDays(1);
            guard++;
        }
        return out;
    }

    // ---- voices and speech ----
    public String bibleVoice() { return sp.getString("voice_bible", ""); }
    public String extraVoice() { return sp.getString("voice_extra", ""); }
    public void setBibleVoice(String v) { sp.edit().putString("voice_bible", v).apply(); }
    public void setExtraVoice(String v) { sp.edit().putString("voice_extra", v).apply(); }
    public float rate() { return sp.getFloat("rate", 1.0f); }
    public void setRate(float r) { sp.edit().putFloat("rate", r).apply(); }

    // ---- neural voices ----
    /** Swap which bundled voice reads the Bible and which reads the extra books. */
    public boolean swapVoices() { return sp.getBoolean("swap_voices", false); }
    public void setSwapVoices(boolean v) { sp.edit().putBoolean("swap_voices", v).apply(); }
    /** If a chapter's audio isn't prepared yet: true = read it with the phone's voice, false = wait. */
    public boolean phoneFallback() { return sp.getBoolean("phone_fallback", false); }
    public void setPhoneFallback(boolean v) { sp.edit().putBoolean("phone_fallback", v).apply(); }

    // ---- pre-made audio ----
    public String audioTree() { return sp.getString("audio_tree", ""); }
    public void setAudioTree(String uri) { sp.edit().putString("audio_tree", uri).apply(); }

    // ---- last listening position ----
    public int posSession() { return sp.getInt("pos_s", -1); }
    public int posUnit() { return sp.getInt("pos_u", 0); }
    public int posVerse() { return sp.getInt("pos_v", 0); }
    public void setPos(int s, int u, int v) {
        sp.edit().putInt("pos_s", s).putInt("pos_u", u).putInt("pos_v", v).apply();
    }

    public static String dayName(int dow) {
        return DayOfWeek.of(dow).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault());
    }
}
