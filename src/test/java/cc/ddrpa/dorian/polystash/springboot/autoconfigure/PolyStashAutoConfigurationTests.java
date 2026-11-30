package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import cc.ddrpa.dorian.polystash.core.blob.Blob;
import cc.ddrpa.dorian.polystash.core.blob.BlobResult;
import cc.ddrpa.dorian.polystash.core.blob.payload.ByteArrayPayload;
import cc.ddrpa.dorian.polystash.core.blob.payload.Payload;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStoreBuilder;
import cc.ddrpa.dorian.polystash.core.blobstore.ListOptions;
import cc.ddrpa.dorian.polystash.core.exception.GeneralPolyStashException;
import cc.ddrpa.dorian.polystash.core.lifecycle.BlobStoreLifecycleManager;
import cc.ddrpa.dorian.polystash.core.lifecycle.CleanupReport;
import cc.ddrpa.dorian.polystash.core.lifecycle.LifecyclePolicy;
import cc.ddrpa.dorian.polystash.provider.filesystem.FileSystemBlobStoreBuilder;
import cc.ddrpa.dorian.polystash.provider.s3.S3BlobStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetBucketLifecycleConfigurationRequest;
import software.amazon.awssdk.services.s3.model.LifecycleRule;
import software.amazon.awssdk.services.s3.model.PutBucketLifecycleConfigurationRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class PolyStashAutoConfigurationTests {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PolyStashAutoConfiguration.class));

    @Test
    void holderInjectionResolvesNamedBlobStore() {
        Path baseDir = Path.of(System.getProperty("java.io.tmpdir"), "polystash-test-avatar");

        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.avatar.builder=fs",
                        "polystash.blobstore.avatar.baseDir=" + baseDir)
                .withUserConfiguration(HolderConsumerConfiguration.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(BlobStoreHolder.class);
                    assertThat(context).hasSingleBean(HolderConsumer.class);
                    assertThatThrownBy(() -> context.getBean(BlobStore.class))
                            .isInstanceOf(NoSuchBeanDefinitionException.class);

                    HolderConsumer consumer = context.getBean(HolderConsumer.class);
                    assertThat(consumer.avatarStore()).isNotNull();
                    assertThat(consumer.avatarStore().getBlobStoreName()).isEqualTo("avatar");
                });
    }

    @Test
    void holderResolvesMultipleNamedBlobStores() {
        Path avatarDir = Path.of(System.getProperty("java.io.tmpdir"), "polystash-test-named-avatar");
        Path attachmentDir = Path.of(System.getProperty("java.io.tmpdir"), "polystash-test-named-attachments");

        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.avatar.builder=fs",
                        "polystash.blobstore.avatar.baseDir=" + avatarDir,
                        "polystash.blobstore.attachments.builder=fs",
                        "polystash.blobstore.attachments.baseDir=" + attachmentDir)
                .run(context -> {
                    BlobStoreHolder holder = context.getBean(BlobStoreHolder.class);
                    assertThat(holder.getBlobStore("avatar").getBlobStoreName()).isEqualTo("avatar");
                    assertThat(holder.getBlobStore("attachments").getBlobStoreName())
                            .isEqualTo("attachments");
                    assertThatThrownBy(() -> holder.getBlobStore("missing"))
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessageContaining("missing");
                });
    }

    @Test
    void doesNotRegisterBlobStoreBeans() {
        Path baseDir = Path.of(System.getProperty("java.io.tmpdir"), "polystash-test-no-blobstore-bean");

        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.avatar.builder=fs",
                        "polystash.blobstore.avatar.baseDir=" + baseDir)
                .run(context -> {
                    assertThat(context).hasSingleBean(BlobStoreHolder.class);
                    assertThatThrownBy(() -> context.getBean("avatar", BlobStore.class))
                            .isInstanceOf(NoSuchBeanDefinitionException.class);
                });
    }

    @Test
    void defaultConfigurationCreatesNamedDefaultBlobStore() {
        contextRunner
                .run(context -> {
                    BlobStoreHolder holder = context.getBean(BlobStoreHolder.class);
                    BlobStore defaultStore = holder.getBlobStore("default");
                    assertThat(defaultStore.getBlobStoreName()).isEqualTo("default");

                    BlobStoreLifecycleManager manager = context.getBean(BlobStoreLifecycleManager.class);
                    assertThat(manager.isSchedulerRunning()).isFalse();
                });
    }

    @Test
    void lifecyclePropertiesBindingAndScheduledCleanupForFileSystem(@TempDir Path tempDir) throws Exception {
        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.uploads.builder=fs",
                        "polystash.blobstore.uploads.baseDir=" + tempDir,
                        "polystash.blobstore.uploads.lifecycle.ttl=80ms",
                        "polystash.blobstore.uploads.lifecycle.cleanup.enabled=true",
                        "polystash.blobstore.uploads.lifecycle.cleanup.interval=50ms")
                .run(context -> {
                    BlobStoreHolder holder = context.getBean(BlobStoreHolder.class);
                    BlobStore uploads = holder.getBlobStore("uploads");
                    LifecyclePolicy policy = uploads.getLifecyclePolicy();

                    assertThat(policy.isActive()).isTrue();
                    assertThat(policy.getTtl()).isEqualTo(Duration.ofMillis(80));
                    assertThat(policy.getCleanup().isEnabled()).isTrue();
                    assertThat(policy.getCleanup().getInterval()).isEqualTo(Duration.ofMillis(50));

                    Blob uploaded = uploads.put("temp/", "ephemeral.txt",
                            new ByteArrayPayload("bye".getBytes(StandardCharsets.UTF_8)),
                            Collections.emptyMap(), "text/plain");
                    Path targetFile = tempDir.resolve(uploaded.getObjectName());
                    assertThat(Files.exists(targetFile)).isTrue();

                    BlobStoreLifecycleManager manager = context.getBean(BlobStoreLifecycleManager.class);
                    assertThat(manager.isSchedulerRunning()).isTrue();

                    // 等待后台定时调度触发清理
                    long deadline = System.currentTimeMillis() + 3000;
                    while (Files.exists(targetFile) && System.currentTimeMillis() < deadline) {
                        Thread.sleep(25);
                    }
                    assertThat(Files.exists(targetFile)).isFalse();

                    // 验证手动触发接口正常
                    CleanupReport manual = manager.cleanupExpired("uploads");
                    assertThat(manual.blobStoreName()).isEqualTo("uploads");
                });
    }

    @Test
    void s3BlobStoreWithLifecycleDefaultsToNotSubmittingRulesAndNeverStartsScheduler() {
        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.oss.builder=" + TestS3BlobStoreBuilder.class.getName(),
                        "polystash.blobstore.oss.endpoint=https://s3.example.com",
                        "polystash.blobstore.oss.bucket=demo-bucket",
                        "polystash.blobstore.oss.accessKey=ak",
                        "polystash.blobstore.oss.secretKey=sk",
                        "polystash.blobstore.oss.lifecycle.ttl=1d")
                .run(context -> {
                    BlobStoreHolder holder = context.getBean(BlobStoreHolder.class);
                    BlobStore store = holder.getBlobStore("oss");
                    assertThat(store).isInstanceOf(S3BlobStore.class);
                    S3BlobStore s3Store = (S3BlobStore) store;
                    assertThat(s3Store.getLifecyclePolicy().getTtl()).isEqualTo(Duration.ofDays(1));
                    assertThat(s3Store.getLifecyclePolicy().getCleanup().isEnabled()).isFalse();
                    assertThat(s3Store.requiresScheduledCleanup()).isFalse();

                    BlobStoreLifecycleManager manager = context.getBean(BlobStoreLifecycleManager.class);
                    assertThat(manager.isSchedulerRunning()).isFalse();

                    S3Client s3Client = (S3Client) s3Store._raw();
                    verify(s3Client, never()).getBucketLifecycleConfiguration(
                            any(GetBucketLifecycleConfigurationRequest.class));
                    verify(s3Client, never()).putBucketLifecycleConfiguration(
                            any(PutBucketLifecycleConfigurationRequest.class));
                });
    }

    @Test
    void s3BlobStoreWithPrefixAndEnabledRuleSyncSubmitsOnceAndNeverStartsScheduler() {
        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.oss.builder=" + TestS3BlobStoreBuilder.class.getName(),
                        "polystash.blobstore.oss.endpoint=https://s3.example.com",
                        "polystash.blobstore.oss.bucket=shared-bucket",
                        "polystash.blobstore.oss.prefix=temp",
                        "polystash.blobstore.oss.accessKey=ak",
                        "polystash.blobstore.oss.secretKey=sk",
                        "polystash.blobstore.oss.lifecycle.ttl=12h",
                        "polystash.blobstore.oss.lifecycle.cleanup.enabled=true")
                .run(context -> {
                    BlobStoreHolder holder = context.getBean(BlobStoreHolder.class);
                    S3BlobStore s3Store = (S3BlobStore) holder.getBlobStore("oss");
                    assertThat(s3Store.getPrefix()).isEqualTo("temp/");
                    assertThat(s3Store.getLifecyclePolicy().getCleanup().isEnabled()).isTrue();
                    assertThat(s3Store.requiresScheduledCleanup()).isFalse();

                    BlobStoreLifecycleManager manager = context.getBean(BlobStoreLifecycleManager.class);
                    assertThat(manager.isSchedulerRunning()).isFalse();

                    S3Client s3Client = (S3Client) s3Store._raw();
                    verify(s3Client, times(1)).getBucketLifecycleConfiguration(
                            any(GetBucketLifecycleConfigurationRequest.class));
                    ArgumentCaptor<PutBucketLifecycleConfigurationRequest> putCaptor =
                            ArgumentCaptor.forClass(PutBucketLifecycleConfigurationRequest.class);
                    verify(s3Client, times(1)).putBucketLifecycleConfiguration(putCaptor.capture());

                    List<LifecycleRule> rules = putCaptor.getValue().lifecycleConfiguration().rules();
                    assertThat(rules).hasSize(1);
                    assertThat(rules.get(0).id()).isEqualTo("polystash-lifecycle-oss");
                    assertThat(rules.get(0).filter().prefix()).isEqualTo("temp/");
                    assertThat(rules.get(0).expiration().days()).isEqualTo(1);
                });
    }

    @Test
    void invalidS3PrefixFailsFastAtStartup() {
        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.oss.builder=s3",
                        "polystash.blobstore.oss.endpoint=https://s3.example.com",
                        "polystash.blobstore.oss.bucket=demo-bucket",
                        "polystash.blobstore.oss.prefix=../escape",
                        "polystash.blobstore.oss.accessKey=ak",
                        "polystash.blobstore.oss.secretKey=sk")
                .run(context -> assertThat(context).hasFailed());
    }

    public static class TestS3BlobStoreBuilder implements BlobStoreBuilder {
        private String name;
        private FullBlobStoreProperties properties;

        @Override
        public BlobStoreBuilder name(String blobStoreName) {
            this.name = blobStoreName;
            return this;
        }

        @Override
        public BlobStoreBuilder properties(FullBlobStoreProperties properties) {
            this.properties = properties;
            return this;
        }

        @Override
        public BlobStore build() {
            S3BlobStore store = new S3BlobStore(
                    name,
                    properties.getEndpoint(),
                    properties.getBucket(),
                    properties.getPrefix(),
                    Mockito.mock(S3Client.class),
                    Mockito.mock(S3Presigner.class),
                    properties.getAccessKey(),
                    properties.getSecretKey(),
                    properties.getRegion());
            if (properties.getLifecycle() != null) {
                store.configureLifecycle(properties.getLifecycle().toLifecyclePolicy(false));
            }
            return store;
        }

        @Override
        public void validate(FullBlobStoreProperties properties) {
        }
    }

    @Test
    void invalidLifecycleConfigFailsFastAtStartup(@TempDir Path tempDir) {
        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.bad.builder=fs",
                        "polystash.blobstore.bad.baseDir=" + tempDir,
                        "polystash.blobstore.bad.lifecycle.ttl=-5m")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void unrelatedScheduledExecutorServiceBeanIsIgnored(@TempDir Path tempDir) {
        TrackingCleanupRecorder.reset();
        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.uploads.builder=" + TrackingFileSystemBlobStoreBuilder.class.getName(),
                        "polystash.blobstore.uploads.baseDir=" + tempDir,
                        "polystash.blobstore.uploads.lifecycle.ttl=40ms",
                        "polystash.blobstore.uploads.lifecycle.cleanup.enabled=true",
                        "polystash.blobstore.uploads.lifecycle.cleanup.interval=30ms")
                .withUserConfiguration(UnrelatedSchedulerConfiguration.class)
                .run(context -> {
                    ScheduledExecutorService unrelated = context.getBean("unrelatedScheduler",
                            ScheduledExecutorService.class);
                    try {
                        assertThat(TrackingCleanupRecorder.cleanupLatch.await(3, TimeUnit.SECONDS)).isTrue();
                        assertThat(TrackingCleanupRecorder.threadNames).isNotEmpty()
                                .allSatisfy(name -> assertThat(name)
                                        .startsWith("polystash-lifecycle-cleanup-")
                                        .doesNotStartWith("unrelated-host-scheduler-"));
                    } finally {
                        unrelated.shutdownNow();
                    }
                });
    }

    @Test
    void namedLifecycleSchedulerBeanIsUsedAndNotShutdownByManager(@TempDir Path tempDir) {
        TrackingCleanupRecorder.reset();
        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.uploads.builder=" + TrackingFileSystemBlobStoreBuilder.class.getName(),
                        "polystash.blobstore.uploads.baseDir=" + tempDir,
                        "polystash.blobstore.uploads.lifecycle.ttl=40ms",
                        "polystash.blobstore.uploads.lifecycle.cleanup.enabled=true",
                        "polystash.blobstore.uploads.lifecycle.cleanup.interval=30ms")
                .withUserConfiguration(NamedLifecycleSchedulerConfiguration.class)
                .run(context -> {
                    ScheduledExecutorService external = context.getBean(
                            PolyStashAutoConfiguration.LIFECYCLE_SCHEDULER_BEAN_NAME,
                            ScheduledExecutorService.class);
                    try {
                        assertThat(TrackingCleanupRecorder.cleanupLatch.await(3, TimeUnit.SECONDS)).isTrue();
                        assertThat(TrackingCleanupRecorder.threadNames).isNotEmpty()
                                .allSatisfy(name -> assertThat(name).startsWith("host-polystash-scheduler-"));

                        BlobStoreLifecycleManager manager = context.getBean(BlobStoreLifecycleManager.class);
                        assertThat(manager.isSchedulerRunning()).isTrue();
                        manager.close();
                        assertThat(manager.isSchedulerRunning()).isFalse();
                        assertThat(external.isShutdown()).isFalse();
                    } finally {
                        external.shutdownNow();
                    }
                });
    }

    @Test
    void qualifiedLifecycleSchedulerBeanIsUsed(@TempDir Path tempDir) {
        TrackingCleanupRecorder.reset();
        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.uploads.builder=" + TrackingFileSystemBlobStoreBuilder.class.getName(),
                        "polystash.blobstore.uploads.baseDir=" + tempDir,
                        "polystash.blobstore.uploads.lifecycle.ttl=40ms",
                        "polystash.blobstore.uploads.lifecycle.cleanup.enabled=true",
                        "polystash.blobstore.uploads.lifecycle.cleanup.interval=30ms")
                .withUserConfiguration(QualifiedLifecycleSchedulerConfiguration.class)
                .run(context -> {
                    ScheduledExecutorService external = context.getBean("customCleanupPool",
                            ScheduledExecutorService.class);
                    try {
                        assertThat(TrackingCleanupRecorder.cleanupLatch.await(3, TimeUnit.SECONDS)).isTrue();
                        assertThat(TrackingCleanupRecorder.threadNames).isNotEmpty()
                                .allSatisfy(name -> assertThat(name).startsWith("qualified-polystash-scheduler-"));

                        BlobStoreLifecycleManager manager = context.getBean(BlobStoreLifecycleManager.class);
                        manager.close();
                        assertThat(manager.isSchedulerRunning()).isFalse();
                        assertThat(external.isShutdown()).isFalse();
                    } finally {
                        external.shutdownNow();
                    }
                });
    }

    static final class TrackingCleanupRecorder {
        static volatile CountDownLatch cleanupLatch = new CountDownLatch(1);
        static final List<String> threadNames = new CopyOnWriteArrayList<>();

        static void reset() {
            cleanupLatch = new CountDownLatch(1);
            threadNames.clear();
        }
    }

    public static class TrackingFileSystemBlobStoreBuilder implements BlobStoreBuilder {
        private final FileSystemBlobStoreBuilder delegate = new FileSystemBlobStoreBuilder();

        @Override
        public BlobStoreBuilder name(String blobStoreName) {
            delegate.name(blobStoreName);
            return this;
        }

        @Override
        public BlobStoreBuilder properties(FullBlobStoreProperties properties) {
            FullBlobStoreProperties copy = new FullBlobStoreProperties(FileSystemBlobStoreBuilder.TYPE)
                    .setBaseDir(properties.getBaseDir())
                    .setExtra(properties.getExtra())
                    .setLifecycle(properties.getLifecycle());
            delegate.properties(copy);
            return this;
        }

        @Override
        public BlobStore build() throws GeneralPolyStashException {
            BlobStore inner = delegate.build();
            return new BlobStore(inner::getBlobStoreName) {
                {
                    super.configureLifecycle(inner.getLifecyclePolicy());
                }

                @Override
                public boolean requiresScheduledCleanup() {
                    return inner.requiresScheduledCleanup();
                }

                @Override
                public CleanupReport cleanupExpired() throws GeneralPolyStashException {
                    CleanupReport report = inner.cleanupExpired();
                    TrackingCleanupRecorder.threadNames.add(Thread.currentThread().getName());
                    TrackingCleanupRecorder.cleanupLatch.countDown();
                    return report;
                }

                @Override
                public Object _raw() {
                    return inner._raw();
                }

                @Override
                public Iterable<BlobResult> list(String prefix, ListOptions listOptions)
                        throws GeneralPolyStashException {
                    return inner.list(prefix, listOptions);
                }

                @Override
                public Blob get(String objectName) throws GeneralPolyStashException {
                    return inner.get(objectName);
                }

                @Override
                public Blob put(String prefix, String readableName, Payload<?> payload,
                                Map<String, String> userDefinedAttributes, String contentType)
                        throws GeneralPolyStashException {
                    return inner.put(prefix, readableName, payload, userDefinedAttributes, contentType);
                }

                @Override
                public Blob putOrReplace(String objectName, String readableName, Payload<?> payload,
                                         Map<String, String> userDefinedAttributes, String contentType)
                        throws GeneralPolyStashException {
                    return inner.putOrReplace(objectName, readableName, payload, userDefinedAttributes, contentType);
                }

                @Override
                public void remove(String objectName, boolean silent) throws GeneralPolyStashException {
                    inner.remove(objectName, silent);
                }

                @Override
                public Blob stat(String objectName) throws GeneralPolyStashException {
                    return inner.stat(objectName);
                }

                @Override
                public boolean exist(String objectName) throws GeneralPolyStashException {
                    return inner.exist(objectName);
                }

                @Override
                public Blob move(String sourceObjectName, String targetPrefix) throws GeneralPolyStashException {
                    return inner.move(sourceObjectName, targetPrefix);
                }
            };
        }

        @Override
        public void validate(FullBlobStoreProperties properties) {
            delegate.validate(properties);
        }
    }

    @Configuration
    static class UnrelatedSchedulerConfiguration {
        @Primary
        @Bean(name = "unrelatedScheduler", destroyMethod = "")
        ScheduledExecutorService unrelatedScheduler() {
            AtomicInteger idx = new AtomicInteger(1);
            return Executors.newScheduledThreadPool(1, r -> {
                Thread t = new Thread(r, "unrelated-host-scheduler-" + idx.getAndIncrement());
                t.setDaemon(true);
                return t;
            });
        }
    }

    @Configuration
    static class NamedLifecycleSchedulerConfiguration {
        @Bean(name = PolyStashAutoConfiguration.LIFECYCLE_SCHEDULER_BEAN_NAME, destroyMethod = "")
        ScheduledExecutorService polyStashLifecycleScheduler() {
            AtomicInteger idx = new AtomicInteger(1);
            return Executors.newScheduledThreadPool(1, r -> {
                Thread t = new Thread(r, "host-polystash-scheduler-" + idx.getAndIncrement());
                t.setDaemon(true);
                return t;
            });
        }
    }

    @Configuration
    static class QualifiedLifecycleSchedulerConfiguration {
        @Bean(name = "customCleanupPool", destroyMethod = "")
        @Qualifier(PolyStashAutoConfiguration.LIFECYCLE_SCHEDULER_BEAN_NAME)
        ScheduledExecutorService customCleanupPool() {
            AtomicInteger idx = new AtomicInteger(1);
            return Executors.newScheduledThreadPool(1, r -> {
                Thread t = new Thread(r, "qualified-polystash-scheduler-" + idx.getAndIncrement());
                t.setDaemon(true);
                return t;
            });
        }
    }

    @Configuration
    static class HolderConsumerConfiguration {

        @Bean
        HolderConsumer holderConsumer(BlobStoreHolder holder) {
            return new HolderConsumer(holder);
        }
    }

    static class HolderConsumer {

        private final BlobStore avatarStore;

        HolderConsumer(BlobStoreHolder holder) {
            this.avatarStore = holder.getBlobStore("avatar");
        }

        BlobStore avatarStore() {
            return avatarStore;
        }
    }
}
