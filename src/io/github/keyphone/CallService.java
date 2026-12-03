package io.github.keyphone;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.InCallService;

import java.util.ArrayList;
import java.util.List;

/**
 * Экран разговора для Telecom: прошивка CT07 привязывает InCallService приложения-звонилки по умолчанию
 * (meta-data android.telecom.IN_CALL_SERVICE_UI). Для экстренных вызовов Telecom всё равно берёт системный InCallUI.
 * Звонок (мелодию) проигрывает сам Telecom; здесь — список вызовов, запуск InCallActivity и уведомление.
 */
public final class CallService extends InCallService {
    interface Listener {
        void onCallsChanged();
    }

    static CallService instance;
    static final List<Call> calls = new ArrayList<>();
    static Listener listener;
    private static final int NOTIF = 1;

    private final Call.Callback cb = new Call.Callback() {
        @Override
        public void onStateChanged(Call call, int state) {
            changed();
        }

        @Override
        public void onDetailsChanged(Call call, Call.Details details) {
            changed();
        }

        @Override
        public void onChildrenChanged(Call call, List<Call> children) {
            changed();
        }

        @Override
        public void onParentChanged(Call call, Call parent) {
            changed();
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        calls.clear();
        cancelNotification();
        super.onDestroy();
    }

    @Override
    public void onCallAdded(Call call) {
        instance = this;
        calls.add(call);
        call.registerCallback(cb);
        showUi();
        changed();
    }

    @Override
    public void onCallRemoved(Call call) {
        call.unregisterCallback(cb);
        calls.remove(call);
        changed();
    }

    @Override
    public void onCallAudioStateChanged(CallAudioState state) {
        changed();
    }

    @Override
    public void onBringToForeground(boolean showDialpad) {
        showUi();
    }

    private void showUi() {
        Intent i = new Intent(this, InCallActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
        try {
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    private void changed() {
        updateNotification();
        if (listener != null) listener.onCallsChanged();
    }

    // ---------------- уведомление «идёт вызов» ----------------

    private void updateNotification() {
        Call c = primary();
        if (c == null || c.getState() == Call.STATE_DISCONNECTED) { cancelNotification(); return; }
        int st = c.getState();
        String title = st == Call.STATE_RINGING ? "Входящий вызов"
                : st == Call.STATE_HOLDING ? "Вызов на удержании" : "Идёт вызов";
        String who = InCallActivity.nameOf(this, c);
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, InCallActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this)
                .setSmallIcon(R.drawable.ic_stat_call)
                .setContentTitle(title)
                .setContentText(who)
                .setContentIntent(pi)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_CALL)
                .setPriority(Notification.PRIORITY_MAX);
        if (st == Call.STATE_ACTIVE && c.getDetails().getConnectTimeMillis() > 0) {
            b.setUsesChronometer(true).setWhen(c.getDetails().getConnectTimeMillis()).setShowWhen(true);
        }
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTIF, b.build());
    }

    private void cancelNotification() {
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(NOTIF);
    }

    // ---------------- общее для экранов ----------------

    /** Главный вызов: входящий, затем набираемый, активный, на удержании. */
    static Call primary() {
        Call best = null;
        int bestRank = -1;
        for (Call c : calls) {
            if (c.getParent() != null) continue; // участник конференции — показываем конференцию
            int r = rank(c.getState());
            if (r > bestRank) { best = c; bestRank = r; }
        }
        return best;
    }

    /** Второй вызов (на удержании или ожидающий), кроме primary. */
    static Call secondary(Call primary) {
        Call best = null;
        int bestRank = -1;
        for (Call c : calls) {
            if (c == primary || c.getParent() != null || c.getState() == Call.STATE_DISCONNECTED) continue;
            int r = rank(c.getState());
            if (r > bestRank) { best = c; bestRank = r; }
        }
        return best;
    }

    private static int rank(int state) {
        switch (state) {
            case Call.STATE_RINGING: return 6;
            case Call.STATE_SELECT_PHONE_ACCOUNT: return 5;
            case Call.STATE_DIALING:
            case Call.STATE_CONNECTING:
            case Call.STATE_NEW: return 4;
            case Call.STATE_ACTIVE: return 3;
            case Call.STATE_HOLDING: return 2;
            case Call.STATE_DISCONNECTING: return 1;
            default: return 0;
        }
    }

    static boolean hasLiveCall() {
        for (Call c : calls) {
            int s = c.getState();
            if (s != Call.STATE_DISCONNECTED && s != Call.STATE_DISCONNECTING) return true;
        }
        return false;
    }

    static CallAudioState audio() {
        return instance != null ? instance.getCallAudioState() : null;
    }

    static void toggleMute() {
        CallAudioState a = audio();
        if (instance != null && a != null) instance.setMuted(!a.isMuted());
    }

    static void toggleSpeaker() {
        CallAudioState a = audio();
        if (instance == null || a == null) return;
        if (a.getRoute() == CallAudioState.ROUTE_SPEAKER) instance.setAudioRoute(CallAudioState.ROUTE_WIRED_OR_EARPIECE);
        else instance.setAudioRoute(CallAudioState.ROUTE_SPEAKER);
    }

    static void setRoute(int route) {
        if (instance != null) instance.setAudioRoute(route);
    }
}
