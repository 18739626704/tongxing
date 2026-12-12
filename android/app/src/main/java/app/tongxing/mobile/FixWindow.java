package app.tongxing.mobile;

import java.util.TreeSet;

/** Main-thread filter. Keep only elapsed timestamps, never coordinates. */
final class FixWindow {
    static final long MOVING_INTERVAL = 4_000L;
    static final long MAX_AGE = 86_400_000L;
    private final TreeSet<Long> usableTimes = new TreeSet<>();
    private long started;
    private long newest = -1;
    private long lastAccepted = -1;
    private boolean lastUsable;

    void reset(long start) {
        started = start;
        newest = lastAccepted = -1;
        lastUsable = false;
        usableTimes.clear();
    }

    boolean valid(long at, long now) {
        return at >= started && at <= now && now - at <= MAX_AGE;
    }

    boolean delayed(long at) {
        return at <= newest;
    }

    // Caller updates motion and provider state only for chronological fixes.
    boolean accept(long at, long now, boolean usable, long interval) {
        if (!valid(at, now)) return false;
        usableTimes.headSet(now - MAX_AGE).clear();
        long spacing = Math.min(interval, MOVING_INTERVAL);
        if (delayed(at)) {
            // A network callback can overtake a whole GPS batch. Fill holes without
            // rewinding the live cadence or replaying overlapping provider batches.
            if (!usable) return false;
            Long before = usableTimes.floor(at);
            Long after = usableTimes.ceiling(at);
            if ((before != null && at - before < spacing)
                    || (after != null && after - at < spacing)) return false;
        } else {
            newest = at;
            if (lastAccepted >= 0 && (lastUsable || !usable) && at - lastAccepted < interval) return false;
            lastAccepted = at;
            lastUsable = usable;
        }
        if (usable) usableTimes.add(at);
        return true;
    }
}
