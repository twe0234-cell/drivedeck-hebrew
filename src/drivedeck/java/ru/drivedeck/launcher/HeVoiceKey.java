package ru.drivedeck.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * he-18: stop overwriting /data/tw/speech_name so Topway Car Settings keeps whatever voice app
 * the user selected (e.g. Gemini or Google). Performs a single one-time migration from he-16/17's
 * WheelKeyActivity back to Gemini if Gemini is installed, then never touches speech_name again.
 */
final class HeVoiceKey {
    static final String FILE = "/data/tw/speech_name";
    static final int MIN_VOICE = 9; // first voice app with WheelKeyActivity
    private static final String PREF_RESTORED = "he18_speech_restored";
    private static volatile boolean sSuTried = false;

    static void pointAsync(final Context app, final String why) {
        new Thread(new Runnable() {
            public void run() { point(app, why); }
        }, "dd-he-voicekey").start();
    }

    private static synchronized void point(Context app, String why) {
        if (app == null) return;
        SharedPreferences he = app.getSharedPreferences(RootBootEnforcer.HE_PREFS, 0);
        boolean restored = he.getBoolean(PREF_RESTORED, false);
        String cur = read();
        if (!SpeechName.shouldRestoreFromWheelKey(cur, restored)) {
            if (!restored) he.edit().putBoolean(PREF_RESTORED, true).apply();
            return;
        }
        try {
            if (app.getPackageManager().getLaunchIntentForPackage(SpeechName.BARD_PKG) == null) {
                he.edit().putBoolean(PREF_RESTORED, true).apply();
                return;
            }
        } catch (Throwable ignored) {
            return;
        }
        boolean ok = false;
        File f = new File(FILE);
        if (f.isFile()) {
            // overwrite in place: the file keeps its owner, mode and SELinux label (com.tw.service must read it)
            try {
                FileOutputStream out = new FileOutputStream(f);
                try { out.write(SpeechName.BARD_CONTENT.getBytes("UTF-8")); } finally { out.close(); }
                ok = SpeechName.pointsAtBard(read());
            } catch (Throwable e) {
                HeLog.w("voice key: direct restore refused, trying su", e);
            }
        }
        if (!ok) {
            if (sSuTried) return;
            sSuTried = true;
            String cmd = "printf '%s\\n%s\\n' " + SpeechName.BARD_PKG + " " + SpeechName.BARD_CLS + " > " + FILE
                    + "; chmod 666 " + FILE + "; restorecon " + FILE;
            try {
                Runtime.getRuntime().exec(new String[] { "su", "-c", cmd }).waitFor();
            } catch (Throwable e) {
                HeLog.w("voice key: su restore failed", e);
            }
            ok = SpeechName.pointsAtBard(read());
        }
        if (ok) he.edit().putBoolean(PREF_RESTORED, true).apply();
        HeLog.i("voice key (migrate/" + why + "): restored speech_name from WheelKeyActivity to Gemini"
                + (ok ? "" : " (failed)"));
    }

    /**
     * he-17: the voice app (10+) keeps recordings for hidur-hastam until they are uploaded; tell it the car woke
     * (explicit broadcast, allowed to a manifest receiver). At process start also keep system log lines (HeRemote).
     */
    static void kickOutboxAsync(final Context app, final boolean processStart) {
        new Thread(new Runnable() {
            public void run() {
                if (processStart) HeRemote.keepSystemLines();
                try {
                    if (app.getPackageManager().getPackageInfo(SpeechName.PKG, 0).versionCode < 10) return;
                    app.sendBroadcast(new android.content.Intent("il.carvoice.he.OUTBOX")
                            .setClassName(SpeechName.PKG, "il.carvoice.he.OutboxReceiver"));
                } catch (Throwable ignored) { }
            }
        }, "dd-he-outbox").start();
    }

    static String read() {
        try {
            File f = new File(FILE);
            if (!f.isFile()) return null;
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] buf = new byte[512];
                int n = in.read(buf);
                return n <= 0 ? "" : new String(buf, 0, n, "UTF-8");
            } finally {
                in.close();
            }
        } catch (Throwable e) {
            return "?" + e.getClass().getSimpleName();
        }
    }

    /** For the remote log header: what the key opens, and whether a short or a long press does it. */
    static String state(Context app) {
        String mode = "?";
        try { mode = Settings.System.getString(app.getContentResolver(), "SWC_VOICE_MODE"); } catch (Throwable ignored) { }
        return "speech_name=" + SpeechName.oneLine(read()) + " SWC_VOICE_MODE=" + mode;
    }
}
