package cc.ddrpa.dorian.polystash.core.lifecycle;

import org.jspecify.annotations.Nullable;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * BlobStore 生命周期策略聚合对象，包含实例级 TTL、清理策略与时间源。
 */
public final class LifecyclePolicy {

    private static final LifecyclePolicy DISABLED = builder().build();

    @Nullable
    private final Duration ttl;
    private final CleanupPolicy cleanup;
    private final Clock clock;

    private LifecyclePolicy(Builder builder) {
        this.ttl = builder.ttl;
        this.cleanup = builder.cleanup != null ? builder.cleanup : CleanupPolicy.disabled();
        this.clock = builder.clock != null ? builder.clock : Clock.systemUTC();
    }

    public static LifecyclePolicy disabled() {
        return DISABLED;
    }

    public static Builder builder() {
        return new Builder();
    }

    @Nullable
    public Duration getTtl() {
        return ttl;
    }

    /**
     * 是否配置了实例级 TTL。
     */
    public boolean hasTtl() {
        return ttl != null;
    }

    public CleanupPolicy getCleanup() {
        return cleanup;
    }

    public Clock getClock() {
        return clock;
    }

    /**
     * 是否启用了任意生命周期能力（TTL 或定时清理）。
     */
    public boolean isActive() {
        return hasTtl() || cleanup.isEnabled();
    }

    /**
     * 计算新写入对象的过期时间点；未设置 TTL 时返回 {@code null}（永不过期）。
     */
    @Nullable
    public Instant calculateExpiresAt() {
        return ttl != null ? clock.instant().plus(ttl) : null;
    }

    /**
     * 判断对象在当前时间点是否已过期；{@code expiresAt} 为 {@code null} 时视为永不过期。
     */
    public boolean isExpired(@Nullable Instant expiresAt) {
        if (expiresAt == null) {
            return false;
        }
        return !clock.instant().isBefore(expiresAt);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        LifecyclePolicy that = (LifecyclePolicy) o;
        return Objects.equals(ttl, that.ttl)
                && Objects.equals(cleanup, that.cleanup);
    }

    @Override
    public int hashCode() {
        return Objects.hash(ttl, cleanup);
    }

    public static final class Builder {
        @Nullable
        private Duration ttl;
        private CleanupPolicy cleanup = CleanupPolicy.disabled();
        private Clock clock = Clock.systemUTC();

        public Builder ttl(@Nullable Duration ttl) {
            if (ttl != null && (ttl.isZero() || ttl.isNegative())) {
                throw new IllegalArgumentException("ttl must be positive");
            }
            this.ttl = ttl;
            return this;
        }

        public Builder cleanup(CleanupPolicy cleanup) {
            this.cleanup = cleanup != null ? cleanup : CleanupPolicy.disabled();
            return this;
        }

        public Builder clock(Clock clock) {
            this.clock = clock != null ? clock : Clock.systemUTC();
            return this;
        }

        public LifecyclePolicy build() {
            return new LifecyclePolicy(this);
        }
    }
}
