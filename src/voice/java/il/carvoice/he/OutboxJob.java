package il.carvoice.he;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.util.Log;

import java.io.File;

/**
 * Voice 10: sends the recordings in filesDir/voice_outbox to hidur-hastam.
 *
 * One persisted JobScheduler job (the framework's durable queue; the voice app has no AndroidX, so no WorkManager):
 * it needs any network, survives a reboot, and is scheduled again for the next due retry. Started after each
 * recording, at boot, when DriveDeck sees the car wake (explicit broadcast to OutboxReceiver) and from "נסה שוב".
 * One job id, one drain at a time in this process, and the per-recording lease in Outbox, so a file is never
 * uploaded by two workers at once.
 */
public class OutboxJob extends JobService {
    static final int JOB_ID = 7310;
    private static Outbox sBox;
    private static final Object DRAIN = new Object();

    static synchronized Outbox box(Context c) {
        if (sBox == null) sBox = new Outbox(new File(c.getApplicationContext().getFilesDir(), "voice_outbox"));
        return sBox;
    }

    /** Queue the next upload for when it is due and there is a network. */
    static void schedule(Context c) {
        try {
            Context app = c.getApplicationContext();
            long now = System.currentTimeMillis();
            Outbox b = box(app);
            b.recover(CarRecorder.current, now);
            long due = b.nextDue(now);
            JobScheduler js = (JobScheduler) app.getSystemService("jobscheduler");
            if (due == Long.MAX_VALUE) return;
            JobInfo.Builder jb = new JobInfo.Builder(JOB_ID, new ComponentName(app, OutboxJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL);
            if (due > now) jb.setMinimumLatency(due - now);
            js.schedule(jb.build());
        } catch (Throwable e) {
            Log.w(Commands.TAG, "outbox: schedule failed: " + e);
        }
    }

    public boolean onStartJob(final JobParameters params) {
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                try {
                    drain(app);
                } catch (Throwable e) {
                    Log.w(Commands.TAG, "outbox: drain failed: " + e);
                }
                jobFinished(params, false);
                schedule(app); // the next due retry, if anything is still waiting
            }
        }, "outbox-upload").start();
        return true;
    }

    public boolean onStopJob(JobParameters params) {
        // the network went away mid-upload: the recording stays (its lease expires), the job runs again
        return true;
    }

    static InboxUpload.Result drain(Context app) {
        synchronized (DRAIN) {
            long now = System.currentTimeMillis();
            Outbox b = box(app);
            b.recover(CarRecorder.current, now);
            InboxUpload.Result r = InboxUpload.drain(b, new InboxUpload.Client(InboxUpload.URL_PROD), Secret.load(app), now);
            Log.i(Commands.TAG, "outbox: sent " + r.sent + ", retry " + r.retried + ", held " + r.held
                    + (r.last == null ? "" : ", last: " + r.last));
            return r;
        }
    }
}
