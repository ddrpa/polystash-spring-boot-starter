package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import cc.ddrpa.dorian.polystash.bootstrap.BlobStoreHolder;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
