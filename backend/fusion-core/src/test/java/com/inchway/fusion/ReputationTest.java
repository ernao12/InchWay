package com.inchway.fusion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 上报者信誉（规划 §6.2.5）。 */
class ReputationTest {

    @Test
    @DisplayName("新用户信誉 0.6")
    void newUserStartsAtPoint6() {
        assertEquals(0.6, Reputation.newUser().reliability(), 1e-12);
    }

    @Test
    @DisplayName("证实 α + 1，驳回 β + 2，否认被推翻 β + 1")
    void asymmetricUpdates() {
        Reputation r = Reputation.newUser();
        assertEquals(4.0 / 6, r.reportConfirmed().reliability(), 1e-12);
        assertEquals(3.0 / 7, r.reportRejected().reliability(), 1e-12);
        assertEquals(3.0 / 6, r.denialRefuted().reliability(), 1e-12);
    }

    @Test
    @DisplayName("每周向先验收缩 2%")
    void shrinksTowardPrior() {
        Reputation veteran = new Reputation(13, 2);

        Reputation afterOneWeek = veteran.shrink(Duration.ofDays(7));
        assertEquals(3 + 10 * 0.98, afterOneWeek.alpha(), 1e-9);
        assertEquals(2, afterOneWeek.beta(), 1e-12);

        Reputation afterOneYear = veteran.shrink(Duration.ofDays(364));
        assertEquals(3 + 10 * Math.pow(0.98, 52), afterOneYear.alpha(), 1e-9);
    }

    @Test
    @DisplayName("时间间隔不能为负，α、β 必须为正")
    void rejectsInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> Reputation.newUser().shrink(Duration.ofDays(-1)));
        assertThrows(IllegalArgumentException.class, () -> new Reputation(0, 1));
    }
}
