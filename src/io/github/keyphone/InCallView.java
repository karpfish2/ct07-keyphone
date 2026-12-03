package io.github.keyphone;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.DisplayMetrics;
import android.view.View;

/** Экран разговора: кто, статус/таймер, индикаторы, второй вызов, панель-список, бар софт-клавиш. */
final class InCallView extends View {
    static final int GREEN = 0xFF34A853;

    ThemeColors t;
    String name = "", number = "", label = "", status = "", second, dtmf = "";
    String left = "", center = "", right = "";
    boolean ringing, ended, speaker, muted, held, letter = true;
    long connect;
    PhoneView.Sheet sheet;

    final float d;
    float sp;
    private final float baseSp;
    private float fontScale = 1f;
    private String snack;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final RectF r = new RectF();

    private final Runnable hideSnack = new Runnable() {
        @Override
        public void run() {
            snack = null;
            invalidate();
        }
    };

    InCallView(Context c) {
        super(c);
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        d = dm.density;
        baseSp = dm.scaledDensity;
        sp = baseSp;
    }

    void setFontScale(float s) {
        fontScale = s;
        sp = baseSp * s;
        invalidate();
    }

    void showSnack(String s) {
        snack = s;
        removeCallbacks(hideSnack);
        postDelayed(hideSnack, 2000);
        invalidate();
    }

    private float softH() {
        return Math.max(28 * d, 15 * sp * 1.9f);
    }

    private float mid(float cy) {
        return cy - (text.ascent() + text.descent()) / 2;
    }

    private void set(Typeface tf, float size, int color) {
        text.setTypeface(tf);
        text.setTextSize(size);
        text.setColor(color);
    }

    private void center(Canvas c, String s, float cx, float base) {
        c.drawText(s, cx - text.measureText(s) / 2, base, text);
    }

    private String fit(String s, float max) {
        if (s == null) return "";
        if (text.measureText(s) <= max) return s;
        while (s.length() > 1 && text.measureText(s + "…") > max) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    @Override
    protected void onDraw(Canvas c) {
        if (t == null) return;
        int w = getWidth(), h = getHeight();
        c.drawColor(t.surface);
        float bottom = h - softH();
        float y = 10 * d;

        // Статус сверху: «Входящий вызов · SIM1».
        set(medium, 13 * sp, ringing ? GREEN : ended ? t.error : t.primary);
        center(c, fit(status, w - 24 * d), w / 2f, mid(y + 8 * d));
        y += 26 * d;

        // Аватар.
        float rad = Math.min(30 * d, (bottom - y) * 0.16f);
        float cy = y + rad + 4 * d;
        fill.setColor(ringing ? GREEN : t.primaryContainer);
        c.drawCircle(w / 2f, cy, rad, fill);
        if (letter) {
            set(medium, rad * 1.05f, ringing ? 0xFFFFFFFF : t.onPrimaryContainer);
            center(c, initial(name), w / 2f, mid(cy));
        } else {
            stroke.setColor(ringing ? 0xFFFFFFFF : t.onPrimaryContainer);
            PhoneView.drawPhone(c, w / 2f, cy, rad / 11f, stroke);
        }
        y = cy + rad + 10 * d;

        // Имя (до двух строк) и номер.
        set(regular, 21 * sp, t.onSurface);
        StaticLayout nl = new StaticLayout(name, text, (int) (w - 24 * d), Layout.Alignment.ALIGN_CENTER, 1f, 0f, false);
        int lines = Math.min(2, nl.getLineCount());
        float nh = nl.getLineBottom(lines - 1);
        c.save();
        c.translate(12 * d, y);
        c.clipRect(0, 0, w - 24 * d, nh);
        nl.draw(c);
        c.restore();
        y += nh + 2 * d;
        String sub = label.isEmpty() ? number : number.isEmpty() ? label : label + " · " + number;
        if (!sub.isEmpty() && !sub.equals(name)) {
            set(regular, 14 * sp, t.onSurfaceVariant);
            center(c, fit(sub, w - 24 * d), w / 2f, y - text.ascent());
            y += text.getFontSpacing();
        }

        // Таймер или состояние.
        y += 6 * d;
        String big;
        if (connect > 0 && !ended && !ringing) big = held ? "На удержании" : Fmt.dur((System.currentTimeMillis() - connect) / 1000);
        else big = "";
        if (!big.isEmpty()) {
            set(light, (held ? 18 : 26) * sp, held ? t.onSurfaceVariant : t.onSurface);
            center(c, big, w / 2f, y - text.ascent());
            y += text.getFontSpacing();
        }

        // Индикаторы.
        StringBuilder chips = new StringBuilder();
        if (speaker) chips.append("Динамик");
        if (muted) chips.append(chips.length() > 0 ? " · " : "").append("Микрофон выкл.");
        if (chips.length() > 0 && !ended) {
            String s = chips.toString();
            set(medium, 13 * sp, t.onSecondaryContainer);
            float cw = text.measureText(s) + 20 * d, ch = 13 * sp * 2f;
            y += 4 * d;
            r.set((w - cw) / 2, y, (w + cw) / 2, y + ch);
            fill.setColor(t.secondaryContainer);
            c.drawRoundRect(r, ch / 2, ch / 2, fill);
            center(c, s, w / 2f, mid(r.centerY()));
            y += ch + 4 * d;
        }
        if (!dtmf.isEmpty()) {
            set(regular, 18 * sp, t.onSurface);
            String s = dtmf;
            while (s.length() > 1 && text.measureText(s) > w - 24 * d) s = s.substring(1);
            center(c, s, w / 2f, y + 4 * d - text.ascent());
        }

        // Второй вызов.
        if (second != null) {
            set(regular, 14 * sp, t.onSurfaceVariant);
            float ch = 14 * sp * 2.4f;
            r.set(10 * d, bottom - ch - 8 * d, w - 10 * d, bottom - 8 * d);
            fill.setColor(t.surfaceContainerHigh);
            c.drawRoundRect(r, 14 * d, 14 * d, fill);
            c.drawText(fit(second, r.width() - 24 * d), r.left + 12 * d, mid(r.centerY()), text);
        }

        if (sheet != null) {
            fill.setColor(t.scrim);
            c.drawRect(0, 0, w, h, fill);
            PhoneView.drawSheet(c, w, h, softH(), sheet, t, d, sp, baseSp, fontScale, fill, stroke, text, regular, medium);
        }
        drawSoftBar(c, w, h);
        if (snack != null) {
            set(regular, 14 * sp, t.surface);
            String s = fit(snack, w - 48 * d);
            float tw = text.measureText(s), ch = 14 * sp * 2.2f, sb = h - softH() - 8 * d;
            r.set((w - tw) / 2 - 16 * d, sb - ch, (w + tw) / 2 + 16 * d, sb);
            fill.setColor(t.onSurface);
            c.drawRoundRect(r, ch / 2, ch / 2, fill);
            c.drawText(s, (w - tw) / 2, mid(r.centerY()), text);
        }
    }

    private void drawSoftBar(Canvas c, int w, int h) {
        float softH = softH(), top = h - softH;
        fill.setColor(t.surfaceContainerHigh);
        c.drawRect(0, top, w, h, fill);
        String l = sheet != null ? "" : left, ce = sheet != null ? "Выбрать" : center, ri = sheet != null ? "Назад" : right;
        set(medium, 15 * sp, t.onSurface);
        float base = mid(top + softH / 2);
        c.drawText(l, 10 * d, base, text);
        text.setColor(sheet != null || ended ? t.onSurface : t.error); // «Отклонить»/«Завершить» — красным
        c.drawText(ri, w - 10 * d - text.measureText(ri), base, text);
        text.setColor(sheet == null && ringing ? GREEN : t.primary);
        c.drawText(ce, (w - text.measureText(ce)) / 2, base, text);
    }

    static String initial(String name) {
        if (name == null) return "#";
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (Character.isLetter(ch)) return String.valueOf(Character.toUpperCase(ch));
        }
        return "#";
    }
}
