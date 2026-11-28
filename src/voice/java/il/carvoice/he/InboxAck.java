package il.carvoice.he;

import java.util.Map;

/**
 * Voice 10: what to do with a recording after the server answered (plain Java, JVM-tested in test/OutboxTest.java).
 *
 * The local audio may be deleted ONLY when the answer proves that hidur-hastam stored it:
 *   HTTP 200 or 201, ok == true, item.id present, item.audio_path in the private contact-audio store, and
 *   item.source_ref equal to this recording's id (also for duplicate == true: the server found the same
 *   source_ref, so the audio is already there from an earlier attempt).
 * A failed transcription (Gemini) still has ok == true with the audio stored: deleting is safe, the server can
 * process it again. Anything else keeps the file: a clear refusal about the file itself (400 / 413) holds it with
 * a visible reason; everything unclear (no answer, cut connection, 5xx, 401/403/429, a body that does not parse)
 * retries later.
 */
final class InboxAck {
    static final int ACK = 0, RETRY = 1, HOLD = 2;

    final int kind;
    final String reason;     // Hebrew, shown on screen (never contains the secret)
    final boolean duplicate;
    final String itemId;

    private InboxAck(int kind, String reason, boolean duplicate, String itemId) {
        this.kind = kind;
        this.reason = reason;
        this.duplicate = duplicate;
        this.itemId = itemId;
    }

    static InboxAck retry(String why) { return new InboxAck(RETRY, why, false, null); }

    @SuppressWarnings("unchecked")
    static InboxAck decide(int code, String body, String recordingId) {
        if (code <= 0) return retry("אין חיבור לשרת");
        if (code == 400) return new InboxAck(HOLD, "השרת דחה את הקובץ" + errorOf(body), false, null);
        if (code == 413) return new InboxAck(HOLD, "ההקלטה גדולה מדי לשרת" + errorOf(body), false, null);
        if (code == 401 || code == 403) return retry("מפתח ההעלאה לא התקבל בשרת (" + code + ") – בדוק בהגדרות");
        if (code == 503) return retry("השרת לא מוכן לקבל הקלטות (503)" + errorOf(body));
        if (code != 200 && code != 201) return retry("שגיאת שרת " + code);

        Object root;
        try {
            root = Json.parse(body);
        } catch (Throwable e) {
            return retry("תשובת השרת לא ברורה");
        }
        if (!(root instanceof Map)) return retry("תשובת השרת לא ברורה");
        Map<String, Object> m = (Map<String, Object>) root;
        if (!Boolean.TRUE.equals(m.get("ok"))) return retry("השרת לא אישר קליטה");
        Object itemObj = m.get("item");
        if (!(itemObj instanceof Map)) return retry("השרת לא החזיר רשומה");
        Map<String, Object> item = (Map<String, Object>) itemObj;
        String id = str(item.get("id"));
        String audio = str(item.get("audio_path"));
        String ref = str(item.get("source_ref"));
        boolean dup = Boolean.TRUE.equals(m.get("duplicate"));
        if (id == null || id.isEmpty()) return retry("השרת לא החזיר מזהה רשומה");
        if (audio == null || !audio.startsWith("contact-audio/") || audio.contains(".."))
            return retry("השרת לא אישר שמירת קובץ שמע");
        if (recordingId == null || !recordingId.equals(ref)) return retry("השרת החזיר רשומה של הקלטה אחרת");
        return new InboxAck(ACK, dup ? "כבר נקלט בהידור הסת\"ם" : "נקלט בהידור הסת\"ם", dup, id);
    }

    private static String str(Object o) { return o instanceof String ? (String) o : null; }

    /** The server's Hebrew "error" text, if any, as " – text" (short). */
    @SuppressWarnings("unchecked")
    private static String errorOf(String body) {
        try {
            Object r = Json.parse(body);
            if (r instanceof Map) {
                Object e = ((Map<String, Object>) r).get("error");
                if (e instanceof String && !((String) e).isEmpty()) {
                    String t = (String) e;
                    return " – " + (t.length() > 120 ? t.substring(0, 120) : t);
                }
            }
        } catch (Throwable ignored) { }
        return "";
    }
}
