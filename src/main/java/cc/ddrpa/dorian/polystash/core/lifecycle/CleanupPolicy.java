package cc.ddrpa.dorian.polystash.core.lifecycle;

import java.time.Duration;
import java.util.Objects;

/**
 * 过期对象清理策略配置。
 */
public final class CleanupPolicy {

    public static final Duration DEFAULT_INTERVAL = Duration.ofHours(8);
    public static final Duration DEFAULT_INITIAL_DELAY = Duration.ofMinutes(3);
    public static final int DEFAULT_MAX_DELETES_PER_RUN = 1000;

    private static final CleanupPolicy DISABLED = new Builder()
            .enabled(false)
            .build();

    private static final CleanupPolicy DEFAULTS = new Builder()
            .enabled(true)
            .build();

    private final boolean enabled;
    private final Duration interval;

    private CleanupPolicy(Builder builder) {
        this.enabled = builder.enabled;
        this.interval = builder.interval;
    }

    public static CleanupPolicy disabled() {
        return DISABLED;
    }

    public static CleanupPolicy defaults() {
        return DEFAULTS;
    }

    public static Builder builder() {
        return new Builder();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Duration getInterval() {
        return interval;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        CleanupPolicy that = (CleanupPolicy) o;
        return enabled == that.enabled
                && Objects.equals(interval, that.interval);
    }

    @Override
    public int hashCode() {
        return Objects.hash(enabled, interval);
    }

    public static final class Builder {
        private boolean enabled = false;
        private Duration interval = DEFAULT_INTERVAL;

        public Builder enabled(boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        public Builder interval(Duration interval) {
            if (interval == null || interval.isZero() || interval.isNegative()) {
                throw new IllegalArgumentException("Cleanup interval must be positive");
            }
            this.interval = interval;
            return this;
        }

        public CleanupPolicy build() {
            return new CleanupPolicy(this);
        }
    }
}
