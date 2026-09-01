package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import cc.ddrpa.dorian.polystash.provider.filesystem.FileSystemBlobStoreBuilder;

import java.util.SortedMap;
import java.util.TreeMap;

/**
 * 解析 PolyStash 配置中的具名 BlobStore 实例列表。
 */
final class BlobStoreConfigurationSupport {

    static final String DEFAULT_BLOBSTORE_NAME = "default";

    private BlobStoreConfigurationSupport() {
    }

    static SortedMap<String, FullBlobStoreProperties> resolveBlobstoreConfigs(PolyStashProperties properties) {
        SortedMap<String, FullBlobStoreProperties> blobstoreConfigs = new TreeMap<>(properties.getBlobstore());
        if (blobstoreConfigs.isEmpty()) {
            blobstoreConfigs.put(DEFAULT_BLOBSTORE_NAME,
                    new FullBlobStoreProperties()
                            .setBuilder(FileSystemBlobStoreBuilder.TYPE)
                            .setBaseDir("blobstore"));
        }
        return blobstoreConfigs;
    }
}
