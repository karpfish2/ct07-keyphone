package io.github.keyphone;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.DisconnectCause;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telecom.VideoProfile;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * Экран разговора (показывается поверх блокировки).
 * Входящий: OK/зелёная — ответить, правая — отклонить, левая — без звука.
 * Разговор: OK — динамик, левая — меню, правая — завершить, цифры — тональный набор, зелёная — второй вызов.
 * Красную обрабатывает система (сброс), громкость — тоже система (поток разговора).
 */
public final class InCallActivity extends Activity implements CallService.Listener {
    private static final int SHEET_MENU = 1, SHEET_SIM = 2;
    private static final int A_SPEAKER = 1, A_MUTE = 2, A_HOLD = 3, A_SWAP = 4, A_MERGE = 5, A_ADD = 6, A_CONTACTS = 7,
            A_HIDE = 8, A_BT = 9, A_EARPIECE = 10;
    /** Кэш имён по номеру: {имя, тип номера, id контакта}. */
    private static final HashMap<String, String[]> NAMES = new HashMap<>();

    private InCallView view;
    private Prefs prefs;
    private final Handler h = new Handler();
    private int downCode = -1;
    private Call shown;            // вызов на экране
    private boolean endedShown;
    private char dtmfDown;
    private List<PhoneAccountHandle> simChoices = new ArrayList<>();

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            view.invalidate();
            h.postDelayed(this, 1000);
        }
    };

    private final Runnable finishRun = new Runnable() {
        @Override
        public void run() {
            if (!CallService.hasLiveCall()) finish();
            else refresh();
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_VOICE_CALL);
        prefs = new Prefs(this);
        view = new InCallView(this);
        view.setFocusable(false);
        view.setFontScale(Prefs.FONT[prefs.font]);
        view.t = prefs.theme();
        w.setStatusBarColor(view.t.surface);
        w.setNavigationBarColor(view.t.surface);
        w.getDecorView().setSystemUiVisibility(prefs.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        setContentView(view);
        CallService.listener = this;
        refresh();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        MouseMode.removeSelf(this);
        CallService.listener = this;
        h.removeCallbacks(tick);
        h.post(tick);
        refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(tick);
    }

    @Override
    protected void onDestroy() {
        if (CallService.listener == this) CallService.listener = null;
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onCallsChanged() {
        refresh();
    }

    // ---------------- состояние ----------------

    static String nameOf(Context ctx, Call c) {
        Call.Details det = c.getDetails();
        if (det.hasProperty(Call.Details.PROPERTY_CONFERENCE)) return "Конференция";
        int pres = det.getHandlePresentation();
        if (pres == TelecomManager.PRESENTATION_RESTRICTED) return "Скрытый номер";
        String num = numberOf(c);
        if (pres != TelecomManager.PRESENTATION_ALLOWED || num.isEmpty()) return "Неизвестный";
        String[] n = lookup(ctx, num, null);
        return n != null && n[0] != null ? n[0] : num;
    }

    static String numberOf(Call c) {
        Uri u = c.getDetails().getHandle();
        return u == null || u.getSchemeSpecificPart() == null ? "" : u.getSchemeSpecificPart();
    }

    /** Имя из кэша; если нет — ищем в фоне и перерисовываем. */
    private static String[] lookup(final Context ctx, final String number, final Runnable done) {
        synchronized (NAMES) {
            if (NAMES.containsKey(number)) return NAMES.get(number);
            NAMES.put(number, null);
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                String[] r = Calls.lookup(ctx.getContentResolver(), number);
                synchronized (NAMES) {
                    NAMES.put(number, r);
                }
                if (done != null) done.run();
            }
        }).start();
        return null;
    }

    private final Runnable refreshOnUi = new Runnable() {
        @Override
        public void run() {
            h.post(new Runnable() {
                @Override
                public void run() {
                    refresh();
                }
            });
        }
    };

    private void refresh() {
        Call p = CallService.primary();
        if (p == null) {
            // Все вызовы удалены: если успели показать завершение — закрыться.
            if (shown != null && !endedShown) showEnded(shown);
            if (!endedShown) finish();
            return;
        }
        int st = p.getState();
        if (st == Call.STATE_DISCONNECTED) {
            showEnded(p);
            return;
        }
        h.removeCallbacks(finishRun);
        endedShown = false;
        if (shown != p) { view.dtmf = ""; view.sheet = null; }
        shown = p;
        Call.Details det = p.getDetails();
        String num = numberOf(p);
        String[] info = det.hasProperty(Call.Details.PROPERTY_CONFERENCE) || num.isEmpty() ? null
                : lookup(this, num, refreshOnUi);
        view.name = nameOf(this, p);
        view.letter = info != null && info[0] != null;
        view.number = view.letter ? num : "";
        view.label = info != null && info[1] != null ? info[1] : "";
        view.ringing = st == Call.STATE_RINGING;
        view.ended = false;
        view.held = st == Call.STATE_HOLDING;
        view.connect = st == Call.STATE_ACTIVE || st == Call.STATE_HOLDING ? det.getConnectTimeMillis() : 0;
        String sim = simLabel(det.getAccountHandle());
        String status;
        switch (st) {
            case Call.STATE_RINGING: status = CallService.secondary(p) != null ? "Ожидающий вызов" : "Входящий вызов"; break;
            case Call.STATE_DIALING:
            case Call.STATE_CONNECTING:
            case Call.STATE_NEW: status = "Вызов…"; break;
            case Call.STATE_SELECT_PHONE_ACCOUNT: status = "Выберите SIM"; break;
            case Call.STATE_HOLDING: status = "На удержании"; break;
            case Call.STATE_DISCONNECTING: status = "Завершение…"; break;
            default: status = "Разговор";
        }
        view.status = sim != null ? status + " · " + sim : status;
        CallAudioState a = CallService.audio();
        view.speaker = a != null && a.getRoute() == CallAudioState.ROUTE_SPEAKER;
        view.muted = a != null && a.isMuted();
        Call s2 = CallService.secondary(p);
        if (s2 != null) {
            int s2s = s2.getState();
            String what = s2s == Call.STATE_HOLDING ? "На удержании" : s2s == Call.STATE_ACTIVE ? "Идёт разговор"
                    : s2s == Call.STATE_RINGING ? "Входящий" : "Второй вызов";
            view.second = what + ": " + nameOf(this, s2);
        } else view.second = null;
        // Софт-клавиши.
        if (view.ringing) {
            view.left = "Без звука"; view.center = "Ответить"; view.right = "Отклонить";
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (st == Call.STATE_SELECT_PHONE_ACCOUNT) {
                view.left = ""; view.center = "Выбрать"; view.right = "Отмена";
                if (view.sheet == null) simSheet(p);
            } else if (st == Call.STATE_ACTIVE || st == Call.STATE_HOLDING) {
                view.left = "Меню"; view.center = view.speaker ? "Телефон" : "Динамик"; view.right = "Завершить";
            } else {
                view.left = "Меню"; view.center = view.speaker ? "Телефон" : "Динамик"; view.right = "Отмена";
            }
        }
        view.invalidate();
    }

    private void showEnded(Call p) {
        if (endedShown) return;
        endedShown = true;
        view.sheet = null;
        view.ringing = false;
        view.ended = true;
        view.connect = 0;
        DisconnectCause dc = p.getDetails().getDisconnectCause();
        String why = "Вызов завершён";
        if (dc != null) {
            switch (dc.getCode()) {
                case DisconnectCause.BUSY: why = "Занято"; break;
                case DisconnectCause.MISSED: why = "Пропущенный вызов"; break;
                case DisconnectCause.REJECTED: why = "Отклонён"; break;
                case DisconnectCause.ERROR:
                    why = dc.getLabel() != null && dc.getLabel().length() > 0 ? dc.getLabel().toString() : "Ошибка вызова";
                    break;
                case DisconnectCause.RESTRICTED: why = "Вызов запрещён"; break;
                default:
                    if (dc.getLabel() != null && dc.getLabel().length() > 0) why = dc.getLabel().toString();
            }
        }
        long ct = p.getDetails().getConnectTimeMillis();
        if (ct > 0 && dc != null && dc.getCode() != DisconnectCause.MISSED) {
            why = why + " · " + Fmt.dur((System.currentTimeMillis() - ct) / 1000);
        }
        view.status = why;
        view.left = ""; view.center = ""; view.right = "Закрыть";
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view.invalidate();
        h.removeCallbacks(finishRun);
        h.postDelayed(finishRun, 1800);
    }

    private String simLabel(PhoneAccountHandle acc) {
        if (acc == null) return null;
        List<PhoneAccountHandle> l = Calls.accounts(this);
        if (l.size() < 2) return null;
        for (int k = 0; k < l.size(); k++) if (l.get(k).equals(acc)) return "SIM" + (k + 1);
        return null;
    }

    // ---------------- действия ----------------

    private void answer(Call c) {
        c.answer(VideoProfile.STATE_AUDIO_ONLY);
    }

    private void silence() {
        try {
            ((TelecomManager) getSystemService(TELECOM_SERVICE)).silenceRinger();
            view.showSnack("Звонок без звука");
        } catch (Exception e) {
            view.showSnack("Не удалось выключить звук");
        }
    }

    private void simSheet(Call c) {
        simChoices = new ArrayList<>();
        Bundle x = c.getDetails().getIntentExtras();
        List<PhoneAccountHandle> l = null;
        try {
            if (x != null) l = x.getParcelableArrayList(Call.AVAILABLE_PHONE_ACCOUNTS);
            if (l == null && c.getDetails().getExtras() != null) {
                l = c.getDetails().getExtras().getParcelableArrayList(Call.AVAILABLE_PHONE_ACCOUNTS);
            }
        } catch (Exception ignored) {
        }
        if (l == null || l.isEmpty()) l = Calls.accounts(this);
        simChoices.addAll(l);
        List<PhoneAccountHandle> all = Calls.accounts(this);
        PhoneView.Sheet s = new PhoneView.Sheet();
        s.kind = SHEET_SIM;
        s.title = "Позвонить с";
        s.main = new String[simChoices.size()];
        s.ids = new int[simChoices.size()];
        for (int k = 0; k < simChoices.size(); k++) {
            int idx = all.indexOf(simChoices.get(k));
            s.main[k] = Calls.accountName(this, all, idx >= 0 ? idx : k);
            s.ids[k] = k;
        }
        view.sheet = s;
    }

    private void openMenu() {
        Call p = shown;
        if (p == null) return;
        Call s2 = CallService.secondary(p);
        CallAudioState a = CallService.audio();
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        boolean bt = a != null && (a.getSupportedRouteMask() & CallAudioState.ROUTE_BLUETOOTH) != 0;
        if (bt) {
            boolean onBt = a.getRoute() == CallAudioState.ROUTE_BLUETOOTH;
            ids.add(onBt ? A_EARPIECE : A_BT);
            names.add(onBt ? "Звук в телефон" : "Звук в Bluetooth");
        }
        ids.add(A_SPEAKER);
        names.add(view.speaker ? "Выключить динамик" : "Включить динамик");
        ids.add(A_MUTE);
        names.add(view.muted ? "Включить микрофон" : "Выключить микрофон");
        Call.Details d = p.getDetails();
        if (p.getState() == Call.STATE_HOLDING || d.can(Call.Details.CAPABILITY_HOLD)
                || d.can(Call.Details.CAPABILITY_SUPPORT_HOLD)) {
            ids.add(A_HOLD);
            names.add(p.getState() == Call.STATE_HOLDING ? "Снять с удержания" : "Удержать");
        }
        if (s2 != null && s2.getState() == Call.STATE_HOLDING) { ids.add(A_SWAP); names.add("Переключить вызов"); }
        if (s2 != null && (d.can(Call.Details.CAPABILITY_MERGE_CONFERENCE) || p.getConferenceableCalls().contains(s2))) {
            ids.add(A_MERGE);
            names.add("Объединить");
        }
        ids.add(A_ADD);
        names.add("Добавить вызов");
        ids.add(A_CONTACTS);
        names.add("Контакты");
        ids.add(A_HIDE);
        names.add("Свернуть");
        PhoneView.Sheet s = new PhoneView.Sheet();
        s.kind = SHEET_MENU;
        s.title = "Вызов";
        s.ids = new int[ids.size()];
        for (int k = 0; k < s.ids.length; k++) s.ids[k] = ids.get(k);
        s.main = names.toArray(new String[0]);
        view.sheet = s;
    }

    private void menuAction(int id) {
        Call p = shown;
        if (p == null) return;
        Call s2 = CallService.secondary(p);
        switch (id) {
            case A_SPEAKER: CallService.toggleSpeaker(); break;
            case A_MUTE: CallService.toggleMute(); break;
            case A_BT: CallService.setRoute(CallAudioState.ROUTE_BLUETOOTH); break;
            case A_EARPIECE: CallService.setRoute(CallAudioState.ROUTE_WIRED_OR_EARPIECE); break;
            case A_HOLD:
                if (p.getState() == Call.STATE_HOLDING) p.unhold();
                else p.hold();
                break;
            case A_SWAP: if (s2 != null) s2.unhold(); break;
            case A_MERGE:
                if (s2 != null && p.getConferenceableCalls().contains(s2)) p.conference(s2);
                else p.mergeConference();
                break;
            case A_ADD:
                startActivity(new Intent(Intent.ACTION_DIAL).setClass(this, PhoneActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                break;
            case A_CONTACTS: PhoneActivity.openContacts(this); break;
            case A_HIDE: moveTaskToBack(true); break;
        }
    }

    // ---------------- клавиши ----------------

    private static boolean passThrough(int code) {
        return code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_POWER
                || code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_ENDCALL;
    }

    private static char dtmfChar(int code) {
        if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) return (char) ('0' + code - KeyEvent.KEYCODE_0);
        if (code == KeyEvent.KEYCODE_STAR) return '*';
        if (code == KeyEvent.KEYCODE_POUND) return '#';
        return 0;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (passThrough(code)) return super.onKeyDown(code, e);
        if (e.getRepeatCount() > 0) return true;
        downCode = code;
        Call p = shown;
        if (endedShown || p == null) return true; // закроется на отпускании
        int st = p.getState();
        PhoneView.Sheet s = view.sheet;
        if (s != null) {
            int n = s.size();
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_UP: if (n > 0) s.sel = (s.sel + n - 1) % n; break;
                case KeyEvent.KEYCODE_DPAD_DOWN: if (n > 0) s.sel = (s.sel + 1) % n; break;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_CALL:
                    selectSheet(s);
                    break;
                default:
                    if (code >= KeyEvent.KEYCODE_1 && code <= KeyEvent.KEYCODE_9 && code - KeyEvent.KEYCODE_1 < n) {
                        s.sel = code - KeyEvent.KEYCODE_1;
                        selectSheet(s);
                    }
            }
            view.invalidate();
            return true;
        }
        if (st == Call.STATE_RINGING) {
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_CALL) {
                answer(p);
            }
            return true;
        }
        char ch = dtmfChar(code);
        if (ch != 0) {
            if (st == Call.STATE_ACTIVE) {
                p.playDtmfTone(ch);
                dtmfDown = ch;
                view.dtmf = view.dtmf + ch;
                view.invalidate();
            }
            return true;
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                CallService.toggleSpeaker();
                break;
            case KeyEvent.KEYCODE_CALL: {
                Call s2 = CallService.secondary(p);
                if (s2 != null && s2.getState() == Call.STATE_HOLDING) s2.unhold(); // переключиться
                else if (p.getState() == Call.STATE_HOLDING) p.unhold();
                break;
            }
        }
        return true;
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (passThrough(code)) return super.onKeyUp(code, e);
        boolean mine = code == downCode;
        if (mine) downCode = -1;
        if (dtmfDown != 0 && dtmfChar(code) == dtmfDown) {
            Call p = shown;
            if (p != null) p.stopDtmfTone();
            dtmfDown = 0;
        }
        if (!mine) return true;
        if (endedShown) {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_SOFT_RIGHT
                    || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) finish();
            return true;
        }
        Call p = shown;
        if (p == null) return true;
        int st = p.getState();
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (view.sheet != null) {
                    boolean sim = view.sheet.kind == SHEET_SIM;
                    view.sheet = null;
                    if (sim) p.disconnect(); // отказались выбирать SIM — вызова не будет
                } else if (st == Call.STATE_RINGING) p.reject(false, null);
                else p.disconnect();
                break;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
                if (view.sheet != null) { if (view.sheet.kind != SHEET_SIM) view.sheet = null; }
                else if (st == Call.STATE_RINGING) silence();
                else if (st != Call.STATE_SELECT_PHONE_ACCOUNT) openMenu();
                break;
        }
        view.invalidate();
        return true;
    }

    private void selectSheet(PhoneView.Sheet s) {
        if (s.size() == 0) return;
        int id = s.ids[s.sel];
        view.sheet = null;
        Call p = shown;
        if (p == null) return;
        if (s.kind == SHEET_SIM) {
            if (id < simChoices.size()) p.phoneAccountSelected(simChoices.get(id), false);
        } else {
            menuAction(id);
        }
        refresh();
    }
}
