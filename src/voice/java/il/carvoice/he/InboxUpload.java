package il.carvoice.he;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Voice 10: sends the outbox to hidur-hastam (plain Java, JVM-tested against a local HTTP server).
 *
 * POST https://www.hidur-hastam.com/api/voice/inbox, multipart/form-data: file (<id>.aac, audio/aac), source =
 * car_ts18, source_ref = the recording's fixed id (the same on every retry: the server answers duplicate instead of
 * storing it twice), title. Authorization: Bearer <upload key> (never logged). The server transcribes before it
 * answers, so the read timeout is long; a timeout after the server stored the audio is harmless: the retry gets
 * duplicate == true.
 *
 * Size: Vercel functions take at most 4.5 MB of request body, below the app's own 20 MB limit, so the recorder stops
 * at MAX_BYTES and a bigger file is held with a reason instead of being sent and refused.
 */
final class InboxUpload {
    static final String URL_PROD = "https://www.hidur-hastam.com/api/voice/inbox";
    static final String SOURCE = "car_ts18";
    static final long MAX_BYTES = 4_000_000L;

    interface Http {
        /** The server's answer; throws when there was none (no network, cut connection, timeout). */
        Response post(File audio, String id, String title, String secret) throws Exception;
    }

    static final class Response {
        final int code;
        final String body;
        Response(int code, String body) { this.code = code; this.body = body; }
    }

    static final class Result {
        int sent, held, retried;
        String last;        // Hebrew, the last outcome
        boolean noKey;
    }

    /** Upload everything due, one recording at a time. Stops at the first transport failure (no network). */
    static Result drain(Outbox box, Http http, String secret, long now) {
        Result r = new Result();
        if (secret == null || secret.trim().isEmpty()) {
            for (Outbox.Entry e; (e = box.claim(now)) != null; ) {
                box.waitFor(e, "חסר מפתח העלאה (הגדרות העוזר הקולי)", now, 6 * 60 * 60_000L);
            }
            r.noKey = true;
            r.last = "חסר מפתח העלאה";
            return r;
        }
        for (int guard = 0; guard < 100; guard++) {
            Outbox.Entry e = box.claim(now);
            if (e == null) break;
            if (e.size > MAX_BYTES || box.audio(e.id).length() > MAX_BYTES) {
                box.hold(e, "ההקלטה גדולה מ-4MB, השרת לא יקבל אותה. היא נשמרת במכשיר.");
                r.held++;
                continue;
            }
            Response resp;
            try {
                resp = http.post(box.audio(e.id), e.id, e.title, secret.trim());
            } catch (Throwable ex) {
                resp = new Response(-1, null);
            }
            InboxAck a = InboxAck.decide(resp.code, resp.body, e.id);
            r.last = a.reason;
            if (a.kind == InboxAck.ACK) { box.ack(e); r.sent++; continue; }
            if (a.kind == InboxAck.HOLD) { box.hold(e, a.reason); r.held++; continue; }
            box.retry(e, a.reason, now);
            r.retried++;
            if (resp.code <= 0) break; // no network: the job waits for it
        }
        return r;
    }

    /** The real HTTP client. */
    static final class Client implements Http {
        final String url;
        Client(String url) { this.url = url; }

        public Response post(File audio, String id, String title, String secret) throws Exception {
            String b = "----carvoice" + id.replace("-", "");
            byte[] head = (field(b, "source", SOURCE) + field(b, "source_ref", id)
                    + (title == null || title.isEmpty() ? "" : field(b, "title", title))
                    + "--" + b + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + id + Outbox.EXT
                    + "\"\r\nContent-Type: audio/aac\r\n\r\n").getBytes("UTF-8");
            byte[] tail = ("\r\n--" + b + "--\r\n").getBytes("UTF-8");
            long len = head.length + audio.length() + tail.length;

            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            try {
                c.setConnectTimeout(20_000);
                c.setReadTimeout(180_000);
                c.setDoOutput(true);
                c.setRequestMethod("POST");
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("Authorization", "Bearer " + secret);
                c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + b);
                c.setRequestProperty("Accept", "application/json");
                c.setFixedLengthStreamingMode(len);
                OutputStream out = c.getOutputStream();
                try {
                    out.write(head);
                    InputStream in = new FileInputStream(audio);
                    try {
                        byte[] buf = new byte[16384];
                        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                    } finally {
                        in.close();
                    }
                    out.write(tail);
                } finally {
                    out.close();
                }
                int code = c.getResponseCode();
                InputStream body = code >= 400 ? c.getErrorStream() : c.getInputStream();
                return new Response(code, readAll(body));
            } finally {
                c.disconnect();
            }
        }

        private static String field(String b, String name, String value) {
            return "--" + b + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n";
        }

        private static String readAll(InputStream in) throws java.io.IOException {
            if (in == null) return "";
            try {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0 && o.size() < 1_000_000; ) o.write(buf, 0, n);
                return new String(o.toByteArray(), "UTF-8");
            } finally {
                in.close();
            }
        }
    }
}
