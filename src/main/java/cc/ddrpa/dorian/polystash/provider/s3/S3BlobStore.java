package cc.ddrpa.dorian.polystash.provider.s3;

import cc.ddrpa.dorian.polystash.core.blob.Blob;
import cc.ddrpa.dorian.polystash.core.blob.BlobResult;
import cc.ddrpa.dorian.polystash.core.blob.payload.InputStreamPayload;
import cc.ddrpa.dorian.polystash.core.blob.payload.Payload;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.blobstore.ListOptions;
import cc.ddrpa.dorian.polystash.core.exception.AccessDeniedException;
import cc.ddrpa.dorian.polystash.core.exception.BlobNotFoundException;
import cc.ddrpa.dorian.polystash.core.exception.GeneralPolyStashException;
import cc.ddrpa.dorian.polystash.core.exception.IOErrorOccursException;
import cc.ddrpa.dorian.polystash.core.lifecycle.CleanupReport;
import cc.ddrpa.dorian.polystash.core.lifecycle.LifecyclePolicy;
import cc.ddrpa.dorian.polystash.utils.StringPool;
import cc.ddrpa.dorian.polystash.utils.http.ContentDisposition;
import cc.ddrpa.dorian.polystash.utils.http.URIManipulation;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketLifecycleConfiguration;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.ExpirationStatus;
import software.amazon.awssdk.services.s3.model.GetBucketLifecycleConfigurationRequest;
import software.amazon.awssdk.services.s3.model.GetBucketLifecycleConfigurationResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.LifecycleExpiration;
import software.amazon.awssdk.services.s3.model.LifecycleRule;
import software.amazon.awssdk.services.s3.model.LifecycleRuleFilter;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.MetadataDirective;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutBucketLifecycleConfigurationRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public class S3BlobStore extends BlobStore implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(S3BlobStore.class);

    // 预签名 URL 的过期时间默认为 7 天
    private static final Duration DEFAULT_PRESIGNED_URL_EXPIRATION = Duration.ofDays(7);
    private static final int MULTIPART_PART_SIZE = 5 * 1024 * 1024;
    private static final int MAX_LIFECYCLE_RULE_ID_LENGTH = 255;
    public static final String META_EXPIRES_AT = "polystash-expires-at";
    public static final String BUCKET_LIFECYCLE_RULE_ID_PREFIX = "polystash-lifecycle-";

    private final String bucket;
    private final String basePrefix;
    private final S3Client s3Client;
    private final S3Presigner s3Presigner;
    private final String accessKey;
    private final String secretKey;
    private final String region;
    private final URI endpointUri;
    private final String delimiter;

    public S3BlobStore(String blobStoreName, String endpoint, String bucket,
                       S3Client s3Client, S3Presigner s3Presigner,
                       String accessKey, String secretKey, String region) {
        this(blobStoreName, endpoint, bucket, null, s3Client, s3Presigner, accessKey, secretKey, region);
    }

    public S3BlobStore(String blobStoreName, String endpoint, String bucket,
                       @Nullable String prefix,
                       S3Client s3Client, S3Presigner s3Presigner,
                       String accessKey, String secretKey, String region) {
        super(new S3BlobStoreContext(blobStoreName, endpoint, bucket, normalizeBasePrefix(prefix)));
        this.bucket = bucket;
        this.basePrefix = normalizeBasePrefix(prefix);
        this.delimiter = "/";
        this.s3Client = s3Client;
        this.s3Presigner = s3Presigner;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
        this.region = region;
        this.endpointUri = URI.create(endpoint);
        replacePublicAccessIdentifierHandler((context, objectName) -> {
            S3BlobStoreContext blobStoreContext = (S3BlobStoreContext) context;
            return URIManipulation.uri(blobStoreContext.getEndpoint(), blobStoreContext.getBucket(),
                    toS3Key(objectName)).toString();
        });
    }

    public String getPrefix() {
        return basePrefix;
    }

    @Override
    public Iterable<BlobResult> list(String prefix, ListOptions listOptions) {
        ListObjectsV2Request.Builder requestBuilder = ListObjectsV2Request.builder()
                .bucket(bucket)
                .prefix(toS3Prefix(prefix));
        if (!listOptions.recursive()) {
            requestBuilder.delimiter(listOptions.delimiter() != null
                    ? listOptions.delimiter()
                    : delimiter);
        }

        List<S3Object> objects = new ArrayList<>();
        try {
            s3Client.listObjectsV2Paginator(requestBuilder.build())
                    .stream()
                    .flatMap(page -> page.contents().stream())
                    .filter(obj -> basePrefix.isEmpty() || !basePrefix.equals(obj.key()))
                    .forEach(objects::add);
        } catch (S3Exception e) {
            return List.of(new BlobResult(e));
        }

        return () -> new Iterator<>() {
            private final Iterator<S3Object> objectIterator = objects.iterator();

            @Override
            public boolean hasNext() {
                return objectIterator.hasNext();
            }

            @Override
            public BlobResult next() {
                try {
                    return new BlobResult(fromS3Object(objectIterator.next()));
                } catch (Exception e) {
                    return new BlobResult(e);
                }
            }
        };
    }

    @Override
    public Blob get(String objectName) throws GeneralPolyStashException {
        ResponseInputStream<GetObjectResponse> response;
        try {
            response = s3Client.getObject(GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(toS3Key(objectName))
                    .build());
        } catch (NoSuchKeyException e) {
            throw new BlobNotFoundException(e.getMessage(), e);
        } catch (S3Exception e) {
            if (isNoSuchKey(e)) {
                throw new BlobNotFoundException(e.awsErrorDetails().errorMessage(), e);
            }
            throw new IOErrorOccursException(e.awsErrorDetails().errorMessage(), e);
        } catch (Exception e) {
            throw new IOErrorOccursException(
                    String.format("Unexpected error occurred while getting object '%s' from bucket '%s'",
                            objectName, bucket), e);
        }

        Blob blob = fromGetObjectResponse(objectName, response);
        if (lifecyclePolicy.isExpired(blob.getExpiresAt())) {
            closeQuietly(response);
            throw new BlobNotFoundException(
                    String.format("Blob '%s' has expired at '%s'", objectName, blob.getExpiresAt()));
        }
        return blob;
    }

    @Override
    public Blob put(String prefix, String readableName, Payload<?> payload,
                    Map<String, String> userDefinedAttributes, String contentType)
            throws GeneralPolyStashException {
        String objectName = generateObjectName(prefix);
        return putOrReplace(objectName, readableName, payload, userDefinedAttributes, contentType);
    }

    @Override
    public Blob putOrReplace(String objectName, String readableName, Payload<?> payload,
                             Map<String, String> userDefinedAttributes, String contentType)
            throws GeneralPolyStashException {
        Map<String, String> metadata = new HashMap<>();
        if (userDefinedAttributes != null && !userDefinedAttributes.isEmpty()) {
            metadata.putAll(userDefinedAttributes);
            metadata.remove(META_EXPIRES_AT);
        }

        Instant expiresAt = lifecyclePolicy.calculateExpiresAt();
        if (expiresAt != null) {
            metadata.put(META_EXPIRES_AT, String.valueOf(expiresAt.toEpochMilli()));
        }

        PutObjectRequest.Builder putBuilder = PutObjectRequest.builder()
                .bucket(bucket)
                .key(toS3Key(objectName))
                .contentType(contentType)
                .contentDisposition(ContentDisposition.attachment(readableName));
        if (!metadata.isEmpty()) {
            putBuilder.metadata(metadata);
        }

        try (InputStream inputStream = payload.stream()) {
            long length = payload.length();
            if (length >= 0) {
                s3Client.putObject(putBuilder.build(), RequestBody.fromInputStream(inputStream, length));
            } else {
                multipartUpload(putBuilder.build(), inputStream, contentType, readableName, metadata);
            }
        } catch (Exception e) {
            throw new IOErrorOccursException(
                    String.format("Failed to put object '%s' to bucket '%s'", objectName, bucket), e);
        }
        return statRaw(objectName);
    }

    private void multipartUpload(PutObjectRequest putRequest, InputStream inputStream,
                                 String contentType, String readableName,
                                 Map<String, String> metadata) throws IOException {
        CreateMultipartUploadRequest.Builder createBuilder = CreateMultipartUploadRequest.builder()
                .bucket(bucket)
                .key(putRequest.key())
                .contentType(contentType)
                .contentDisposition(ContentDisposition.attachment(readableName));
        if (metadata != null && !metadata.isEmpty()) {
            createBuilder.metadata(metadata);
        }
        CreateMultipartUploadResponse createResponse = s3Client.createMultipartUpload(createBuilder.build());
        String uploadId = createResponse.uploadId();

        List<CompletedPart> completedParts = new ArrayList<>();
        byte[] buffer = new byte[MULTIPART_PART_SIZE];
        int partNumber = 1;
        try {
            int bytesRead;
            while ((bytesRead = readFully(inputStream, buffer)) > 0) {
                UploadPartResponse uploadPartResponse = s3Client.uploadPart(
                        UploadPartRequest.builder()
                                .bucket(bucket)
                                .key(putRequest.key())
                                .uploadId(uploadId)
                                .partNumber(partNumber)
                                .build(),
                        RequestBody.fromInputStream(new ByteArrayInputStream(buffer, 0, bytesRead), bytesRead));
                completedParts.add(CompletedPart.builder()
                        .partNumber(partNumber)
                        .eTag(uploadPartResponse.eTag())
                        .build());
                partNumber++;
            }
            s3Client.completeMultipartUpload(CompleteMultipartUploadRequest.builder()
                    .bucket(bucket)
                    .key(putRequest.key())
                    .uploadId(uploadId)
                    .multipartUpload(CompletedMultipartUpload.builder().parts(completedParts).build())
                    .build());
        } catch (Exception e) {
            try {
                s3Client.abortMultipartUpload(builder -> builder
                        .bucket(bucket)
                        .key(putRequest.key())
                        .uploadId(uploadId));
            } catch (Exception ignored) {
            }
            if (e instanceof IOException ioException) {
                throw ioException;
            }
            throw new IOException("Multipart upload failed", e);
        }
    }

    private static int readFully(InputStream inputStream, byte[] buffer) throws IOException {
        int offset = 0;
        while (offset < buffer.length) {
            int read = inputStream.read(buffer, offset, buffer.length - offset);
            if (read < 0) {
                break;
            }
            offset += read;
        }
        return offset;
    }

    @Override
    public Blob stat(String objectName) throws GeneralPolyStashException {
        Blob blob = statRaw(objectName);
        if (lifecyclePolicy.isExpired(blob.getExpiresAt())) {
            throw new BlobNotFoundException(
                    String.format("Blob '%s' has expired at '%s'", objectName, blob.getExpiresAt()));
        }
        return blob;
    }

    private Blob statRaw(String objectName) throws GeneralPolyStashException {
        try {
            HeadObjectResponse response = s3Client.headObject(HeadObjectRequest.builder()
                    .bucket(bucket)
                    .key(toS3Key(objectName))
                    .build());
            return fromHeadObjectResponse(objectName, response);
        } catch (NoSuchKeyException e) {
            throw new BlobNotFoundException(e.getMessage(), e);
        } catch (S3Exception e) {
            if (isNoSuchKey(e)) {
                throw new BlobNotFoundException(e.awsErrorDetails().errorMessage(), e);
            }
            throw new IOErrorOccursException(e.awsErrorDetails().errorMessage(), e);
        } catch (Exception e) {
            throw new IOErrorOccursException(
                    String.format("S3 operation failed while getting object metadata for '%s' from bucket '%s'",
                            objectName, bucket), e);
        }
    }

    @Override
    public boolean exist(String objectName) throws GeneralPolyStashException {
        try {
            Blob blob = stat(objectName);
            return Objects.nonNull(blob);
        } catch (BlobNotFoundException e) {
            return false;
        }
    }

    @Override
    public void remove(String objectName, boolean silent) throws GeneralPolyStashException {
        try {
            s3Client.deleteObject(DeleteObjectRequest.builder()
                    .bucket(bucket)
                    .key(toS3Key(objectName))
                    .build());
        } catch (NoSuchKeyException e) {
            // ignore missing object
        } catch (S3Exception e) {
            if (isNoSuchKey(e)) {
                return;
            }
            if (!silent) {
                throw new IOErrorOccursException(e.awsErrorDetails().errorMessage(), e);
            }
        } catch (Exception e) {
            if (silent) {
                return;
            }
            throw new IOErrorOccursException(
                    String.format("S3 operation failed while removing object '%s' from bucket '%s'",
                            objectName, bucket), e);
        }
    }

    @Override
    public Blob move(String sourceObjectName, String targetPrefix) throws GeneralPolyStashException {
        Blob sourceBlob = stat(sourceObjectName);
        String targetObjectName = generateObjectName(targetPrefix);
        if (exist(targetObjectName)) {
            throw new AccessDeniedException(
                    String.format("Failed to move object '%s': target object '%s' already exists",
                            sourceObjectName, targetObjectName));
        }

        Map<String, String> metadata = sourceBlob.getUserDefinedAttributes() != null
                ? new LinkedHashMap<>(sourceBlob.getUserDefinedAttributes())
                : new LinkedHashMap<>();
        metadata.remove(META_EXPIRES_AT);

        Instant newExpiresAt = lifecyclePolicy.calculateExpiresAt();
        if (newExpiresAt != null) {
            metadata.put(META_EXPIRES_AT, String.valueOf(newExpiresAt.toEpochMilli()));
        }

        try {
            CopyObjectRequest.Builder copyBuilder = CopyObjectRequest.builder()
                    .sourceBucket(bucket)
                    .sourceKey(toS3Key(sourceObjectName))
                    .destinationBucket(bucket)
                    .destinationKey(toS3Key(targetObjectName))
                    .metadataDirective(MetadataDirective.REPLACE);
            if (StringUtils.isNotBlank(sourceBlob.getContentType())) {
                copyBuilder.contentType(sourceBlob.getContentType());
            }
            if (StringUtils.isNotBlank(sourceBlob.getReadableName())) {
                copyBuilder.contentDisposition(ContentDisposition.attachment(sourceBlob.getReadableName()));
            }
            if (!metadata.isEmpty()) {
                copyBuilder.metadata(metadata);
            }
            s3Client.copyObject(copyBuilder.build());
        } catch (S3Exception e) {
            throw new IOErrorOccursException(
                    String.format("Failed to copy source object '%s' to target object '%s' in bucket '%s': %s",
                            sourceObjectName, targetObjectName, bucket, e.awsErrorDetails().errorMessage()), e);
        } catch (Exception e) {
            throw new IOErrorOccursException(
                    String.format("Failed to copy source object '%s' to target object '%s' in bucket '%s'",
                            sourceObjectName, targetObjectName, bucket), e);
        }

        try {
            remove(sourceObjectName, false);
        } catch (GeneralPolyStashException e) {
            throw new IOErrorOccursException(
                    String.format("Source object '%s' copied to '%s' but failed to delete source in bucket '%s'",
                            sourceObjectName, targetObjectName, bucket), e);
        }
        return statRaw(targetObjectName);
    }

    @Override
    public BlobStore configureLifecycle(LifecyclePolicy policy) {
        super.configureLifecycle(policy);
        if (lifecyclePolicy.hasTtl() && lifecyclePolicy.getCleanup().isEnabled()) {
            syncBucketLifecycleRule();
        }
        return this;
    }

    @Override
    public boolean requiresScheduledCleanup() {
        return false;
    }

    @Override
    public CleanupReport cleanupExpired() {
        Instant startedAt = lifecyclePolicy.getClock().instant();
        return CleanupReport.empty(getBlobStoreName(), startedAt);
    }

    /**
     * 尝试通过 S3 Bucket Lifecycle API 同步本实例对应的过期清理规则（Best-Effort）。
     * <p>
     * 失败时仅记录 ERROR 级别日志而不抛出异常中断启动。
     *
     * @return 是否同步成功（含幂等跳过）
     */
    public boolean syncBucketLifecycleRule() {
        if (!lifecyclePolicy.hasTtl()) {
            return false;
        }
        int expirationDays = toExpirationDays(lifecyclePolicy.getTtl());
        String ruleId = buildLifecycleRuleId(getBlobStoreName());
        LifecycleRule desiredRule = LifecycleRule.builder()
                .id(ruleId)
                .status(ExpirationStatus.ENABLED)
                .filter(LifecycleRuleFilter.builder().prefix(basePrefix).build())
                .expiration(LifecycleExpiration.builder().days(expirationDays).build())
                .build();

        List<LifecycleRule> existingRules;
        try {
            GetBucketLifecycleConfigurationResponse response = s3Client.getBucketLifecycleConfiguration(
                    GetBucketLifecycleConfigurationRequest.builder()
                            .bucket(bucket)
                            .build());
            existingRules = (response != null && response.hasRules()) ? response.rules() : List.of();
        } catch (S3Exception e) {
            if (isNoSuchLifecycleConfiguration(e)) {
                existingRules = List.of();
            } else {
                String msg = e.awsErrorDetails() != null ? e.awsErrorDetails().errorMessage() : e.getMessage();
                logger.error("Failed to fetch existing S3 bucket lifecycle configuration for BlobStore '{}' "
                                + "(bucket='{}', prefix='{}', ruleId='{}'): {}. Skipping lifecycle rule sync "
                                + "to avoid overwriting existing rules. Check s3:GetLifecycleConfiguration/"
                                + "s3:PutLifecycleConfiguration permissions, manage rules manually in the S3 console, "
                                + "or set lifecycle.cleanup.enabled=false.",
                        getBlobStoreName(), bucket, basePrefix, ruleId, msg, e);
                return false;
            }
        } catch (Exception e) {
            logger.error("Failed to fetch existing S3 bucket lifecycle configuration for BlobStore '{}' "
                            + "(bucket='{}', prefix='{}', ruleId='{}'): {}. Skipping lifecycle rule sync "
                            + "to avoid overwriting existing rules. Check s3:GetLifecycleConfiguration/"
                            + "s3:PutLifecycleConfiguration permissions, manage rules manually in the S3 console, "
                            + "or set lifecycle.cleanup.enabled=false.",
                    getBlobStoreName(), bucket, basePrefix, ruleId, e.getMessage(), e);
            return false;
        }

        int matchCount = 0;
        LifecycleRule firstMatching = null;
        for (LifecycleRule rule : existingRules) {
            if (ruleId.equals(rule.id())) {
                matchCount++;
                if (firstMatching == null) {
                    firstMatching = rule;
                }
            }
        }
        if (matchCount == 1 && isEquivalentManagedRule(firstMatching, ruleId, expirationDays, basePrefix)) {
            logger.debug("S3 bucket lifecycle rule '{}' for BlobStore '{}' is already up to date (bucket='{}', prefix='{}', expirationDays={})",
                    ruleId, getBlobStoreName(), bucket, basePrefix, expirationDays);
            return true;
        }

        List<LifecycleRule> mergedRules = new ArrayList<>(existingRules.size() + 1);
        boolean replaced = false;
        for (LifecycleRule rule : existingRules) {
            if (ruleId.equals(rule.id())) {
                if (!replaced) {
                    mergedRules.add(desiredRule);
                    replaced = true;
                }
            } else {
                mergedRules.add(rule);
            }
        }
        if (!replaced) {
            mergedRules.add(desiredRule);
        }

        try {
            s3Client.putBucketLifecycleConfiguration(PutBucketLifecycleConfigurationRequest.builder()
                    .bucket(bucket)
                    .lifecycleConfiguration(BucketLifecycleConfiguration.builder()
                            .rules(mergedRules)
                            .build())
                    .build());
            logger.info("Synchronized S3 bucket lifecycle rule '{}' for BlobStore '{}' (bucket='{}', prefix='{}', expirationDays={})",
                    ruleId, getBlobStoreName(), bucket, basePrefix, expirationDays);
            return true;
        } catch (S3Exception e) {
            String msg = e.awsErrorDetails() != null ? e.awsErrorDetails().errorMessage() : e.getMessage();
            logger.error("Failed to submit S3 bucket lifecycle rule '{}' for BlobStore '{}' "
                            + "(bucket='{}', prefix='{}', expirationDays={}): {}. Objects will still expire "
                            + "logically on read, but physical cleanup requires configuring lifecycle rules in "
                            + "S3 console/Terraform or granting s3:PutLifecycleConfiguration permission.",
                    ruleId, getBlobStoreName(), bucket, basePrefix, expirationDays, msg, e);
            return false;
        } catch (Exception e) {
            logger.error("Failed to submit S3 bucket lifecycle rule '{}' for BlobStore '{}' "
                            + "(bucket='{}', prefix='{}', expirationDays={}): {}. Objects will still expire "
                            + "logically on read, but physical cleanup requires configuring lifecycle rules in "
                            + "S3 console/Terraform or granting s3:PutLifecycleConfiguration permission.",
                    ruleId, getBlobStoreName(), bucket, basePrefix, expirationDays, e.getMessage(), e);
            return false;
        }
    }

    /**
     * 获取一个预签名的 URL，用于访问对象
     *
     * @param objectName     对象名称
     * @param expireDuration 链接过期时间，默认为 7 天；受到 S3 兼容服务实现的限制，若要设置更长时间，请考虑通过 bucket 的 Policy 设置
     * @return 用于访问文件的 URL
     * @throws BlobNotFoundException 如果指定的对象不存在，抛出此异常
     */
    public String presignObjectUrlToGet(
            @NonNull String objectName,
            @Nullable Duration expireDuration) throws GeneralPolyStashException {
        return presignObjectUrlToGet(objectName, expireDuration, null, null);
    }

    /**
     * 获取一个预签名的 URL，用于访问对象
     *
     * @param objectName       对象名称
     * @param expireDuration   链接过期时间，默认为 7 天；受到 S3 兼容服务实现的限制，若要设置更长时间，请考虑通过 bucket 的 Policy 设置
     * @param extraHeaders     要求客户端发起的请求在请求头中包含指定键值对
     * @param extraQueryParams 要求客户端发起的请求在查询参数中包含指定键值对
     * @return 用于访问文件的 URL
     * @throws BlobNotFoundException 如果指定的对象不存在，抛出此异常
     */
    public String presignObjectUrlToGet(
            @NonNull String objectName,
            @Nullable Duration expireDuration,
            @Nullable Map<String, String> extraHeaders,
            @Nullable Map<String, String> extraQueryParams)
            throws GeneralPolyStashException {
        Duration expiry = expireDuration == null ? DEFAULT_PRESIGNED_URL_EXPIRATION : expireDuration;
        GetObjectRequest.Builder getBuilder = GetObjectRequest.builder()
                .bucket(bucket)
                .key(toS3Key(objectName));
        if ((extraHeaders != null && !extraHeaders.isEmpty())
                || (extraQueryParams != null && !extraQueryParams.isEmpty())) {
            getBuilder.overrideConfiguration(c -> {
                if (extraHeaders != null) {
                    extraHeaders.forEach(c::putHeader);
                }
                if (extraQueryParams != null) {
                    extraQueryParams.forEach(c::putRawQueryParameter);
                }
            });
        }
        try {
            String url = s3Presigner.presignGetObject(GetObjectPresignRequest.builder()
                    .signatureDuration(expiry)
                    .getObjectRequest(getBuilder.build())
                    .build()).url().toString();
            return S3EndpointProviders.rewritePresignedUrl(endpointUri, url);
        } catch (S3Exception e) {
            if (isNoSuchKey(e)) {
                throw new BlobNotFoundException(e.awsErrorDetails().errorMessage(), e);
            }
            throw new IOErrorOccursException(e.awsErrorDetails().errorMessage(), e);
        } catch (Exception e) {
            throw new IOErrorOccursException(
                    String.format("Failed to generate presigned URL for object '%s' in bucket '%s'",
                            objectName, bucket), e);
        }
    }

    /**
     * 获取一个预签名的 URL，用于上传对象
     */
    public String presignObjectUrlToPut(
            @NonNull String objectName,
            @Nullable Duration expireDuration)
            throws IOErrorOccursException {
        return presignObjectUrlToPut(objectName, expireDuration, null, null);
    }

    /**
     * 获取一个预签名的 URL，用于上传对象
     */
    public String presignObjectUrlToPut(
            @NonNull String objectName,
            @Nullable Duration expireDuration,
            @Nullable Map<String, String> extraHeaders,
            @Nullable Map<String, String> extraQueryParams)
            throws IOErrorOccursException {
        Duration expiry = expireDuration == null ? DEFAULT_PRESIGNED_URL_EXPIRATION : expireDuration;
        PutObjectRequest.Builder putBuilder = PutObjectRequest.builder()
                .bucket(bucket)
                .key(toS3Key(objectName));
        if ((extraHeaders != null && !extraHeaders.isEmpty())
                || (extraQueryParams != null && !extraQueryParams.isEmpty())) {
            putBuilder.overrideConfiguration(c -> {
                if (extraHeaders != null) {
                    extraHeaders.forEach(c::putHeader);
                }
                if (extraQueryParams != null) {
                    extraQueryParams.forEach(c::putRawQueryParameter);
                }
            });
        }
        try {
            String url = s3Presigner.presignPutObject(PutObjectPresignRequest.builder()
                    .signatureDuration(expiry)
                    .putObjectRequest(putBuilder.build())
                    .build()).url().toString();
            return S3EndpointProviders.rewritePresignedUrl(endpointUri, url);
        } catch (Exception e) {
            throw new IOErrorOccursException("Unclassified Error", e);
        }
    }

    /**
     * 构造一个 Map，需要通过 POST 方式上传文件时，可以使用这个 Map 作为 form-data 的数据。
     */
    public Map<String, String> getPresignedPostFormData(
            @NonNull String objectName,
            @Nullable Duration expireDuration,
            @Nullable String contentTypePrefix,
            @Nullable Long contentLengthLowerLimit,
            @Nullable Long contentLengthUpperLimit)
            throws GeneralPolyStashException {
        Duration expiry = expireDuration == null ? DEFAULT_PRESIGNED_URL_EXPIRATION : expireDuration;
        try {
            return S3PostPolicySigner.sign(
                    bucket,
                    toS3Key(objectName),
                    accessKey,
                    secretKey,
                    region,
                    Instant.now().plus(expiry),
                    contentTypePrefix,
                    contentLengthLowerLimit,
                    contentLengthUpperLimit);
        } catch (Exception e) {
            throw new IOErrorOccursException("Unclassified Error", e);
        }
    }

    @Override
    public Object _raw() {
        return this.s3Client;
    }

    @Override
    public void close() {
        try {
            s3Presigner.close();
        } catch (Exception ignored) {
        }
        try {
            s3Client.close();
        } catch (Exception ignored) {
        }
    }

    private String generateObjectName(String prefix) {
        if (prefix.startsWith(delimiter)) {
            prefix = prefix.substring(1);
        }
        if (prefix.endsWith(delimiter)) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }
        if (StringUtils.isBlank(prefix)) {
            return UUID.randomUUID().toString();
        } else {
            return prefix + delimiter + UUID.randomUUID();
        }
    }

    private Blob fromHeadObjectResponse(String objectName, HeadObjectResponse response) {
        Instant lastModified = response.lastModified();
        Blob blob = new Blob()
                .setObjectName(objectName)
                .setLastModified(lastModified)
                .setContentType(response.contentType())
                .setLength(response.contentLength() == null ? -1 : response.contentLength());
        String originalETag = response.eTag();
        if (StringUtils.isNotBlank(originalETag)) {
            blob.setETag(originalETag.replaceAll("\"", StringPool.EMPTY));
        }
        String filename = null;
        String contentDispositionInHeader = response.contentDisposition();
        if (StringUtils.isNotBlank(contentDispositionInHeader)) {
            filename = ContentDisposition.parseFilename(contentDispositionInHeader);
        }

        Map<String, String> rawMetadata = response.metadata();
        Instant expiresAt = parseExpiresAt(rawMetadata);
        if (Objects.nonNull(rawMetadata) && !rawMetadata.isEmpty()) {
            Map<String, String> sanitized = sanitizeUserMetadata(rawMetadata);
            blob.setUserDefinedAttributes(sanitized);
            if (StringUtils.isBlank(filename)) {
                filename = sanitized.getOrDefault("filename", StringPool.EMPTY);
            }
        }
        if (StringUtils.isNotBlank(filename)) {
            blob.setReadableName(filename);
        }
        blob.setExpiresAt(expiresAt);
        return blob;
    }

    private Blob fromS3Object(S3Object s3Object) {
        Instant lastModified = s3Object.lastModified();
        return new Blob()
                .setObjectName(fromS3Key(s3Object.key()))
                .setETag(s3Object.eTag() == null ? null : s3Object.eTag().replaceAll("\"", StringPool.EMPTY))
                .setLastModified(lastModified)
                .setLength(s3Object.size() == null ? -1 : s3Object.size());
    }

    private Blob fromGetObjectResponse(String objectName,
                                       ResponseInputStream<GetObjectResponse> response) {
        GetObjectResponse metadata = response.response();
        Instant lastModified = metadata.lastModified();
        Blob blob = new Blob()
                .setObjectName(objectName)
                .setPayload(new InputStreamPayload(response));
        String etag = metadata.eTag();
        if (StringUtils.isNotBlank(etag)) {
            blob.setETag(etag.replaceAll("\"", StringPool.EMPTY));
        }
        String contentType = metadata.contentType();
        if (StringUtils.isBlank(contentType)) {
            blob.setContentType("application/octet-stream");
        } else {
            blob.setContentType(contentType.trim());
        }
        if (metadata.contentLength() != null) {
            blob.setLength(metadata.contentLength());
        }
        if (lastModified != null) {
            blob.setLastModified(lastModified);
        }
        String contentDisposition = metadata.contentDisposition();
        if (StringUtils.isNotBlank(contentDisposition)) {
            blob.setReadableName(ContentDisposition.parseFilename(contentDisposition));
        }

        Map<String, String> rawMetadata = metadata.metadata();
        Instant expiresAt = parseExpiresAt(rawMetadata);
        if (Objects.nonNull(rawMetadata) && !rawMetadata.isEmpty()) {
            blob.setUserDefinedAttributes(sanitizeUserMetadata(rawMetadata));
        }
        blob.setExpiresAt(expiresAt);
        return blob;
    }

    @Nullable
    private static Instant parseExpiresAt(@Nullable Map<String, String> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        String raw = metadata.get(META_EXPIRES_AT);
        if (raw == null) {
            for (Map.Entry<String, String> entry : metadata.entrySet()) {
                if (META_EXPIRES_AT.equalsIgnoreCase(entry.getKey())) {
                    raw = entry.getValue();
                    break;
                }
            }
        }
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        try {
            return Instant.ofEpochMilli(Long.parseLong(trimmed));
        } catch (NumberFormatException ignored) {
            try {
                return Instant.parse(trimmed);
            } catch (Exception ignoredAgain) {
                return null;
            }
        }
    }

    private static Map<String, String> sanitizeUserMetadata(Map<String, String> rawMetadata) {
        Map<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : rawMetadata.entrySet()) {
            if (!META_EXPIRES_AT.equalsIgnoreCase(entry.getKey())) {
                copy.put(entry.getKey(), entry.getValue());
            }
        }
        return copy;
    }

    private static void closeQuietly(InputStream stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (IOException ignored) {
        }
    }

    private static boolean isNoSuchKey(S3Exception e) {
        if (e.statusCode() == 404) {
            return true;
        }
        String code = e.awsErrorDetails() != null ? e.awsErrorDetails().errorCode() : null;
        return "NoSuchKey".equalsIgnoreCase(code) || "NotFound".equalsIgnoreCase(code);
    }

    static int toExpirationDays(Duration ttl) {
        long wholeDays = ttl.toDays();
        Duration remainder = ttl.minusDays(wholeDays);
        long days = remainder.isZero() ? wholeDays : wholeDays + 1L;
        if (days < 1L) {
            days = 1L;
        }
        return (int) Math.min(Integer.MAX_VALUE, days);
    }

    static String normalizeBasePrefix(@Nullable String rawPrefix) {
        if (StringUtils.isBlank(rawPrefix)) {
            return StringPool.EMPTY;
        }
        String trimmed = rawPrefix.trim();
        if (trimmed.contains("\\")) {
            throw new IllegalArgumentException(
                    "S3 BlobStore prefix must not contain '..' or '\\': " + rawPrefix);
        }
        String[] segments = trimmed.split("/");
        List<String> normalized = new ArrayList<>(segments.length);
        for (String segment : segments) {
            if (segment.isEmpty()) {
                continue;
            }
            if ("..".equals(segment)) {
                throw new IllegalArgumentException(
                        "S3 BlobStore prefix must not contain '..' or '\\': " + rawPrefix);
            }
            normalized.add(segment);
        }
        if (normalized.isEmpty()) {
            return StringPool.EMPTY;
        }
        return String.join(StringPool.SLASH, normalized) + StringPool.SLASH;
    }

    private String toS3Key(String objectName) {
        if (basePrefix.isEmpty()) {
            return objectName;
        }
        return basePrefix + StringUtils.stripStart(objectName, delimiter);
    }

    private String toS3Prefix(@Nullable String prefix) {
        if (basePrefix.isEmpty()) {
            return prefix;
        }
        if (prefix == null || prefix.isEmpty()) {
            return basePrefix;
        }
        return basePrefix + StringUtils.stripStart(prefix, delimiter);
    }

    private String fromS3Key(String s3Key) {
        if (basePrefix.isEmpty()) {
            return s3Key;
        }
        if (s3Key.startsWith(basePrefix)) {
            return s3Key.substring(basePrefix.length());
        }
        return s3Key;
    }

    private static String buildLifecycleRuleId(@Nullable String blobStoreName) {
        String suffix = StringUtils.isNotBlank(blobStoreName) ? blobStoreName.trim() : "default";
        String id = BUCKET_LIFECYCLE_RULE_ID_PREFIX + suffix;
        return id.length() <= MAX_LIFECYCLE_RULE_ID_LENGTH
                ? id
                : id.substring(0, MAX_LIFECYCLE_RULE_ID_LENGTH);
    }

    private static boolean isNoSuchLifecycleConfiguration(S3Exception e) {
        String code = e.awsErrorDetails() != null ? e.awsErrorDetails().errorCode() : null;
        if ("NoSuchBucket".equalsIgnoreCase(code)) {
            return false;
        }
        if ("NoSuchLifecycleConfiguration".equalsIgnoreCase(code)
                || "NoSuchLifecycle".equalsIgnoreCase(code)) {
            return true;
        }
        return e.statusCode() == 404 && StringUtils.isBlank(code);
    }

    private static boolean isEquivalentManagedRule(LifecycleRule existing,
                                                   String expectedRuleId,
                                                   int expectedDays,
                                                   String expectedPrefix) {
        if (!expectedRuleId.equals(existing.id())) {
            return false;
        }
        if (existing.status() != ExpirationStatus.ENABLED) {
            return false;
        }
        LifecycleExpiration expiration = existing.expiration();
        if (expiration == null
                || !Integer.valueOf(expectedDays).equals(expiration.days())
                || expiration.date() != null
                || Boolean.TRUE.equals(expiration.expiredObjectDeleteMarker())) {
            return false;
        }
        LifecycleRuleFilter filter = existing.filter();
        if (filter != null) {
            if (filter.tag() != null
                    || filter.and() != null
                    || filter.objectSizeGreaterThan() != null
                    || filter.objectSizeLessThan() != null
                    || !StringUtils.defaultString(filter.prefix()).equals(expectedPrefix)) {
                return false;
            }
        } else if (!StringUtils.defaultString(existing.prefix()).equals(expectedPrefix)) {
            return false;
        }
        return !existing.hasTransitions()
                && !existing.hasNoncurrentVersionTransitions()
                && existing.noncurrentVersionExpiration() == null
                && existing.abortIncompleteMultipartUpload() == null;
    }
}
