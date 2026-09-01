package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import cc.ddrpa.dorian.polystash.bootstrap.BlobStoreBootstrap;
import cc.ddrpa.dorian.polystash.bootstrap.BlobStoreHolder;
import cc.ddrpa.dorian.polystash.core.exception.GeneralPolyStashException;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * PolyStash Spring Boot 4 自动配置：{@link BlobStoreHolder} 由 {@link Bean} 注册，
 * 各具名 {@link cc.ddrpa.dorian.polystash.core.blobstore.BlobStore} 由 {@link PolyStashBeanRegistrar} 注册。
 */
@AutoConfiguration
@EnableConfigurationProperties(PolyStashProperties.class)
@Import(PolyStashBeanRegistrar.class)
public class PolyStashAutoConfiguration {

    @Bean(destroyMethod = "close")
    public BlobStoreHolder blobStoreHolder(PolyStashProperties properties) throws GeneralPolyStashException {
        return BlobStoreBootstrap.createAndPopulate(properties.getBlobstore());
    }
}
