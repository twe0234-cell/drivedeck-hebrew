package il.carvoice.he;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Voice 10: (re)queues the outbox upload at boot and when DriveDeck sees the car wake (explicit broadcast
 * il.carvoice.he.OUTBOX; Topway's quick boot is a sleep, not a reboot, so BOOT_COMPLETED alone is not enough).
 */
public class OutboxReceiver extends BroadcastReceiver {
    public void onReceive(Context c, Intent i) {
        OutboxJob.schedule(c);
    }
}
