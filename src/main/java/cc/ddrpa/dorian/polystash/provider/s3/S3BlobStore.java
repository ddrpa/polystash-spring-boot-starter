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
import cc.ddrpa.dorian.polystash.utils.StringPool;
import cc.ddrpa.dorian.polystash.utils.http.ContentDisposition;
import cc.ddrpa.dorian.polystash.utils.http.URIManipulation;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.MetadataDirective;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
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

    // 预签名 URL 的过期时间默认为 7 天
    private static final Duration DEFAULT_PRESIGNED_URL_EXPIRATION = Duration.ofDays(7);
    private static final int MULTIPART_PART_SIZE = 5 * 1024 * 1024;

    private final String bucket;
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
        super(new S3BlobStoreContext(blobStoreName, endpoint, bucket));
        this.bucket = bucket;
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
                    objectName).toString();
        });
    }

    @Override
    public Iterable<BlobResult> list(String prefix, ListOptions listOptions) {
        ListObjectsV2Request.Builder requestBuilder = ListObjectsV2Request.builder()
                .bucket(bucket)
                .prefix(prefix);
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
        try {
            ResponseInputStream<GetObjectResponse> response = s3Client.getObject(GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectName)
                    .build());
            return fromGetObjectResponse(objectName, response);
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
        }

        PutObjectRequest.Builder putBuilder = PutObjectRequest.builder()
                .bucket(bucket)
                .key(objectName)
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
        return stat(objectName);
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
        try {
            HeadObjectResponse response = s3Client.headObject(HeadObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectName)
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
    public void remove(String objectName, boolean silent) throws GeneralPolyStashException {
        try {
            s3Client.deleteObject(DeleteObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectName)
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
    public boolean exist(String objectName) throws GeneralPolyStashException {
        try {
            Blob blob = stat(objectName);
            return Objects.nonNull(blob);
        } catch (BlobNotFoundException e) {
            return false;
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

        try {
            CopyObjectRequest.Builder copyBuilder = CopyObjectRequest.builder()
                    .sourceBucket(bucket)
                    .sourceKey(sourceObjectName)
                    .destinationBucket(bucket)
                    .destinationKey(targetObjectName)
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
        return stat(targetObjectName);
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
            @NotNull String objectName,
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
            @NotNull String objectName,
            @Nullable Duration expireDuration,
            @Nullable Map<String, String> extraHeaders,
            @Nullable Map<String, String> extraQueryParams)
            throws GeneralPolyStashException {
        Duration expiry = expireDuration == null ? DEFAULT_PRESIGNED_URL_EXPIRATION : expireDuration;
        GetObjectRequest.Builder getBuilder = GetObjectRequest.builder()
                .bucket(bucket)
                .key(objectName);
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
     * <p>
     * 注意：用户可以使用预签名的 URL 上传任意文件到对象存储而不需要通过验证。如果此行为不符合预期，请通过 lambda 或其他方式验证文件内容。
     *
     * @param objectName     对象名称
     * @param expireDuration 链接过期时间，默认为 7 天；受到 S3 兼容服务实现的限制，若要设置更长时间，请考虑通过 bucket 的 Policy 设置
     * @return 用于以 HTTP PUT 方式上传文件的 URL
     * @throws IOErrorOccursException
     * @see <a
     * href="https://www.reddit.com/r/aws/comments/zmbw4h/enforce_content_type_during_upload_with_s3_signed/">Enforce
     * content type during upload with S3 signed url</a>
     */
    public String presignObjectUrlToPut(
            @NotNull String objectName,
            @Nullable Duration expireDuration)
            throws IOErrorOccursException {
        return presignObjectUrlToPut(objectName, expireDuration, null, null);
    }

    /**
     * 获取一个预签名的 URL，用于上传对象
     * <p>
     * 注意：用户可以使用预签名的 URL 上传任意文件到对象存储而不需要通过验证。如果此行为不符合预期，请通过 lambda 或其他方式验证文件内容。
     * <p>
     * 注意：不要尝试通过 extraHeaders 参数设置 Content-Type 限制，恶意用户可以绕过这个机制
     *
     * @param objectName       对象名称
     * @param expireDuration   链接过期时间，默认为 7 天；受到 S3 兼容服务实现的限制，若要设置更长时间，请考虑通过 bucket 的 Policy 设置
     * @param extraHeaders     要求客户端发起的请求在请求头中包含指定键值对
     * @param extraQueryParams 要求客户端发起的请求在查询参数中包含指定键值对
     * @return 用于以 HTTP PUT 方式上传文件的 URL
     * @see <a
     * href="https://www.reddit.com/r/aws/comments/zmbw4h/enforce_content_type_during_upload_with_s3_signed/">Enforce
     * content type during upload with S3 signed url</a>
     */
    public String presignObjectUrlToPut(
            @NotNull String objectName,
            @Nullable Duration expireDuration,
            @Nullable Map<String, String> extraHeaders,
            @Nullable Map<String, String> extraQueryParams)
            throws IOErrorOccursException {
        Duration expiry = expireDuration == null ? DEFAULT_PRESIGNED_URL_EXPIRATION : expireDuration;
        PutObjectRequest.Builder putBuilder = PutObjectRequest.builder()
                .bucket(bucket)
                .key(objectName);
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
     * <p>
     * 注意：恶意用户可伪造 HTTP POST 的 FormData 从而绕过验证。如果此行为不符合预期，请通过 lambda 或其他方式验证文件内容。
     *
     * @param objectName              上传对象的名称
     * @param expireDuration          过期时间
     * @param contentTypePrefix       可指定请求的 Content-Type 为何种模式，例如 image/ 匹配所有图片类型
     * @param contentLengthLowerLimit 上传文件的最小长度
     * @param contentLengthUpperLimit 上传文件的最大长度
     * @return map of form data in HTTP POST
     * @see <a
     * href="https://www.reddit.com/r/aws/comments/zmbw4h/enforce_content_type_during_upload_with_s3_signed/">Enforce
     * content type during upload with S3 signed url</a>
     */
    public Map<String, String> getPresignedPostFormData(
            @NotNull String objectName,
            @Nullable Duration expireDuration,
            @Nullable String contentTypePrefix,
            @Nullable Long contentLengthLowerLimit,
            @Nullable Long contentLengthUpperLimit)
            throws GeneralPolyStashException {
        Duration expiry = expireDuration == null ? DEFAULT_PRESIGNED_URL_EXPIRATION : expireDuration;
        try {
            return S3PostPolicySigner.sign(
                    bucket,
                    objectName,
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
        // clean delimiter at the start and end of prefix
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

    /**
     * 从 HeadObjectResponse 构建 S3Blob，没有 payload
     *
     * @param objectName 对象名称
     * @param response   HeadObject 响应
     * @return Blob 元数据
     */
    private Blob fromHeadObjectResponse(String objectName, HeadObjectResponse response) {
        Blob blob = new Blob()
                .setObjectName(objectName)
                .setLastModified(response.lastModified())
                .setContentType(response.contentType())
                .setLength(response.contentLength() == null ? -1 : response.contentLength());
        String originalETag = response.eTag();
        // S3 返回的 ETag 可能被双引号包裹
        if (StringUtils.isNotBlank(originalETag)) {
            blob.setETag(originalETag.replaceAll("\"", StringPool.EMPTY));
        }
        String filename = null;
        // 尝试从 Content-Disposition header 中获取文件名
        String contentDispositionInHeader = response.contentDisposition();
        if (StringUtils.isNotBlank(contentDispositionInHeader)) {
            filename = ContentDisposition.parseFilename(contentDispositionInHeader);
        }
        // 尝试获取 UserDefinedAttributes
        Map<String, String> userMetadata = response.metadata();
        if (Objects.nonNull(userMetadata) && !userMetadata.isEmpty()) {
            blob.setUserDefinedAttributes(userMetadata);
            // 如果 content-disposition 中没有 filename，则尝试从 userMetadata 中获取
            if (StringUtils.isBlank(filename)) {
                filename = userMetadata.getOrDefault("filename", StringPool.EMPTY);
            }
        }
        if (StringUtils.isNotBlank(filename)) {
            blob.setReadableName(filename);
        }
        return blob;
    }

    /**
     * 从 list 方法中返回的 S3Object 构建 S3Blob，没有 payload, content-type, content-disposition
     *
     * @param s3Object list 返回的对象摘要
     * @return Blob 元数据
     */
    private Blob fromS3Object(S3Object s3Object) {
        Blob blob = new Blob()
                .setObjectName(s3Object.key())
                .setETag(s3Object.eTag() == null ? null : s3Object.eTag().replaceAll("\"", StringPool.EMPTY))
                .setLastModified(s3Object.lastModified())
                .setLength(s3Object.size() == null ? -1 : s3Object.size());
        return blob;
    }

    /**
     * 从 GetObjectResponse 构建 S3Blob，有 payload，没有其他信息
     *
     * @param objectName 对象名称
     * @param response   GetObject 响应流
     * @return 包含 payload 的 Blob
     */
    private Blob fromGetObjectResponse(String objectName,
                                       ResponseInputStream<GetObjectResponse> response) {
        GetObjectResponse metadata = response.response();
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
        if (metadata.lastModified() != null) {
            blob.setLastModified(metadata.lastModified());
        }
        String contentDisposition = metadata.contentDisposition();
        if (StringUtils.isNotBlank(contentDisposition)) {
            blob.setReadableName(ContentDisposition.parseFilename(contentDisposition));
        }
        return blob;
    }

    private static boolean isNoSuchKey(S3Exception e) {
        if (e.statusCode() == 404) {
            return true;
        }
        String code = e.awsErrorDetails() != null ? e.awsErrorDetails().errorCode() : null;
        return "NoSuchKey".equalsIgnoreCase(code) || "NotFound".equalsIgnoreCase(code);
    }
}
