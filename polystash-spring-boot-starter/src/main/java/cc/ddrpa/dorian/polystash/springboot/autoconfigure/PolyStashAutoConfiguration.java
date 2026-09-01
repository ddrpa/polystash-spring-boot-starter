package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import cc.ddrpa.dorian.polystash.bootstrap.BlobStoreBootstrap;
import cc.ddrpa.dorian.polystash.bootstrap.BlobStoreHolder;
import cc.ddrpa.dorian.polystash.core.exception.GeneralPolyStashException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * PolyStash 自动配置类，负责根据配置文件创建具名 BlobStore 实例，并由
 * {@link BlobStoreHolder} 统一管理。
 * <p>
 * Boot 3 线仅注册 {@link BlobStoreHolder}，不将各个 BlobStore 注册为独立 Spring Bean。
 */
@Configuration
@EnableConfigurationProperties(PolyStashProperties.class)
public class PolyStashAutoConfiguration {

    private static final Logger logger = LoggerFactory.getLogger(PolyStashAutoConfiguration.class);

    @Bean(destroyMethod = "close")
    public BlobStoreHolder blobStoreHolder(PolyStashProperties properties) throws GeneralPolyStashException {
        logger.info("开始初始化 PolyStash BlobStore 配置");
        if (properties.getBlobstore().isEmpty()) {
            logger.warn("未配置任何 BlobStore，将使用默认配置 '{}'，文件将存储在本地磁盘的 '${WORK_DIR}/blobstore' 目录下",
                    BlobStoreBootstrap.DEFAULT_BLOBSTORE_NAME);
        }
        BlobStoreHolder holder = BlobStoreBootstrap.createAndPopulate(properties.getBlobstore());
        logger.info("PolyStash BlobStore 配置初始化完成，共配置 {} 个 BlobStore",
                BlobStoreBootstrap.resolveConfigs(properties.getBlobstore()).size());
        return holder;
    }
}
