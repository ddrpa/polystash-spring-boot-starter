package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import cc.ddrpa.dorian.polystash.core.lifecycle.CleanupPolicy;
import cc.ddrpa.dorian.polystash.core.lifecycle.LifecyclePolicy;

import java.time.Duration;
import java.util.Objects;

/**
 * BlobStore 生命周期配置属性（映射 {@code polystash.blobstore.<name>.lifecycle}）。
 */
public class LifecycleProperties {

    /**
     * 当前 BlobStore 内对象的统一 TTL（如 {@code 24h}、{@code 7d}）。为空表示永不过期。
     */
    private Duration ttl;

    /**
     * 过期对象清理调度配置。
     */
    private CleanupProperties cleanup = new CleanupProperties();

    public Duration getTtl() {
        return ttl;
    }

    public LifecycleProperties setTtl(Duration ttl) {
        this.ttl = ttl;
        return this;
    }

    public CleanupProperties getCleanup() {
        return cleanup;
    }

    public LifecycleProperties setCleanup(CleanupProperties cleanup) {
        this.cleanup = cleanup != null ? cleanup : new CleanupProperties();
        return this;
    }

    /**
     * 校验生命周期配置的合法性，非法配置在启动阶段抛出 {@link IllegalArgumentException}。
     */
    public void validate(String blobStoreName) {
        if (ttl != null && (ttl.isZero() || ttl.isNegative())) {
            throw new IllegalArgumentException(
                    String.format("BlobStore '%s' lifecycle.ttl must be positive", blobStoreName));
        }
        if (cleanup != null) {
            if (cleanup.getInterval() == null || cleanup.getInterval().isZero() || cleanup.getInterval().isNegative()) {
                throw new IllegalArgumentException(
                        String.format("BlobStore '%s' lifecycle.cleanup.interval must be positive", blobStoreName));
            }
        }
    }

    /**
     * 转换为核心领域模型 {@link LifecyclePolicy}（默认在配置了 {@code ttl} 时启用清理开关）。
     */
    public LifecyclePolicy toLifecyclePolicy() {
        return toLifecyclePolicy(ttl != null);
    }

    /**
     * 转换为核心领域模型 {@link LifecyclePolicy}，允许由具体存储类型指定 {@code cleanup.enabled} 的默认值。
     *
     * @param defaultCleanupEnabled 未显式配置 {@code cleanup.enabled} 时使用的默认值
     */
    public LifecyclePolicy toLifecyclePolicy(boolean defaultCleanupEnabled) {
        CleanupProperties c = cleanup != null ? cleanup : new CleanupProperties();
        boolean cleanupEnabled = c.getEnabled() != null ? c.getEnabled() : defaultCleanupEnabled;

        CleanupPolicy cleanupPolicy = CleanupPolicy.builder()
                .enabled(cleanupEnabled)
                .interval(c.getInterval())
                .build();

        return LifecyclePolicy.builder()
                .ttl(ttl)
                .cleanup(cleanupPolicy)
                .build();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        LifecycleProperties that = (LifecycleProperties) o;
        return Objects.equals(ttl, that.ttl)
                && Objects.equals(cleanup, that.cleanup);
    }

    @Override
    public int hashCode() {
        return Objects.hash(ttl, cleanup);
    }

    @Override
    public String toString() {
        return "LifecycleProperties{" +
                "ttl=" + ttl +
                ", cleanup=" + cleanup +
                '}';
    }

    public static class CleanupProperties {
        private Boolean enabled;
        private Duration interval = CleanupPolicy.DEFAULT_INTERVAL;

        public Boolean getEnabled() {
            return enabled;
        }

        public CleanupProperties setEnabled(Boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        public Duration getInterval() {
            return interval;
        }

        public CleanupProperties setInterval(Duration interval) {
            this.interval = interval;
            return this;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            CleanupProperties that = (CleanupProperties) o;
            return Objects.equals(enabled, that.enabled)
                    && Objects.equals(interval, that.interval);
        }

        @Override
        public int hashCode() {
            return Objects.hash(enabled, interval);
        }

        @Override
        public String toString() {
            return "CleanupProperties{" +
                    "enabled=" + enabled +
                    ", interval=" + interval +
                    '}';
        }
    }
}
