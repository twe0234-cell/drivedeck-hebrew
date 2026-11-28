package il.carvoice.he;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The assistant's own screen ("הגדרות" in the assistant panel since voice 10, no icon of its own): what can be said, what was heard lately,
 * a typed command for testing without the microphone, and DriveDeck's GitHub updates / remote log. The DriveDeck
 * actions are explicit broadcasts to DriveDeck (the system app does the work and answers on screen).
 */
public class SettingsActivity extends Activity {
    static final String DD_PKG = "ru.drivedeck.launcher";
    static final String DD_RECEIVER = "ru.drivedeck.launcher.VoiceBootReceiver";

    static void send(android.content.Context c, String action, String key, String value) {
        Intent i = new Intent("ru.drivedeck.he." + action);
        i.setClassName(DD_PKG, DD_RECEIVER);
        if (key != null && value != null) i.putExtra(key, value);
        c.sendBroadcast(i);
    }

    private static final String HELP =
            "מוזיקה: \"הבא\", \"קודם\", \"עצור\", \"המשך\", \"תגביר\", \"תנמיך\"\n"
            + "ניגון: \"תנגן את ישי ריבו\", \"שירים של אברהם פריד\"\n"
            + "זמר דרייב: \"לייק\", \"עקוב אחרי האמן\"\n"
            + "ניווט: \"נווט הביתה\", \"נווט לעבודה\", \"קח אותי לירושלים\"\n"
            + "אפליקציות: \"פתח וויז\", \"פתח יוטיוב\", \"פתח הגדרות\" (כל אפליקציה בשמה), \"מסך הבית\"\n"
            + "רכב: \"בדיקת רכב\", \"קודי תקלה\"\n"
            + "שאלות: \"מה השעה\", \"איזה יום היום\"\n"
            + "ואם משהו לא ברור – העוזר שואל \"לנגן את …?\" / \"לנווט אל …?\" ואפשר לענות \"כן\", \"לא\", \"נווט\" או \"פתח\"\n"
            + "הקלטה להידור הסת\"ם: \"הקלט\", \"הקלטה\"\n"
            + "מערכת: \"בדוק עדכונים\", \"שלח לוג\", \"עזרה\"";

    private TextView history;

    static String wheelLabel(String target) {
        if (WheelKeyActivity.HEBREW.equals(target)) return "כפתור הקול בהגה: העוזר העברי (לחץ להחלפה)";
        if (WheelKeyActivity.RECORD.equals(target)) return "כפתור הקול בהגה: הקלטה להידור הסת\"ם (לחץ להחלפה)";
        return "כפתור הקול בהגה: Gemini (לחץ להחלפה)";
    }

    /** Gemini -> Hebrew assistant -> recording -> Gemini. */
    static String nextWheel(String target) {
        if (WheelKeyActivity.GEMINI.equals(target)) return WheelKeyActivity.HEBREW;
        if (WheelKeyActivity.HEBREW.equals(target)) return WheelKeyActivity.RECORD;
        return WheelKeyActivity.GEMINI;
    }

    private TextView outbox;

    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("עוזר קולי – הגדרות");
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(1);
        col.setPadding(48, 32, 48, 32);
        col.setLayoutDirection(1);

        col.addView(text("מה אפשר להגיד", 26));
        col.addView(text(HELP, 18));

        col.addView(text("בדיקה בלי מיקרופון", 26));
        final EditText typed = new EditText(this);
        typed.setHint("הקלד פקודה, למשל: פתח וויז");
        typed.setSingleLine(true);
        col.addView(typed);
        col.addView(button("בצע את הפקודה", new View.OnClickListener() {
            public void onClick(View v) {
                CharSequence s = typed.getText();
                String t = s == null ? "" : s.toString().trim();
                if (t.isEmpty()) { toast("הקלד פקודה קודם"); return; }
                java.util.ArrayList<String> one = new java.util.ArrayList<String>();
                one.add(t);
                new Commands(SettingsActivity.this).run(one);
                showHistory();
            }
        }));

        final android.content.SharedPreferences vp = getSharedPreferences("voice", 0);
        final Button speak = new Button(this);
        speak.setTextSize(20);
        speak.setText(vp.getBoolean("speak", true) ? "תשובות בקול: פועל (לחץ לכיבוי)" : "תשובות בקול: כבוי (לחץ להפעלה)");
        speak.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean on = !vp.getBoolean("speak", true);
                vp.edit().putBoolean("speak", on).apply();
                speak.setText(on ? "תשובות בקול: פועל (לחץ לכיבוי)" : "תשובות בקול: כבוי (לחץ להפעלה)");
            }
        });
        col.addView(speak);

        // voice 9: what the steering-wheel voice key opens (WheelKeyActivity; DriveDeck points the key there)
        final Button wheel = new Button(this);
        wheel.setTextSize(20);
        wheel.setText(wheelLabel(vp.getString(WheelKeyActivity.PREF, WheelKeyActivity.GEMINI)));
        wheel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String next = nextWheel(vp.getString(WheelKeyActivity.PREF, WheelKeyActivity.GEMINI));
                vp.edit().putString(WheelKeyActivity.PREF, next).apply();
                wheel.setText(wheelLabel(next));
            }
        });
        col.addView(wheel);
        col.addView(text("בלי אינטרנט: העוזר עובר לבד לזיהוי דיבור במכשיר. צריך שתהיה מותקנת עברית ב: "
                + "הגדרות Google ← קול ← זיהוי דיבור אופליין.", 16));

        // voice 10: recordings for hidur-hastam
        col.addView(text("הקלטות להידור הסת\"ם", 26));
        col.addView(text("הקלטה: בחלון העוזר הקולי (כפתור \"הקלטה להידור הסת\"ם\" או לומר \"הקלט\"), או מכפתור הקול בהגה אם "
                + "בחרת בו למעלה. כל הקלטה נשמרת קודם במכשיר ונשלחת לבד כשיש רשת; היא נמחקת מהמכשיר רק אחרי שהידור הסת\"ם "
                + "אישר שקלט אותה.", 18));
        outbox = text("", 18);
        col.addView(outbox);
        final EditText key = new EditText(this);
        key.setHint("מפתח העלאה של הידור הסת\"ם");
        key.setSingleLine(true);
        key.setInputType(0x81); // text | password
        col.addView(key);
        col.addView(button("שמור מפתח העלאה", new View.OnClickListener() {
            public void onClick(View v) {
                CharSequence s = key.getText();
                String t = s == null ? "" : s.toString().trim();
                if (t.isEmpty()) { toast("הדבק את המפתח קודם"); return; }
                boolean ok = Secret.save(SettingsActivity.this, t);
                key.setText("");
                toast(ok ? "המפתח נשמר (מוצפן במכשיר)" : "שמירת המפתח נכשלה");
                if (ok) { OutboxJob.box(SettingsActivity.this).retryAllNow(); OutboxJob.schedule(SettingsActivity.this); }
                showOutbox();
            }
        }));
        col.addView(button("נסה לשלוח עכשיו", new View.OnClickListener() {
            public void onClick(View v) {
                int n = OutboxJob.box(SettingsActivity.this).retryAllNow();
                OutboxJob.schedule(SettingsActivity.this);
                toast(n == 0 ? "אין הקלטות שממתינות" : "נשלח כשיש רשת (" + n + ")");
                showOutbox();
            }
        }));
        col.addView(button("רענן", new View.OnClickListener() {
            public void onClick(View v) { showOutbox(); }
        }));
        showOutbox();

        col.addView(text("מה נשמע לאחרונה", 26));
        history = text("", 16);
        col.addView(history);
        showHistory();

        col.addView(text("DriveDeck – עדכונים ולוג", 26));
        col.addView(text("עדכונים: DriveDeck והעוזר הקולי בודקים לבד כל כמה שעות אם יש גרסה חדשה ב-GitHub ומתקינים אותה. "
                + "עדכון של DriveDeck מותקן בהנעה הבאה (לפני שה-OBD מתחבר), או מיד בלחיצה על הכפתור.", 18));
        col.addView(text("לוג: הלוג של המולטימדיה נשלח לריפו הפרטי zemer-drive, ענף drivedeck-logs. צריך טוקן GitHub "
                + "(Fine-grained, הרשאת Contents: Read and write לריפו zemer-drive). אם ZemerDrive כבר מוגדר עם טוקן – "
                + "DriveDeck ישתמש בו לבד (root), ואין צורך להזין שוב.", 18));

        final EditText token = new EditText(this);
        token.setHint("github_pat_…  (טוקן GitHub)");
        token.setSingleLine(true);
        token.setInputType(0x81); // text | password
        col.addView(token);
        col.addView(button("שמור טוקן", new View.OnClickListener() {
            public void onClick(View v) {
                CharSequence s = token.getText();
                String t = s == null ? "" : s.toString().trim();
                if (t.isEmpty()) { toast("הדבק טוקן קודם"); return; }
                send(SettingsActivity.this, "SET_TOKEN", "token", t);
                token.setText("");
            }
        }));
        col.addView(button("בדיקת רכב (OBD)", new View.OnClickListener() {
            public void onClick(View v) { send(SettingsActivity.this, "OBD", null, null); }
        }));
        col.addView(button("בדוק עדכונים עכשיו", new View.OnClickListener() {
            public void onClick(View v) { send(SettingsActivity.this, "CHECK_UPDATE", null, null); toast("נשלח ל-DriveDeck"); }
        }));
        col.addView(button("שלח לוג מלא עכשיו", new View.OnClickListener() {
            public void onClick(View v) { send(SettingsActivity.this, "SEND_LOG", null, null); toast("נשלח ל-DriveDeck"); }
        }));
        col.addView(text("עוזר קולי גרסה " + VoiceActivity.VERSION, 14));

        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        setContentView(sv);
    }

    private void showOutbox() {
        StringBuilder b = new StringBuilder();
        b.append(Secret.has(this) ? "מפתח העלאה: שמור" : "מפתח העלאה: חסר – ההקלטות נשמרות במכשיר עד שיוזן");
        java.util.List<Outbox.Entry> list = OutboxJob.box(this).list();
        if (list.isEmpty()) b.append("\nאין הקלטות שממתינות. כל מה שהוקלט נקלט בהידור הסת\"ם.");
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("d.M HH:mm", java.util.Locale.ROOT);
        for (Outbox.Entry e : list) {
            String st = Outbox.HELD.equals(e.state) ? "⚠ נעצרה" : Outbox.SENDING.equals(e.state) ? "נשלחת" : Outbox.SENT.equals(e.state)
                    ? "נקלטה (נמחקת מהמכשיר)" : "ממתינה";
            b.append("\n• ").append(f.format(new java.util.Date(e.created))).append("  ").append(e.size / 1024).append(" KB  ").append(st);
            if (e.attempts > 0) b.append(" · ניסיונות: ").append(e.attempts);
            if (e.error != null) b.append("\n   ").append(e.error);
        }
        outbox.setText(b.toString());
    }

    private void showHistory() {
        String h = Commands.history(this);
        history.setText(h.isEmpty() ? "עדיין לא נאמר כלום" : h);
    }

    private TextView text(String s, float size) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setPadding(0, 12, 0, 12);
        return t;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(20);
        b.setOnClickListener(l);
        return b;
    }

    private void toast(String s) {
        try { Toast.makeText(getApplicationContext(), s, 0).show(); } catch (Throwable ignored) { }
    }
}
