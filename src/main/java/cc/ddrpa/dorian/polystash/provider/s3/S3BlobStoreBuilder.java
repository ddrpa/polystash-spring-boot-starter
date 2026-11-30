package cc.ddrpa.dorian.polystash.provider.s3;

import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStoreBuilder;
import cc.ddrpa.dorian.polystash.core.lifecycle.LifecyclePolicy;
import cc.ddrpa.dorian.polystash.springboot.autoconfigure.FullBlobStoreProperties;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;

public class S3BlobStoreBuilder implements BlobStoreBuilder {

    public static final String TYPE = "s3";

    private String blobStoreName;
    private String endpoint;
    private String bucket;
    private String prefix;
    private String accessKey;
    private String secretKey;
    private String region = "us-east-1";
    private Boolean pathStyleAccess;
    private LifecyclePolicy lifecyclePolicy;

    @Override
    public S3BlobStoreBuilder name(String blobStoreName) {
        this.blobStoreName = blobStoreName;
        return this;
    }

    @Override
    public S3BlobStoreBuilder properties(FullBlobStoreProperties fullBlobStoreProperties) {
        S3BlobStoreProperties properties = S3BlobStoreProperties.validate(fullBlobStoreProperties);
        this.endpoint = properties.getEndpoint();
        this.bucket = properties.getBucket();
        this.prefix = properties.getPrefix();
        this.accessKey = properties.getAccessKey();
        this.secretKey = properties.getSecretKey();
        this.region = properties.getRegion();
        this.pathStyleAccess = properties.getPathStyleAccess();
        if (fullBlobStoreProperties.getLifecycle() != null) {
            this.lifecyclePolicy = fullBlobStoreProperties.getLifecycle().toLifecyclePolicy(false);
        }
        return this;
    }

    public S3BlobStoreBuilder lifecycle(LifecyclePolicy lifecyclePolicy) {
        this.lifecyclePolicy = lifecyclePolicy;
        return this;
    }

    public S3BlobStoreBuilder endpoint(String endpoint) {
        this.endpoint = endpoint;
        return this;
    }

    public S3BlobStoreBuilder bucket(String bucket) {
        this.bucket = bucket;
        return this;
    }

    public S3BlobStoreBuilder prefix(String prefix) {
        this.prefix = prefix;
        return this;
    }

    public S3BlobStoreBuilder credentials(String accessKey, String secretKey) {
        this.accessKey = accessKey;
        this.secretKey = secretKey;
        return this;
    }

    public S3BlobStoreBuilder accessKey(String accessKey) {
        this.accessKey = accessKey;
        return this;
    }

    public S3BlobStoreBuilder secretKey(String secretKey) {
        this.secretKey = secretKey;
        return this;
    }

    public S3BlobStoreBuilder region(String region) {
        this.region = region;
        return this;
    }

    public S3BlobStoreBuilder pathStyleAccess(Boolean pathStyleAccess) {
        this.pathStyleAccess = pathStyleAccess;
        return this;
    }

    @Override
    public BlobStore build() {
        URI endpointUri = URI.create(endpoint);
        boolean pathStyle = resolvePathStyleAccess(endpointUri);
        Region awsRegion = Region.of(StringUtils.hasText(region) ? region : "us-east-1");
        StaticCredentialsProvider credentialsProvider = StaticCredentialsProvider.create(
                AwsBasicCredentials.create(accessKey, secretKey));

        S3Configuration s3Configuration = S3Configuration.builder()
                .pathStyleAccessEnabled(pathStyle)
                .chunkedEncodingEnabled(false)
                .build();

        S3ClientBuilder clientBuilder = S3Client.builder()
                .region(awsRegion)
                .credentialsProvider(credentialsProvider)
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .serviceConfiguration(s3Configuration)
                .forcePathStyle(pathStyle)
                .endpointOverride(endpointUri);

        if (S3EndpointProviders.hasContextPath(endpointUri)) {
            clientBuilder.endpointProvider(
                    S3EndpointProviders.contextPathProvider(endpointUri, pathStyle));
        }

        S3Client s3Client = clientBuilder.build();

        S3Presigner s3Presigner = S3Presigner.builder()
                .region(awsRegion)
                .credentialsProvider(credentialsProvider)
                .serviceConfiguration(s3Configuration)
                .endpointOverride(endpointUri)
                .build();
        S3BlobStore blobStore = new S3BlobStore(blobStoreName, endpoint, bucket, prefix, s3Client, s3Presigner,
                accessKey, secretKey, awsRegion.id());
        if (lifecyclePolicy != null) {
            blobStore.configureLifecycle(lifecyclePolicy);
        }
        return blobStore;
    }

    boolean resolvePathStyleAccess(URI endpointUri) {
        if (pathStyleAccess != null) {
            return pathStyleAccess;
        }
        if (S3EndpointProviders.hasContextPath(endpointUri)) {
            return true;
        }
        return true;
    }

    /**
     * Package-visible for tests: resolve path-style for a given endpoint string.
     */
    boolean resolvePathStyleAccessForTest(String endpoint) {
        return resolvePathStyleAccess(URI.create(endpoint));
    }

    @Override
    public void validate(FullBlobStoreProperties properties) {
        if (!StringUtils.hasText(properties.getEndpoint())) {
            throw new IllegalArgumentException(
                    String.format("S3 BlobStore '%s' 缺少必需的 'endpoint' 配置", blobStoreName));
        }
        if (!StringUtils.hasText(properties.getBucket())) {
            throw new IllegalArgumentException(
                    String.format("S3 BlobStore '%s' 缺少必需的 'bucket' 配置", blobStoreName));
        }
        if (!StringUtils.hasText(properties.getAccessKey())
                || !StringUtils.hasText(properties.getSecretKey())) {
            throw new IllegalArgumentException(
                    String.format("S3 BlobStore '%s' 缺少认证信息，需要提供 accessKey + secretKey", blobStoreName));
        }
        S3BlobStore.normalizeBasePrefix(properties.getPrefix());
    }
}
