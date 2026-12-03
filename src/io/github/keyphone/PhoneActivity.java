package io.github.keyphone;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/**
 * «Телефон» для кнопочного CT07: журнал вызовов и набор номера.
 * Журнал: ↑/↓, ←/→ — вкладки, OK — подробности, зелёная — вызов, долгое OK — действия, цифры — набор.
 * Набор: цифры, * #, долгое 0 — «+», долгая 2–9 — быстрый набор, долгая 1 — голосовая почта,
 * ↑/↓ — подсказки, зелёная/OK — вызов, правая — стереть (удержание — всё).
 */
public final class PhoneActivity extends Activity {
    private static final int SHEET_MENU = 1, SHEET_ENTRY = 2, SHEET_SIM = 3, SHEET_SPEED = 4, SHEET_SPEED_ITEM = 5,
            SHEET_CLEAR = 6, SHEET_DIAL_MENU = 7, SHEET_INFO = 8;
    private static final int M_CONTACTS = 0, M_SPEED = 1, M_SIM = 2, M_DEFAULT = 3, M_CLEAR = 4, M_COLOR = 5,
            M_THEME = 6, M_FONT = 7, M_EXIT = 8;
    private static final int A_CALL = 20, A_SMS = 21, A_EDIT = 22, A_OPEN = 23, A_SAVE = 24, A_DELETE = 25,
            A_CLEAR = 26, A_YES = 27, A_NO = 28, A_PAUSE = 29, A_WAIT = 30, A_CHANGE = 31, A_REMOVE = 32;
    private static final int REQ_PERM = 1, REQ_SPEED = 2;
    static final String CONTACTS_PKG = "io.github.keycontacts";

    private PhoneView view;
    private Prefs prefs;
    private HandlerThread worker;
    private Handler wh;
    private final Handler h = new Handler();

    private List<Calls.Num> nums = Collections.emptyList();
    private HashMap<String, Calls.Num> idx = new HashMap<>();
    private List<Calls.Entry> log = Collections.emptyList();
    private List<PhoneAccountHandle> accounts = Collections.emptyList();
    private int downCode = -1;
    private boolean okDown, asked, backLong, longDigit;
    private Calls.Entry sheetEntry;
    private String pendingNumber;
    private int speedDigit = -1;

    private final ContentObserver mouseObserver = new ContentObserver(new Handler()) {
        @Override
        public void onChange(boolean self) {
            MouseMode.removeSelf(PhoneActivity.this);
        }
    };

    private final Runnable reloadRun = new Runnable() {
        @Override
        public void run() {
            reload();
        }
    };

    private final ContentObserver dataObserver = new ContentObserver(new Handler()) {
        @Override
        public void onChange(boolean self) {
            h.removeCallbacks(reloadRun);
            h.postDelayed(reloadRun, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        prefs = new Prefs(this);
        view = new PhoneView(this);
        view.setFocusable(false);
        view.setFontScale(Prefs.FONT[prefs.font]);
        setContentView(view);
        worker = new HandlerThread("phone-io");
        worker.start();
        wh = new Handler(worker.getLooper());
        applyTheme();
        view.noAccess = !hasAccess();
        handleIntent(getIntent(), true);
    }

    @Override
    protected void onDestroy() {
        worker.quit();
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handleIntent(i, false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        MouseMode.removeSelf(this);
        ContentResolver cr = getContentResolver();
        cr.registerContentObserver(MouseMode.URI, false, mouseObserver);
        view.noAccess = !hasAccess();
        if (view.noAccess) {
            if (!asked) { asked = true; askAccess(); }
        } else {
            cr.registerContentObserver(CallLog.Calls.CONTENT_URI, true, dataObserver);
            cr.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, dataObserver);
            reload();
            if (view.screen == PhoneView.LOG) clearMissed();
        }
        updateBanner();
        view.invalidate();
    }

    @Override
    protected void onPause() {
        super.onPause();
        getContentResolver().unregisterContentObserver(mouseObserver);
        getContentResolver().unregisterContentObserver(dataObserver);
        h.removeCallbacks(reloadRun);
    }

    // ---------------- доступ ----------------

    private boolean hasAccess() {
        return checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED;
    }

    private void askAccess() {
        requestPermissions(new String[]{Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG,
                Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS,
                Manifest.permission.READ_PHONE_STATE}, REQ_PERM);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        view.noAccess = !hasAccess();
        if (!view.noAccess) reload();
        view.invalidate();
    }

    // ---------------- интенты ----------------

    private void handleIntent(Intent i, boolean fresh) {
        if (i == null) return;
        String a = i.getAction();
        Uri data = i.getData();
        view.sheet = null;
        if ((Intent.ACTION_DIAL.equals(a) || Intent.ACTION_VIEW.equals(a)) && data != null && "tel".equals(data.getScheme())) {
            openDial(data.getSchemeSpecificPart());
        } else if (Intent.ACTION_DIAL.equals(a) || "com.android.phone.action.TOUCH_DIALER".equals(a)) {
            openDial("");
        } else if (Intent.ACTION_VIEW.equals(a) || "com.android.phone.action.RECENT_CALLS".equals(a)) {
            showLog(1); // уведомление о пропущенном → вкладка «Пропущенные»
        } else if (Intent.ACTION_CALL_BUTTON.equals(a)) {
            showLog(0); // зелёная с главного экрана — журнал, как на кнопочных телефонах
        } else if (!fresh) {
            if (view.screen != PhoneView.DIAL || view.number.isEmpty()) showLog(view.tab);
        }
        view.invalidate();
    }

    private void openDial(String number) {
        view.screen = PhoneView.DIAL;
        view.number = number == null ? "" : number;
        view.suggSel = -1;
        view.resetScroll();
        numberChanged();
    }

    private void showLog(int tab) {
        view.screen = PhoneView.LOG;
        view.tab = tab;
        view.sel = 0;
        view.resetScroll();
        applyTab();
        clearMissed();
    }

    // ---------------- данные ----------------

    private void applyTheme() {
        ThemeColors t = prefs.theme();
        view.t = t;
        Window w = getWindow();
        w.setStatusBarColor(t.surface);
        w.setNavigationBarColor(t.surface);
        w.getDecorView().setSystemUiVisibility(prefs.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        view.invalidate();
    }

    private void reload() {
        if (view.noAccess) return;
        wh.post(new Runnable() {
            @Override
            public void run() {
                final List<PhoneAccountHandle> acc = Calls.accounts(PhoneActivity.this);
                List<Calls.Num> n = new ArrayList<>();
                try {
                    n = Calls.loadNumbers(getContentResolver());
                } catch (Exception ignored) {
                }
                final List<Calls.Num> fn = n;
                final HashMap<String, Calls.Num> fi = Calls.index(n);
                final List<Calls.Entry> l = Calls.loadLog(PhoneActivity.this, fi, acc);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        accounts = acc;
                        nums = fn;
                        idx = fi;
                        log = l;
                        view.loaded = true;
                        applyTab();
                        if (view.screen == PhoneView.DIAL) numberChanged();
                        view.invalidate();
                    }
                });
            }
        });
    }

    private void applyTab() {
        Calls.Entry was = view.sel < view.shown.size() ? view.shown.get(view.sel) : null;
        List<Calls.Entry> out = new ArrayList<>();
        for (Calls.Entry e : log) {
            if (view.tab == 1 && e.type != CallLog.Calls.MISSED_TYPE && e.type != 5) continue;
            out.add(e);
        }
        view.shown = out;
        int sel = 0;
        if (was != null) {
            for (int k = 0; k < out.size(); k++) if (out.get(k).ids.get(0).equals(was.ids.get(0))) { sel = k; break; }
        }
        view.sel = sel;
    }

    /** Пропущенные — прочитаны, уведомление Telecom снято (можно приложению-звонилке по умолчанию). */
    private void clearMissed() {
        if (view.noAccess) return;
        try {
            ((TelecomManager) getSystemService(TELECOM_SERVICE)).cancelMissedCallsNotification();
        } catch (Exception ignored) {
        }
        final ContentResolver cr = getContentResolver();
        if (checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return;
        wh.post(new Runnable() {
            @Override
            public void run() {
                Calls.markRead(cr);
            }
        });
    }

    private void numberChanged() {
        String n = view.number;
        view.suggSel = -1;
        view.sugg = Calls.suggest(nums, log, n, 30);
        Calls.Num exact = n.length() >= 3 ? idx.get(Calls.key(n)) : null;
        view.numberName = exact != null && Calls.key(n).length() >= 7 ? exact.name : null;
    }

    private void updateBanner() {
        android.telecom.Call c = CallService.primary();
        if (c != null && CallService.hasLiveCall()) {
            view.banner = "Идёт вызов · " + InCallActivity.nameOf(this, c) + " — зелёная";
        } else view.banner = null;
    }

    private boolean isDefaultDialer() {
        try {
            return getPackageName().equals(((TelecomManager) getSystemService(TELECOM_SERVICE)).getDefaultDialerPackage());
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------- вызов ----------------

    /** Набрать номер: спецкоды, выбор SIM, затем placeCall. */
    private void dial(String number) {
        if (number == null) return;
        number = number.trim();
        if (number.isEmpty()) {
            // Пустой набор + зелёная — подставить последний набранный номер.
            for (Calls.Entry e : log) {
                if (e.type == CallLog.Calls.OUTGOING_TYPE && !e.number.isEmpty()) { openDial(e.number); return; }
            }
            return;
        }
        if (number.equals("*#06#")) { showImei(); return; }
        if (number.startsWith("*#*#") && number.endsWith("#*#*") && number.length() > 8) {
            String code = number.substring(4, number.length() - 4);
            sendBroadcast(new Intent("android.provider.Telephony.SECRET_CODE", Uri.parse("android_secret_code://" + code)));
            view.showSnack("Код отправлен");
            return;
        }
        if (accounts.size() > 1 && (prefs.sim <= 0 || prefs.sim > accounts.size())) {
            pendingNumber = number;
            PhoneView.Sheet s = new PhoneView.Sheet();
            s.kind = SHEET_SIM;
            s.title = "Позвонить с";
            s.main = new String[accounts.size()];
            s.ids = new int[accounts.size()];
            for (int k = 0; k < accounts.size(); k++) {
                s.main[k] = Calls.accountName(this, accounts, k);
                s.ids[k] = k;
            }
            view.sheet = s;
            return;
        }
        placeCall(number, accounts.size() > 1 ? accounts.get(prefs.sim - 1) : null);
    }

    private void placeCall(String number, PhoneAccountHandle acc) {
        Uri uri = number.equals("voicemail") ? Uri.fromParts("voicemail", "", null) : Uri.fromParts("tel", number, null);
        Bundle extras = new Bundle();
        if (acc != null) extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, acc);
        try {
            ((TelecomManager) getSystemService(TELECOM_SERVICE)).placeCall(uri, extras);
        } catch (Exception e) {
            try {
                Intent i = new Intent(Intent.ACTION_CALL, uri);
                if (acc != null) i.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, acc);
                startActivity(i);
            } catch (Exception e2) {
                view.showSnack("Не удалось позвонить");
                return;
            }
        }
        // После вызова в «Телефоне» — журнал, а не набранный номер.
        view.number = "";
        view.screen = PhoneView.LOG;
        view.tab = 0;
        view.sel = 0;
        applyTab();
    }

    private void showImei() {
        TelephonyManager tm = (TelephonyManager) getSystemService(TELEPHONY_SERVICE);
        List<String> lines = new ArrayList<>();
        try {
            int n = Math.max(1, tm.getPhoneCount());
            for (int k = 0; k < n; k++) {
                String id = tm.getDeviceId(k);
                if (id == null) continue;
                // В CDMA-слоте вместо IMEI приходит MEID: 14 шестнадцатеричных символов.
                String kind = id.length() == 14 && !id.matches("\\d+") ? "MEID" : "IMEI";
                lines.add(kind + (n > 1 ? " (SIM" + (k + 1) + ")" : "") + ": " + id);
            }
        } catch (SecurityException e) {
            view.showSnack("Нужно право «Телефон»");
            return;
        }
        if (lines.isEmpty()) { view.showSnack("IMEI недоступен"); return; }
        PhoneView.Sheet s = new PhoneView.Sheet();
        s.kind = SHEET_INFO;
        s.title = "IMEI";
        s.main = lines.toArray(new String[0]);
        s.ids = new int[lines.size()];
        view.sheet = s;
        view.number = "";
        numberChanged();
    }

    private void callVoicemail() {
        String vm = null;
        try {
            vm = ((TelephonyManager) getSystemService(TELEPHONY_SERVICE)).getVoiceMailNumber();
        } catch (Exception ignored) {
        }
        if (vm == null || vm.isEmpty()) { view.showSnack("Номер голосовой почты не задан"); return; }
        view.number = "";
        dial("voicemail");
    }

    private void speedDial(int digit) {
        String n = prefs.speedNumber(digit);
        if (n == null) { view.showSnack("Клавиша " + digit + " не назначена · Меню → Быстрый набор"); return; }
        view.number = "";
        dial(n);
    }

    private void returnToCall() {
        startActivity(new Intent(this, InCallActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void start(Intent i) {
        try {
            startActivity(i);
        } catch (ActivityNotFoundException | SecurityException e) {
            view.showSnack("Нет подходящего приложения");
        }
    }

    static void openContacts(Activity a) {
        Intent i = a.getPackageManager().getLaunchIntentForPackage(CONTACTS_PKG);
        if (i == null) i = new Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI);
        try {
            a.startActivity(i);
        } catch (Exception ignored) {
        }
    }

    private void saveToContacts(String number) {
        Intent i = new Intent(Intent.ACTION_INSERT_OR_EDIT);
        i.setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE);
        i.putExtra(ContactsContract.Intents.Insert.PHONE, number);
        if (getPackageManager().getLaunchIntentForPackage(CONTACTS_PKG) != null) i.setPackage(CONTACTS_PKG);
        start(i);
    }

    private void openContact(long id) {
        Intent i = new Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id));
        if (getPackageManager().getLaunchIntentForPackage(CONTACTS_PKG) != null) i.setPackage(CONTACTS_PKG);
        start(i);
    }

    private void sms(String number) {
        Intent i = new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null));
        // SMS-приложений два (сток и KeySMS) — сразу в основное, без системного выбора
        String def = android.provider.Telephony.Sms.getDefaultSmsPackage(this);
        if (def != null) i.setPackage(def);
        start(i);
    }

    private void deleteEntry(final Calls.Entry e) {
        final ContentResolver cr = getContentResolver();
        wh.post(new Runnable() {
            @Override
            public void run() {
                final boolean ok = Calls.delete(cr, e.ids);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        view.showSnack(ok ? "Удалено из журнала" : "Не удалось удалить");
                        if (view.screen == PhoneView.DETAIL) view.screen = PhoneView.LOG;
                        reload();
                    }
                });
            }
        });
    }

    private void clearLog() {
        final ContentResolver cr = getContentResolver();
        wh.post(new Runnable() {
            @Override
            public void run() {
                final boolean ok = Calls.clear(cr);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        view.showSnack(ok ? "Журнал очищен" : "Не удалось очистить");
                        view.screen = PhoneView.LOG;
                        reload();
                    }
                });
            }
        });
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_SPEED || res != RESULT_OK || data == null || data.getData() == null || speedDigit < 0) return;
        Cursor c = null;
        try {
            c = getContentResolver().query(data.getData(), new String[]{Phone.NUMBER, Phone.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                prefs.setSpeed(speedDigit, c.getString(0), c.getString(1));
                view.showSnack("Клавиша " + speedDigit + ": " + c.getString(1));
            }
        } catch (Exception e) {
            view.showSnack("Не удалось прочитать номер");
        } finally {
            if (c != null) c.close();
        }
        speedSheet(speedDigit);
        view.invalidate();
    }

    // ---------------- клавиши ----------------

    private static boolean isDigit(int code) {
        return code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9;
    }

    private static boolean passThrough(int code) {
        return code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_POWER || code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_ENDCALL;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (passThrough(code)) return super.onKeyDown(code, e);
        boolean first = e.getRepeatCount() == 0;
        if (first) { downCode = code; okDown = false; backLong = false; longDigit = false; }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            if (first) {
                if (view.sheet != null) { selectSheet(view.sheet); view.invalidate(); }
                else { okDown = true; e.startTracking(); }
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_SOFT_RIGHT) {
            if (e.getRepeatCount() == 3 && view.sheet == null && view.screen == PhoneView.DIAL && !view.number.isEmpty()) {
                view.number = "";
                numberChanged();
                backLong = true;
                view.invalidate();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SOFT_LEFT) return true;
        if (view.sheet != null) sheetKeyDown(code, e);
        else if (!view.noAccess) {
            switch (view.screen) {
                case PhoneView.LOG: logKeyDown(code, e); break;
                case PhoneView.DIAL: dialKeyDown(code, e); break;
                default: detailKeyDown(code, first);
            }
        }
        view.invalidate();
        return true;
    }

    @Override
    public boolean onKeyLongPress(int code, KeyEvent e) {
        if ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) && okDown) {
            okDown = false;
            if (view.sheet == null && !view.noAccess) {
                if (view.screen == PhoneView.LOG && view.sel < view.shown.size()) entrySheet(view.shown.get(view.sel));
                else if (view.screen == PhoneView.DETAIL && view.det != null) entrySheet(view.det);
            }
            view.invalidate();
            return true;
        }
        if (view.screen == PhoneView.DIAL && view.sheet == null && (isDigit(code) || code == KeyEvent.KEYCODE_STAR
                || code == KeyEvent.KEYCODE_POUND)) {
            longDigit = true;
            String n = view.number;
            int dg = code - KeyEvent.KEYCODE_0;
            if (code == KeyEvent.KEYCODE_0 && n.endsWith("0")) {
                view.number = n.substring(0, n.length() - 1) + "+";
            } else if (code == KeyEvent.KEYCODE_STAR && n.endsWith("*")) {
                view.number = n.substring(0, n.length() - 1) + ","; // пауза
            } else if (code == KeyEvent.KEYCODE_POUND && n.endsWith("#")) {
                view.number = n.substring(0, n.length() - 1) + ";"; // ожидание
            } else if (code == KeyEvent.KEYCODE_1 && n.equals("1")) {
                callVoicemail();
            } else if (dg >= 2 && dg <= 9 && n.equals(String.valueOf(dg))) {
                speedDial(dg);
            }
            numberChanged();
            view.invalidate();
            return true;
        }
        return super.onKeyLongPress(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (passThrough(code)) return super.onKeyUp(code, e);
        boolean mine = code == downCode;
        if (mine) downCode = -1;
        boolean longPress = e.isCanceled() || (e.getFlags() & KeyEvent.FLAG_CANCELED_LONG_PRESS) != 0;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (mine && !longPress && !backLong) back();
                backLong = false;
                break;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
                if (mine) left();
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (mine && okDown && !longPress) ok();
                okDown = false;
                break;
        }
        view.invalidate();
        return true; // CALL не отдаём PhoneWindow
    }

    private void left() {
        if (view.sheet != null) { view.sheet = null; return; }
        if (view.noAccess) return;
        if (view.screen == PhoneView.DIAL) dialMenu();
        else if (view.screen == PhoneView.DETAIL && view.det != null) entrySheet(view.det);
        else openMenu(-1);
    }

    private void back() {
        if (view.sheet != null) { view.sheet = null; return; }
        if (view.noAccess) { finish(); return; }
        switch (view.screen) {
            case PhoneView.DIAL:
                if (!view.number.isEmpty()) {
                    view.number = view.number.substring(0, view.number.length() - 1);
                    numberChanged();
                } else showLog(view.tab);
                break;
            case PhoneView.DETAIL:
                view.screen = PhoneView.LOG;
                view.det = null;
                break;
            default:
                finish();
        }
    }

    private void ok() {
        if (view.noAccess) { askAccess(); return; }
        switch (view.screen) {
            case PhoneView.LOG:
                if (view.sel < view.shown.size()) {
                    view.det = view.shown.get(view.sel);
                    view.detSel = 0;
                    view.screen = PhoneView.DETAIL;
                    view.resetScroll();
                }
                break;
            case PhoneView.DIAL:
                callFromDial();
                break;
            default:
                if (view.det != null) dial(view.det.number);
        }
    }

    private void callFromDial() {
        if (view.suggSel >= 0 && view.suggSel < view.sugg.size()) dial(view.sugg.get(view.suggSel).number);
        else dial(view.number);
    }

    private void logKeyDown(int code, KeyEvent e) {
        int n = view.shown.size();
        boolean first = e.getRepeatCount() == 0;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (n > 0) view.sel = first ? (view.sel + n - 1) % n : Math.max(0, view.sel - 1);
                return;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) view.sel = first ? (view.sel + 1) % n : Math.min(n - 1, view.sel + 1);
                return;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (first) {
                    view.tab = 1 - view.tab;
                    view.sel = 0;
                    view.resetScroll();
                    applyTab();
                }
                return;
            case KeyEvent.KEYCODE_CALL:
                if (!first) return;
                if (view.banner != null) { returnToCall(); return; }
                if (view.sel < n) dial(view.shown.get(view.sel).number);
                else openDial("");
                return;
        }
        if (first && (isDigit(code) || code == KeyEvent.KEYCODE_STAR || code == KeyEvent.KEYCODE_POUND)) {
            openDial(String.valueOf(charOf(code)));
            e.startTracking(); // долгое нажатие первой цифры — быстрый набор
        }
    }

    private static char charOf(int code) {
        if (code == KeyEvent.KEYCODE_STAR) return '*';
        if (code == KeyEvent.KEYCODE_POUND) return '#';
        return (char) ('0' + code - KeyEvent.KEYCODE_0);
    }

    private void dialKeyDown(int code, KeyEvent e) {
        boolean first = e.getRepeatCount() == 0;
        int n = view.sugg.size();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (n > 0) view.suggSel = view.suggSel <= -1 ? n - 1 : view.suggSel - 1;
                return;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) view.suggSel = view.suggSel >= n - 1 ? -1 : view.suggSel + 1;
                return;
            case KeyEvent.KEYCODE_CALL:
                if (!first) return;
                if (view.number.isEmpty() && view.banner != null) { returnToCall(); return; }
                callFromDial();
                return;
        }
        if (first && (isDigit(code) || code == KeyEvent.KEYCODE_STAR || code == KeyEvent.KEYCODE_POUND)
                && view.number.length() < 60) {
            view.number = view.number + charOf(code);
            numberChanged();
            e.startTracking();
            if (view.number.equals("*#06#")) showImei(); // как на любом телефоне — без вызова
        }
    }

    private void detailKeyDown(int code, boolean first) {
        Calls.Entry d = view.det;
        if (d == null) return;
        int n = d.calls.size();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (n > 0) view.detSel = (view.detSel + n - 1) % n;
                return;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) view.detSel = (view.detSel + 1) % n;
                return;
            case KeyEvent.KEYCODE_CALL:
                if (first) dial(d.number);
        }
    }

    // ---------------- панели ----------------

    private PhoneView.Sheet sheet(int kind, String title, List<Integer> ids, List<String> names) {
        PhoneView.Sheet s = new PhoneView.Sheet();
        s.kind = kind;
        s.title = title;
        s.ids = new int[ids.size()];
        for (int k = 0; k < s.ids.length; k++) s.ids[k] = ids.get(k);
        s.main = names.toArray(new String[0]);
        return s;
    }

    private void entrySheet(Calls.Entry e) {
        sheetEntry = e;
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        boolean num = !e.number.isEmpty() && e.presentation == CallLog.Calls.PRESENTATION_ALLOWED;
        if (num) {
            ids.add(A_CALL); names.add("Позвонить");
            ids.add(A_SMS); names.add("Написать SMS");
            ids.add(A_EDIT); names.add("Изменить перед вызовом");
            if (e.contactId >= 0) { ids.add(A_OPEN); names.add("Открыть контакт"); }
            else { ids.add(A_SAVE); names.add("Сохранить в контакты"); }
        }
        ids.add(A_DELETE);
        names.add("Удалить из журнала");
        ids.add(A_CLEAR);
        names.add("Очистить журнал");
        view.sheet = sheet(SHEET_ENTRY, PhoneView.who(e), ids, names);
    }

    private void dialMenu() {
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (!view.number.isEmpty()) {
            ids.add(A_SAVE); names.add("Сохранить в контакты");
            ids.add(A_SMS); names.add("Написать SMS");
            ids.add(A_PAUSE); names.add("Добавить паузу (,)");
            ids.add(A_WAIT); names.add("Добавить ожидание (;)");
        }
        ids.add(M_CONTACTS + 100);
        names.add("Контакты");
        ids.add(M_SPEED + 100);
        names.add("Быстрый набор");
        view.sheet = sheet(SHEET_DIAL_MENU, "Набор", ids, names);
    }

    private void openMenu(int selId) {
        List<Integer> ids = new ArrayList<>();
        ids.add(M_CONTACTS);
        ids.add(M_SPEED);
        if (accounts.size() > 1) ids.add(M_SIM);
        if (!isDefaultDialer()) ids.add(M_DEFAULT);
        ids.add(M_CLEAR);
        ids.add(M_COLOR);
        ids.add(M_THEME);
        ids.add(M_FONT);
        ids.add(M_EXIT);
        PhoneView.Sheet s = new PhoneView.Sheet();
        s.kind = SHEET_MENU;
        s.title = "Меню";
        int n = ids.size();
        s.ids = new int[n];
        s.main = new String[n];
        s.value = new String[n];
        s.adjust = new boolean[n];
        for (int k = 0; k < n; k++) {
            int id = ids.get(k);
            s.ids[k] = id;
            if (id == selId) s.sel = k;
            switch (id) {
                case M_CONTACTS: s.main[k] = "Контакты"; break;
                case M_SPEED: s.main[k] = "Быстрый набор"; break;
                case M_SIM:
                    s.main[k] = "Звонить с";
                    s.value[k] = prefs.sim <= 0 || prefs.sim > accounts.size() ? "Спрашивать" : "SIM" + prefs.sim;
                    break;
                case M_DEFAULT: s.main[k] = "Сделать основной звонилкой"; break;
                case M_CLEAR: s.main[k] = "Очистить журнал"; break;
                case M_COLOR: s.main[k] = "Цвет"; s.value[k] = ThemeColors.SEED_NAMES[prefs.seed]; break;
                case M_THEME: s.main[k] = "Тема"; s.value[k] = prefs.dark ? "Тёмная" : "Светлая"; break;
                case M_FONT: s.main[k] = "Шрифт"; s.value[k] = Math.round(Prefs.FONT[prefs.font] * 100) + " %"; break;
                case M_EXIT: s.main[k] = "Выход"; break;
            }
            s.adjust[k] = id == M_SIM || id == M_COLOR || id == M_THEME || id == M_FONT;
        }
        view.sheet = s;
    }

    private void speedSheet(int selDigit) {
        PhoneView.Sheet s = new PhoneView.Sheet();
        s.kind = SHEET_SPEED;
        s.title = "Быстрый набор (долгое нажатие)";
        s.main = new String[8];
        s.value = new String[8];
        s.ids = new int[8];
        for (int d = 2; d <= 9; d++) {
            String n = prefs.speedNumber(d), nm = prefs.speedName(d);
            s.main[d - 2] = d + "   " + (n == null ? "не задано" : nm != null ? nm : n);
            s.value[d - 2] = n != null && nm != null ? n : null;
            s.ids[d - 2] = d;
            if (d == selDigit) s.sel = d - 2;
        }
        view.sheet = s;
    }

    private void assignSpeed(int digit) {
        speedDigit = digit;
        Intent i = new Intent(Intent.ACTION_PICK, Phone.CONTENT_URI);
        if (getPackageManager().getLaunchIntentForPackage(CONTACTS_PKG) != null) i.setPackage(CONTACTS_PKG);
        try {
            startActivityForResult(i, REQ_SPEED);
        } catch (ActivityNotFoundException e) {
            view.showSnack("Нет приложения контактов");
        }
    }

    private void sheetKeyDown(int code, KeyEvent e) {
        PhoneView.Sheet s = view.sheet;
        int n = s.size();
        boolean first = e.getRepeatCount() == 0;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) s.sel = (s.sel + (code == KeyEvent.KEYCODE_DPAD_UP ? n - 1 : 1)) % n;
                return;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (s.kind == SHEET_MENU && first) adjust(s.ids[s.sel], code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                return;
            case KeyEvent.KEYCODE_CALL:
                if (first && n > 0) selectSheet(s);
                return;
        }
        if (!first || !isDigit(code)) return;
        if (s.kind == SHEET_SPEED) { // цифра = клавиша быстрого набора
            int dg = code - KeyEvent.KEYCODE_0;
            if (dg >= 2) { s.sel = dg - 2; selectSheet(s); }
            return;
        }
        if (code != KeyEvent.KEYCODE_0 && code - KeyEvent.KEYCODE_1 < n) {
            s.sel = code - KeyEvent.KEYCODE_1;
            selectSheet(s);
        }
    }

    private void selectSheet(PhoneView.Sheet s) {
        if (s.size() == 0) return;
        int id = s.ids[s.sel];
        switch (s.kind) {
            case SHEET_INFO:
                view.sheet = null;
                return;
            case SHEET_SIM:
                view.sheet = null;
                if (pendingNumber != null && id < accounts.size()) placeCall(pendingNumber, accounts.get(id));
                pendingNumber = null;
                return;
            case SHEET_ENTRY: {
                view.sheet = null;
                Calls.Entry e = sheetEntry;
                if (e == null) return;
                switch (id) {
                    case A_CALL: dial(e.number); break;
                    case A_SMS: sms(e.number); break;
                    case A_EDIT: openDial(e.number); break;
                    case A_OPEN: openContact(e.contactId); break;
                    case A_SAVE: saveToContacts(e.number); break;
                    case A_DELETE: deleteEntry(e); break;
                    case A_CLEAR: confirmClear(); break;
                }
                return;
            }
            case SHEET_DIAL_MENU:
                view.sheet = null;
                switch (id) {
                    case A_SAVE: saveToContacts(view.number); break;
                    case A_SMS: sms(view.number); break;
                    case A_PAUSE: view.number += ","; numberChanged(); break;
                    case A_WAIT: view.number += ";"; numberChanged(); break;
                    case M_CONTACTS + 100: openContacts(this); break;
                    case M_SPEED + 100: speedSheet(-1); break;
                }
                return;
            case SHEET_CLEAR:
                view.sheet = null;
                if (id == A_YES) clearLog();
                return;
            case SHEET_SPEED: {
                int dg = id;
                if (prefs.speedNumber(dg) == null) { view.sheet = null; assignSpeed(dg); return; }
                speedDigit = dg;
                List<Integer> ids = new ArrayList<>();
                List<String> names = new ArrayList<>();
                ids.add(A_CHANGE); names.add("Изменить");
                ids.add(A_REMOVE); names.add("Очистить");
                view.sheet = sheet(SHEET_SPEED_ITEM, "Клавиша " + dg, ids, names);
                return;
            }
            case SHEET_SPEED_ITEM:
                view.sheet = null;
                if (id == A_CHANGE) assignSpeed(speedDigit);
                else { prefs.setSpeed(speedDigit, null, null); speedSheet(speedDigit); }
                return;
        }
        // главное меню
        switch (id) {
            case M_CONTACTS: view.sheet = null; openContacts(this); break;
            case M_SPEED: speedSheet(-1); break;
            case M_DEFAULT: {
                view.sheet = null;
                Intent i = new Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER);
                i.putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, getPackageName());
                start(i);
                break;
            }
            case M_CLEAR: confirmClear(); break;
            case M_EXIT: view.sheet = null; finish(); break;
            default: adjust(id, 1);
        }
    }

    private void confirmClear() {
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(A_YES); names.add("Очистить");
        ids.add(A_NO); names.add("Отмена");
        view.sheet = sheet(SHEET_CLEAR, "Очистить весь журнал?", ids, names);
    }

    private void adjust(int id, int dir) {
        switch (id) {
            case M_SIM: {
                int n = accounts.size() + 1;
                prefs.sim = ((Math.max(0, prefs.sim) + dir) % n + n) % n;
                break;
            }
            case M_COLOR:
                prefs.seed = (prefs.seed + dir + ThemeColors.SEEDS.length) % ThemeColors.SEEDS.length;
                applyTheme();
                break;
            case M_THEME:
                prefs.dark = !prefs.dark;
                applyTheme();
                break;
            case M_FONT:
                prefs.font = Math.max(0, Math.min(Prefs.FONT.length - 1, prefs.font + dir));
                view.setFontScale(Prefs.FONT[prefs.font]);
                break;
            default:
                return;
        }
        prefs.save();
        openMenu(id);
    }
}
