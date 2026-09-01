package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import cc.ddrpa.dorian.polystash.bootstrap.BlobStoreBootstrap;
import cc.ddrpa.dorian.polystash.bootstrap.BlobStoreHolder;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.config.FullBlobStoreProperties;
import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.beans.factory.BeanRegistry;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

import java.util.SortedMap;

/**
 * Spring Framework 7 程序化 Bean 注册，将各具名 BlobStore 注册为 Spring Bean。
 */
public class PolyStashBeanRegistrar implements BeanRegistrar {

    @Override
    public void register(BeanRegistry registry, Environment environment) {
        PolyStashProperties properties = Binder.get(environment)
                .bind(PolyStashProperties.PREFIX, PolyStashProperties.class)
                .orElseGet(PolyStashProperties::new);

        SortedMap<String, FullBlobStoreProperties> configs =
                BlobStoreBootstrap.resolveConfigs(properties.getBlobstore());
        String primary = BlobStoreBootstrap.resolvePrimary(properties.getPrimary(), configs);

        for (String name : configs.keySet()) {
            String qualifier = name;
            if (qualifier.equals(primary)) {
                registry.registerBean(qualifier, BlobStore.class, spec -> spec
                        .supplier(ctx -> ctx.bean(BlobStoreHolder.class).getRequiredBlobStore(qualifier))
                        .primary());
            } else {
                registry.registerBean(qualifier, BlobStore.class, spec -> spec
                        .supplier(ctx -> ctx.bean(BlobStoreHolder.class).getRequiredBlobStore(qualifier)));
            }
        }
    }
}
