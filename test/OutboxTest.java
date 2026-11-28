package il.carvoice.he;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Plain-JVM test of the voice app's recording outbox (Outbox, InboxAck, InboxUpload, Json), against a fake
 * hidur-hastam server on localhost that stores by source_ref like the real one.
 *   javac -d /tmp/ot src/voice/java/il/carvoice/he/{Json,InboxAck,Outbox,InboxUpload}.java test/OutboxTest.java
 *   java -cp /tmp/ot il.carvoice.he.OutboxTest
 */
public class OutboxTest {
    static int fails = 0;

    static void check(boolean ok, String what) {
        if (!ok) fails++;
        System.out.println((ok ? "ok   " : "FAIL ") + what);
    }

    static String item(String ref, String audio) {
        return "{\"id\":\"11111111-2222-3333-4444-555555555555\",\"source\":\"car_ts18\",\"source_ref\":\"" + ref
                + "\",\"audio_path\":" + (audio == null ? "null" : "\"" + audio + "\"") + ",\"status\":\"pending\"}";
    }

    static Outbox fresh() throws Exception {
        File d = Files.createTempDirectory("outbox").toFile();
        return new Outbox(new File(d, "voice_outbox"));
    }

    static String record(Outbox box, int bytes) throws Exception {
        String id = Outbox.newId();
        FileOutputStream o = new FileOutputStream(box.part(id));
        o.write(new byte[bytes]);
        o.close();
        return id;
    }

    /** A fake server: like /api/voice/inbox, one row per source_ref, duplicate on a repeat. */
    static final class Fake implements HttpHandler {
        final Map<String, Integer> stored = new HashMap<String, Integer>();
        final AtomicInteger posts = new AtomicInteger();
        volatile String mode = "ok";       // ok | 500 | 401 | 413 | aiFail | garbage | noAudio | otherRef | drop
        volatile String auth;

        public void handle(HttpExchange x) throws java.io.IOException {
            posts.incrementAndGet();
            auth = x.getRequestHeaders().getFirst("Authorization");
            InputStream in = x.getRequestBody();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            String body = new String(b.toByteArray(), "ISO-8859-1");
            String ref = between(body, "name=\"source_ref\"\r\n\r\n", "\r\n");
            String src = between(body, "name=\"source\"\r\n\r\n", "\r\n");
            boolean hasFile = body.contains("name=\"file\"; filename=\"" + ref + ".aac\"\r\nContent-Type: audio/aac");
            int code;
            String out;
            if ("drop".equals(mode)) { x.close(); return; }
            if ("500".equals(mode)) { code = 500; out = "{\"error\":\"x\"}"; }
            else if ("401".equals(mode)) { code = 401; out = "{\"error\":\"Unauthorized\"}"; }
            else if ("413".equals(mode)) { code = 413; out = "{\"error\":\"ההקלטה חורגת ממגבלת 20MB\"}"; }
            else if ("garbage".equals(mode)) { code = 201; out = "<html>proxy</html>"; }
            else if (!"car_ts18".equals(src) || !hasFile) { code = 400; out = "{\"error\":\"bad form\"}"; }
            else {
                boolean dup = stored.containsKey(ref);
                stored.put(ref, stored.containsKey(ref) ? stored.get(ref) + 1 : 1);
                String audio = "noAudio".equals(mode) ? null : "contact-audio/9d0e5c55-0000-4000-8000-000000000000/abc.aac";
                String r = "otherRef".equals(mode) ? "00000000-0000-4000-8000-000000000000" : ref;
                code = dup ? 200 : 201;
                out = "{\"ok\":true,\"item\":" + item(r, audio) + ",\"duplicate\":" + dup
                        + ("aiFail".equals(mode) ? ",\"warning\":\"התמלול נכשל\"" : "") + "}";
            }
            byte[] o = out.getBytes("UTF-8");
            x.getResponseHeaders().set("Content-Type", "application/json");
            x.sendResponseHeaders(code, o.length);
            OutputStream os = x.getResponseBody();
            os.write(o);
            os.close();
        }

        static String between(String s, String a, String z) {
            int i = s.indexOf(a);
            if (i < 0) return null;
            int j = s.indexOf(z, i + a.length());
            return j < 0 ? null : s.substring(i + a.length(), j);
        }
    }

    public static void main(String[] args) throws Exception {
        // ---- InboxAck: what proves the server stored the audio
        String id = "6f1c2a0e-3b4d-4e5f-8a9b-0c1d2e3f4a5b";
        check(InboxAck.decide(201, "{\"ok\":true,\"item\":" + item(id, "contact-audio/a/b.aac") + ",\"duplicate\":false}", id).kind == InboxAck.ACK, "201 ok + id + audio_path + same source_ref = delete");
        check(InboxAck.decide(200, "{\"ok\":true,\"item\":" + item(id, "contact-audio/a/b.aac") + ",\"duplicate\":true}", id).duplicate, "200 duplicate of the same source_ref = delete");
        check(InboxAck.decide(201, "{\"ok\":true,\"item\":" + item(id, "contact-audio/a/b.aac") + ",\"warning\":\"Gemini failed\"}", id).kind == InboxAck.ACK, "transcription failed but audio stored = delete");
        check(InboxAck.decide(201, "{\"ok\":true,\"item\":" + item(id, null) + "}", id).kind == InboxAck.RETRY, "no audio_path = keep");
        check(InboxAck.decide(201, "{\"ok\":true,\"item\":" + item("00000000-0000-4000-8000-000000000000", "contact-audio/a/b.aac") + "}", id).kind == InboxAck.RETRY, "other source_ref = keep");
        check(InboxAck.decide(201, "{\"ok\":false}", id).kind == InboxAck.RETRY, "ok false = keep");
        check(InboxAck.decide(201, "{\"ok\":true}", id).kind == InboxAck.RETRY, "no item = keep");
        check(InboxAck.decide(201, "{\"ok\":true,\"item\":{\"audio_path\":\"contact-audio/a/b.aac\",\"source_ref\":\"" + id + "\"}}", id).kind == InboxAck.RETRY, "no item.id = keep");
        check(InboxAck.decide(201, "{\"ok\":tr", id).kind == InboxAck.RETRY, "cut body = keep");
        check(InboxAck.decide(204, "", id).kind == InboxAck.RETRY, "204 = keep");
        check(InboxAck.decide(-1, null, id).kind == InboxAck.RETRY, "no answer = keep");
        check(InboxAck.decide(500, "", id).kind == InboxAck.RETRY, "500 = retry");
        check(InboxAck.decide(401, "{\"error\":\"Unauthorized\"}", id).kind == InboxAck.RETRY, "401 = retry, keep");
        check(InboxAck.decide(413, "{\"error\":\"big\"}", id).kind == InboxAck.HOLD, "413 = hold, keep");
        check(InboxAck.decide(400, "{\"error\":\"סוג קובץ השמע אינו נתמך\"}", id).reason.contains("אינו נתמך"), "400 shows the server's reason");
        check(InboxAck.decide(201, "{\"ok\":true,\"item\":" + item(id, "contact-audio/../x") + "}", id).kind == InboxAck.RETRY, "odd audio_path = keep");

        // ---- Outbox: durable states
        Outbox box = fresh();
        String r1 = record(box, 1000);
        Outbox.Entry e1 = box.finish(r1, "בדיקה", 1000);
        check(e1 != null && box.audio(r1).isFile() && !box.part(r1).exists(), "finish: .part -> .aac, queued");
        check(Outbox.PENDING.equals(new Outbox(box.dir).get(r1).state), "state survives a new Outbox (process restart)");
        String empty = Outbox.newId();
        new FileOutputStream(box.part(empty)).close();
        check(box.finish(empty, null, 1000) == null && !box.part(empty).exists(), "empty recording is not queued");

        Outbox.Entry c = box.claim(2000);
        check(c != null && Outbox.SENDING.equals(c.state), "claim takes it");
        check(box.claim(2000) == null, "a second worker gets nothing while the lease holds");
        new Outbox(box.dir).recover(null, 2000 + Outbox.LEASE_MS + 1);
        check(Outbox.PENDING.equals(box.get(r1).state), "crash during upload: lease expires, back to pending");

        String cut = record(box, 500);
        new Outbox(box.dir).recover(null, 3000);
        check(box.get(cut) != null && box.audio(cut).isFile(), "power cut while recording: the .part is queued at start");
        String live = record(box, 500);
        box.recover(live, 3000);
        check(box.get(live) == null && box.part(live).isFile(), "the recording in progress is left alone");
        box.part(live).delete();

        Outbox.Entry x = box.claim(10_000);
        box.retry(x, "אין חיבור", 10_000);
        check(box.get(x.id).next == 10_000 + 30_000 && box.audio(x.id).isFile(), "retry: file kept, next try in 30 s");
        check(Outbox.backoff(2) == 60_000 && Outbox.backoff(20) == 3_600_000, "backoff doubles up to 1 h");
        check(box.nextDue(10_000) == 10_000, "nextDue sees the other pending one now");

        // ---- end to end against the fake server
        Fake fake = new Fake();
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/api/voice/inbox", fake);
        srv.start();
        String url = "http://127.0.0.1:" + srv.getAddress().getPort() + "/api/voice/inbox";
        InboxUpload.Client http = new InboxUpload.Client(url);
        try {
            Outbox b = fresh();
            String a = record(b, 2000);
            b.finish(a, "פגישה", 0);

            InboxUpload.Result none = InboxUpload.drain(b, http, "", 0);
            check(none.noKey && fake.posts.get() == 0 && b.audio(a).isFile(), "no upload key: nothing sent, file kept");
            b.retryAllNow();

            // offline: nothing listens
            InboxUpload.Result off = InboxUpload.drain(b, new InboxUpload.Client("http://127.0.0.1:1/x"), "k", 0);
            check(off.retried == 1 && b.audio(a).isFile(), "no network: kept, retried later");

            b.retryAllNow();
            fake.mode = "500";
            InboxUpload.drain(b, http, "k", 0);
            check(b.audio(a).isFile() && Outbox.PENDING.equals(b.get(a).state), "server error: kept");

            b.retryAllNow();
            fake.mode = "drop";
            InboxUpload.drain(b, http, "k", 0);
            check(b.audio(a).isFile(), "connection cut before the answer: kept");

            b.retryAllNow();
            fake.mode = "noAudio";
            InboxUpload.drain(b, http, "k", 0);
            check(b.audio(a).isFile(), "answer without audio_path: kept");

            // the server stored it, but the answer got lost (timeout after storing) -> retry gets duplicate
            b.retryAllNow();
            fake.mode = "garbage";
            InboxUpload.drain(b, http, "k", 0);
            check(b.audio(a).isFile(), "unparsable answer: kept");

            b.retryAllNow();
            fake.mode = "aiFail";
            InboxUpload.Result ok = InboxUpload.drain(b, http, "secret-xyz", 0);
            check(ok.sent == 1 && !b.audio(a).exists() && b.get(a) == null, "stored (transcription failed): local copy deleted");
            check("Bearer secret-xyz".equals(fake.auth), "Bearer header sent");
            check(fake.stored.size() == 1 && fake.stored.containsKey(a), "server has one row for the recording (retries reused its source_ref)");

            // same id again (e.g. delete failed earlier and the meta came back): server answers duplicate
            String d = record(b, 100);
            b.finish(d, null, 0);
            fake.mode = "ok";
            InboxUpload.drain(b, http, "k", 0);
            int rows = fake.stored.size();
            // simulate a lost answer: put the same recording back and send again
            FileOutputStream again = new FileOutputStream(b.part(d));
            again.write(new byte[100]);
            again.close();
            b.finish(d, null, 0);
            InboxUpload.drain(b, http, "k", 0);
            check(fake.stored.size() == rows && fake.stored.get(d) == 2 && !b.audio(d).exists(), "same source_ref twice = one row, duplicate acked");

            String big = record(b, (int) InboxUpload.MAX_BYTES + 1);
            b.finish(big, null, 0);
            int p0 = fake.posts.get();
            InboxUpload.drain(b, http, "k", 0);
            check(Outbox.HELD.equals(b.get(big).state) && b.audio(big).isFile() && fake.posts.get() == p0, "too big: held, kept, not sent");

            String t = record(b, 100);
            b.finish(t, null, 0);
            fake.mode = "413";
            InboxUpload.drain(b, http, "k", 0);
            check(Outbox.HELD.equals(b.get(t).state) && b.audio(t).isFile(), "413: held, kept");

            fake.mode = "otherRef";
            String o = record(b, 100);
            b.finish(o, null, 0);
            InboxUpload.drain(b, http, "k", 0);
            check(b.audio(o).isFile(), "answer for another recording: kept");

            fake.mode = "401";
            b.retryAllNow();
            InboxUpload.Result u = InboxUpload.drain(b, http, "wrong", 0);
            check(u.sent == 0 && b.audio(o).isFile() && u.last.contains("מפתח"), "wrong key: kept, says so");
        } finally {
            srv.stop(0);
        }

        // ---- Json
        Object j = Json.parse("{\"a\":[1,2.5,-3e2],\"b\":\"\\u05e9\\\"x\",\"c\":null,\"d\":{}}");
        check(j instanceof Map && "ש\"x".equals(((Map<?, ?>) j).get("b")), "json strings and escapes");

        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        if (fails != 0) System.exit(1);
    }
}
