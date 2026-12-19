package app.tongxing.mobile;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Build;
import org.json.JSONException;
import org.json.JSONObject;

final class DeviceStatus {
    private DeviceStatus() {}

    static void append(Context context, JSONObject sample) throws JSONException {
        var connections = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities net = connections.getNetworkCapabilities(connections.getActiveNetwork());
        String type = net == null ? null
                : net.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "WIFI"
                : net.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "MOBILE" : null;
        String model = (Build.MANUFACTURER + " " + Build.MODEL).trim();
        sample.put("deviceModel", model.substring(0, Math.min(80, model.length())));
        sample.put("networkType", type);
    }

    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("MissingPermission")
    static String currentWifi(Context context) {
        if (context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return null;
        try {
            var manager = context.getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
            var info = manager == null ? null : manager.getConnectionInfo();
            return info == null ? null : cleanName(info.getSSID());
        } catch (RuntimeException denied) { return null; }
    }

    static String cleanName(String raw) {
        if (raw == null) return null;
        String name = raw.trim();
        if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\""))
            name = name.substring(1, name.length() - 1).trim();
        if (name.isEmpty() || name.length() > 64 || name.equalsIgnoreCase("<unknown ssid>")
                || name.equalsIgnoreCase("0x") || name.matches("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")
                || name.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT))
            return null;
        return name;
    }

    static boolean fresh(JSONObject point, long now) {
        if (point == null) return false;
        long age = now - point.optLong("recordedAt");
        return age >= -30_000 && age <= 120_000;
    }

    static String motionLabel(String value) {
        return switch (value) {
            case "STILL" -> "停留中";
            case "MOVING" -> "移动中";
            case "FAST" -> "较快移动";
            default -> "";
        };
    }

    static String networkLabel(String value) {
        return switch (value) {
            case "WIFI" -> "Wi-Fi";
            case "MOBILE" -> "移动网络";
            default -> "";
        };
    }
}
