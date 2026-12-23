package org.chronobible.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a plain text file into chapters and verses. Understands:
 *   "1:1 In the beginning..." lines, or
 *   "Chapter 1" / "CHAPTER I." headings followed by numbered verses ("1 text", "1. text")
 *   or plain paragraphs (each paragraph becomes one verse).
 */
final class Importer {
    private static final Pattern CV = Pattern.compile("^\\s*(\\d+)\\s*[:.]\\s*(\\d+)\\s+(.+)$");
    private static final Pattern HEAD = Pattern.compile("^\\s*(?:chapter|ch\\.?)\\s+([0-9]+|[ivxlcdm]+)\\b.*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern VERSE = Pattern.compile("^\\s*(\\d{1,3})[.)]?\\s+(.+)$");

    static List<List<String>> parse(String text) {
        String[] lines = text.replace("\r", "").split("\n");
        // Mode 1: chapter:verse on every line.
        int cvLines = 0;
        for (String l : lines) if (CV.matcher(l).matches()) cvLines++;
        if (cvLines > 5) return parseChapterVerse(lines);
        return parseHeadings(lines);
    }

    private static List<String> chapterAt(List<List<String>> out, int c) {
        while (out.size() < c) out.add(new ArrayList<>());
        return out.get(c - 1);
    }

    private static List<List<String>> parseChapterVerse(String[] lines) {
        List<List<String>> out = new ArrayList<>();
        List<String> cur = null;
        for (String l : lines) {
            Matcher m = CV.matcher(l);
            if (m.matches()) {
                int c = Integer.parseInt(m.group(1));
                cur = chapterAt(out, Math.max(1, c));
                cur.add(m.group(3).trim());
            } else if (cur != null && !l.trim().isEmpty() && !cur.isEmpty()) {
                int i = cur.size() - 1;
                cur.set(i, cur.get(i) + " " + l.trim());
            }
        }
        return clean(out);
    }

    private static List<List<String>> parseHeadings(String[] lines) {
        List<List<String>> out = new ArrayList<>();
        List<String> cur = null;
        StringBuilder para = new StringBuilder();
        boolean numbered = false;
        for (String raw : lines) {
            String l = raw.trim();
            Matcher h = HEAD.matcher(l);
            if (h.matches()) {
                flush(cur, para);
                int c = toInt(h.group(1));
                cur = chapterAt(out, Math.max(1, c));
                numbered = false;
                continue;
            }
            if (cur == null) continue; // text before the first chapter heading is skipped
            if (l.isEmpty()) { if (!numbered) flush(cur, para); continue; }
            Matcher v = VERSE.matcher(l);
            if (v.matches()) {
                flush(cur, para);
                numbered = true;
                para.append(v.group(2).trim());
            } else {
                if (para.length() > 0) para.append(' ');
                para.append(l);
            }
        }
        flush(cur, para);
        return clean(out);
    }

    private static void flush(List<String> cur, StringBuilder para) {
        if (cur != null && para.length() > 0) cur.add(para.toString().trim());
        para.setLength(0);
    }

    private static List<List<String>> clean(List<List<String>> out) {
        // Drop trailing empty chapters.
        while (!out.isEmpty() && out.get(out.size() - 1).isEmpty()) out.remove(out.size() - 1);
        return out;
    }

    static int toInt(String s) {
        try { return Integer.parseInt(s); } catch (Exception ignored) { }
        s = s.toLowerCase(Locale.US);
        int total = 0, prev = 0;
        for (int i = s.length() - 1; i >= 0; i--) {
            int v;
            switch (s.charAt(i)) {
                case 'i': v = 1; break;
                case 'v': v = 5; break;
                case 'x': v = 10; break;
                case 'l': v = 50; break;
                case 'c': v = 100; break;
                case 'd': v = 500; break;
                case 'm': v = 1000; break;
                default: v = 0;
            }
            if (v < prev) total -= v; else { total += v; prev = v; }
        }
        return total;
    }
}
