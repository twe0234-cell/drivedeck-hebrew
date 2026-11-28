package il.carvoice.he;

import android.app.Activity;
import android.os.Bundle;

/** "בדיקת רכב" (a button in the assistant panel since voice 10): opens DriveDeck's car check screen (live data, drive check, codes). */
public class CarCheckActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        SettingsActivity.send(this, "OBD", null, null);
        finish();
    }
}
