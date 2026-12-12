package app.tongxing.mobile;

import static org.junit.Assert.*;
import org.junit.Test;

public class FixWindowTest {
    private final FixWindow window = new FixWindow();

    @Test public void networkCallbackDoesNotEraseDelayedRide() {
        window.reset(1_000);
        long now = 601_000;
        assertTrue(window.accept(now, now, false, 60_000));
        for (long t = 1_000; t < now; t += 15_000) {
            assertTrue(window.accept(t, now, true, 60_000));
        }
        for (long t = 1_000; t < now; t += 15_000) {
            assertFalse(window.accept(t, now, true, 60_000));
        }
        assertTrue(window.accept(now + 100, now + 100, true, 60_000));
    }

    @Test public void overlapIsCheckedInBothDirectionsAndLiveCadenceIsPreserved() {
        assertTrue(window.accept(100_000, 100_000, true, 60_000));
        assertFalse(window.accept(98_000, 100_000, true, 60_000));
        assertTrue(window.accept(50_000, 100_000, true, 60_000));
        assertFalse(window.accept(52_000, 100_000, true, 60_000));
        assertFalse(window.accept(70_000, 100_000, false, 60_000));
        assertFalse(window.accept(115_000, 115_000, true, 60_000));
        assertTrue(window.accept(160_000, 160_000, true, 60_000));
    }

    @Test public void delayedSportPointsRemainDistinctAndDeduplicate() {
        window.reset(1000);
        assertTrue(window.accept(9000, 9000, true, 1750));
        assertTrue(window.accept(7000, 9000, true, 1750));
        assertTrue(window.accept(5000, 9000, true, 1750));
        assertFalse(window.accept(5000, 9000, true, 1750));
    }

    @Test public void rejectPreviousSessionFutureAndExpiredFixes() {
        assertTrue(window.accept(1_000, 1_000, true, 12_000));
        window.reset(2_000);
        assertFalse(window.accept(1_999, 2_000, true, 12_000));
        assertFalse(window.accept(2_001, 2_000, true, 12_000));
        assertFalse(window.accept(2_000, 2_001 + FixWindow.MAX_AGE, true, 12_000));
        assertTrue(window.accept(2_001, 2_001 + FixWindow.MAX_AGE, true, 12_000));
    }
}
