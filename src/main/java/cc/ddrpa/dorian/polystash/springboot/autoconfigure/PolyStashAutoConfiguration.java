package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStoreBuilder;
import cc.ddrpa.dorian.polystash.core.exception.GeneralPolyStashException;
import cc.ddrpa.dorian.polystash.provider.filesystem.FileSystemBlobStoreBuilder;
import cc.ddrpa.dorian.polystash.provider.s3.S3BlobStoreBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

import java.util.Map;
import java.util.SortedMap;

/**
 * PolyStash 自动配置类，负责根据配置文件创建具名 BlobStore 实例，并由
 * {@link BlobStoreHolder} 统一管理。
 *
 * @see PolyStashProperties
 * @see BlobStoreHolder
 */
@Configuration
@EnableConfigurationProperties(PolyStashProperties.class)
public class PolyStashAutoConfiguration {

    private static final Logger logger = LoggerFactory.getLogger(PolyStashAutoConfiguration.class);

    /**
     * 创建并配置 BlobStoreHolder Bean，管理所有具名 BlobStore 实例。
     * <p>
     * 如果配置文件中没有指定任何 BlobStore 配置，将自动创建一个名为
     * {@code default} 的文件系统存储，路径为 '${WORK_DIR}/blobstore'。
     *
     * @param properties PolyStash 的配置属性
     * @return 配置完成的 BlobStoreHolder 实例
     */
    @Bean
    public BlobStoreHolder blobStoreHolder(PolyStashProperties properties) {
        logger.info("开始初始化 PolyStash BlobStore 配置");
        BlobStoreHolder holder = new BlobStoreHolder();
        holder.registerBlobStoreBuilder(S3BlobStoreBuilder.TYPE, S3BlobStoreBuilder.class);
        logger.info("已注册内置 BlobStoreBuilder: S3BlobStoreBuilder.class: s3");
        holder.registerBlobStoreBuilder(FileSystemBlobStoreBuilder.TYPE, FileSystemBlobStoreBuilder.class);
        logger.info("已注册内置 BlobStoreBuilder: FileSystemBlobStoreBuilder.class: fs");

        SortedMap<String, FullBlobStoreProperties> blobstoreConfigs =
                BlobStoreConfigurationSupport.resolveBlobstoreConfigs(properties);
        if (properties.getBlobstore().isEmpty()) {
            logger.warn("未配置任何 BlobStore，将使用默认配置 '{}', 文件将存储在本地磁盘的 '${WORK_DIR}/blobstore' 目录下",
                    BlobStoreConfigurationSupport.DEFAULT_BLOBSTORE_NAME);
        }

        for (Map.Entry<String, FullBlobStoreProperties> entry : blobstoreConfigs.entrySet()) {
            String blobStoreName = entry.getKey();
            FullBlobStoreProperties blobStoreProperties = entry.getValue();
            try {
                processBlobStoreConfiguration(holder, blobStoreName, blobStoreProperties);
            } catch (Exception e) {
                logger.error("处理 BlobStore 配置 '{}' 时发生错误: {}", blobStoreName, e.getMessage(), e);
                throw new RuntimeException(
                        String.format("Failed to process BlobStore configuration '%s'", blobStoreName), e);
            }
        }

        logger.info("PolyStash BlobStore 配置初始化完成，共配置 {} 个 BlobStore", blobstoreConfigs.size());
        return holder;
    }

    private void processBlobStoreConfiguration(BlobStoreHolder holder,
                                               String blobStoreName,
                                               FullBlobStoreProperties blobStoreProperties)
            throws GeneralPolyStashException {

        logger.debug("处理 BlobStore 配置: {}", blobStoreName);
        String builderType = blobStoreProperties.getBuilder();
        if (!StringUtils.hasText(builderType)) {
            throw new IllegalArgumentException(
                    String.format("BlobStore '%s' 缺少必需的 'builder' 配置", blobStoreName));
        }
        BlobStoreBuilder blobStoreBuilder = createBlobStoreBuilder(builderType, holder);
        blobStoreBuilder.validate(blobStoreProperties);

        BlobStore blobStore = blobStoreBuilder
                .name(blobStoreName)
                .properties(blobStoreProperties)
                .build();
        holder.registerBlobStore(blobStore);
    }

    private BlobStoreBuilder createBlobStoreBuilder(String builder, BlobStoreHolder holder) {
        BlobStoreBuilder blobStoreBuilder = holder.getBlobStoreBuilder(builder);
        if (blobStoreBuilder != null) {
            return blobStoreBuilder;
        }
        try {
            Class<?> builderClass = Class.forName(builder);
            if (BlobStoreBuilder.class.isAssignableFrom(builderClass)) {
                @SuppressWarnings("unchecked")
                Class<? extends BlobStoreBuilder> typedClass = (Class<? extends BlobStoreBuilder>) builderClass;
                holder.registerBlobStoreBuilder(typedClass);
                return typedClass.getDeclaredConstructor().newInstance();
            } else {
                throw new IllegalArgumentException(
                        String.format("类 '%s' 不是 BlobStoreBuilder 的实现", builder));
            }
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException(
                    String.format("未找到 BlobStoreBuilder 类: '%s'", builder), e);
        } catch (Exception e) {
            throw new RuntimeException(
                    String.format("创建 BlobStoreBuilder 实例失败: '%s'", builder), e);
        }
    }
}
