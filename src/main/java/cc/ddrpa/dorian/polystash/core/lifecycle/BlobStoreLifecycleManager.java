package cc.ddrpa.dorian.polystash.core.lifecycle;

import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.exception.GeneralPolyStashException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * BlobStore 生命周期统一管理器。
 * <p>
 * 负责内置轻量级定时过期清理调度，并对外提供手动触发清理接口，
 * 以便集群部署时关闭内置调度并由外部调度系统（如 XXL-JOB、Quartz）统一触发。
 * <p>
 * 默认按需创建独立的后台守护线程池；也支持通过构造器显式注入外部
 * {@link ScheduledExecutorService}。对于外部传入的调度器，管理器不拥有其生命周期，
 * 调用 {@link #close()} 时仅取消已注册的清理任务而不会关闭该调度器。
 */
public class BlobStoreLifecycleManager implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(BlobStoreLifecycleManager.class);

    private final Supplier<Map<String, BlobStore>> blobStoresSupplier;
    private final @Nullable ScheduledExecutorService externalScheduler;
    private final List<ScheduledFuture<?>> scheduledTasks = new ArrayList<>();
    private volatile ScheduledExecutorService scheduler;
    private volatile boolean started = false;

    public BlobStoreLifecycleManager(Map<String, BlobStore> blobStores) {
        this(blobStores, null);
    }

    /**
     * 使用静态 BlobStore 映射与可选外部调度器创建生命周期管理器。
     *
     * @param blobStores        受管的 BlobStore 映射
     * @param externalScheduler 可选的外部调度器；为 {@code null} 时在 {@link #start()} 按需自建隔离线程池，
     *                          非 {@code null} 时复用该调度器且 {@link #close()} 不会关闭它
     */
    public BlobStoreLifecycleManager(Map<String, BlobStore> blobStores,
                                     @Nullable ScheduledExecutorService externalScheduler) {
        this(snapshotSupplier(blobStores), externalScheduler);
    }

    private static Supplier<Map<String, BlobStore>> snapshotSupplier(Map<String, BlobStore> blobStores) {
        Objects.requireNonNull(blobStores, "blobStores");
        Map<String, BlobStore> snapshot = Collections.unmodifiableMap(new LinkedHashMap<>(blobStores));
        return () -> snapshot;
    }

    public BlobStoreLifecycleManager(Supplier<Map<String, BlobStore>> blobStoresSupplier) {
        this(blobStoresSupplier, null);
    }

    /**
     * 使用动态 BlobStore 提供器与可选外部调度器创建生命周期管理器。
     *
     * @param blobStoresSupplier 受管 BlobStore 的提供器
     * @param externalScheduler  可选的外部调度器；为 {@code null} 时在 {@link #start()} 按需自建隔离线程池，
     *                           非 {@code null} 时复用该调度器且 {@link #close()} 不会关闭它
     */
    public BlobStoreLifecycleManager(Supplier<Map<String, BlobStore>> blobStoresSupplier,
                                     @Nullable ScheduledExecutorService externalScheduler) {
        this.blobStoresSupplier = Objects.requireNonNull(blobStoresSupplier, "blobStoresSupplier");
        this.externalScheduler = externalScheduler;
    }

    /**
     * 启动内置定时清理调度器。
     * <p>
     * 仅当至少有一个 BlobStore 开启了 {@code cleanup.enabled = true} 时才会初始化调度任务；
     * 若未注入外部调度器，则按需创建内部后台守护线程池。
     */
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        Map<String, BlobStore> stores = blobStoresSupplier.get();
        int enabledCount = 0;
        for (BlobStore store : stores.values()) {
            if (store.requiresScheduledCleanup()) {
                enabledCount++;
            }
        }
        if (enabledCount == 0) {
            logger.debug("No BlobStore has scheduled lifecycle cleanup enabled; skipping scheduler thread creation");
            return;
        }

        if (this.externalScheduler != null) {
            this.scheduler = this.externalScheduler;
            logger.info("Using externally provided ScheduledExecutorService for lifecycle cleanup ({} BlobStore(s) enabled)",
                    enabledCount);
        } else {
            int poolSize = Math.min(4, enabledCount);
            AtomicInteger threadIndex = new AtomicInteger(1);
            this.scheduler = Executors.newScheduledThreadPool(poolSize, runnable -> {
                Thread thread = new Thread(runnable,
                        "polystash-lifecycle-cleanup-" + threadIndex.getAndIncrement());
                thread.setDaemon(true);
                return thread;
            });
        }

        for (Map.Entry<String, BlobStore> entry : stores.entrySet()) {
            BlobStore store = entry.getValue();
            if (!store.requiresScheduledCleanup()) {
                continue;
            }
            CleanupPolicy cleanup = store.getLifecyclePolicy().getCleanup();
            long intervalMs = Math.max(1L, cleanup.getInterval().toMillis());
            long initialDelayMs = Math.min(CleanupPolicy.DEFAULT_INITIAL_DELAY.toMillis(), intervalMs);
            ScheduledFuture<?> future = scheduler.scheduleWithFixedDelay(
                    () -> runScheduledCleanup(store),
                    initialDelayMs,
                    intervalMs,
                    TimeUnit.MILLISECONDS);
            this.scheduledTasks.add(future);
            logger.info("Scheduled lifecycle cleanup for BlobStore '{}' (initialDelay={}ms, interval={}ms)",
                    store.getBlobStoreName(), initialDelayMs, intervalMs);
        }
    }

    /**
     * 后台定时清理调度器是否处于运行状态。
     */
    public boolean isSchedulerRunning() {
        ScheduledExecutorService executor = this.scheduler;
        return executor != null && !executor.isShutdown();
    }

    /**
     * 手动触发指定 BlobStore 的过期对象清理。
     */
    public CleanupReport cleanupExpired(String blobStoreName) throws GeneralPolyStashException {
        BlobStore store = resolveStore(blobStoreName);
        return store.cleanupExpired();
    }

    /**
     * 手动触发所有启用了生命周期的受管 BlobStore 的过期对象清理。
     */
    public Map<String, CleanupReport> cleanupAll() {
        Map<String, CleanupReport> reports = new LinkedHashMap<>();
        for (Map.Entry<String, BlobStore> entry : blobStoresSupplier.get().entrySet()) {
            String name = entry.getKey();
            BlobStore store = entry.getValue();
            if (!store.getLifecyclePolicy().isActive()) {
                continue;
            }
            try {
                reports.put(name, store.cleanupExpired());
            } catch (Exception e) {
                logger.warn("Lifecycle cleanup failed for BlobStore '{}': {}", name, e.getMessage(), e);
            }
        }
        return reports;
    }

    private BlobStore resolveStore(String blobStoreName) {
        BlobStore store = blobStoresSupplier.get().get(blobStoreName);
        if (store == null) {
            throw new IllegalArgumentException(
                    String.format("BlobStore '%s' not found. Available names: %s",
                            blobStoreName, String.join(", ", blobStoresSupplier.get().keySet())));
        }
        return store;
    }

    private void runScheduledCleanup(BlobStore store) {
        try {
            CleanupReport report = store.cleanupExpired();
            if (report.deletedCount() > 0 || report.failedCount() > 0) {
                logger.debug("Lifecycle cleanup completed for '{}': scanned={}, expired={}, deleted={}, failed={}, reclaimedBytes={}, truncated={}",
                        report.blobStoreName(),
                        report.scannedCount(),
                        report.expiredCount(),
                        report.deletedCount(),
                        report.failedCount(),
                        report.reclaimedBytes(),
                        report.truncated());
            }
        } catch (Throwable t) {
            logger.warn("Scheduled lifecycle cleanup failed for BlobStore '{}': {}",
                    store.getBlobStoreName(), t.getMessage(), t);
        }
    }

    /**
     * 停止生命周期清理调度。
     * <p>
     * 会取消所有由本管理器提交的定时清理任务；若使用的是内部自建线程池，则会将其优雅关闭；
     * 若使用的是外部注入的 {@link ScheduledExecutorService}，则不会关闭该线程池。
     */
    @Override
    public synchronized void close() {
        for (ScheduledFuture<?> future : scheduledTasks) {
            future.cancel(false);
        }
        scheduledTasks.clear();

        ScheduledExecutorService executor = this.scheduler;
        this.scheduler = null;
        if (executor == null || this.externalScheduler != null) {
            return;
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
