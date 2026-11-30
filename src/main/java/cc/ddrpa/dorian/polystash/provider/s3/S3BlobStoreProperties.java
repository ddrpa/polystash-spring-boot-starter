package cc.ddrpa.dorian.polystash.provider.s3;

import cc.ddrpa.dorian.polystash.springboot.autoconfigure.FullBlobStoreProperties;
import org.apache.commons.lang3.StringUtils;

import java.util.Objects;

public class S3BlobStoreProperties {

    private static final String BUILDER = "s3";

    /**
     * Endpoint of bucket
     */
    private String endpoint;
    /**
     * Region of bucket
     */
    private String region;
    /**
     * Access key of bucket
     */
    private String accessKey;
    /**
     * Secret key of bucket
     */
    private String secretKey;
    /**
     * Bucket name of bucket
     */
    private String bucket;
    /**
     * Optional object key prefix for isolating objects in a shared bucket
     */
    private String prefix;
    /**
     * Whether to use path-style access for S3 requests.
     */
    private Boolean pathStyleAccess;

    /**
     * 校验并转换为 S3 专用配置。
     *
     * @param fullProperties 完整配置
     * @return S3 配置
     */
    public static S3BlobStoreProperties validate(FullBlobStoreProperties fullProperties) {
        if (!fullProperties.getBuilder().equalsIgnoreCase(BUILDER)) {
            throw new RuntimeException(
                    String.format("Configuration type mismatch: expected S3BlobStoreProperties (builder='%s') but got builder='%s'",
                            BUILDER, fullProperties.getBuilder()));
        }
        S3BlobStoreProperties properties = new S3BlobStoreProperties();
        properties.setAccessKey(fullProperties.getAccessKey());
        properties.setSecretKey(fullProperties.getSecretKey());
        properties.setEndpoint(fullProperties.getEndpoint());
        if (StringUtils.isBlank(fullProperties.getRegion())) {
            properties.setRegion("us-east-1");
        } else {
            properties.setRegion(fullProperties.getRegion());
        }
        properties.setBucket(fullProperties.getBucket());
        properties.setPrefix(fullProperties.getPrefix());
        properties.setPathStyleAccess(fullProperties.getPathStyleAccess());
        return properties;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public String getAccessKey() {
        return accessKey;
    }

    public void setAccessKey(String accessKey) {
        this.accessKey = accessKey;
    }

    public String getSecretKey() {
        return secretKey;
    }

    public void setSecretKey(String secretKey) {
        this.secretKey = secretKey;
    }

    public String getBucket() {
        return bucket;
    }

    public void setBucket(String bucket) {
        this.bucket = bucket;
    }

    public String getPrefix() {
        return prefix;
    }

    public void setPrefix(String prefix) {
        this.prefix = prefix;
    }

    public Boolean getPathStyleAccess() {
        return pathStyleAccess;
    }

    public void setPathStyleAccess(Boolean pathStyleAccess) {
        this.pathStyleAccess = pathStyleAccess;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        S3BlobStoreProperties that = (S3BlobStoreProperties) o;
        return Objects.equals(endpoint, that.endpoint)
                && Objects.equals(region, that.region)
                && Objects.equals(accessKey, that.accessKey)
                && Objects.equals(secretKey, that.secretKey)
                && Objects.equals(bucket, that.bucket)
                && Objects.equals(prefix, that.prefix)
                && Objects.equals(pathStyleAccess, that.pathStyleAccess);
    }

    @Override
    public int hashCode() {
        return Objects.hash(endpoint, region, accessKey, secretKey, bucket, prefix, pathStyleAccess);
    }

    @Override
    public String toString() {
        return "S3BlobStoreProperties{" +
                "endpoint='" + endpoint + '\'' +
                ", region='" + region + '\'' +
                ", accessKey='" + accessKey + '\'' +
                ", secretKey='" + secretKey + '\'' +
                ", bucket='" + bucket + '\'' +
                ", prefix='" + prefix + '\'' +
                ", pathStyleAccess=" + pathStyleAccess +
                '}';
    }
}
