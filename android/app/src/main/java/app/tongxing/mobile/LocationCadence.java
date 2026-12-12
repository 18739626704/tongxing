package app.tongxing.mobile;

import android.location.Location;

final class LocationCadence {
    long providerInterval(long now) {
        return now < movingUntil ? 5_000 : 15_000;
    }
    static final long MOVING_INTERVAL = FixWindow.MOVING_INTERVAL;
    static final long STATIONARY_INTERVAL = 60_000;
    private static final long MOVEMENT_WINDOW = 120_000;
    private Location anchor;
    private long movingUntil;

    void step(long now) {
        movingUntil = Math.max(movingUntil, now + MOVEMENT_WINDOW);
    }

    void fix(Location point, long now) {
        if (point.getAccuracy() > 60) return;
        if (anchor == null) anchor = point;
        // Several devices return GPS speed without a speed-accuracy estimate.
        boolean speed = point.hasSpeed() && (point.hasSpeedAccuracy()
                ? point.getSpeed() - point.getSpeedAccuracyMetersPerSecond() >= 0.6
                : point.getAccuracy() <= 20 && point.getSpeed() >= 1.2f);
        double displacement = anchor.distanceTo(point);
        if (speed || displacement >= Math.max(9, Math.hypot(anchor.getAccuracy(), point.getAccuracy()) * 0.95)) {
            anchor = point;
            step(now);
        } else if (point.getAccuracy() * 2 < anchor.getAccuracy()) {
            anchor = point;
        }
    }

    long interval(long now) {
        return anchor == null || now < movingUntil ? MOVING_INTERVAL : STATIONARY_INTERVAL;
    }

    void reset() {
        anchor = null;
        movingUntil = 0;
    }
}
