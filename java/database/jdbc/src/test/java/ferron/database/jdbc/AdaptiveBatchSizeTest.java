package ferron.database.jdbc;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdaptiveBatchSizeTest {
    @Test void latencyAndHeapShrinkOnlyWithinLimits() {
        AdaptiveBatchSize policy = new AdaptiveBatchSize(1000);
        policy.observe(100_000_000, 0, 100);
        assertEquals(500, policy.size());
        policy.observe(0, 90, 100);
        assertEquals(250, policy.size());
        policy.observe(0, 95, 100);
        assertEquals(128, policy.size());
        policy.limit(50);
        policy.observe(0, 99, 100);
        assertEquals(50, policy.size());
    }

    @Test void recoveryRequiresThreeConsecutiveFastSendsAndHeadroom() {
        AdaptiveBatchSize policy = new AdaptiveBatchSize(800);
        policy.observe(120_000_000, 0, 100);
        for (int i=0; i<2; i++) policy.observe(1, 0, 100);
        policy.observe(1, 75, 100);
        for (int i=0; i<2; i++) policy.observe(1, 0, 100);
        assertEquals(400, policy.size());
        policy.observe(1, 0, 100);
        assertEquals(800, policy.size());
        for (int i=0; i<6; i++) policy.observe(1, 0, 100);
        assertEquals(800, policy.size());
    }
}
