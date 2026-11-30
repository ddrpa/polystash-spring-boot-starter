package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStoreBuilder;
import jakarta.annotation.PreDestroy;

import java.lang.reflect.InvocationTargetException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * BlobStore 持有者容器，是获取存储实例的一等入口。
 * <p>
 * 该类注册为 Spring Bean。所有 BlobStore 均为具名实例，业务代码应注入
 * {@code BlobStoreHolder}，再通过配置中的名称获取具体的 {@link BlobStore}。
 * 不同环境可在配置中切换同一名称下的 {@code builder}（如 local 使用 {@code fs}、
 * prod 使用 {@code s3}），业务代码无需改动。
 *
 * @see BlobStore
 * @see BlobStoreBuilder
 */
public class BlobStoreHolder {

    /**
     * 按别名记录的 BlobStoreBuilder 映射表。
     * <p>
     * 键为别名（如 "s3"、"fs"），值为对应的 BlobStoreBuilder 类。
     */
    private final Map<String, Class<? extends BlobStoreBuilder>> aliasBuilderMap = new HashMap<>();

    /**
     * 按类名记录的 BlobStoreBuilder 映射表。
     */
    private final Map<String, Class<? extends BlobStoreBuilder>> classNameBuilderMap = new HashMap<>();

    /**
     * 按名称记录的 BlobStore 实例映射表。
     * <p>
     * 键为 BlobStore 的名称（配置 map key），值为对应实例。
     */
    private final Map<String, BlobStore> blobStoreMap = new HashMap<>();

    /**
     * 为指定的别名注册 BlobStoreBuilder。
     *
     * @param alias                 BlobStoreBuilder 的别名标识符
     * @param blobStoreBuilderClazz 要注册的 BlobStoreBuilder 类
     */
    public void registerBlobStoreBuilder(String alias,
                                         Class<? extends BlobStoreBuilder> blobStoreBuilderClazz) {
        aliasBuilderMap.put(alias, blobStoreBuilderClazz);
        classNameBuilderMap.put(blobStoreBuilderClazz.getName(), blobStoreBuilderClazz);
    }

    /**
     * 按类名注册 BlobStoreBuilder。
     *
     * @param blobStoreBuilderClazz 要注册的 BlobStoreBuilder 类
     */
    public void registerBlobStoreBuilder(Class<? extends BlobStoreBuilder> blobStoreBuilderClazz) {
        classNameBuilderMap.put(blobStoreBuilderClazz.getName(), blobStoreBuilderClazz);
    }

    /**
     * 根据别名获取 BlobStoreBuilder 实例。
     *
     * @param alias BlobStoreBuilder 的别名标识符
     * @return 对应的 BlobStoreBuilder 实例
     * @throws IllegalArgumentException 当别名不存在时抛出
     */
    public BlobStoreBuilder getBlobStoreBuilder(String alias) {
        Class<? extends BlobStoreBuilder> builderClazz = aliasBuilderMap.get(alias);
        if (builderClazz == null) {
            throw new IllegalArgumentException(
                    String.format("BlobStoreBuilder not found for alias '%s'. Available aliases: %s",
                            alias, String.join(", ", aliasBuilderMap.keySet())));
        }
        try {
            return builderClazz.getDeclaredConstructor().newInstance();
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException |
                 NoSuchMethodException e) {
            throw new RuntimeException(
                    String.format("Failed to create BlobStoreBuilder instance for alias '%s' with class '%s'",
                            alias, builderClazz.getName()), e);
        }
    }

    /**
     * 根据类获取 BlobStoreBuilder 实例。
     *
     * @param clazz 要查找的 BlobStoreBuilder 类
     * @return 对应的 BlobStoreBuilder 实例
     * @throws IllegalArgumentException 当类未注册时抛出
     */
    public BlobStoreBuilder getBlobStoreBuilder(Class<? extends BlobStoreBuilder> clazz) {
        Class<? extends BlobStoreBuilder> builderClazz = classNameBuilderMap.get(clazz.getName());
        if (builderClazz == null) {
            throw new IllegalArgumentException(
                    String.format("BlobStoreBuilder not registered for class '%s'. Available classes: %s",
                            clazz.getName(), String.join(", ", classNameBuilderMap.keySet())));
        }
        try {
            return builderClazz.getDeclaredConstructor().newInstance();
        } catch (InstantiationException | IllegalAccessException | NoSuchMethodException |
                 InvocationTargetException e) {
            throw new RuntimeException(
                    String.format("Failed to instantiate BlobStoreBuilder class '%s'", builderClazz.getName()), e);
        }
    }

    /**
     * 注册具名 BlobStore 实例。
     *
     * @param blobStore 要注册的 BlobStore 实例（名称取自 {@link BlobStore#getBlobStoreName()}）
     */
    public void registerBlobStore(BlobStore blobStore) {
        blobStoreMap.put(blobStore.getBlobStoreName(), blobStore);
    }

    /**
     * 根据名称获取 BlobStore 实例。
     * <p>
     * 名称对应配置中 {@code polystash.blobstore.<name>} 的 key。
     *
     * @param blobStoreName BlobStore 的名称标识符
     * @return 对应的 BlobStore 实例
     * @throws IllegalArgumentException 当名称不存在时抛出
     */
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
     * 获取所有已注册的具名 BlobStore 只读视图。
     *
     * @return 名称到 BlobStore 实例的不可变映射
     */
    public Map<String, BlobStore> getAllBlobStores() {
        return Collections.unmodifiableMap(blobStoreMap);
    }

    /**
     * 关闭所有实现了 {@link AutoCloseable} 的 BlobStore（例如 S3 客户端）。
     */
    @PreDestroy
    public void destroy() {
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
}
