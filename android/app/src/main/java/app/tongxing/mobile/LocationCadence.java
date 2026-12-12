package app.tongxing.mobile;

import android.location.Location;

/** Use the capture clock so a late batch cannot extend today's high rate. */
final class LocationCadence {
    static final long MOVING_INTERVAL = 2_500;
    static final long STATIONARY_INTERVAL = 45_000;
    private Location anchor;
    private long movingUntil;
    private long fastUntil;
    private long probeUntil;

    long providerInterval(long now) {
        if (now < fastUntil) return 2_000;
        if (now < movingUntil || now < probeUntil) return 3_000;
        return 10_000;
    }

    void step(long now) {
        movingUntil = Math.max(movingUntil, now + 120_000);
    }

    void fix(Location point, long now) {
        if (point.getAccuracy() > 60) return;
        if (anchor == null) anchor = new Location(point);
        double speed = !point.hasSpeed() ? 0 : point.hasSpeedAccuracy()
                ? point.getSpeed() - point.getSpeedAccuracyMetersPerSecond()
                : point.getAccuracy() <= 20 && point.getSpeed() >= 1.2f ? point.getSpeed() : 0;
        double displacement = anchor.distanceTo(point);
        double uncertainty = Math.hypot(anchor.getAccuracy(), point.getAccuracy());
        boolean moved = displacement >= Math.max(9, uncertainty * .95);
        if (speed >= .6 || moved) {
            if (speed >= 4 || (moved && displacement > Math.max(35, uncertainty * 2))) {
                fastUntil = Math.max(fastUntil, now + 30_000);
            }
            anchor = new Location(point);
            step(now);
        } else {
            // Briefly probe a possible departure. Keep the anchor so short steps accumulate.
            if (point.getAccuracy() <= 20 && displacement >= Math.max(5, uncertainty * .65)) {
                probeUntil = Math.max(probeUntil, now + 15_000);
            }
            if (point.getAccuracy() * 2 < anchor.getAccuracy()) anchor = new Location(point);
        }
    }

    long interval(long now) {
        if (now < fastUntil) return 1_750;
        return now < movingUntil || now < probeUntil ? MOVING_INTERVAL : STATIONARY_INTERVAL;
    }

    void reset() {
        anchor = null;
        movingUntil = fastUntil = probeUntil = 0;
    }
}
