package edu.purdue.cs536.sgstream.glass;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.util.regex.Pattern;

/**
 * The phone's address, remembered across launches for networks where the phone's broadcast
 * beacon can't reach the glasses (e.g. Purdue's PAL3.0, which puts devices on the same access
 * point in different subnets). Set by starting the app once with {@code --es host <phone IP>};
 * cleared with {@code --ez forget_host true}. After that, a normal launch (from the app menu)
 * tries the beacon first, then this address and the Wi-Fi gateway in turn.
 *
 * <p>Addresses found by the beacon are not remembered: they are found again automatically, and
 * remembering them would overwrite the address for networks without broadcast.
 */
final class RememberedPhone {
    private static final String TAG = "SGS.RememberedPhone";
    private static final String PREFS = "phone";
    private static final String KEY = "host";
    /** IPv4 address or host name. */
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9.-]{1,253}");

    private RememberedPhone() {
    }

    /** The remembered address, or null. */
    static String get(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null);
    }

    /** Applies {@code host} / {@code forget_host} launch extras, if present. */
    static void applyIntent(Context context, Intent intent) {
        if (intent == null) return;
        if (intent.getBooleanExtra("forget_host", false)) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply();
            Log.i(TAG, "forgot the phone's address");
        }
        String host = intent.getStringExtra("host");
        if (host == null) return;
        host = host.trim();
        if (!VALID.matcher(host).matches()) {
            Log.w(TAG, "ignoring invalid host \"" + host + "\"");
            return;
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, host).apply();
        Log.i(TAG, "remembering the phone at " + host);
    }
}
