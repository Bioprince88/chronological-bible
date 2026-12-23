package org.chronobible.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Colors, theme and small helpers for building screens in code. */
final class Ui {
    static final int GOLD = Color.rgb(0xe2, 0xa7, 0x2e);
    // Set by applyTheme for light or dark.
    static int BAND, PRIMARY, BG, INK, MUTE, CARD, LINE, HILITE, BAND_SUB;
    static boolean dark;

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.getDefault());

    /** Call first in onCreate, before building views. */
    static void applyTheme(Activity a) {
        int t = new Prefs(a).theme();
        boolean systemDark = (a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        dark = t == 2 || (t == 0 && systemDark);
        a.setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        if (dark) {
            BAND = Color.rgb(0x3d, 0x0d, 0x16);
            PRIMARY = Color.rgb(0xa3, 0x25, 0x3a);
            BG = Color.rgb(0x14, 0x0c, 0x0d);
            INK = Color.rgb(0xf3, 0xec, 0xe9);
            MUTE = Color.rgb(0xb3, 0xa6, 0xa8);
            CARD = Color.rgb(0x22, 0x16, 0x18);
            LINE = Color.rgb(0x3a, 0x2a, 0x2d);
            HILITE = Color.rgb(0x5a, 0x44, 0x10);
        } else {
            BAND = Color.rgb(0x7d, 0x15, 0x26);
            PRIMARY = Color.rgb(0x7d, 0x15, 0x26);
            BG = Color.WHITE;
            INK = Color.rgb(0x1c, 0x14, 0x16);
            MUTE = Color.rgb(0x6d, 0x61, 0x64);
            CARD = Color.rgb(0xfa, 0xf6, 0xf5);
            LINE = Color.rgb(0xea, 0xdf, 0xdf);
            HILITE = Color.rgb(0xfb, 0xe7, 0xb8);
        }
        BAND_SUB = Color.rgb(0xf0, 0xd9, 0xb0);
        a.getWindow().setStatusBarColor(BAND);
        a.getWindow().getDecorView().setBackgroundColor(BG);
    }

    static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    static String date(LocalDate d) { return d == null ? "" : d.format(DATE); }

    static TextView text(Context c, float sp, boolean bold, int color) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
        return t;
    }

    static Button button(Context c, String label, boolean primary) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTextColor(primary ? Color.WHITE : INK);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(c, 10));
        if (primary) bg.setColor(PRIMARY);
        else { bg.setColor(CARD); bg.setStroke(dp(c, 1), LINE); }
        b.setBackground(bg);
        b.setMinHeight(dp(c, 48));
        b.setPadding(dp(c, 14), 0, dp(c, 14), 0);
        return b;
    }

    /** A small light button for the colored top bar. */
    static Button barButton(Context c, String label) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTextColor(Color.WHITE);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(c, 18));
        bg.setColor(Color.argb(0x33, 0xff, 0xff, 0xff));
        b.setBackground(bg);
        b.setMinHeight(dp(c, 40));
        b.setMinimumHeight(dp(c, 40));
        b.setPadding(dp(c, 14), 0, dp(c, 14), 0);
        return b;
    }

    /**
     * The bar at the top of every screen: Home on the left (except on the home screen), the title,
     * and an optional button on the right.
     */
    static LinearLayout topBar(Activity a, String title, boolean showHome, Button right) {
        LinearLayout bar = row(a);
        bar.setBackgroundColor(BAND);
        bar.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
        if (showHome) {
            Button home = barButton(a, "⌂ Home");
            home.setOnClickListener(v -> goHome(a));
            bar.addView(home);
        }
        TextView t = text(a, 20, true, Color.WHITE);
        t.setText(title);
        t.setSingleLine(true);
        t.setPadding(dp(a, showHome ? 12 : 4), 0, dp(a, 8), 0);
        bar.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (right != null) bar.addView(right);
        return bar;
    }

    static void goHome(Activity a) {
        Intent i = new Intent(a, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        a.startActivity(i);
        if (!(a instanceof MainActivity)) a.finish();
    }

    static GradientDrawable card(Context c) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(c, 14));
        bg.setColor(CARD);
        bg.setStroke(dp(c, 1), LINE);
        return bg;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout.LayoutParams weight(Context c, int marginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(c, marginDp), 0, dp(c, marginDp), 0);
        return lp;
    }

    static View gap(Context c, int dpWidth) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, dpWidth), 1));
        return v;
    }
}
