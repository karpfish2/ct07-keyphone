package io.github.keyphone;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CallLog;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.PhoneLookup;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/** Журнал звонков, номера контактов, SIM-аккаунты. Методы с запросами — из рабочего потока. */
final class Calls {
    private Calls() {}

    /** Строка журнала: подряд идущие вызовы одного номера сгруппированы. */
    static final class Entry {
        String number = "", name, label, account;
        long date;
        int duration, type, count = 1, presentation = CallLog.Calls.PRESENTATION_ALLOWED;
        boolean isNew;
        long contactId = -1;
        final List<Long> ids = new ArrayList<>();
        final List<Entry> calls = new ArrayList<>(); // отдельные вызовы группы (для подробностей)
    }

    /** Номер контакта. */
    static final class Num {
        long contactId;
        String name, number, label, key, digits;
    }

    /** Подсказка набора. */
    static final class Sugg {
        String name, number, label;
    }

    /** Ключ для сравнения номеров: последние 9 цифр (8 9xx… и +7 9xx… совпадут). */
    static String key(String number) {
        String d = T9.digitsOf(number);
        return d.length() > 9 ? d.substring(d.length() - 9) : d;
    }

    static List<Num> loadNumbers(ContentResolver cr) {
        List<Num> out = new ArrayList<>();
        Cursor c = cr.query(Phone.CONTENT_URI, new String[]{Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER,
                Phone.TYPE, Phone.LABEL}, null, null, Phone.DISPLAY_NAME + " COLLATE LOCALIZED ASC");
        if (c == null) return out;
        try {
            while (c.moveToNext()) {
                Num n = new Num();
                n.contactId = c.getLong(0);
                n.number = nz(c.getString(2));
                n.name = c.getString(1);
                if (n.name == null || n.name.isEmpty()) n.name = n.number;
                n.label = phoneType(c.isNull(3) ? 0 : c.getInt(3), c.getString(4));
                n.key = T9.key(n.name);
                n.digits = T9.digitsOf(n.number);
                out.add(n);
            }
        } finally {
            c.close();
        }
        return out;
    }

    static HashMap<String, Num> index(List<Num> nums) {
        HashMap<String, Num> m = new HashMap<>();
        for (Num n : nums) {
            String k = key(n.number);
            if (!k.isEmpty() && !m.containsKey(k)) m.put(k, n);
        }
        return m;
    }

    static List<Entry> loadLog(Context ctx, HashMap<String, Num> idx, List<PhoneAccountHandle> accounts) {
        ContentResolver cr = ctx.getContentResolver();
        List<Entry> out = new ArrayList<>();
        Uri uri = CallLog.Calls.CONTENT_URI.buildUpon().appendQueryParameter("limit", "500").build();
        Cursor c;
        try {
            c = cr.query(uri, new String[]{CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.DATE,
                    CallLog.Calls.DURATION, CallLog.Calls.TYPE, CallLog.Calls.CACHED_NAME, CallLog.Calls.NEW,
                    CallLog.Calls.PHONE_ACCOUNT_ID, CallLog.Calls.NUMBER_PRESENTATION}, null, null,
                    CallLog.Calls.DATE + " DESC");
        } catch (SecurityException e) {
            return out;
        }
        if (c == null) return out;
        try {
            Entry last = null;
            while (c.moveToNext()) {
                Entry e = new Entry();
                e.ids.add(c.getLong(0));
                e.number = nz(c.getString(1));
                e.date = c.getLong(2);
                e.duration = c.getInt(3);
                e.type = c.getInt(4);
                e.name = c.getString(5);
                e.isNew = c.getInt(6) != 0 && e.type == CallLog.Calls.MISSED_TYPE;
                e.account = simLabel(accounts, c.getString(7));
                e.presentation = c.getInt(8);
                Num n = idx.get(key(e.number));
                if (n != null) { e.name = n.name; e.label = n.label; e.contactId = n.contactId; }
                else if (e.name != null && e.name.isEmpty()) e.name = null;
                if (last != null && sameNumber(last, e) && Fmt.sameDay(last.date, e.date)
                        && (last.type == CallLog.Calls.MISSED_TYPE) == (e.type == CallLog.Calls.MISSED_TYPE)) {
                    last.count++;
                    last.ids.add(e.ids.get(0));
                    last.calls.add(e);
                    last.isNew |= e.isNew;
                    continue;
                }
                e.calls.add(copyOf(e));
                out.add(e);
                last = e;
            }
        } finally {
            c.close();
        }
        return out;
    }

    private static Entry copyOf(Entry e) {
        Entry x = new Entry();
        x.number = e.number; x.name = e.name; x.label = e.label; x.account = e.account; x.date = e.date;
        x.duration = e.duration; x.type = e.type; x.isNew = e.isNew; x.contactId = e.contactId;
        x.ids.addAll(e.ids);
        return x;
    }

    private static boolean sameNumber(Entry a, Entry b) {
        if (a.presentation != CallLog.Calls.PRESENTATION_ALLOWED || b.presentation != CallLog.Calls.PRESENTATION_ALLOWED) {
            return a.presentation == b.presentation;
        }
        return key(a.number).equals(key(b.number)) && !key(a.number).isEmpty();
    }

    /** Подсказки по набранным цифрам: контакты (T9 по имени, номер) и номера из журнала. */
    static List<Sugg> suggest(List<Num> nums, List<Entry> log, String q, int max) {
        List<Sugg> s3 = new ArrayList<>(), s2 = new ArrayList<>(), s1 = new ArrayList<>();
        String qd = T9.digitsOf(q);
        if (qd.isEmpty()) return s3;
        HashSet<String> seen = new HashSet<>();
        for (Num n : nums) {
            int m = T9.match(n.key, n.digits, qd); // номер совпадает только с 2 цифр (одна «8» — почти все)
            if (m == 0) continue;
            String k = key(n.number);
            if (!seen.add(k + "|" + n.contactId)) continue;
            Sugg s = new Sugg();
            s.name = n.name;
            s.number = n.number;
            s.label = n.label;
            (m == 3 ? s3 : m == 2 ? s2 : s1).add(s);
        }
        HashSet<String> keys = new HashSet<>();
        for (Num n : nums) keys.add(key(n.number));
        for (Entry e : log) {
            String k = key(e.number);
            if (qd.length() < 2 || keys.contains(k) || !T9.digitsOf(e.number).contains(qd) || !keys.add(k)) continue;
            Sugg s = new Sugg();
            s.number = e.number;
            s1.add(s);
        }
        List<Sugg> out = new ArrayList<>(s3);
        out.addAll(s2);
        out.addAll(s1);
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    /** Имя по номеру (для экрана разговора). */
    static String[] lookup(ContentResolver cr, String number) {
        if (number == null || number.isEmpty()) return null;
        Cursor c = null;
        try {
            c = cr.query(Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)),
                    new String[]{PhoneLookup.DISPLAY_NAME, PhoneLookup.TYPE, PhoneLookup.LABEL, PhoneLookup._ID},
                    null, null, null);
            if (c != null && c.moveToFirst()) {
                return new String[]{c.getString(0), phoneType(c.isNull(1) ? 0 : c.getInt(1), c.getString(2)),
                        String.valueOf(c.getLong(3))};
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    static void markRead(ContentResolver cr) {
        try {
            ContentValues v = new ContentValues();
            v.put(CallLog.Calls.NEW, 0);
            v.put(CallLog.Calls.IS_READ, 1);
            cr.update(CallLog.Calls.CONTENT_URI, v, CallLog.Calls.NEW + "=1 AND " + CallLog.Calls.TYPE + "="
                    + CallLog.Calls.MISSED_TYPE, null);
        } catch (Exception ignored) {
        }
    }

    static boolean delete(ContentResolver cr, List<Long> ids) {
        if (ids.isEmpty()) return false;
        StringBuilder sb = new StringBuilder(CallLog.Calls._ID + " IN (");
        for (int k = 0; k < ids.size(); k++) sb.append(k == 0 ? "" : ",").append(ids.get(k));
        sb.append(')');
        try {
            return cr.delete(CallLog.Calls.CONTENT_URI, sb.toString(), null) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    static boolean clear(ContentResolver cr) {
        try {
            cr.delete(CallLog.Calls.CONTENT_URI, null, null);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------- SIM ----------------

    static List<PhoneAccountHandle> accounts(Context ctx) {
        try {
            TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
            List<PhoneAccountHandle> l = tm.getCallCapablePhoneAccounts();
            return l != null ? l : new ArrayList<PhoneAccountHandle>();
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    /** «SIM1»/«SIM2» по id аккаунта из журнала; null, если SIM одна. */
    static String simLabel(List<PhoneAccountHandle> accounts, String id) {
        if (accounts.size() < 2 || id == null) return null;
        for (int k = 0; k < accounts.size(); k++) if (id.equals(accounts.get(k).getId())) return "SIM" + (k + 1);
        return null;
    }

    static String accountName(Context ctx, List<PhoneAccountHandle> accounts, int k) {
        String n = "SIM" + (k + 1);
        try {
            TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
            PhoneAccount a = tm.getPhoneAccount(accounts.get(k));
            if (a != null && a.getLabel() != null && a.getLabel().length() > 0) n = n + " · " + a.getLabel();
        } catch (Exception ignored) {
        }
        return n;
    }

    static String phoneType(int type, String label) {
        switch (type) {
            case Phone.TYPE_MOBILE: return "Мобильный";
            case Phone.TYPE_HOME: return "Домашний";
            case Phone.TYPE_WORK: return "Рабочий";
            case Phone.TYPE_MAIN: return "Основной";
            case Phone.TYPE_WORK_MOBILE: return "Рабочий мобильный";
            case Phone.TYPE_CUSTOM: return label != null && !label.isEmpty() ? label : "Телефон";
            default: return "Телефон";
        }
    }

    static String nz(String s) {
        return s == null ? "" : s;
    }
}
