package cc.ddrpa.dorian.polystash.core.lifecycle;

import cc.ddrpa.dorian.polystash.core.blob.Blob;
import cc.ddrpa.dorian.polystash.core.blob.BlobResult;
import cc.ddrpa.dorian.polystash.core.blob.payload.ByteArrayPayload;
import cc.ddrpa.dorian.polystash.core.blob.payload.Payload;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.blobstore.ListOptions;
import cc.ddrpa.dorian.polystash.core.exception.GeneralPolyStashException;
import cc.ddrpa.dorian.polystash.provider.filesystem.FileSystemBlobStoreBuilder;
import cc.ddrpa.dorian.polystash.provider.s3.S3BlobStore;
import cc.ddrpa.dorian.polystash.springboot.autoconfigure.FullBlobStoreProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class BlobStoreLifecycleManagerTests {

    @TempDir
    Path tempDir;

    @Test
    void usesExternalSchedulerAndDoesNotShutdownOnClose() throws Exception {
        AtomicInteger threadIndex = new AtomicInteger(1);
        ScheduledThreadPoolExecutor externalScheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "custom-ext-scheduler-" + threadIndex.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });

        try {
            CountDownLatch cleanupCompleted = new CountDownLatch(1);
            List<String> executingThreads = new CopyOnWriteArrayList<>();
            BlobStore store = createTrackingStore("ext-store", LifecyclePolicy.builder()
                    .ttl(Duration.ofMillis(30))
                    .cleanup(CleanupPolicy.builder()
                            .enabled(true)
                            .interval(Duration.ofMillis(25))
                            .build())
                    .build(), executingThreads, cleanupCompleted);

            store.put("tmp/", "a.txt",
                    new ByteArrayPayload("data".getBytes(StandardCharsets.UTF_8)),
                    Collections.emptyMap(), "text/plain");

            BlobStoreLifecycleManager manager = new BlobStoreLifecycleManager(
                    Map.of("ext-store", store), externalScheduler);
            manager.start();

            assertThat(manager.isSchedulerRunning()).isTrue();
            assertThat(cleanupCompleted.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(executingThreads).isNotEmpty()
                    .allSatisfy(name -> assertThat(name).startsWith("custom-ext-scheduler-"));

            manager.close();

            assertThat(manager.isSchedulerRunning()).isFalse();
            assertThat(externalScheduler.isShutdown()).isFalse();

            externalScheduler.purge();
            assertThat(externalScheduler.getQueue()).isEmpty();
        } finally {
            externalScheduler.shutdownNow();
        }
    }

    @Test
    void skipsSchedulingOnExternalSchedulerWhenNoStoreEnabled() throws Exception {
        ScheduledThreadPoolExecutor externalScheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "unused-ext-scheduler");
            thread.setDaemon(true);
            return thread;
        });

        try {
            BlobStore store = createStore("disabled-store", LifecyclePolicy.builder()
                    .ttl(Duration.ofMinutes(10))
                    .cleanup(CleanupPolicy.disabled())
                    .build());

            BlobStoreLifecycleManager manager = new BlobStoreLifecycleManager(
                    () -> Map.of("disabled-store", store), externalScheduler);
            manager.start();

            assertThat(manager.isSchedulerRunning()).isFalse();
            assertThat(externalScheduler.getQueue()).isEmpty();

            manager.close();
            assertThat(manager.isSchedulerRunning()).isFalse();
            assertThat(externalScheduler.isShutdown()).isFalse();
        } finally {
            externalScheduler.shutdownNow();
        }
    }

    @Test
    void createsInternalDaemonSchedulerByDefault() throws Exception {
        CountDownLatch cleanupCompleted = new CountDownLatch(1);
        List<String> executingThreads = new CopyOnWriteArrayList<>();
        BlobStore store = createTrackingStore("internal-store", LifecyclePolicy.builder()
                .ttl(Duration.ofMillis(30))
                .cleanup(CleanupPolicy.builder()
                        .enabled(true)
                        .interval(Duration.ofMillis(25))
                        .build())
                .build(), executingThreads, cleanupCompleted);

        BlobStoreLifecycleManager manager = new BlobStoreLifecycleManager(Map.of("internal-store", store));
        try {
            manager.start();
            assertThat(manager.isSchedulerRunning()).isTrue();
            assertThat(cleanupCompleted.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(executingThreads).isNotEmpty()
                    .allSatisfy(name -> assertThat(name).startsWith("polystash-lifecycle-cleanup-"));
        } finally {
            manager.close();
        }
        assertThat(manager.isSchedulerRunning()).isFalse();
    }

    @Test
    void neverStartsSchedulerForS3StoreEvenWhenCleanupEnabled() {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner s3Presigner = mock(S3Presigner.class);
        S3BlobStore s3Store = new S3BlobStore(
                "s3-store", "https://s3.example.com", "demo-bucket",
                s3Client, s3Presigner, "ak", "sk", "us-east-1");
        s3Store.configureLifecycle(LifecyclePolicy.builder()
                .ttl(Duration.ofDays(1))
                .cleanup(CleanupPolicy.defaults())
                .build());

        assertThat(s3Store.requiresScheduledCleanup()).isFalse();

        BlobStoreLifecycleManager manager = new BlobStoreLifecycleManager(Map.of("s3-store", s3Store));
        try {
            manager.start();
            assertThat(manager.isSchedulerRunning()).isFalse();
        } finally {
            manager.close();
        }
    }

    private BlobStore createStore(String name, LifecyclePolicy policy) throws Exception {
        return new FileSystemBlobStoreBuilder()
                .name(name)
                .properties(new FullBlobStoreProperties("fs").setBaseDir(tempDir.resolve(name).toString()))
                .lifecycle(policy)
                .build();
    }

    private BlobStore createTrackingStore(String name, LifecyclePolicy policy,
                                          List<String> executingThreads,
                                          CountDownLatch cleanupCompleted) throws Exception {
        BlobStore delegate = createStore(name, policy);
        return new TrackingBlobStore(delegate, executingThreads, cleanupCompleted);
    }

    private static final class TrackingBlobStore extends BlobStore {
        private final BlobStore delegate;
        private final List<String> executingThreads;
        private final CountDownLatch cleanupCompleted;

        private TrackingBlobStore(BlobStore delegate,
                                  List<String> executingThreads,
                                  CountDownLatch cleanupCompleted) {
            super(delegate::getBlobStoreName);
            this.delegate = delegate;
            this.executingThreads = executingThreads;
            this.cleanupCompleted = cleanupCompleted;
            super.configureLifecycle(delegate.getLifecyclePolicy());
        }

        @Override
        public boolean requiresScheduledCleanup() {
            return delegate.requiresScheduledCleanup();
        }

        @Override
        public CleanupReport cleanupExpired() throws GeneralPolyStashException {
            CleanupReport report = delegate.cleanupExpired();
            executingThreads.add(Thread.currentThread().getName());
            cleanupCompleted.countDown();
            return report;
        }

        @Override
        public Object _raw() {
            return delegate._raw();
        }

        @Override
        public Iterable<BlobResult> list(String prefix, ListOptions listOptions) throws GeneralPolyStashException {
            return delegate.list(prefix, listOptions);
        }

        @Override
        public Blob get(String objectName) throws GeneralPolyStashException {
            return delegate.get(objectName);
        }

        @Override
        public Blob put(String prefix, String readableName, Payload<?> payload,
                        Map<String, String> userDefinedAttributes, String contentType)
                throws GeneralPolyStashException {
            return delegate.put(prefix, readableName, payload, userDefinedAttributes, contentType);
        }

        @Override
        public Blob putOrReplace(String objectName, String readableName, Payload<?> payload,
                                 Map<String, String> userDefinedAttributes, String contentType)
                throws GeneralPolyStashException {
            return delegate.putOrReplace(objectName, readableName, payload, userDefinedAttributes, contentType);
        }

        @Override
        public void remove(String objectName, boolean silent) throws GeneralPolyStashException {
            delegate.remove(objectName, silent);
        }

        @Override
        public Blob stat(String objectName) throws GeneralPolyStashException {
            return delegate.stat(objectName);
        }

        @Override
        public boolean exist(String objectName) throws GeneralPolyStashException {
            return delegate.exist(objectName);
        }

        @Override
        public Blob move(String sourceObjectName, String targetPrefix) throws GeneralPolyStashException {
            return delegate.move(sourceObjectName, targetPrefix);
        }
    }
}
