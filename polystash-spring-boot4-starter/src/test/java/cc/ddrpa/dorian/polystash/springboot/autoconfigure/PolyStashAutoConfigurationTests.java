package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import cc.ddrpa.dorian.polystash.bootstrap.BlobStoreHolder;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class PolyStashAutoConfigurationTests {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PolyStashAutoConfiguration.class));

    @Test
    void registersNamedBlobStoreBeans() {
        Path baseDir = Path.of(System.getProperty("java.io.tmpdir"), "polystash-boot4-avatar");

        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.avatar.builder=fs",
                        "polystash.blobstore.avatar.baseDir=" + baseDir)
                .run(context -> {
                    assertThat(context).hasSingleBean(BlobStoreHolder.class);
                    BlobStore avatar = context.getBean("avatar", BlobStore.class);
                    assertThat(avatar.getBlobStoreName()).isEqualTo("avatar");
                });
    }

    @Test
    void holderAndNamedBeansShareSameInstances() {
        Path avatarDir = Path.of(System.getProperty("java.io.tmpdir"), "polystash-boot4-shared-avatar");
        Path attachmentDir = Path.of(System.getProperty("java.io.tmpdir"), "polystash-boot4-shared-attachments");

        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.avatar.builder=fs",
                        "polystash.blobstore.avatar.baseDir=" + avatarDir,
                        "polystash.blobstore.attachments.builder=fs",
                        "polystash.blobstore.attachments.baseDir=" + attachmentDir)
                .run(context -> {
                    BlobStoreHolder holder = context.getBean(BlobStoreHolder.class);
                    assertThat(context.getBean("avatar", BlobStore.class))
                            .isSameAs(holder.getBlobStore("avatar"));
                    assertThat(context.getBean("attachments", BlobStore.class))
                            .isSameAs(holder.getBlobStore("attachments"));
                });
    }

    @Test
    void primaryBlobStoreIsMarked() {
        Path avatarDir = Path.of(System.getProperty("java.io.tmpdir"), "polystash-boot4-primary-avatar");
        Path attachmentDir = Path.of(System.getProperty("java.io.tmpdir"), "polystash-boot4-primary-attachments");

        contextRunner
                .withPropertyValues(
                        "polystash.primary=attachments",
                        "polystash.blobstore.avatar.builder=fs",
                        "polystash.blobstore.avatar.baseDir=" + avatarDir,
                        "polystash.blobstore.attachments.builder=fs",
                        "polystash.blobstore.attachments.baseDir=" + attachmentDir)
                .run(context -> {
                    BlobStore primary = context.getBean(BlobStore.class);
                    assertThat(primary.getBlobStoreName()).isEqualTo("attachments");
                });
    }

    @Test
    void defaultConfigurationCreatesNamedDefaultBlobStore() {
        contextRunner.run(context -> {
            BlobStoreHolder holder = context.getBean(BlobStoreHolder.class);
            BlobStore defaultStore = holder.getBlobStore("default");
            assertThat(defaultStore.getBlobStoreName()).isEqualTo("default");
            assertThat(context.getBean("default", BlobStore.class)).isSameAs(defaultStore);
        });
    }

    @Test
    void holderInjectionResolvesNamedBlobStore() {
        Path baseDir = Path.of(System.getProperty("java.io.tmpdir"), "polystash-boot4-holder-consumer");

        contextRunner
                .withPropertyValues(
                        "polystash.blobstore.avatar.builder=fs",
                        "polystash.blobstore.avatar.baseDir=" + baseDir)
                .withUserConfiguration(HolderConsumerConfiguration.class)
                .run(context -> {
                    HolderConsumer consumer = context.getBean(HolderConsumer.class);
                    assertThat(consumer.avatarStore()).isNotNull();
                    assertThat(consumer.avatarStore().getBlobStoreName()).isEqualTo("avatar");
                    assertThat(context.getBean("avatar", BlobStore.class)).isSameAs(consumer.avatarStore());
                });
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
