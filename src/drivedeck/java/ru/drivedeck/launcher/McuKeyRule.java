package ru.drivedeck.launcher;

/**
 * Pure JVM-testable rules for Topway MCU steering-wheel / panel key messages (TWUtil 0x0201 = 513).
 *
 * On Topway TS18, steering-wheel voice (0x5a) and phone (0x18 / 0x2f) keys arrive from the MCU via TWUtil
 * rather than Android KeyEvents. TWService drops 0x5a on long press (arg1=2) when DEFAULT_PHONE_CONNECT_APP
 * is empty, and drops 0x18 depending on internal mActivity / call state flags.
 */
final class McuKeyRule {
    static final int MSG_KEY = 513;    // 0x0201
    static final int KEY_PHONE = 24;   // 0x18
    static final int KEY_ENDCALL = 25; // 0x19
    static final int KEY_BT = 47;      // 0x2f
    static final int KEY_VOICE = 90;   // 0x5a

    static final int ACT_NONE = 0;
    static final int ACT_VOICE = 1;
    static final int ACT_PHONE = 2;

    private McuKeyRule() { }

    static int actionFor(int what, int arg1, int arg2, boolean inCall) {
        if (what != MSG_KEY) return ACT_NONE;
        if (arg2 == KEY_VOICE && (arg1 == 1 || arg1 == 2)) {
            return inCall ? ACT_NONE : ACT_VOICE;
        }
        if (arg2 == KEY_PHONE && (arg1 == 1 || arg1 == 2)) {
            return inCall ? ACT_NONE : ACT_PHONE;
        }
        if (arg2 == KEY_BT && (arg1 == 1 || arg1 == 2)) {
            return ACT_PHONE;
        }
        return ACT_NONE;
    }
}
