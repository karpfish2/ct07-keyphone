package io.github.keyphone;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.provider.CallLog;
import android.text.TextPaint;
import android.util.DisplayMetrics;
import android.view.View;

import java.util.Collections;
import java.util.List;

/**
 * Весь экран «Телефона» — один View: журнал, набор номера с подсказками, подробности по номеру;
 * поверх — панель-список, бар софт-клавиш, всплывашка. Состояние меняет PhoneActivity.
 */
final class PhoneView extends View {
    static final int LOG = 0, DIAL = 1, DETAIL = 2;
    static final int GREEN = 0xFF34A853;
    private static final int[] AVATAR = {0xFF4F6BED, 0xFF0B8043, 0xFFD93025, 0xFFE37400, 0xFF8E44AD, 0xFF00897B,
            0xFFC2185B, 0xFF5D4037};

    /** Выдвижная панель-список. */
    static final class Sheet {
        String title;
        String[] main = new String[0], value;
        boolean[] adjust;
        int[] ids;
        int sel, top, kind;

        int size() {
            return main.length;
        }
    }

    ThemeColors t;
    int screen, tab;            // tab: 0 — все, 1 — пропущенные
    List<Calls.Entry> shown = Collections.emptyList();
    boolean loaded, noAccess;
    int sel;
    String number = "", numberName;
    List<Calls.Sugg> sugg = Collections.emptyList();
    int suggSel = -1;
    Calls.Entry det;
    int detSel;
    Sheet sheet;
    String banner;              // «идёт вызов» — вернуться зелёной

    final float d;
    float sp;
    private final float baseSp;
    private float fontScale = 1f;
    private String snack;
    private float listTop;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final RectF r = new RectF();
    private static final Path P = new Path();

    private final Runnable hideSnack = new Runnable() {
        @Override
        public void run() {
            snack = null;
            invalidate();
        }
    };

    PhoneView(Context c) {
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
        postDelayed(hideSnack, 2400);
        invalidate();
    }

    void resetScroll() {
        listTop = 0;
    }

    int pageRows() {
        return Math.max(1, (int) ((getHeight() - softH() - headH()) / rowH()));
    }

    // ---------------- размеры и текст ----------------

    float softH() {
        return Math.max(28 * d, 15 * sp * 1.9f);
    }

    float headH() {
        return Math.max(32 * d, 15 * sp * 2.2f);
    }

    float rowH() {
        return Math.max(40 * d, (16 + 13) * sp * 1.45f);
    }

    private float bannerH() {
        return banner == null ? 0 : Math.max(26 * d, 14 * sp * 2f);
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
        return fit(text, s, max);
    }

    private static String fit(TextPaint text, String s, float max) {
        if (s == null) return "";
        if (text.measureText(s) <= max) return s;
        while (s.length() > 1 && text.measureText(s + "…") > max) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    static String initial(String name) {
        if (name == null) return "#";
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (Character.isLetter(ch)) return String.valueOf(Character.toUpperCase(ch));
        }
        return "#";
    }

    static int avatarColor(String name) {
        int h = name == null ? 0 : name.hashCode();
        return AVATAR[((h % AVATAR.length) + AVATAR.length) % AVATAR.length];
    }

    static String who(Calls.Entry e) {
        if (e.presentation == CallLog.Calls.PRESENTATION_RESTRICTED) return "Скрытый номер";
        if (e.presentation != CallLog.Calls.PRESENTATION_ALLOWED || e.number.isEmpty()) return "Неизвестный";
        return e.name != null ? e.name : e.number;
    }

    // ---------------- отрисовка ----------------

    @Override
    protected void onDraw(Canvas c) {
        if (t == null) return;
        int w = getWidth(), h = getHeight();
        c.drawColor(t.surface);
        float bottom = h - softH();
        if (screen == DETAIL && det == null) screen = LOG;
        float top = 0;
        if (banner != null && !noAccess) {
            float bh = bannerH();
            r.set(6 * d, 3 * d, w - 6 * d, bh);
            fill.setColor(GREEN);
            c.drawRoundRect(r, (bh - 3 * d) / 2, (bh - 3 * d) / 2, fill);
            set(medium, 14 * sp, 0xFFFFFFFF);
            c.drawText(fit(banner, w - 28 * d), 14 * d, mid(r.centerY()), text);
            top = bh + 2 * d;
        }
        if (noAccess) {
            set(regular, 15 * sp, t.onSurfaceVariant);
            center(c, "Нет доступа к журналу звонков", w / 2f, mid(bottom * 0.4f));
            center(c, "OK — разрешить", w / 2f, mid(bottom * 0.4f) + text.getFontSpacing() * 1.4f);
        } else {
            switch (screen) {
                case LOG: drawLog(c, w, top, bottom); break;
                case DIAL: drawDial(c, w, top, bottom); break;
                default: drawDetail(c, w, top, bottom);
            }
        }
        if (sheet != null) {
            fill.setColor(t.scrim);
            c.drawRect(0, 0, w, h, fill);
            drawSheet(c, w, h, softH(), sheet, t, d, sp, baseSp, fontScale, fill, stroke, text, regular, medium);
        }
        drawSoftBar(c, w, h);
        if (snack != null) drawSnack(c, w, h);
    }

    // ---------------- журнал ----------------

    private void drawLog(Canvas c, int w, float top, float bottom) {
        float hh = headH();
        // Вкладки «Все · Пропущенные».
        String[] tabs = {"Все", "Пропущенные"};
        float x = 10 * d, cy = top + hh / 2;
        for (int k = 0; k < 2; k++) {
            boolean on = k == tab;
            set(medium, 14 * sp, on ? t.onSecondaryContainer : t.onSurfaceVariant);
            float tw = text.measureText(tabs[k]) + 20 * d, ch = 14 * sp * 2f;
            r.set(x, cy - ch / 2, x + tw, cy + ch / 2);
            if (on) {
                fill.setColor(t.secondaryContainer);
                c.drawRoundRect(r, ch / 2, ch / 2, fill);
            }
            c.drawText(tabs[k], x + 10 * d, mid(cy), text);
            x += tw + 4 * d;
        }
        float y0 = top + hh;
        if (!loaded) {
            set(regular, 15 * sp, t.onSurfaceVariant);
            center(c, "Загрузка…", w / 2f, mid((y0 + bottom) / 2));
            return;
        }
        int n = shown.size();
        if (n == 0) {
            set(regular, 15 * sp, t.onSurfaceVariant);
            center(c, tab == 1 ? "Пропущенных нет" : "Журнал пуст", w / 2f, mid((y0 + bottom) / 2 - 10 * d));
            set(regular, 13 * sp, t.onSurfaceVariant);
            center(c, "Наберите номер цифрами", w / 2f, mid((y0 + bottom) / 2 + 12 * d));
            return;
        }
        float rh = rowH(), view = bottom - y0;
        if (sel >= n) sel = n - 1;
        scrollTo(sel * rh, rh, view);
        c.save();
        c.clipRect(0, y0, w, bottom);
        float y = y0 - listTop;
        for (int i = 0; i < n; i++, y += rh) {
            if (y + rh < y0 || y > bottom) continue;
            Calls.Entry e = shown.get(i);
            boolean s = i == sel;
            if (s) {
                fill.setColor(t.primaryContainer);
                r.set(6 * d, y + 1.5f * d, w - 6 * d, y + rh - 1.5f * d);
                c.drawRoundRect(r, 14 * d, 14 * d, fill);
            }
            int fg = s ? t.onPrimaryContainer : t.onSurface, fgv = s ? t.onPrimaryContainer : t.onSurfaceVariant;
            boolean missed = e.type == CallLog.Calls.MISSED_TYPE || e.type == 5 /* REJECTED */;
            float rcy = y + rh / 2;
            drawType(c, e.type, 20 * d, rcy, 0.75f * d, s ? t.onPrimaryContainer : missed ? t.error : t.primary);
            float tx = 38 * d;
            set(regular, 13 * sp, fgv);
            String when = Fmt.when(e.date);
            float ww = text.measureText(when);
            c.drawText(when, w - 14 * d - ww, rcy - 1.5f * d, text);
            float right = w - 14 * d - ww - 8 * d;
            String name = who(e) + (e.count > 1 ? " (" + e.count + ")" : "");
            set(medium, 16 * sp, missed && !s ? t.error : fg);
            c.drawText(fit(name, right - tx), tx, rcy - 1.5f * d, text);
            String sub = e.name != null ? (e.label != null ? e.label : e.number) : typeName(e.type);
            if (e.account != null) sub = e.account + " · " + sub;
            set(regular, 13 * sp, fgv);
            c.drawText(fit(sub, w - 14 * d - tx), tx, rcy + 1.5f * d - text.ascent(), text);
            if (e.isNew) {
                fill.setColor(t.error);
                c.drawCircle(w - 10 * d, rcy + 8 * d, 3 * d, fill);
            }
        }
        c.restore();
        drawScrollbar(c, w, y0, view, n * rh);
    }

    private void scrollTo(float selTop, float selH, float view) {
        if (selTop - listTop < 0) listTop = selTop;
        if (selTop + selH - listTop > view) listTop = selTop + selH - view;
        if (listTop < 0) listTop = 0;
    }

    private void drawScrollbar(Canvas c, int w, float y0, float view, float total) {
        if (total <= view) return;
        float th = Math.max(12 * d, view * view / total), ty = y0 + (view - th) * listTop / (total - view);
        fill.setColor(t.outlineVariant);
        r.set(w - 3.5f * d, ty, w - 1 * d, ty + th);
        c.drawRoundRect(r, 1.5f * d, 1.5f * d, fill);
    }

    static String typeName(int type) {
        switch (type) {
            case CallLog.Calls.INCOMING_TYPE: return "Входящий";
            case CallLog.Calls.OUTGOING_TYPE: return "Исходящий";
            case CallLog.Calls.MISSED_TYPE: return "Пропущенный";
            case 5: return "Отклонённый";
            case 6: return "Заблокирован";
            case CallLog.Calls.VOICEMAIL_TYPE: return "Голосовая почта";
            default: return "Вызов";
        }
    }

    /** Стрелка типа вызова: входящий ↙, исходящий ↗, пропущенный ↙ с изломом. */
    private void drawType(Canvas c, int type, float cx, float cy, float u, int color) {
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.8f * u);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setColor(color);
        P.reset();
        if (type == CallLog.Calls.OUTGOING_TYPE) {
            P.moveTo(cx - 6 * u, cy + 6 * u);
            P.lineTo(cx + 6 * u, cy - 6 * u);
            P.moveTo(cx - 1 * u, cy - 6 * u);
            P.lineTo(cx + 6 * u, cy - 6 * u);
            P.lineTo(cx + 6 * u, cy + 1 * u);
        } else if (type == CallLog.Calls.MISSED_TYPE || type == 5) {
            P.moveTo(cx - 8 * u, cy - 5 * u);
            P.lineTo(cx, cy + 3 * u);
            P.lineTo(cx + 7 * u, cy - 4 * u);
            P.moveTo(cx - 8 * u, cy + 1 * u);
            P.lineTo(cx - 8 * u, cy - 5 * u);
            P.lineTo(cx - 2 * u, cy - 5 * u);
        } else {
            P.moveTo(cx + 6 * u, cy - 6 * u);
            P.lineTo(cx - 6 * u, cy + 6 * u);
            P.moveTo(cx - 6 * u, cy - 1 * u);
            P.lineTo(cx - 6 * u, cy + 6 * u);
            P.lineTo(cx + 1 * u, cy + 6 * u);
        }
        c.drawPath(P, stroke);
    }

    /** Трубка (контур), поле ±10u. */
    static void drawPhone(Canvas c, float cx, float cy, float u, Paint s) {
        s.setStyle(Paint.Style.STROKE);
        s.setStrokeWidth(1.8f * u);
        s.setStrokeCap(Paint.Cap.ROUND);
        s.setStrokeJoin(Paint.Join.ROUND);
        P.reset();
        P.moveTo(cx - 6.5f * u, cy - 8 * u);
        P.lineTo(cx - 3 * u, cy - 8 * u);
        P.lineTo(cx - 1.5f * u, cy - 4 * u);
        P.lineTo(cx - 3.5f * u, cy - 2.5f * u);
        P.cubicTo(cx - 2.5f * u, cy + 0.5f * u, cx - 0.5f * u, cy + 2.5f * u, cx + 2.5f * u, cy + 3.5f * u);
        P.lineTo(cx + 4 * u, cy + 1.5f * u);
        P.lineTo(cx + 8 * u, cy + 3 * u);
        P.lineTo(cx + 8 * u, cy + 6.5f * u);
        P.cubicTo(cx + 8 * u, cy + 7.5f * u, cx + 7 * u, cy + 8.5f * u, cx + 6 * u, cy + 8.3f * u);
        P.cubicTo(cx - 1.5f * u, cy + 7.5f * u, cx - 7.5f * u, cy + 1.5f * u, cx - 8.3f * u, cy - 6 * u);
        P.cubicTo(cx - 8.5f * u, cy - 7 * u, cx - 7.5f * u, cy - 8 * u, cx - 6.5f * u, cy - 8 * u);
        c.drawPath(P, s);
    }

    // ---------------- набор ----------------

    private void drawDial(Canvas c, int w, float top, float bottom) {
        float pad = 12 * d, maxW = w - 2 * pad;
        // Номер — крупно; не влезает — мельче, потом показываем конец.
        float size = 32 * sp;
        set(light, size, t.onSurface);
        while (size > 20 * sp && text.measureText(number) > maxW) {
            size -= 2 * sp;
            text.setTextSize(size);
        }
        String shownNum = number;
        if (text.measureText(shownNum) > maxW) {
            while (shownNum.length() > 1 && text.measureText("…" + shownNum) > maxW) shownNum = shownNum.substring(1);
            shownNum = "…" + shownNum;
        }
        float numH = 32 * sp * 1.5f;
        float y = top + 4 * d;
        if (number.isEmpty()) {
            set(regular, 16 * sp, t.onSurfaceVariant);
            center(c, "Наберите номер", w / 2f, mid(y + numH / 2));
        } else {
            center(c, shownNum, w / 2f, mid(y + numH / 2));
            // курсор
            float tw = text.measureText(shownNum);
            fill.setColor(t.primary);
            c.drawRect(w / 2f + tw / 2 + 2 * d, y + numH * 0.25f, w / 2f + tw / 2 + 3.5f * d, y + numH * 0.75f, fill);
        }
        y += numH;
        if (numberName != null) {
            set(medium, 15 * sp, t.primary);
            center(c, fit(numberName, maxW), w / 2f, mid(y + 8 * d));
            y += 18 * d;
        }
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1, d));
        stroke.setColor(t.outlineVariant);
        c.drawLine(pad, y + 3 * d, w - pad, y + 3 * d, stroke);
        y += 6 * d;
        int n = sugg.size();
        if (n == 0) {
            if (!number.isEmpty()) {
                set(regular, 13 * sp, t.onSurfaceVariant);
                center(c, "Зелёная — позвонить", w / 2f, mid(y + 16 * d));
            }
            return;
        }
        float rh = rowH(), view = bottom - y;
        if (suggSel >= 0) scrollTo(suggSel * rh, rh, view);
        else listTop = 0;
        c.save();
        c.clipRect(0, y, w, bottom);
        float yy = y - listTop;
        for (int i = 0; i < n; i++, yy += rh) {
            if (yy + rh < y || yy > bottom) continue;
            Calls.Sugg s = sugg.get(i);
            boolean on = i == suggSel;
            if (on) {
                fill.setColor(t.primaryContainer);
                r.set(6 * d, yy + 1.5f * d, w - 6 * d, yy + rh - 1.5f * d);
                c.drawRoundRect(r, 14 * d, 14 * d, fill);
            }
            int fg = on ? t.onPrimaryContainer : t.onSurface, fgv = on ? t.onPrimaryContainer : t.onSurfaceVariant;
            float ar = Math.min(rh * 0.34f, 15 * d), ax = 14 * d + ar, cy = yy + rh / 2, tx = ax + ar + 10 * d;
            if (s.name != null) {
                fill.setColor(avatarColor(s.name));
                c.drawCircle(ax, cy, ar, fill);
                set(medium, ar * 1.05f, 0xFFFFFFFF);
                center(c, initial(s.name), ax, mid(cy));
                set(medium, 16 * sp, fg);
                c.drawText(fit(s.name, w - 14 * d - tx), tx, cy - 1.5f * d, text);
                set(regular, 13 * sp, fgv);
                c.drawText(fit((s.label != null ? s.label + " · " : "") + s.number, w - 14 * d - tx), tx,
                        cy + 1.5f * d - text.ascent(), text);
            } else {
                fill.setColor(t.surfaceContainerHigh);
                c.drawCircle(ax, cy, ar, fill);
                stroke.setColor(t.onSurfaceVariant);
                drawPhone(c, ax, cy, ar / 13f, stroke);
                set(medium, 16 * sp, fg);
                c.drawText(fit(s.number, w - 14 * d - tx), tx, mid(cy), text);
            }
        }
        c.restore();
    }

    // ---------------- подробности ----------------

    private void drawDetail(Canvas c, int w, float top, float bottom) {
        Calls.Entry e = det;
        float rad = 20 * d, ax = 14 * d + rad, hh = 2 * rad + 14 * d, cy = top + hh / 2;
        String who = who(e);
        if (e.name != null) {
            fill.setColor(avatarColor(e.name));
            c.drawCircle(ax, cy, rad, fill);
            set(medium, rad * 1.05f, 0xFFFFFFFF);
            center(c, initial(e.name), ax, mid(cy));
        } else {
            fill.setColor(t.surfaceContainerHigh);
            c.drawCircle(ax, cy, rad, fill);
            stroke.setColor(t.onSurfaceVariant);
            drawPhone(c, ax, cy, rad / 12f, stroke);
        }
        float tx = ax + rad + 12 * d, tw = w - tx - 12 * d;
        set(medium, 18 * sp, t.onSurface);
        c.drawText(fit(who, tw), tx, cy - 2 * d, text);
        set(regular, 14 * sp, t.onSurfaceVariant);
        String sub = e.name != null ? (e.label != null ? e.label + " · " : "") + e.number : "Нет в контактах";
        c.drawText(fit(sub, tw), tx, cy + 2 * d - text.ascent(), text);
        float y0 = top + hh;
        int n = e.calls.size();
        float rh = Math.max(36 * d, (15 + 12) * sp * 1.4f), view = bottom - y0;
        if (detSel >= n) detSel = n - 1;
        scrollTo(detSel * rh, rh, view);
        c.save();
        c.clipRect(0, y0, w, bottom);
        float y = y0 - listTop;
        for (int i = 0; i < n; i++, y += rh) {
            if (y + rh < y0 || y > bottom) continue;
            Calls.Entry k = e.calls.get(i);
            boolean s = i == detSel;
            if (s) {
                fill.setColor(t.surfaceContainerHigh);
                r.set(6 * d, y + 1.5f * d, w - 6 * d, y + rh - 1.5f * d);
                c.drawRoundRect(r, 12 * d, 12 * d, fill);
            }
            boolean missed = k.type == CallLog.Calls.MISSED_TYPE || k.type == 5;
            float rcy = y + rh / 2;
            drawType(c, k.type, 20 * d, rcy, 0.7f * d, missed ? t.error : t.primary);
            set(regular, 15 * sp, t.onSurface);
            c.drawText(fit(Fmt.full(k.date), w - 50 * d), 38 * d, rcy - 1 * d, text);
            String info = missed ? typeName(k.type) : typeName(k.type) + " · " + Fmt.durWords(k.duration);
            if (k.account != null) info = k.account + " · " + info;
            set(regular, 12 * sp, missed ? t.error : t.onSurfaceVariant);
            c.drawText(fit(info, w - 50 * d), 38 * d, rcy + 1 * d - text.ascent(), text);
        }
        c.restore();
        drawScrollbar(c, w, y0, view, n * rh);
    }

    // ---------------- бар, панель, всплывашка ----------------

    private void drawSoftBar(Canvas c, int w, int h) {
        float softH = softH(), top = h - softH;
        boolean raised = sheet != null || screen == DIAL;
        fill.setColor(raised ? t.surfaceContainerHigh : t.surface);
        c.drawRect(0, top, w, h, fill);
        String left, center, right;
        boolean call = false;
        if (sheet != null) {
            left = ""; center = sheet.size() > 0 ? "Выбрать" : ""; right = "Назад";
        } else if (noAccess) {
            left = ""; center = "Разрешить"; right = "Выход";
        } else if (screen == DIAL) {
            left = "Меню"; center = "Вызов"; right = number.isEmpty() ? "Назад" : "Стереть";
            call = true;
        } else if (screen == DETAIL) {
            left = "Меню"; center = "Вызов"; right = "Назад";
            call = true;
        } else {
            left = "Меню"; center = shown.isEmpty() ? "" : "Подробно"; right = "Выход";
        }
        set(medium, 15 * sp, t.onSurface);
        float base = mid(top + softH / 2);
        c.drawText(left, 10 * d, base, text);
        c.drawText(right, w - 10 * d - text.measureText(right), base, text);
        text.setColor(call ? GREEN : t.primary);
        c.drawText(center, (w - text.measureText(center)) / 2, base, text);
    }

    static void drawSheet(Canvas c, int w, int h, float softH, Sheet s, ThemeColors t, float d, float sp, float baseSp,
                          float fontScale, Paint fill, Paint stroke, TextPaint text, Typeface regular, Typeface medium) {
        RectF r = new RectF();
        float rowH = 34 * sp / baseSp * d;
        float titleH = 40 * d * fontScale;
        float bottom = h - softH;
        float maxList = h * 0.82f - softH - titleH;
        int visible = Math.max(1, (int) (maxList / rowH));
        int rows = Math.min(visible, Math.max(1, s.size()));
        if (s.sel < s.top) s.top = s.sel;
        if (s.sel >= s.top + visible) s.top = s.sel - visible + 1;
        float top = bottom - titleH - rows * rowH - 8 * d;
        float rad = 24 * d;
        fill.setColor(t.surfaceContainerHigh);
        r.set(0, top, w, bottom + rad);
        c.drawRoundRect(r, rad, rad, fill);
        text.setTypeface(medium);
        text.setTextSize(17 * sp);
        text.setColor(t.onSurface);
        float tb = top + titleH / 2 - (text.ascent() + text.descent()) / 2 + 2 * d;
        c.drawText(fit(text, s.title, w - 70 * d), 20 * d, tb, text);
        if (s.size() > visible) {
            text.setTypeface(regular);
            text.setTextSize(13 * sp);
            text.setColor(t.onSurfaceVariant);
            String pos = (s.sel + 1) + "/" + s.size();
            c.drawText(pos, w - 20 * d - text.measureText(pos), tb, text);
        }
        float y = top + titleH;
        for (int k = s.top; k < Math.min(s.size(), s.top + visible); k++, y += rowH) {
            boolean sel = k == s.sel;
            if (sel) {
                fill.setColor(t.primaryContainer);
                r.set(8 * d, y + 2 * d, w - 8 * d, y + rowH - 2 * d);
                c.drawRoundRect(r, (rowH - 4 * d) / 2, (rowH - 4 * d) / 2, fill);
            }
            float left = 20 * d, right = w - 20 * d;
            String val = s.value != null ? s.value[k] : null;
            if (val != null) {
                if (sel && s.adjust != null && s.adjust[k]) val = "‹ " + val + " ›";
                text.setTypeface(regular);
                text.setTextSize(15 * sp);
                text.setColor(sel ? t.onPrimaryContainer : t.onSurfaceVariant);
                float vw = Math.min(text.measureText(val), (right - left) * 0.55f);
                float cy = y + rowH / 2 - (text.ascent() + text.descent()) / 2;
                c.drawText(fit(text, val, vw + 1), right - vw, cy, text);
                right -= vw + 8 * d;
            }
            text.setTypeface(sel ? medium : regular);
            text.setTextSize(16 * sp);
            text.setColor(sel ? t.onPrimaryContainer : t.onSurface);
            float cy = y + rowH / 2 - (text.ascent() + text.descent()) / 2;
            c.drawText(fit(text, s.main[k], right - left), left, cy, text);
        }
    }

    private void drawSnack(Canvas c, int w, int h) {
        set(regular, 14 * sp, t.surface);
        String s = fit(snack, w - 48 * d);
        float tw = text.measureText(s);
        float ch = 14 * sp * 2.2f;
        float bottom = h - softH() - 8 * d;
        r.set((w - tw) / 2 - 16 * d, bottom - ch, (w + tw) / 2 + 16 * d, bottom);
        fill.setColor(t.onSurface);
        c.drawRoundRect(r, ch / 2, ch / 2, fill);
        c.drawText(s, (w - tw) / 2, mid(r.centerY()), text);
    }
}
