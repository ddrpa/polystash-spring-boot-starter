package cc.ddrpa.dorian.polystash.bootstrap;

import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStoreBuilder;

import java.lang.reflect.InvocationTargetException;
import java.util.HashMap;
import java.util.Map;

/**
 * BlobStore 持有者容器，是获取存储实例的一等入口。
 * <p>
 * 所有 BlobStore 均为具名实例，业务代码可通过本类按配置名称获取具体的 {@link BlobStore}。
 *
 * @see BlobStore
 * @see BlobStoreBuilder
 */
public class BlobStoreHolder {

    private final Map<String, Class<? extends BlobStoreBuilder>> aliasBuilderMap = new HashMap<>();
    private final Map<String, Class<? extends BlobStoreBuilder>> classNameBuilderMap = new HashMap<>();
    private final Map<String, BlobStore> blobStoreMap = new HashMap<>();

    public void registerBlobStoreBuilder(String alias,
                                         Class<? extends BlobStoreBuilder> blobStoreBuilderClazz) {
        aliasBuilderMap.put(alias, blobStoreBuilderClazz);
        classNameBuilderMap.put(blobStoreBuilderClazz.getName(), blobStoreBuilderClazz);
    }

    public void registerBlobStoreBuilder(Class<? extends BlobStoreBuilder> blobStoreBuilderClazz) {
        classNameBuilderMap.put(blobStoreBuilderClazz.getName(), blobStoreBuilderClazz);
    }

    public boolean hasBuilderAlias(String alias) {
        return aliasBuilderMap.containsKey(alias);
    }

    public BlobStoreBuilder getBlobStoreBuilder(String alias) {
        Class<? extends BlobStoreBuilder> builderClazz = aliasBuilderMap.get(alias);
        if (builderClazz == null) {
            throw new IllegalArgumentException(
                    String.format("BlobStoreBuilder not found for alias '%s'. Available aliases: %s",
                            alias, String.join(", ", aliasBuilderMap.keySet())));
        }
        return instantiateBuilder(builderClazz, alias);
    }

    public BlobStoreBuilder getBlobStoreBuilder(Class<? extends BlobStoreBuilder> clazz) {
        Class<? extends BlobStoreBuilder> builderClazz = classNameBuilderMap.get(clazz.getName());
        if (builderClazz == null) {
            throw new IllegalArgumentException(
                    String.format("BlobStoreBuilder not registered for class '%s'. Available classes: %s",
                            clazz.getName(), String.join(", ", classNameBuilderMap.keySet())));
        }
        return instantiateBuilder(builderClazz, clazz.getName());
    }

    public void registerBlobStore(BlobStore blobStore) {
        blobStoreMap.put(blobStore.getBlobStoreName(), blobStore);
    }

    public BlobStore getBlobStore(String blobStoreName) {
        BlobStore blobStore = blobStoreMap.get(blobStoreName);
        if (blobStore == null) {
            throw new IllegalArgumentException(
                    String.format("BlobStore '%s' not found. Available names: %s",
                            blobStoreName, String.join(", ", blobStoreMap.keySet())));
        }
        return blobStore;
    }

    /**
     * 按名称获取 BlobStore，供 Spring 工厂方法注册具名 Bean 时使用。
     */
    public BlobStore getRequiredBlobStore(String blobStoreName) {
        return getBlobStore(blobStoreName);
    }

    public void close() {
        for (BlobStore blobStore : blobStoreMap.values()) {
            if (blobStore instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Exception ignored) {
                }
            }
        }
        blobStoreMap.clear();
    }

    private BlobStoreBuilder instantiateBuilder(Class<? extends BlobStoreBuilder> builderClazz, String identifier) {
        try {
            return builderClazz.getDeclaredConstructor().newInstance();
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException |
                 NoSuchMethodException e) {
            throw new RuntimeException(
                    String.format("Failed to create BlobStoreBuilder instance for '%s' with class '%s'",
                            identifier, builderClazz.getName()), e);
        }
    }
}
