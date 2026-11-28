package il.carvoice.he;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

/**
 * Voice 10: recordings waiting for hidur-hastam, in the app's private storage (filesDir/voice_outbox, mode 0700,
 * not cache, not shared storage). Plain Java (JVM-tested in test/OutboxTest.java).
 *
 * Per recording, named by a fixed random UUID that is also the upload's source_ref:
 *   <id>.aac.part  while the recorder writes (AAC/ADTS: a file cut by a crash or power loss still plays),
 *   <id>.aac       the finished audio (synced to disk before it is called saved),
 *   <id>.meta      the state (written to .tmp, synced, renamed: never half written).
 * States: pending (waits, next = earliest next try), sending (one worker holds a 10 min lease), sent (the server
 * proved it stored the audio; only the local delete is left), held (the server refused the file itself; kept and
 * shown, sent again only on "נסה שוב").
 *
 * Contents are synced before each rename (Java cannot sync a directory; the renames stay on one volume).
 * The audio is deleted only after the meta says "sent"; if the delete fails the next pass deletes it, never
 * uploads it again.
 */
final class Outbox {
    static final String PENDING = "pending", SENDING = "sending", SENT = "sent", HELD = "held";
    static final long LEASE_MS = 10 * 60_000L;
    static final String EXT = ".aac", PART = ".aac.part", META = ".meta";

    static final class Entry {
        String id, state, title, error;
        long created, size, next, lease;
        int attempts;

        String audioName() { return id + EXT; }
    }

    final File dir;

    Outbox(File dir) {
        this.dir = dir;
        dir.mkdirs();
    }

    static String newId() { return UUID.randomUUID().toString(); }

    static boolean validId(String id) {
        return id != null && id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }

    File part(String id) { return new File(dir, id + PART); }
    File audio(String id) { return new File(dir, id + EXT); }
    private File meta(String id) { return new File(dir, id + META); }

    /** The recorder stopped: make the audio durable and queue it. Null when nothing was recorded. */
    synchronized Entry finish(String id, String title, long now) {
        File p = part(id);
        if (!p.isFile() || p.length() == 0) {
            p.delete();
            return null;
        }
        sync(p);
        File a = audio(id);
        if (!p.renameTo(a)) return null;
        Entry e = new Entry();
        e.id = id;
        e.state = PENDING;
        e.title = title;
        e.created = now;
        e.size = a.length();
        e.next = 0;
        write(e);
        return e;
    }

    /**
     * After a process start: a .part left by a crash or a power cut is queued (ADTS plays up to the cut),
     * an expired "sending" lease goes back to pending, "sent" leftovers are deleted, a meta whose audio is
     * missing is held with a visible reason. [recording] is the id the recorder is writing now (or null).
     */
    synchronized void recover(String recording, long now) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (!n.endsWith(PART)) continue;
            String id = n.substring(0, n.length() - PART.length());
            if (!validId(id) || id.equals(recording)) continue;
            if (meta(id).isFile()) continue;
            finish(id, "הקלטה שנקטעה (שוחזרה)", f.lastModified() > 0 ? f.lastModified() : now);
        }
        for (Entry e : list()) {
            if (SENT.equals(e.state)) { cleanup(e); continue; }
            if (!audio(e.id).isFile()) {
                if (!HELD.equals(e.state)) { e.state = HELD; e.error = "קובץ השמע חסר במכשיר"; write(e); }
                continue;
            }
            if (SENDING.equals(e.state) && e.lease <= now) {
                e.state = PENDING;
                e.next = 0;
                write(e);
            }
        }
    }

    /** All recordings with a state, oldest first. */
    synchronized List<Entry> list() {
        List<Entry> out = new ArrayList<Entry>();
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            String n = f.getName();
            if (!n.endsWith(META)) continue;
            Entry e = read(f);
            if (e != null) out.add(e);
        }
        Collections.sort(out, new Comparator<Entry>() {
            public int compare(Entry a, Entry b) { return a.created < b.created ? -1 : a.created > b.created ? 1 : a.id.compareTo(b.id); }
        });
        return out;
    }

    synchronized Entry get(String id) { return validId(id) ? read(meta(id)) : null; }

    /** Take the oldest due recording for upload (one at a time: the lease keeps a second worker off it). */
    synchronized Entry claim(long now) {
        for (Entry e : list()) {
            boolean free = PENDING.equals(e.state) || (SENDING.equals(e.state) && e.lease <= now);
            if (!free || e.next > now || !audio(e.id).isFile()) continue;
            e.state = SENDING;
            e.lease = now + LEASE_MS;
            write(e);
            return e;
        }
        return null;
    }

    /** The server proved it stored the audio: mark sent, then delete the local copy. */
    synchronized void ack(Entry e) {
        e.state = SENT;
        e.error = null;
        write(e);
        cleanup(e);
    }

    /** A failed or unclear attempt: keep the file, try again later (30 s, doubling, at most 1 h). */
    synchronized void retry(Entry e, String why, long now) {
        e.attempts++;
        e.state = PENDING;
        e.error = why;
        e.next = now + backoff(e.attempts);
        write(e);
    }

    /** Not tried (e.g. no upload key yet): stays pending with a reason, no attempt counted. */
    synchronized void waitFor(Entry e, String why, long now, long delay) {
        e.state = PENDING;
        e.error = why;
        e.next = now + delay;
        write(e);
    }

    /** The server refused the file itself: keep it, show why, send again only when asked. */
    synchronized void hold(Entry e, String why) {
        e.attempts++;
        e.state = HELD;
        e.error = why;
        write(e);
    }

    /** "נסה שוב": everything waiting or held is due now. */
    synchronized int retryAllNow() {
        int n = 0;
        for (Entry e : list()) {
            if (SENT.equals(e.state) || !audio(e.id).isFile()) continue;
            if (SENDING.equals(e.state)) continue;
            e.state = PENDING;
            e.next = 0;
            write(e);
            n++;
        }
        return n;
    }

    /** Earliest time an upload is due, Long.MAX_VALUE when nothing waits. */
    synchronized long nextDue(long now) {
        long best = Long.MAX_VALUE;
        for (Entry e : list()) {
            if (PENDING.equals(e.state)) best = Math.min(best, Math.max(e.next, now));
            else if (SENDING.equals(e.state)) best = Math.min(best, Math.max(e.lease, now));
        }
        return best;
    }

    static long backoff(int attempts) {
        long d = 30_000L << Math.min(Math.max(attempts - 1, 0), 7); // 30 s, 1, 2, 4, 8, 16, 32, 64 min
        return Math.min(d, 60 * 60_000L);
    }

    private void cleanup(Entry e) {
        File a = audio(e.id);
        if (a.exists() && !a.delete()) return; // next pass
        if (!a.exists()) meta(e.id).delete();
    }

    // ------------------------------------------------------------------ files

    private void write(Entry e) {
        Properties p = new Properties();
        p.setProperty("id", e.id);
        p.setProperty("state", e.state);
        p.setProperty("created", String.valueOf(e.created));
        p.setProperty("size", String.valueOf(e.size));
        p.setProperty("next", String.valueOf(e.next));
        p.setProperty("lease", String.valueOf(e.lease));
        p.setProperty("attempts", String.valueOf(e.attempts));
        if (e.title != null) p.setProperty("title", e.title);
        if (e.error != null) p.setProperty("error", e.error);
        File tmp = new File(dir, e.id + META + ".tmp");
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                p.store(out, null);
                out.flush();
                out.getFD().sync();
            } finally {
                out.close();
            }
            if (!tmp.renameTo(meta(e.id))) throw new java.io.IOException("rename failed");
            } catch (java.io.IOException ex) {
            throw new IllegalStateException("outbox write failed: " + ex.getMessage(), ex);
        }
    }

    private Entry read(File f) {
        Properties p = new Properties();
        try {
            FileInputStream in = new FileInputStream(f);
            try { p.load(in); } finally { in.close(); }
        } catch (Throwable e) {
            return null;
        }
        Entry e = new Entry();
        e.id = p.getProperty("id");
        if (!validId(e.id)) return null;
        e.state = p.getProperty("state", PENDING);
        e.title = p.getProperty("title");
        e.error = p.getProperty("error");
        e.created = num(p, "created");
        e.size = num(p, "size");
        e.next = num(p, "next");
        e.lease = num(p, "lease");
        e.attempts = (int) num(p, "attempts");
        return e;
    }

    private static long num(Properties p, String k) {
        try { return Long.parseLong(p.getProperty(k, "0")); } catch (NumberFormatException e) { return 0; }
    }

    private static void sync(File f) {
        try {
            RandomAccessFile r = new RandomAccessFile(f, "rw");
            try { r.getFD().sync(); } finally { r.close(); }
        } catch (Throwable ignored) { }
    }
}
