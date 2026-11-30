package ru.drivedeck.launcher;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;

import java.lang.reflect.Method;

/**
 * he-18: listens directly to Topway MCU key events (TWUtil 0x0201) from DriveDeck (uid 1000).
 *
 * - Logs every steering-wheel / panel MCU key to HeLog so presses are always observable.
 * - Opens Gemini (via WheelKeyActivity or directly) on 0x5a for both short (arg1=1) and long (arg1=2) press.
 * - Opens Topway Bluetooth / Dialer (com.tw.bt) on 0x18 / 0x2f when no call is active.
 */
final class HeMcuKey {
    private static final String GSA = "com.google.android.googlequicksearchbox";
    private static final long DEBOUNCE_MS = 1500L;

    private static volatile boolean sStarted = false;
    private static volatile Object sTwUtil;
    private static volatile Handler sHandler;
    private static volatile long sLastVoice = 0L;
    private static volatile long sLastPhone = 0L;

    private HeMcuKey() { }

    static void init(final Context app) {
        if (app == null || sStarted) return;
        sStarted = true;
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            public void run() { startOnMain(app); }
        });
    }

    private static void startOnMain(final Context app) {
        try {
            Class<?> cls = Class.forName("android.tw.john.TWUtil");
            Object tw = cls.getConstructor().newInstance();
            short[] filter = new short[] { (short) McuKeyRule.MSG_KEY };
            int rc;
            try {
                Method open1 = cls.getMethod("open", short[].class);
                rc = (Integer) open1.invoke(tw, (Object) filter);
            } catch (NoSuchMethodException e) {
                Method open2 = cls.getMethod("open", short[].class, int.class);
                rc = (Integer) open2.invoke(tw, filter, -1);
            }
            if (rc != 0) {
                HeLog.i("mcu keys: TWUtil.open returned " + rc);
                return;
            }
            cls.getMethod("start").invoke(tw);
            final Handler main = new Handler(Looper.getMainLooper()) {
                @Override
                public void handleMessage(Message msg) {
                    onMessage(app, this, msg);
                }
            };
            cls.getMethod("addHandler", String.class, Handler.class).invoke(tw, "DriveDeckHe", main);
            sTwUtil = tw;
            sHandler = main;
            HeLog.i("mcu keys: listening on TWUtil 0x201");
        } catch (Throwable e) {
            HeLog.w("mcu keys: TWUtil init failed", e);
        }
    }

    private static void onMessage(final Context app, Handler main, Message msg) {
        if (msg == null || msg.what != McuKeyRule.MSG_KEY) return;
        HeLog.i("mcu key 0x" + Integer.toHexString(msg.arg2) + " (" + msg.arg2 + ") arg1=" + msg.arg1
                + " fg=" + HeHome.foreground());
        HeHome.disarm("mcu key " + msg.arg2);
        int act = McuKeyRule.actionFor(msg.what, msg.arg1, msg.arg2, HeCall.inCall(app));
        long now = SystemClock.elapsedRealtime();
        if (act == McuKeyRule.ACT_VOICE) {
            if (sLastVoice > 0L && now - sLastVoice < DEBOUNCE_MS) return;
            sLastVoice = now;
            final int pressType = msg.arg1;
            if (pressType == 1) {
                main.postDelayed(new Runnable() {
                    public void run() { launchVoiceNow(app, pressType); }
                }, 250L);
            } else {
                launchVoiceNow(app, pressType);
            }
        } else if (act == McuKeyRule.ACT_PHONE) {
            if (sLastPhone > 0L && now - sLastPhone < DEBOUNCE_MS) return;
            sLastPhone = now;
            HeCall.openPhone(app, "mcu key 0x" + Integer.toHexString(msg.arg2));
        }
    }

    private static void launchVoiceNow(Context app, int pressType) {
        try {
            Intent wheel = new Intent().setClassName(SpeechName.PKG, SpeechName.CLS).addFlags(0x10000000);
            app.startActivity(wheel);
            HeLog.i("mcu voice (arg1=" + pressType + ") -> WheelKeyActivity");
            return;
        } catch (Throwable e) {
            HeLog.w("mcu voice -> WheelKeyActivity failed", e);
        }
        for (String action : new String[] { "android.intent.action.VOICE_COMMAND",
                "android.intent.action.ASSIST", "android.intent.action.VOICE_ASSIST" }) {
            try {
                app.startActivity(new Intent(action).setPackage(GSA).addFlags(0x10000000));
                HeLog.i("mcu voice (arg1=" + pressType + ") -> GSA " + action);
                return;
            } catch (Throwable ignored) { }
        }
        try {
            Intent bard = app.getPackageManager().getLaunchIntentForPackage(SpeechName.BARD_PKG);
            if (bard != null) {
                bard.addFlags(0x10000000);
                app.startActivity(bard);
                HeLog.i("mcu voice (arg1=" + pressType + ") -> Bard launch");
                return;
            }
        } catch (Throwable e) {
            HeLog.w("mcu voice -> Bard failed", e);
        }
        HeLog.i("mcu voice (arg1=" + pressType + "): no Gemini/voice target found");
    }
}
