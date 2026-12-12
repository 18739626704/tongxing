package app.tongxing.mobile;

import android.location.Location;
import org.json.JSONArray;
import org.json.JSONObject;

final class RouteStabilizer {
    private static final double MAX_ACCURACY_METERS = 100;
    private static final double MAX_SPEED_METERS_PER_SECOND = 100;

    private RouteStabilizer() {}

    static JSONArray stabilize(JSONArray raw) {
        JSONArray points = new JSONArray();
        JSONObject anchor = null;
        JSONObject preceding = null;
        long lastTime = Long.MIN_VALUE;
        float[] distance = new float[1];
        for (int i = 0; i < raw.length(); i++) {
            JSONObject fix = raw.optJSONObject(i);
            if (!usable(fix)) continue;
            long at = fix.optLong("recordedAt");
            if (at <= lastTime) continue;
            boolean restart = false;
            if (anchor == null || at - lastTime > RouteTimeline.MAX_MOVING_GAP) {
                preceding = null;
                anchor = fix;
            } else if (fix.optDouble("accuracy") <= 20 && anchor.optDouble("accuracy") > 50
                    && !outside(anchor, fix, distance)) {
                // Let a good GPS fix replace an imprecise network anchor.
                preceding = null;
                anchor = fix;
            } else if (outside(anchor, fix, distance)) {
                double meters = distance[0];
                double seconds = (at - lastTime) / 1000.0;
                boolean confirmed = confirms(raw, i, anchor, fix, distance);
                if (confirmed || (i == raw.length() - 1 && continuesLeg(preceding, anchor, fix, meters, distance))) {
                    // A bad first fix must not pin an entire dense route to one place.
                    // Start a new segment instead of counting the jump as travel.
                    restart = meters / seconds > MAX_SPEED_METERS_PER_SECOND;
                    preceding = restart ? null : anchor;
                    anchor = fix;
                }
                // Unconfirmed displacement keeps the last supported position for display.
            }
            points.put(copyAt(anchor, fix, at, restart));
            lastTime = at;
        }
        return points;
    }

    private static boolean continuesLeg(JSONObject before, JSONObject last, JSONObject end,
                                         double step, float[] distance) {
        if (before == null || last.optDouble("accuracy") > 20 || end.optDouble("accuracy") > 20) return false;
        long dt = end.optLong("recordedAt") - last.optLong("recordedAt");
        long prior = last.optLong("recordedAt") - before.optLong("recordedAt");
        if (dt <= 0 || dt > 15_000 || prior <= 0 || prior > 15_000) return false;
        measure(before, last, distance);
        double previous = distance[0];
        if (step > 2 * previous * dt / prior || step > 70 * dt / 1000.0) return false;
        measure(before, end, distance);
        return distance[0] >= Math.hypot(previous, step);
    }

    private static boolean confirms(JSONArray raw, int index, JSONObject anchor, JSONObject candidate, float[] distance) {
        double step = distance[0];
        long at = candidate.optLong("recordedAt");
        for (int i = index + 1; i < raw.length(); i++) {
            JSONObject next = raw.optJSONObject(i);
            if (next == null) continue;
            long elapsed = next.optLong("recordedAt") - at;
            if (elapsed > RouteTimeline.MAX_MOVING_GAP) return false;
            if (elapsed <= 0 || !usable(next)) continue;
            if (!outside(anchor, next, distance)) return false;
            double anchorToNext = distance[0];
            measure(candidate, next, distance);
            // A point across the anchor, or an implausibly fast jump, does not confirm this excursion.
            // A large jump after small indoor drift cannot confirm that drift.
            if (step < 35 && distance[0] > 8 * step) return false;
            return distance[0] <= anchorToNext
                    && distance[0] / (elapsed / 1000.0) <= MAX_SPEED_METERS_PER_SECOND;
        }
        return false;
    }

    private static boolean usable(JSONObject fix) {
        if (fix == null || fix.optLong("recordedAt") <= 0) return false;
        double accuracy = fix.optDouble("accuracy");
        return accuracy >= 0 && accuracy <= MAX_ACCURACY_METERS
                && Math.abs(fix.optDouble("latitude")) <= 90 && Math.abs(fix.optDouble("longitude")) <= 180;
    }

    private static boolean outside(JSONObject first, JSONObject second, float[] distance) {
        measure(first, second, distance);
        return distance[0] > RouteTimeline.margin(first, second);
    }

    private static void measure(JSONObject a, JSONObject b, float[] distance) {
        Location.distanceBetween(a.optDouble("latitude"), a.optDouble("longitude"),
                b.optDouble("latitude"), b.optDouble("longitude"), distance);
    }

    private static JSONObject copyAt(JSONObject anchor, JSONObject observed, long at, boolean restart) {
        return Api.json("latitude", anchor.optDouble("latitude"), "longitude", anchor.optDouble("longitude"),
                "accuracy", Math.max(anchor.optDouble("accuracy"), observed.optDouble("accuracy")), "recordedAt", at, "breakBefore", restart);
    }
}
