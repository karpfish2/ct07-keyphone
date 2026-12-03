package io.github.keyphone;

import android.content.Context;
import android.content.SharedPreferences;

/** Настройки: тема, шрифт, SIM для вызовов, быстрый набор 2–9. */
final class Prefs {
    static final float[] FONT = {0.88f, 1f, 1.12f, 1.25f};

    int seed, font = 1;
    int sim;           // 0 — спрашивать, 1.. — номер SIM
    boolean dark;
    private final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getSharedPreferences("phone", Context.MODE_PRIVATE);
        seed = sp.getInt("seed", ThemeColors.defaultSeed(c, 0));
        if (seed < 0 || seed >= ThemeColors.SEEDS.length) seed = 0;
        font = sp.getInt("font", 1);
        if (font < 0 || font >= FONT.length) font = 1;
        dark = sp.getBoolean("dark", false);
        sim = sp.getInt("sim", 0);
    }

    void save() {
        sp.edit().putInt("seed", seed).putInt("font", font).putBoolean("dark", dark).putInt("sim", sim).apply();
    }

    ThemeColors theme() {
        return ThemeColors.from(ThemeColors.SEEDS[seed], dark);
    }

    String speedNumber(int d) {
        return sp.getString("sd" + d, null);
    }

    String speedName(int d) {
        return sp.getString("sdn" + d, null);
    }

    void setSpeed(int d, String number, String name) {
        SharedPreferences.Editor e = sp.edit();
        if (number == null) e.remove("sd" + d).remove("sdn" + d);
        else e.putString("sd" + d, number).putString("sdn" + d, name);
        e.apply();
    }
}
