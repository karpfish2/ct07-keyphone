package io.github.keyphone;

import java.util.Calendar;

/** Даты и длительности по-русски. */
final class Fmt {
    private static final Calendar A = Calendar.getInstance(), B = Calendar.getInstance();
    static final String[] MONTHS = {"янв", "фев", "мар", "апр", "мая", "июн", "июл", "авг", "сен", "окт", "ноя", "дек"};

    private Fmt() {}

    // A и B общие, а журнал читается в рабочем потоке — поэтому synchronized.
    static synchronized boolean sameDay(long a, long b) {
        A.setTimeInMillis(a);
        B.setTimeInMillis(b);
        return A.get(Calendar.YEAR) == B.get(Calendar.YEAR) && A.get(Calendar.DAY_OF_YEAR) == B.get(Calendar.DAY_OF_YEAR);
    }

    static String two(int v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    static synchronized String hm(long t) {
        A.setTimeInMillis(t);
        return A.get(Calendar.HOUR_OF_DAY) + ":" + two(A.get(Calendar.MINUTE));
    }

    /** Коротко для журнала: «14:05», «Вчера», «3 дек», «03.12.25». */
    static synchronized String when(long t) {
        long now = System.currentTimeMillis();
        if (sameDay(t, now)) return hm(t);
        if (sameDay(t, now - 86_400_000L)) return "Вчера";
        A.setTimeInMillis(t);
        B.setTimeInMillis(now);
        if (A.get(Calendar.YEAR) == B.get(Calendar.YEAR)) return A.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[A.get(Calendar.MONTH)];
        return two(A.get(Calendar.DAY_OF_MONTH)) + "." + two(A.get(Calendar.MONTH) + 1) + "." + two(A.get(Calendar.YEAR) % 100);
    }

    /** Полностью: «Сегодня, 14:05», «3 дек, 9:30». */
    static synchronized String full(long t) {
        long now = System.currentTimeMillis();
        String d;
        if (sameDay(t, now)) d = "Сегодня";
        else if (sameDay(t, now - 86_400_000L)) d = "Вчера";
        else {
            A.setTimeInMillis(t);
            B.setTimeInMillis(now);
            d = A.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[A.get(Calendar.MONTH)]
                    + (A.get(Calendar.YEAR) != B.get(Calendar.YEAR) ? " " + A.get(Calendar.YEAR) : "");
        }
        return d + ", " + hm(t);
    }

    /** Длительность: «0:42», «12:05», «1:02:33». */
    static String dur(long sec) {
        if (sec < 0) sec = 0;
        long h = sec / 3600, m = (sec / 60) % 60, s = sec % 60;
        return h > 0 ? h + ":" + two((int) m) + ":" + two((int) s) : m + ":" + two((int) s);
    }

    /** Для журнала: «42 с», «3 мин 5 с». */
    static String durWords(int sec) {
        if (sec < 60) return sec + " с";
        int m = sec / 60, s = sec % 60;
        if (m < 60) return m + " мин" + (s > 0 ? " " + s + " с" : "");
        return (m / 60) + " ч " + (m % 60) + " мин";
    }
}
