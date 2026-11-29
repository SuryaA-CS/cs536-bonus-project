package edu.purdue.cs536.eval;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.os.Build;

import org.json.JSONException;
import org.json.JSONObject;

/** The phone's network right now, for a run's meta.json (no Wi-Fi name: that needs location access). */
final class Network {
    private Network() {}

    static JSONObject describe(Context context) {
        JSONObject o = new JSONObject();
        try {
            ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
            NetworkCapabilities caps = cm == null ? null : cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (caps == null) return o.put("transport", "none");
            String transport = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "wifi"
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "cellular"
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "ethernet" : "other";
            o.put("transport", transport)
                    .put("down_kbps_estimate", caps.getLinkDownstreamBandwidthKbps())
                    .put("up_kbps_estimate", caps.getLinkUpstreamBandwidthKbps());
            if (Build.VERSION.SDK_INT >= 29 && caps.getSignalStrength() != Integer.MIN_VALUE) {
                o.put("signal_strength", caps.getSignalStrength());
            }
            if (Build.VERSION.SDK_INT >= 31 && caps.getTransportInfo() instanceof WifiInfo) {
                WifiInfo w = (WifiInfo) caps.getTransportInfo();
                o.put("wifi_rssi_dbm", w.getRssi()).put("wifi_link_mbps", w.getLinkSpeed())
                        .put("wifi_frequency_mhz", w.getFrequency());
            }
        } catch (JSONException | RuntimeException ignored) {
            // best effort
        }
        return o;
    }
}
