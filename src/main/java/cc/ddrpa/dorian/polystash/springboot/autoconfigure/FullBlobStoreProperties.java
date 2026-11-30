package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * BlobStore 完整配置属性类。
 * <p>
 * 支持文件系统、S3 兼容存储等多种存储类型的配置。
 * 实例名称由 {@code polystash.blobstore} 的 map key 决定，不在此类中配置。
 */
public class FullBlobStoreProperties {

    /**
     * BlobStore 构建器类型
     * 支持的值：
     * - "fs": 文件系统存储
     * - "s3": S3 兼容存储
     * - 自定义实现类的全限定名
     */
    private String builder;

    /**
     * OSS
     * <p>
     * 服务端点 URL，例如 {@code https://oss-cn-hangzhou.aliyuncs.com/}
     * 或带 context-path 的 {@code https://example.net/context-path}。
     * 不要把 bucket 写进 endpoint。
     */
    private String endpoint;

    /**
     * OSS
     * <p>
     * 存储服务区域，默认值：us-east-1
     */
    private String region = "us-east-1";

    /**
     * OSS
     * <p>
     * 访问密钥 ID
     */
    private String accessKey;

    /**
     * OSS
     * <p>
     * 访问密钥
     */
    private String secretKey;

    /**
     * OSS
     * <p>
     * 存储桶名称
     */
    private String bucket;

    /**
     * OSS
     * <p>
     * 可选的对象键前缀（如 {@code temp/}）。未设置时作用于整个 Bucket；
     * 设置后 S3 读写、列举、删除、移动、预签名及 Bucket Lifecycle Rule 均限定在该前缀下。
     */
    private String prefix;

    /**
     * OSS
     * <p>
     * 是否使用 path-style 访问（{@code https://host/bucket/key}）。
     * 未配置时默认开启；endpoint 含 context-path 时也会强制 path-style。
     * 访问真正的 AWS S3 且需要 virtual-hosted 风格时可设为 {@code false}。
     */
    private Boolean pathStyleAccess;

    /**
     * FileSystem
     * <p>
     * 基础目录路径，指定文件存储的根目录
     */
    private String baseDir;

    /**
     * 允许添加额外的配置供自定义实现访问
     * 用于扩展配置，支持特定存储类型的额外参数
     */
    private Map<String, String> extra = new LinkedHashMap<>();

    /**
     * 生命周期管理配置（TTL、过期清理）
     */
    private LifecycleProperties lifecycle;

    public FullBlobStoreProperties() {
    }

    public FullBlobStoreProperties(String builder) {
        this.builder = builder;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public FullBlobStoreProperties setEndpoint(String endpoint) {
        this.endpoint = endpoint;
        return this;
    }

    public String getRegion() {
        return region;
    }

    public FullBlobStoreProperties setRegion(String region) {
        this.region = region;
        return this;
    }

    public String getAccessKey() {
        return accessKey;
    }

    public FullBlobStoreProperties setAccessKey(String accessKey) {
        this.accessKey = accessKey;
        return this;
    }

    public String getSecretKey() {
        return secretKey;
    }

    public FullBlobStoreProperties setSecretKey(String secretKey) {
        this.secretKey = secretKey;
        return this;
    }

    public String getBucket() {
        return bucket;
    }

    public FullBlobStoreProperties setBucket(String bucket) {
        this.bucket = bucket;
        return this;
    }

    public String getPrefix() {
        return prefix;
    }

    public FullBlobStoreProperties setPrefix(String prefix) {
        this.prefix = prefix;
        return this;
    }

    public Boolean getPathStyleAccess() {
        return pathStyleAccess;
    }

    public FullBlobStoreProperties setPathStyleAccess(Boolean pathStyleAccess) {
        this.pathStyleAccess = pathStyleAccess;
        return this;
    }

    public String getBaseDir() {
        return baseDir;
    }

    public FullBlobStoreProperties setBaseDir(String baseDir) {
        this.baseDir = baseDir;
        return this;
    }

    public String getBuilder() {
        return builder;
    }

    public FullBlobStoreProperties setBuilder(String builder) {
        this.builder = builder;
        return this;
    }

    public Map<String, String> getExtra() {
        return extra;
    }

    public FullBlobStoreProperties setExtra(Map<String, String> extra) {
        this.extra = extra;
        return this;
    }

    public LifecycleProperties getLifecycle() {
        return lifecycle;
    }

    public FullBlobStoreProperties setLifecycle(LifecycleProperties lifecycle) {
        this.lifecycle = lifecycle;
        return this;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        FullBlobStoreProperties that = (FullBlobStoreProperties) o;
        return Objects.equals(endpoint, that.endpoint)
                && Objects.equals(region, that.region)
                && Objects.equals(accessKey, that.accessKey)
                && Objects.equals(secretKey, that.secretKey)
                && Objects.equals(bucket, that.bucket)
                && Objects.equals(prefix, that.prefix)
                && Objects.equals(pathStyleAccess, that.pathStyleAccess)
                && Objects.equals(baseDir, that.baseDir)
                && Objects.equals(builder, that.builder)
                && Objects.equals(extra, that.extra)
                && Objects.equals(lifecycle, that.lifecycle);
    }

    @Override
    public int hashCode() {
        return Objects.hash(endpoint, region, accessKey, secretKey, bucket, prefix, pathStyleAccess, baseDir, builder, extra, lifecycle);
    }

    @Override
    public String toString() {
        return "FullBlobStoreProperties{" +
                "endpoint='" + endpoint + '\'' +
                ", region='" + region + '\'' +
                ", accessKey='" + accessKey + '\'' +
                ", secretKey='" + secretKey + '\'' +
                ", bucket='" + bucket + '\'' +
                ", prefix='" + prefix + '\'' +
                ", pathStyleAccess=" + pathStyleAccess +
                ", baseDir='" + baseDir + '\'' +
                ", builder='" + builder + '\'' +
                ", extra=" + extra +
                ", lifecycle=" + lifecycle +
                '}';
    }
}
