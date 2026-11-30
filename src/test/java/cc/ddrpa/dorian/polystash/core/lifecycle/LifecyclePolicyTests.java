package cc.ddrpa.dorian.polystash.core.lifecycle;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class LifecyclePolicyTests {

    @Test
    void calculateExpiresAtAndIsExpiredBehavior() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));

        LifecyclePolicy policy = LifecyclePolicy.builder()
                .ttl(Duration.ofMinutes(15))
                .cleanup(CleanupPolicy.defaults())
                .clock(clock)
                .build();

        assertTrue(policy.hasTtl());
        assertTrue(policy.isActive());
        assertEquals(Duration.ofMinutes(15), policy.getTtl());

        Instant expiresAt = policy.calculateExpiresAt();
        assertEquals(Instant.parse("2026-01-01T00:15:00Z"), expiresAt);

        // null 表示永不过期
        assertFalse(policy.isExpired(null));
        // 未到期
        assertFalse(policy.isExpired(expiresAt));

        // 推进至恰好到期时刻（!now.isBefore(expiresAt) -> 已过期）
        clock.advance(Duration.ofMinutes(15));
        assertTrue(policy.isExpired(expiresAt));

        // 推进超过到期时刻
        clock.advance(Duration.ofSeconds(1));
        assertTrue(policy.isExpired(expiresAt));
    }

    @Test
    void disabledPolicyAndValidation() {
        assertEquals(Duration.ofHours(8), CleanupPolicy.DEFAULT_INTERVAL);
        assertEquals(Duration.ofMinutes(3), CleanupPolicy.DEFAULT_INITIAL_DELAY);
        assertEquals(Duration.ofHours(8), CleanupPolicy.defaults().getInterval());

        LifecyclePolicy disabled = LifecyclePolicy.disabled();
        assertFalse(disabled.hasTtl());
        assertFalse(disabled.isActive());
        assertNull(disabled.getTtl());
        assertNull(disabled.calculateExpiresAt());
        assertFalse(disabled.isExpired(null));

        assertThrows(IllegalArgumentException.class, () -> LifecyclePolicy.builder().ttl(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> LifecyclePolicy.builder().ttl(Duration.ofSeconds(-1)));
        assertThrows(IllegalArgumentException.class, () -> CleanupPolicy.builder().interval(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> CleanupPolicy.builder().interval(Duration.ofMinutes(-5)));
        assertThrows(IllegalArgumentException.class, () -> CleanupPolicy.builder().interval(null));
    }

    static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void advance(Duration delta) {
            current.updateAndGet(t -> t.plus(delta));
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
