package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * PolyStash 配置属性类。
 * <p>
 * 支持配置多个具名 BlobStore 实例；实例名称即 {@code blobstore} map 的 key。
 */
@ConfigurationProperties(prefix = PolyStashProperties.PREFIX)
public class PolyStashProperties {

    public static final String PREFIX = "polystash";

    /**
     * BlobStore 配置映射
     * key: BlobStore 名称
     * value: BlobStore 配置属性
     */
    private SortedMap<String, FullBlobStoreProperties> blobstore = new TreeMap<>();

    public SortedMap<String, FullBlobStoreProperties> getBlobstore() {
        return blobstore;
    }

    public void setBlobstore(SortedMap<String, FullBlobStoreProperties> blobstore) {
        this.blobstore = blobstore;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        PolyStashProperties that = (PolyStashProperties) o;
        return Objects.equals(blobstore, that.blobstore);
    }

    @Override
    public int hashCode() {
        return Objects.hash(blobstore);
    }

    @Override
    public String toString() {
        return "PolyStashProperties{" +
                "blobstore=" + blobstore +
                '}';
    }
}
