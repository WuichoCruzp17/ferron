package ferron.database.jdbc;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdaptiveBatchSizeTest {
    private static void slow(AdaptiveBatchSize policy, int count) {
        for (int i = 0; i < count; i++) policy.observe(100_000_000, 0, 100);
    }

    @Test void memoryIgnoresSlowSendsAndRecoversOnHeapAlone() {
        AdaptiveBatchSize policy = new AdaptiveBatchSize(800, AdaptiveStrategy.MEMORY);
        slow(policy, 5);
        assertEquals(800, policy.size());
        for (int i=0; i<2; i++) policy.observe(1, 95, 100);
        assertEquals(400, policy.size());
        slow(policy, 7);
        assertEquals(800, policy.size());
    }

    @Test void latencyIgnoresHeapForReductionAndRecovery() {
        AdaptiveBatchSize policy = new AdaptiveBatchSize(800, AdaptiveStrategy.LATENCY);
        for (int i=0; i<5; i++) policy.observe(1, 99, 100);
        assertEquals(800, policy.size());
        slow(policy, 3);
        assertEquals(400, policy.size());
        for (int i=0; i<7; i++) policy.observe(1, 99, 100);
        assertEquals(800, policy.size());
    }

    @Test void normalResponseBreaksSlowStreak() {
        AdaptiveBatchSize policy = new AdaptiveBatchSize(1000);
        slow(policy, 2);
        policy.observe(99_999_999, 0, 100);
        slow(policy, 2);
        assertEquals(1000, policy.size());
        slow(policy, 1);
        assertEquals(500, policy.size());
    }

    @Test void latencyHistoryRestartsAfterSettling() {
        AdaptiveBatchSize policy = new AdaptiveBatchSize(1000);
        slow(policy, 3);
        slow(policy, 4 + 2);
        assertEquals(500, policy.size());
        slow(policy, 1);
        assertEquals(250, policy.size());
    }

    @Test void sustainedHeapPressureBypassesSettlingAndRespectsCap() {
        AdaptiveBatchSize policy = new AdaptiveBatchSize(1000);
        policy.observe(0, 90, 100);
        policy.observe(0, 89, 100);
        policy.observe(0, 90, 100);
        assertEquals(1000, policy.size());
        policy.observe(0, 95, 100);
        assertEquals(500, policy.size());
        for (int i = 0; i < 2; i++) policy.observe(0, 90, 100);
        assertEquals(250, policy.size());
        for (int i = 0; i < 4; i++) policy.observe(0, 95, 100);
        assertEquals(128, policy.size());
        policy.limit(50);
        for (int i = 0; i < 2; i++) policy.observe(0, 99, 100);
        assertEquals(50, policy.size());
    }

    @Test void recoveryRequiresSettlingThenThreeFastSendsAndHeadroom() {
        AdaptiveBatchSize policy = new AdaptiveBatchSize(800);
        slow(policy, 3);
        for (int i=0; i<6; i++) policy.observe(1, 0, 100);
        assertEquals(400, policy.size());
        policy.observe(1, 75, 100);
        for (int i=0; i<2; i++) policy.observe(1, 0, 100);
        assertEquals(400, policy.size());
        policy.observe(40_000_000, 74, 100);
        assertEquals(800, policy.size());
        for (int i=0; i<8; i++) policy.observe(1, 0, 100);
        assertEquals(800, policy.size());
    }
}
