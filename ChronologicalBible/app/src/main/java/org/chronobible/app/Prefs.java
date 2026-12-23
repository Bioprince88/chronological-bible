package org.chronobible.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Saved settings and progress. Defaults are Matthew's own setup. */
public final class Prefs {
    // ---- defaults ----
    public static final String DEFAULT_START = "2027-01-01";
    public static final String DEFAULT_DAYS = "1,2,4,5"; // Mon, Tue, Thu, Fri
    public static final int DEFAULT_GOAL = 30;           // minutes a day

    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences("chronobible", Context.MODE_PRIVATE);
    }

    /** Puts every setting back to the defaults. Progress is not touched. */
    public void resetSettings() {
        sp.edit()
                .remove("start").remove("days").remove("goal").remove("extras")
                .remove("hands_free").remove("next_day").remove("rate").remove("theme")
                .remove("swap_voices").remove("phone_fallback").remove("reminder").remove("reminder_min")
                .remove("voice_bible").remove("voice_extra")
                .apply();
    }

    // ---- progress, kept per chapter so the plan can change ----
    public boolean unitDone(int unitIndex) { return sp.getBoolean("ud_" + unitIndex, false); }
    public long unitDoneAt(int unitIndex) { return sp.getLong("ua_" + unitIndex, 0); }

    public boolean isDone(Data.Session s) {
        if (s.units.isEmpty()) return false;
        for (Data.Unit u : s.units) if (!unitDone(u.index)) return false;
        return true;
    }

    /** When the last chapter of a session was marked done (0 if not done or unknown). */
    public long doneAt(Data.Session s) {
        long t = 0;
        for (Data.Unit u : s.units) {
            if (!unitDone(u.index)) return 0;
            t = Math.max(t, unitDoneAt(u.index));
        }
        return t;
    }

    public void setDone(Data.Session s, boolean v) {
        SharedPreferences.Editor e = sp.edit();
        long now = System.currentTimeMillis();
        for (Data.Unit u : s.units) {
            if (v) {
                if (!unitDone(u.index)) e.putBoolean("ud_" + u.index, true).putLong("ua_" + u.index, now);
            } else {
                e.remove("ud_" + u.index).remove("ua_" + u.index);
            }
        }
        e.apply();
    }

    public void markDoneTime(Data.Session s, long t) {
        SharedPreferences.Editor e = sp.edit();
        for (Data.Unit u : s.units) e.putLong("ua_" + u.index, t);
        e.apply();
    }

    public int doneCount(List<Data.Session> sessions) {
        int n = 0;
        for (Data.Session s : sessions) if (isDone(s)) n++;
        return n;
    }

    public int firstOpen(List<Data.Session> sessions) {
        for (int i = 0; i < sessions.size(); i++) if (!isDone(sessions.get(i))) return i;
        return -1;
    }

    public void clearProgress(int unitCount) {
        SharedPreferences.Editor e = sp.edit();
        for (int i = 0; i < unitCount; i++) e.remove("ud_" + i).remove("ua_" + i);
        e.remove("pos_unit").remove("pos_verse");
        e.apply();
    }

    // ---- schedule ----
    public LocalDate start() {
        try { return LocalDate.parse(sp.getString("start", DEFAULT_START)); }
        catch (Exception e) { return LocalDate.parse(DEFAULT_START); }
    }
    public void setStart(LocalDate d) { sp.edit().putString("start", d.toString()).apply(); }

    /** Reading days as DayOfWeek values 1 (Mon) .. 7 (Sun). */
    public Set<Integer> days() {
        String s = sp.getString("days", DEFAULT_DAYS);
        Set<Integer> out = new HashSet<>();
        for (String p : s.split(",")) {
            try { out.add(Integer.parseInt(p.trim())); } catch (Exception ignored) { }
        }
        if (out.isEmpty()) for (String p : DEFAULT_DAYS.split(",")) out.add(Integer.parseInt(p));
        return out;
    }
    public void setDays(Set<Integer> d) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 7; i++) if (d.contains(i)) { if (sb.length() > 0) sb.append(','); sb.append(i); }
        sp.edit().putString("days", sb.toString()).apply();
    }

    public int goalMinutes() { return sp.getInt("goal", DEFAULT_GOAL); }
    public void setGoalMinutes(int m) { sp.edit().putInt("goal", m).apply(); }

    public boolean includeExtras() { return sp.getBoolean("extras", true); }
    public void setIncludeExtras(boolean v) { sp.edit().putBoolean("extras", v).apply(); }

    public List<LocalDate> dates(int count) {
        List<LocalDate> out = new ArrayList<>(count);
        Set<Integer> days = days();
        LocalDate d = start();
        int guard = 0;
        while (out.size() < count && guard < 20000) {
            if (days.contains(d.getDayOfWeek().getValue())) out.add(d);
            d = d.plusDays(1);
            guard++;
        }
        while (out.size() < count) out.add(d); // never happens with at least one reading day
        return out;
    }

    // ---- listening ----
    /** Play the whole day's reading straight through, hands-free. */
    public boolean handsFree() { return sp.getBoolean("hands_free", true); }
    public void setHandsFree(boolean v) { sp.edit().putBoolean("hands_free", v).apply(); }
    /** After a day ends, go straight on to the next one. */
    public boolean continueNextDay() { return sp.getBoolean("next_day", false); }
    public void setContinueNextDay(boolean v) { sp.edit().putBoolean("next_day", v).apply(); }
    public float rate() { return sp.getFloat("rate", 1.0f); }
    public void setRate(float r) { sp.edit().putFloat("rate", r).apply(); }

    /** Daily reminder: on/off and minutes after midnight. */
    public boolean reminder() { return sp.getBoolean("reminder", false); }
    public void setReminder(boolean v) { sp.edit().putBoolean("reminder", v).apply(); }
    public int reminderMinutes() { return sp.getInt("reminder_min", 7 * 60); }
    public void setReminderMinutes(int m) { sp.edit().putInt("reminder_min", m).apply(); }

    // ---- appearance: 0 = follow phone, 1 = light, 2 = dark ----
    public int theme() { return sp.getInt("theme", 0); }
    public void setTheme(int t) { sp.edit().putInt("theme", t).apply(); }

    // ---- voices ----
    public boolean swapVoices() { return sp.getBoolean("swap_voices", false); }
    public void setSwapVoices(boolean v) { sp.edit().putBoolean("swap_voices", v).apply(); }
    /** If a chapter's audio isn't ready: true = read it with the phone's voice, false = wait. */
    public boolean phoneFallback() { return sp.getBoolean("phone_fallback", false); }
    public void setPhoneFallback(boolean v) { sp.edit().putBoolean("phone_fallback", v).apply(); }
    public String bibleVoice() { return sp.getString("voice_bible", ""); }
    public String extraVoice() { return sp.getString("voice_extra", ""); }
    public void setBibleVoice(String v) { sp.edit().putString("voice_bible", v).apply(); }
    public void setExtraVoice(String v) { sp.edit().putString("voice_extra", v).apply(); }

    // ---- pre-made audio from a computer ----
    public String audioTree() { return sp.getString("audio_tree", ""); }
    public void setAudioTree(String uri) { sp.edit().putString("audio_tree", uri).apply(); }

    // ---- last listening position (by chapter, so it survives plan changes) ----
    public int posUnit() { return sp.getInt("pos_unit", -1); }
    public int posVerse() { return sp.getInt("pos_verse", 0); }
    public void setPos(int unitIndex, int verse) {
        sp.edit().putInt("pos_unit", unitIndex).putInt("pos_verse", verse).apply();
    }

    public static String dayName(int dow) {
        return DayOfWeek.of(dow).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault());
    }
}
