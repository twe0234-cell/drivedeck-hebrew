package il.carvoice.he;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * Voice 9: what the steering-wheel voice key opens.
 *
 * The key goes from the car to the unit's system service (com.tw.service), which opens the activity named in
 * /data/tw/speech_name; DriveDeck points that file here. Opening Google from that file directly fires a generic
 * VOICE_COMMAND that DriveDeck and this app also answer, so this activity opens the chosen assistant explicitly:
 * Gemini (default), the Hebrew assistant, or (voice 10) a recording for hidur-hastam (settings: "כפתור הקול בהגה").
 */
public class WheelKeyActivity extends Activity {
    static final String GSA = "com.google.android.googlequicksearchbox";
    static final String PREF = "wheel_target", GEMINI = "gemini", HEBREW = "hebrew", RECORD = "record";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String target = GEMINI;
        try { target = getSharedPreferences("voice", 0).getString(PREF, GEMINI); } catch (Throwable ignored) { }
        if (GEMINI.equals(target) && openGemini()) { finish(); return; }
        openHebrew(RECORD.equals(target));
        finish();
    }

    private boolean openGemini() {
        for (String action : new String[] { "android.intent.action.VOICE_COMMAND", "android.intent.action.ASSIST",
                "android.intent.action.VOICE_ASSIST" }) {
            try {
                startActivity(new Intent(action).setPackage(GSA).addFlags(0x10000000));
                Log.i(Commands.TAG, "wheel voice key -> Gemini (" + action + ")");
                return true;
            } catch (Throwable e) {
                Log.w(Commands.TAG, "wheel voice key: " + action + " to Google failed: " + e);
            }
        }
        try {
            Intent bard = getPackageManager().getLaunchIntentForPackage("com.google.android.apps.bard");
            if (bard != null) {
                bard.addFlags(0x10000000);
                startActivity(bard);
                Log.i(Commands.TAG, "wheel voice key -> Bard launcher");
                return true;
            }
        } catch (Throwable e) {
            Log.w(Commands.TAG, "wheel voice key: Bard launch failed: " + e);
        }
        return false;
    }

    private void openHebrew(boolean record) {
        try {
            startActivity(new Intent().setClassName(getPackageName(), "il.carvoice.he.VoiceActivity")
                    .putExtra(VoiceActivity.EXTRA_RECORD, record).addFlags(0x10000000));
            Log.i(Commands.TAG, "wheel voice key -> " + (record ? "recording for hidur-hastam" : "Hebrew assistant"));
        } catch (Throwable e) {
            Log.w(Commands.TAG, "wheel voice key: Hebrew assistant failed: " + e);
        }
    }
}
