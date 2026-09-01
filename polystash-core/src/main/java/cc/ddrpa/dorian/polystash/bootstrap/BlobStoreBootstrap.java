package cc.ddrpa.dorian.polystash.bootstrap;

import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStoreBuilder;
import cc.ddrpa.dorian.polystash.core.config.FullBlobStoreProperties;
import cc.ddrpa.dorian.polystash.core.exception.GeneralPolyStashException;
import cc.ddrpa.dorian.polystash.provider.filesystem.FileSystemBlobStoreBuilder;
import cc.ddrpa.dorian.polystash.provider.s3.S3BlobStoreBuilder;
import org.apache.commons.lang3.StringUtils;

import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * 无 Spring 依赖的 BlobStore 引导逻辑，供各版本 Starter 复用。
 */
public final class BlobStoreBootstrap {

    public static final String DEFAULT_BLOBSTORE_NAME = "default";

    private BlobStoreBootstrap() {
    }

    public static SortedMap<String, FullBlobStoreProperties> resolveConfigs(
            Map<String, FullBlobStoreProperties> blobstores) {
        SortedMap<String, FullBlobStoreProperties> configs = new TreeMap<>(blobstores);
        if (configs.isEmpty()) {
            configs.put(DEFAULT_BLOBSTORE_NAME,
                    new FullBlobStoreProperties()
                            .setBuilder(FileSystemBlobStoreBuilder.TYPE)
                            .setBaseDir("blobstore"));
        }
        return configs;
    }

    public static BlobStoreHolder createHolder() {
        BlobStoreHolder holder = new BlobStoreHolder();
        holder.registerBlobStoreBuilder(S3BlobStoreBuilder.TYPE, S3BlobStoreBuilder.class);
        holder.registerBlobStoreBuilder(FileSystemBlobStoreBuilder.TYPE, FileSystemBlobStoreBuilder.class);
        return holder;
    }

    public static BlobStoreHolder createAndPopulate(Map<String, FullBlobStoreProperties> blobstores)
            throws GeneralPolyStashException {
        BlobStoreHolder holder = createHolder();
        populateHolder(holder, resolveConfigs(blobstores));
        return holder;
    }

    public static void populateHolder(BlobStoreHolder holder,
                                      SortedMap<String, FullBlobStoreProperties> configs)
            throws GeneralPolyStashException {
        for (Map.Entry<String, FullBlobStoreProperties> entry : configs.entrySet()) {
            String blobStoreName = entry.getKey();
            FullBlobStoreProperties properties = entry.getValue();
            String builderType = properties.getBuilder();
            if (!StringUtils.isNotBlank(builderType)) {
                throw new IllegalArgumentException(
                        String.format("BlobStore '%s' 缺少必需的 'builder' 配置", blobStoreName));
            }
            BlobStoreBuilder blobStoreBuilder = resolveBuilder(builderType, holder);
            blobStoreBuilder.validate(properties);
            BlobStore blobStore = blobStoreBuilder
                    .name(blobStoreName)
                    .properties(properties)
                    .build();
            holder.registerBlobStore(blobStore);
        }
    }

    public static String resolvePrimary(String configuredPrimary,
                                        SortedMap<String, FullBlobStoreProperties> configs) {
        if (StringUtils.isNotBlank(configuredPrimary)) {
            if (!configs.containsKey(configuredPrimary)) {
                throw new IllegalArgumentException(
                        String.format("配置的 primary BlobStore '%s' 不存在，可用名称: %s",
                                configuredPrimary, String.join(", ", configs.keySet())));
            }
            return configuredPrimary;
        }
        if (configs.isEmpty()) {
            return DEFAULT_BLOBSTORE_NAME;
        }
        return configs.firstKey();
    }

    private static BlobStoreBuilder resolveBuilder(String builder, BlobStoreHolder holder) {
        if (holder.hasBuilderAlias(builder)) {
            return holder.getBlobStoreBuilder(builder);
        }
        try {
            Class<?> builderClass = Class.forName(builder);
            if (BlobStoreBuilder.class.isAssignableFrom(builderClass)) {
                @SuppressWarnings("unchecked")
                Class<? extends BlobStoreBuilder> typedClass = (Class<? extends BlobStoreBuilder>) builderClass;
                holder.registerBlobStoreBuilder(typedClass);
                return typedClass.getDeclaredConstructor().newInstance();
            }
            throw new IllegalArgumentException(
                    String.format("类 '%s' 不是 BlobStoreBuilder 的实现", builder));
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException(
                    String.format("未找到 BlobStoreBuilder 类: '%s'", builder), e);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(
                    String.format("创建 BlobStoreBuilder 实例失败: '%s'", builder), e);
        }
    }
}
