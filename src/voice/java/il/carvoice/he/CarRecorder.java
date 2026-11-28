package il.carvoice.he;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaRecorder;
import android.util.Log;

/**
 * Voice 10: records one note for hidur-hastam into the outbox.
 *
 * AAC in an ADTS stream (.aac, mono 16 kHz, 32 kbit/s): no index written at the end, so a recording cut by a crash
 * or by turning the car off still plays up to the cut and is queued at the next start. Stops by itself at 15 min /
 * InboxUpload.MAX_BYTES (the server's request limit). Music is paused (transient audio focus) while recording.
 */
final class CarRecorder {
    static volatile String current; // the id being written now, kept away from Outbox.recover
    static final int MAX_MS = 15 * 60_000;

    interface Listener { void onLimit(); }

    private final Context app;
    private MediaRecorder mr;
    private String id;
    private long started;
    private final AudioManager.OnAudioFocusChangeListener focus = new AudioManager.OnAudioFocusChangeListener() {
        public void onAudioFocusChange(int f) { }
    };

    CarRecorder(Context c) { app = c.getApplicationContext(); }

    boolean recording() { return mr != null; }
    long elapsedMs() { return mr == null ? 0 : System.currentTimeMillis() - started; }

    boolean start(final Listener l) {
        if (mr != null) return true;
        id = Outbox.newId();
        Outbox box = OutboxJob.box(app);
        try {
            mr = new MediaRecorder();
            mr.setAudioSource(1);           // MIC
            mr.setOutputFormat(6);          // AAC_ADTS
            mr.setAudioEncoder(3);          // AAC
            mr.setAudioChannels(1);
            mr.setAudioSamplingRate(16000);
            mr.setAudioEncodingBitRate(32000);
            mr.setMaxDuration(MAX_MS);
            mr.setMaxFileSize(InboxUpload.MAX_BYTES - 64_000L);
            mr.setOutputFile(box.part(id).getAbsolutePath());
            mr.setOnInfoListener(new MediaRecorder.OnInfoListener() {
                public void onInfo(MediaRecorder r, int what, int extra) {
                    if (what == 800 || what == 801) l.onLimit(); // max duration / max file size reached
                }
            });
            mr.prepare();
            current = id;
            mr.start();
            started = System.currentTimeMillis();
            pauseMusic(true);
            Log.i(Commands.TAG, "recording " + id);
            return true;
        } catch (Throwable e) {
            Log.w(Commands.TAG, "recorder start failed: " + e);
            release();
            box.part(id).delete();
            current = null;
            return false;
        }
    }

    /** Stop and queue it. The entry, or null when nothing was recorded. */
    Outbox.Entry stop(String title) {
        if (mr == null) return null;
        try {
            mr.stop();
        } catch (Throwable e) {
            Log.w(Commands.TAG, "recorder stop: " + e); // stopped right after start: the file may be empty
        }
        release();
        pauseMusic(false);
        Outbox.Entry e = OutboxJob.box(app).finish(id, title, System.currentTimeMillis());
        current = null;
        Log.i(Commands.TAG, "recorded " + id + (e == null ? " (empty, dropped)" : " " + e.size + " bytes, queued"));
        if (e != null) OutboxJob.schedule(app);
        return e;
    }

    private void release() {
        try { if (mr != null) mr.release(); } catch (Throwable ignored) { }
        mr = null;
    }

    private void pauseMusic(boolean pause) {
        try {
            AudioManager am = (AudioManager) app.getSystemService("audio");
            if (pause) am.requestAudioFocus(focus, 3, 2); // STREAM_MUSIC, AUDIOFOCUS_GAIN_TRANSIENT
            else am.abandonAudioFocus(focus);
        } catch (Throwable ignored) { }
    }
}
