package il.carvoice.he;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Hebrew in-car voice commands. Started from the app icon, the steering-wheel voice key (DriveDeck routes it here)
 * or VOICE_COMMAND / ASSIST.
 *
 * Voice 8: listens in place (SpeechRecognizer) with a small panel at the bottom of the screen instead of Google's
 * full recogniser screen; prefers the online recogniser and falls back to the on-device one when there is no
 * internet; answers out loud (Hebrew text-to-speech); and when a sentence is not a command it does not stop at
 * "not understood": it asks about the most likely meaning ("לנגן את X?") and listens for yes / no / a choice.
 * Without the microphone permission or a recognition service it uses Google's recogniser screen as before.
 *
 * Voice 10: "הקלטה להידור הסת״ם" in the same panel (a button, the words "הקלט" / "הקלטה", or the wheel key when
 * set to it): records a note into the outbox (CarRecorder), says it is saved, and shows whether it reached
 * hidur-hastam or waits for the network (OutboxJob sends it by itself; nothing to do in the car).
 * One launcher icon for the whole app: settings, the car check and the equalizer are buttons in this panel
 * (their activities stay, without their own icons).
 */
public class VoiceActivity extends Activity {
    private static final int REQ = 7301, REQ_PERM = 7302;
    static final int VERSION = 11;
    static final String EXTRA_RECORD = "record";
    private static final String MIC = "android.permission.RECORD_AUDIO";

    private final Handler main = new Handler(Looper.getMainLooper());
    private SpeechRecognizer rec;
    private TextToSpeech tts;
    private volatile boolean ttsReady;
    private boolean offline;              // retry on the on-device recogniser after a network error
    private boolean confirming;           // the last question was "did you mean ...?"
    private List<Parser.Cmd> options = new ArrayList<Parser.Cmd>();
    private String asked = "";
    private boolean closing;

    private TextView title, heard;
    private LinearLayout choices;
    private Button recBtn;
    private Commands commands;
    private CarRecorder recorder;
    private boolean wantRecord;   // opened to record (wheel key / typed command), waiting for the mic permission
    private String savedId;       // the recording whose upload the panel follows

    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b != null) return; // recreated while Google's recogniser screen is open: its result still arrives here
        Commands.clearHistory(this);
        commands = new Commands(this);
        recorder = new CarRecorder(this);
        buildPanel();
        if (heard != null) heard.setText("");
        OutboxJob.schedule(this); // anything left from an earlier drive
        Intent in = getIntent();
        wantRecord = in != null && in.getBooleanExtra(EXTRA_RECORD, false);
        try {
            tts = new TextToSpeech(getApplicationContext(), new TextToSpeech.OnInitListener() {
                public void onInit(int status) {
                    if (status != 0 || tts == null) return;
                    int r = tts.setLanguage(new Locale("he", "IL"));
                    ttsReady = r >= 0;
                    if (!ttsReady) Log.i(Commands.TAG, "no Hebrew text-to-speech voice (" + r + ")");
                }
            });
        } catch (Throwable e) {
            Log.w(Commands.TAG, "tts: " + e);
        }
        if (checkSelfPermission(MIC) != 0) {
            requestPermissions(new String[] { MIC }, REQ_PERM);
            return;
        }
        if (wantRecord) startRecording(); else start();
    }

    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        if (req != REQ_PERM) return;
        boolean ok = res != null && res.length > 0 && res[0] == 0;
        if (wantRecord) { if (ok) startRecording(); else done("אין הרשאת מיקרופון להקלטה", true); return; }
        if (ok) start(); else legacy();
    }

    private void start() {
        try {
            if (SpeechRecognizer.isRecognitionAvailable(this)) {
                rec = SpeechRecognizer.createSpeechRecognizer(this);
                rec.setRecognitionListener(listener);
                listen();
                return;
            }
        } catch (Throwable e) {
            Log.w(Commands.TAG, "in-place recogniser: " + e);
        }
        legacy();
    }

    private void listen() {
        if (closing || rec == null) return;
        Intent i = new Intent("android.speech.action.RECOGNIZE_SPEECH");
        i.putExtra("android.speech.extra.LANGUAGE_MODEL", "free_form");
        i.putExtra("android.speech.extra.LANGUAGE", "he-IL");
        i.putExtra("android.speech.extra.LANGUAGE_PREFERENCE", "he-IL");
        i.putExtra("android.speech.extra.ONLY_RETURN_LANGUAGE_PREFERENCE", true);
        i.putExtra("android.speech.extra.PARTIAL_RESULTS", true);
        i.putExtra("android.speech.extra.MAX_RESULTS", 5);
        i.putExtra("calling_package", getPackageName());
        if (offline) i.putExtra("android.speech.extra.PREFER_OFFLINE", true);
        title.setText(confirming ? asked : offline ? "מקשיב… (בלי אינטרנט)" : "מקשיב…");
        try {
            rec.startListening(i);
            Log.i(Commands.TAG, "listening in place (voice app " + VERSION + (offline ? ", offline" : "") + ")");
        } catch (Throwable e) {
            Log.w(Commands.TAG, "startListening: " + e);
            legacy();
        }
    }

    private final RecognitionListener listener = new RecognitionListener() {
        public void onReadyForSpeech(Bundle p) { }
        public void onBeginningOfSpeech() { }
        public void onRmsChanged(float db) { }
        public void onBufferReceived(byte[] buf) { }
        public void onEndOfSpeech() { if (!confirming) title.setText("רגע…"); }
        public void onEvent(int type, Bundle p) { }

        public void onPartialResults(Bundle p) {
            ArrayList<String> l = p == null ? null : p.getStringArrayList("results_recognition");
            if (l != null && !l.isEmpty() && l.get(0) != null) heard.setText(l.get(0));
        }

        public void onResults(Bundle p) {
            ArrayList<String> l = p == null ? null : p.getStringArrayList("results_recognition");
            Log.i(Commands.TAG, "heard " + l);
            if (confirming) answer(l); else handle(l);
        }

        public void onError(int err) {
            Log.i(Commands.TAG, "recogniser error " + err + (offline ? " (offline)" : ""));
            // 1 network timeout, 2 network, 4 server: try the on-device recogniser once
            if (!offline && (err == 1 || err == 2 || err == 4)) { offline = true; listen(); return; }
            if (err == 9) { legacy(); return; } // no permission for the service
            String msg;
            if (err == 6 || err == 7) msg = confirming ? "לא שמעתי תשובה" : "לא שמעתי כלום";
            else if (offline) msg = "אין אינטרנט, ועברית לזיהוי דיבור בלי אינטרנט לא מותקנת (הגדרות Google ← קול ← זיהוי דיבור אופליין ← עברית)";
            else msg = "זיהוי הדיבור נכשל (" + err + ")";
            commands.note("", msg);
            done(msg, false);
        }
    };

    /** A sentence was heard: run it, or ask about its most likely meaning. */
    private void handle(List<String> l) {
        if (l == null || l.isEmpty()) { done("לא שמעתי כלום", false); return; }
        String first = l.get(0);
        heard.setText(first);
        Parser.Cmd c = Smart.understand(l);
        if (c != null) { run(first, c); return; }
        options = Smart.guesses(first);
        if (options.isEmpty()) {
            commands.note(first, "לא הבנתי");
            done("לא הבנתי. אפשר לומר \"עזרה\" לרשימת הפקודות", true);
            return;
        }
        ask(first);
    }

    private void ask(String first) {
        confirming = true;
        asked = "לא בטוח שהבנתי. " + Smart.describe(options.get(0)) + "?";
        title.setText(asked);
        choices.removeAllViews();
        for (final Parser.Cmd o : options) {
            Button btn = new Button(this);
            btn.setText(Smart.describe(o));
            btn.setTextSize(20);
            btn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { stopListening(); run(heard.getText() == null ? "" : heard.getText().toString(), o); }
            });
            choices.addView(btn);
        }
        choices.setVisibility(View.VISIBLE);
        say(asked, new Runnable() {
            public void run() {
                if (rec != null) { listen(); return; }
                // Google's screen cannot be asked again: the buttons stay for a while
                main.postDelayed(new Runnable() { public void run() { if (confirming) close(); } }, 12000L);
            }
        });
    }

    /** The answer to "did you mean ...?". */
    private void answer(List<String> l) {
        confirming = false;
        String s = l == null || l.isEmpty() ? "" : l.get(0);
        if (s == null) s = "";
        int yn = Smart.yesNo(s);
        if (yn == 1) { run(s, options.get(0)); return; }
        if (yn == 0) { commands.note(s, "בוטל"); done("בסדר", false); return; }
        int k = Smart.pick(s, options);
        if (k >= 0) { run(s, options.get(k)); return; }
        Parser.Cmd c = Smart.understand(l);
        if (c != null) { run(s, c); return; }
        commands.note(s, "לא הבנתי");
        done("לא הבנתי", false);
    }

    private void run(String said, Parser.Cmd c) {
        confirming = false;
        choices.setVisibility(View.GONE);
        if (Parser.RECORD.equals(c.kind)) { commands.note(said, "הקלטה להידור הסת\"ם"); startRecording(); return; }
        String r = commands.execSafe(c);
        Log.i(Commands.TAG, "\"" + said + "\" -> " + c + " -> " + r);
        commands.note(said, r);
        done(r, false);
    }

    /** Show and say the outcome, then close (after the sentence was spoken). */
    private void done(String text, boolean longer) {
        title.setText(text);
        if (heard != null) heard.setText("");
        final long until = System.currentTimeMillis() + (longer ? 3500L : 1200L);
        say(text, new Runnable() {
            public void run() {
                long left = until - System.currentTimeMillis();
                main.postDelayed(new Runnable() { public void run() { close(); } }, left > 0 ? left : 0);
            }
        });
    }

    /** Speak a sentence (if a Hebrew voice exists), then run next once; next runs anyway after a time limit. */
    private void say(String text, final Runnable next) {
        final boolean[] once = { false };
        final Runnable go = new Runnable() {
            public void run() { if (once[0]) return; once[0] = true; if (!closing) next.run(); }
        };
        if (!ttsReady || !speechOn()) { main.postDelayed(go, 300L); return; }
        try {
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                public void onStart(String id) { }
                public void onDone(String id) { main.post(go); }
                public void onError(String id) { main.post(go); }
            });
            tts.speak(text, 0, null, "say");
            main.postDelayed(go, 1500L + text.length() * 110L);
        } catch (Throwable e) {
            main.postDelayed(go, 300L);
        }
    }

    private boolean speechOn() {
        try { return getSharedPreferences("voice", 0).getBoolean("speak", true); } catch (Throwable e) { return true; }
    }

    private void stopListening() {
        try { if (rec != null) rec.cancel(); } catch (Throwable ignored) { }
    }

    private void close() {
        if (closing || (recorder != null && recorder.recording())) return; // a recording ends only with "סיום"
        closing = true;
        if (heard != null) heard.setText("");
        stopListening();
        finish();
    }

    protected void onDestroy() {
        closing = true;
        if (recorder != null && recorder.recording()) recorder.stop(null); // leaving the screen still saves it
        try { if (rec != null) rec.destroy(); } catch (Throwable ignored) { }
        try { if (tts != null) tts.shutdown(); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ the panel

    private void buildPanel() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0x55000000);
        root.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { close(); } }); // not while recording

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(1);
        card.setLayoutDirection(1);
        card.setBackgroundColor(0xF0202124);
        card.setPadding(48, 28, 48, 28);
        card.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { } }); // taps on the card stay

        title = new TextView(this);
        title.setTextSize(24);
        title.setTextColor(0xFFFFFFFF);
        title.setText("🎤 מקשיב…");
        card.addView(title);

        heard = new TextView(this);
        heard.setTextSize(20);
        heard.setTextColor(0xFFB0C4FF);
        heard.setPadding(0, 10, 0, 6);
        card.addView(heard);

        choices = new LinearLayout(this);
        choices.setOrientation(0);
        choices.setLayoutDirection(1);
        choices.setVisibility(View.GONE);
        card.addView(choices);

        recBtn = new Button(this);
        recBtn.setTextSize(26);
        recBtn.setPadding(24, 28, 24, 28);
        recBtn.setText("⏺  הקלטה להידור הסת\"ם");
        recBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { if (recorder.recording()) finishRecording(); else startRecording(); }
        });
        card.addView(recBtn);

        // voice 10: the app's other screens, instead of three more launcher icons
        LinearLayout more = new LinearLayout(this);
        more.setOrientation(0);
        more.setLayoutDirection(1);
        more.addView(small("הגדרות", new Runnable() { public void run() {
            startActivity(new Intent(VoiceActivity.this, SettingsActivity.class).addFlags(0x10000000)); } }));
        more.addView(small("בדיקת רכב", new Runnable() { public void run() {
            SettingsActivity.send(VoiceActivity.this, "OBD", null, null); } }));
        more.addView(small("אקולייזר", new Runnable() { public void run() { EqActivity.open(VoiceActivity.this); } }));
        card.addView(more);

        root.addView(card, new FrameLayout.LayoutParams(-1, -2, 80)); // MATCH_PARENT x WRAP_CONTENT, BOTTOM
        setContentView(root);
    }

    private Button small(String label, final Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(18);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (recorder.recording()) return; // finish the recording first
                stopListening();
                action.run();
                close();
            }
        });
        return b;
    }

    // ------------------------------------------------------------------ recording for hidur-hastam (voice 10)

    private boolean recRetried;

    private void startRecording() {
        if (closing || recorder.recording()) return;
        wantRecord = false;
        confirming = false;
        stopListening();
        choices.setVisibility(View.GONE);
        if (!recorder.start(new CarRecorder.Listener() {
            public void onLimit() { main.post(new Runnable() { public void run() { finishRecording(); } }); }
        })) {
            // the recogniser may still hold the microphone for a moment
            if (!recRetried) {
                recRetried = true;
                main.postDelayed(new Runnable() { public void run() { startRecording(); } }, 600L);
                return;
            }
            recRetried = false;
            done("המיקרופון לא זמין – נסה שוב", true);
            return;
        }
        recRetried = false;
        recBtn.setText("⏹  סיום ושמירה");
        heard.setText("ההקלטה נשמרת במכשיר ונשלחת לבד להידור הסת\"ם כשיש רשת.");
        tick();
    }

    private void tick() {
        if (!recorder.recording()) return;
        long s = recorder.elapsedMs() / 1000;
        title.setText("🔴 מקליט  " + (s / 60) + ":" + (s % 60 < 10 ? "0" : "") + (s % 60));
        main.postDelayed(new Runnable() { public void run() { tick(); } }, 1000L);
    }

    private void finishRecording() {
        if (!recorder.recording()) return;
        Outbox.Entry e = recorder.stop(null);
        recBtn.setVisibility(View.GONE);
        if (e == null) { done("לא הוקלט כלום", false); return; }
        savedId = e.id;
        title.setText("✓ נשמר במכשיר");
        heard.setText("שולח להידור הסת\"ם…");
        say("ההקלטה נשמרה", new Runnable() { public void run() { } });
        follow(System.currentTimeMillis() + 90_000L);
    }

    /** Show the upload's progress for a while; the job keeps trying after the panel closes. */
    private void follow(final long until) {
        if (closing) return;
        Outbox.Entry e = OutboxJob.box(this).get(savedId);
        String state;
        boolean last;
        if (e == null) { state = "✓ נשלח להידור הסת\"ם"; last = true; }
        else if (Outbox.HELD.equals(e.state)) { state = "⚠ " + e.error + " (ההקלטה שמורה במכשיר)"; last = true; }
        else if (Outbox.SENDING.equals(e.state)) { state = "שולח להידור הסת\"ם…"; last = false; }
        else if (e.error == null) { state = "ממתין לרשת – יישלח לבד"; last = false; }
        else if (e.error.contains("חיבור")) { state = "ממתין לרשת – יישלח לבד"; last = false; }
        else { state = e.error + " – יישלח שוב לבד"; last = false; }
        heard.setText(state);
        if (last || System.currentTimeMillis() > until) {
            main.postDelayed(new Runnable() { public void run() { close(); } }, last ? 4000L : 2500L);
            return;
        }
        main.postDelayed(new Runnable() { public void run() { follow(until); } }, 1000L);
    }

    // ------------------------------------------------------------------ Google's recogniser screen (fallback)

    private void legacy() {
        Intent i = new Intent("android.speech.action.RECOGNIZE_SPEECH");
        i.putExtra("android.speech.extra.LANGUAGE_MODEL", "free_form");
        i.putExtra("android.speech.extra.LANGUAGE", "he-IL");
        i.putExtra("android.speech.extra.LANGUAGE_PREFERENCE", "he-IL");
        i.putExtra("android.speech.extra.ONLY_RETURN_LANGUAGE_PREFERENCE", true);
        i.putExtra("android.speech.extra.PROMPT", "דבר עכשיו…");
        i.putExtra("android.speech.extra.MAX_RESULTS", 5);
        try {
            startActivityForResult(i, REQ);
            Log.i(Commands.TAG, "listening with Google's screen (voice app " + VERSION + ")");
        } catch (Throwable e) {
            Log.w(Commands.TAG, "no speech recogniser: " + e);
            done("לא נמצא זיהוי דיבור של Google – יש להתקין את אפליקציית Google", true);
        }
    }

    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ) return;
        if (commands == null) commands = new Commands(this);
        ArrayList<String> list = data == null ? null : data.getStringArrayListExtra("android.speech.extra.RESULTS");
        Log.i(Commands.TAG, "recogniser result code " + res + ", " + (list == null ? "no" : String.valueOf(list.size())) + " candidates");
        if (title == null) { // recreated activity: no panel, the old behaviour
            if (res == -1 || (list != null && !list.isEmpty())) commands.run(list);
            finish();
            return;
        }
        if (list == null || list.isEmpty()) { close(); return; }
        handle(list);
    }
}
