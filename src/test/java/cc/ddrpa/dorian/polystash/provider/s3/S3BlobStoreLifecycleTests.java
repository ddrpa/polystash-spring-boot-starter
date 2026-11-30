package cc.ddrpa.dorian.polystash.provider.s3;

import cc.ddrpa.dorian.polystash.core.blob.Blob;
import cc.ddrpa.dorian.polystash.core.blob.payload.ByteArrayPayload;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.blobstore.ListOptions;
import cc.ddrpa.dorian.polystash.core.exception.BlobNotFoundException;
import cc.ddrpa.dorian.polystash.core.lifecycle.CleanupPolicy;
import cc.ddrpa.dorian.polystash.core.lifecycle.CleanupReport;
import cc.ddrpa.dorian.polystash.core.lifecycle.LifecyclePolicy;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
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
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.MetadataDirective;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutBucketLifecycleConfigurationRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.paginators.ListObjectsV2Iterable;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class S3BlobStoreLifecycleTests {

    private S3BlobStore createStore(S3Client s3Client, S3Presigner presigner, LifecyclePolicy policy) {
        S3BlobStore store = new S3BlobStore(
                "s3-test", "https://s3.example.com", "test-bucket",
                s3Client, presigner, "ak", "sk", "us-east-1");
        store.configureLifecycle(policy);
        return store;
    }

    @Test
    void putWritesExpiresAtMetadataAndSanitizesUserAttributes() throws Exception {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        Instant expectedExpiry = clock.instant().plus(Duration.ofMinutes(15));

        when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder()
                .contentLength(5L)
                .contentType("text/plain")
                .eTag("\"abc\"")
                .lastModified(clock.instant())
                .metadata(Map.of(
                        S3BlobStore.META_EXPIRES_AT, String.valueOf(expectedExpiry.toEpochMilli()),
                        "biz-tag", "invoice"))
                .build());

        BlobStore store = createStore(s3Client, presigner, LifecyclePolicy.builder()
                .ttl(Duration.ofMinutes(15))
                .clock(clock)
                .build());

        // 保持直接强转兼容性
        assertInstanceOf(S3BlobStore.class, store);
        S3BlobStore s3Store = (S3BlobStore) store;

        Blob uploaded = s3Store.put("temp/", "hello.txt",
                new ByteArrayPayload("hello".getBytes(StandardCharsets.UTF_8)),
                Map.of("biz-tag", "invoice"),
                "text/plain");

        ArgumentCaptor<PutObjectRequest> putCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(putCaptor.capture(), any(RequestBody.class));
        assertEquals(String.valueOf(expectedExpiry.toEpochMilli()),
                putCaptor.getValue().metadata().get(S3BlobStore.META_EXPIRES_AT));
        assertEquals(expectedExpiry, uploaded.getExpiresAt());
        assertEquals("invoice", uploaded.getUserDefinedAttributes().get("biz-tag"));
        assertFalse(uploaded.getUserDefinedAttributes().containsKey(S3BlobStore.META_EXPIRES_AT));

        // 验证 remove 不会产生额外 headObject RPC
        s3Store.remove("temp/any", true);
        verify(s3Client, times(1)).headObject(any(HeadObjectRequest.class));
    }

    @Test
    void expiredGetStatAndExistReturnNotFoundWithoutDeletingObject() throws Exception {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T01:00:00Z"));
        Instant pastExpiry = Instant.parse("2026-01-01T00:30:00Z");

        AtomicBoolean streamClosed = new AtomicBoolean(false);
        ByteArrayInputStream raw = new ByteArrayInputStream("secret".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() throws IOException {
                streamClosed.set(true);
                super.close();
            }
        };
        GetObjectResponse getResp = GetObjectResponse.builder()
                .contentLength(6L)
                .contentType("text/plain")
                .lastModified(Instant.parse("2026-01-01T00:00:00Z"))
                .metadata(Map.of(S3BlobStore.META_EXPIRES_AT, String.valueOf(pastExpiry.toEpochMilli())))
                .build();
        ResponseInputStream<GetObjectResponse> responseStream =
                new ResponseInputStream<>(getResp, AbortableInputStream.create(raw));

        when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(responseStream);
        when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder()
                .contentLength(6L)
                .contentType("text/plain")
                .lastModified(Instant.parse("2026-01-01T00:00:00Z"))
                .metadata(Map.of(S3BlobStore.META_EXPIRES_AT, String.valueOf(pastExpiry.toEpochMilli())))
                .build());

        S3BlobStore store = createStore(s3Client, presigner, LifecyclePolicy.builder()
                .ttl(Duration.ofHours(1))
                .clock(clock)
                .build());

        assertThrows(BlobNotFoundException.class, () -> store.get("expired/file.txt"));
        assertTrue(streamClosed.get(), "Expired ResponseInputStream must be closed to avoid connection leak");
        assertThrows(BlobNotFoundException.class, () -> store.stat("expired/file.txt"));
        assertFalse(store.exist("expired/file.txt"));
        verify(s3Client, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void legacyObjectsWithoutMetadataAreNeverExpiredAndNeverBackfilled() throws Exception {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T02:00:00Z"));

        when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder()
                .contentLength(10L)
                .contentType("text/plain")
                .lastModified(Instant.parse("2025-01-01T00:00:00Z"))
                .metadata(Map.of("owner", "u1"))
                .build());

        S3BlobStore store = createStore(s3Client, presigner, LifecyclePolicy.builder()
                .ttl(Duration.ofMinutes(10))
                .clock(clock)
                .build());

        Blob stat = store.stat("legacy/old.txt");
        assertNull(stat.getExpiresAt());
        assertEquals("u1", stat.getUserDefinedAttributes().get("owner"));
        verify(s3Client, never()).copyObject(any(CopyObjectRequest.class));
        verify(s3Client, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void moveRefreshesTtlUsingCurrentBlobStorePolicy() throws Exception {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:05:00Z"));
        Instant oldExpiry = Instant.parse("2026-01-01T00:10:00Z");
        Instant refreshedExpiry = clock.instant().plus(Duration.ofMinutes(10));

        when(s3Client.headObject(any(HeadObjectRequest.class)))
                // 1. ttlStore.move -> stat(temp/obj1)
                .thenReturn(HeadObjectResponse.builder()
                        .contentLength(10L)
                        .contentType("text/plain")
                        .contentDisposition("attachment; filename=\"a.txt\"")
                        .lastModified(Instant.parse("2026-01-01T00:00:00Z"))
                        .metadata(Map.of(S3BlobStore.META_EXPIRES_AT, String.valueOf(oldExpiry.toEpochMilli()), "owner", "u1"))
                        .build())
                // 2. ttlStore.move -> exist(targetObjectName)
                .thenThrow(NoSuchKeyException.builder().message("404").build())
                // 3. ttlStore.move -> statRaw(targetObjectName)
                .thenReturn(HeadObjectResponse.builder()
                        .contentLength(10L)
                        .contentType("text/plain")
                        .lastModified(clock.instant())
                        .metadata(Map.of(S3BlobStore.META_EXPIRES_AT, String.valueOf(refreshedExpiry.toEpochMilli()), "owner", "u1"))
                        .build())
                // 4. permanentStore.move -> stat(moved)
                .thenReturn(HeadObjectResponse.builder()
                        .contentLength(10L)
                        .contentType("text/plain")
                        .contentDisposition("attachment; filename=\"a.txt\"")
                        .lastModified(clock.instant())
                        .metadata(Map.of(S3BlobStore.META_EXPIRES_AT, String.valueOf(refreshedExpiry.toEpochMilli()), "owner", "u1"))
                        .build())
                // 5. permanentStore.move -> exist(archiveTarget)
                .thenThrow(NoSuchKeyException.builder().message("404").build())
                // 6. permanentStore.move -> statRaw(archiveTarget)
                .thenReturn(HeadObjectResponse.builder()
                        .contentLength(10L)
                        .contentType("text/plain")
                        .lastModified(clock.instant())
                        .metadata(Map.of("owner", "u1"))
                        .build());

        // 有 TTL 的 store：move 后刷新为 now + ttl
        S3BlobStore ttlStore = createStore(s3Client, presigner, LifecyclePolicy.builder()
                .ttl(Duration.ofMinutes(10))
                .clock(clock)
                .build());

        Blob moved = ttlStore.move("temp/obj1", "temp/");
        assertEquals(refreshedExpiry, moved.getExpiresAt());

        ArgumentCaptor<CopyObjectRequest> copyCaptor = ArgumentCaptor.forClass(CopyObjectRequest.class);
        verify(s3Client, times(1)).copyObject(copyCaptor.capture());
        CopyObjectRequest ttlCopy = copyCaptor.getValue();
        assertEquals(MetadataDirective.REPLACE, ttlCopy.metadataDirective());
        assertEquals(String.valueOf(refreshedExpiry.toEpochMilli()),
                ttlCopy.metadata().get(S3BlobStore.META_EXPIRES_AT));
        assertEquals("u1", ttlCopy.metadata().get("owner"));

        // 无 TTL 的 store：move 后移除 polystash-expires-at
        S3BlobStore permanentStore = createStore(s3Client, presigner, LifecyclePolicy.builder()
                .clock(clock)
                .build());
        Blob archived = permanentStore.move(moved.getObjectName(), "archive/");
        assertNull(archived.getExpiresAt());

        ArgumentCaptor<CopyObjectRequest> allCopyCaptor = ArgumentCaptor.forClass(CopyObjectRequest.class);
        verify(s3Client, times(2)).copyObject(allCopyCaptor.capture());
        CopyObjectRequest permanentCopy = allCopyCaptor.getAllValues().get(1);
        assertFalse(permanentCopy.metadata().containsKey(S3BlobStore.META_EXPIRES_AT));
        assertEquals("u1", permanentCopy.metadata().get("owner"));
    }

    @Test
    void presignObjectUrlToGetDoesNotInvokeHeadObject() throws Exception {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));

        S3BlobStore store = createStore(s3Client, presigner, LifecyclePolicy.builder()
                .ttl(Duration.ofHours(1))
                .clock(clock)
                .build());

        PresignedGetObjectRequest presignedGet = mock(PresignedGetObjectRequest.class);
        when(presignedGet.url()).thenReturn(new URL("https://s3.example.com/test-bucket/uploads/a.png?sig=1"));
        when(presigner.presignGetObject(any(GetObjectPresignRequest.class))).thenReturn(presignedGet);

        String url = store.presignObjectUrlToGet("uploads/a.png", Duration.ofMinutes(10));
        assertTrue(url.contains("uploads/a.png"));
        verify(s3Client, never()).headObject(any(HeadObjectRequest.class));
    }

    @Test
    void listDoesNotHeadAndCleanupExpiredAlwaysShortCircuitsWithZeroRpc() throws Exception {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T02:00:00Z"));

        // 未启用生命周期时 cleanupExpired 直接短路，零 S3 RPC
        S3BlobStore inactiveStore = createStore(s3Client, presigner, LifecyclePolicy.disabled());
        assertFalse(inactiveStore.requiresScheduledCleanup());
        CleanupReport inactiveReport = inactiveStore.cleanupExpired();
        assertEquals(0, inactiveReport.scannedCount());
        verifyNoInteractions(s3Client);

        S3Object legacyOldObj = S3Object.builder()
                .key("legacy/old.txt")
                .size(100L)
                .lastModified(Instant.parse("2025-01-01T00:00:00Z"))
                .eTag("\"e1\"")
                .build();
        S3Object expiredObj = S3Object.builder()
                .key("temp/expired.txt")
                .size(50L)
                .lastModified(Instant.parse("2026-01-01T01:00:00Z"))
                .eTag("\"e2\"")
                .build();

        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class)))
                .thenReturn(ListObjectsV2Response.builder()
                        .contents(legacyOldObj, expiredObj)
                        .isTruncated(false)
                        .build());
        when(s3Client.listObjectsV2Paginator(any(ListObjectsV2Request.class)))
                .thenAnswer(inv -> new ListObjectsV2Iterable(s3Client, inv.getArgument(0)));

        S3BlobStore store = createStore(s3Client, presigner, LifecyclePolicy.builder()
                .ttl(Duration.ofMinutes(30))
                .cleanup(CleanupPolicy.defaults())
                .clock(clock)
                .build());

        assertFalse(store.requiresScheduledCleanup());

        // list 不发 headObject 也不按 lastModified 过滤
        List<Blob> listed = StreamSupport.stream(store.list("", ListOptions.withDefault()).spliterator(), false)
                .map(r -> {
                    try {
                        return r.get();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                })
                .toList();
        assertEquals(2, listed.size());
        verify(s3Client, never()).headObject(any(HeadObjectRequest.class));

        // 即使配置了 ttl 和 cleanup.enabled=true，S3 cleanupExpired 也短路返回空报告，绝不扫描或删除
        CleanupReport report = store.cleanupExpired();
        assertEquals(0, report.scannedCount());
        assertEquals(0, report.expiredCount());
        assertEquals(0, report.deletedCount());
        assertEquals(0L, report.reclaimedBytes());
        verify(s3Client, never()).headObject(any(HeadObjectRequest.class));
        verify(s3Client, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void toExpirationDaysRoundsUpToPositiveWholeDays() {
        assertEquals(1, S3BlobStore.toExpirationDays(Duration.ofMillis(1)));
        assertEquals(1, S3BlobStore.toExpirationDays(Duration.ofHours(12)));
        assertEquals(1, S3BlobStore.toExpirationDays(Duration.ofHours(24)));
        assertEquals(2, S3BlobStore.toExpirationDays(Duration.ofDays(1).plusNanos(1)));
        assertEquals(2, S3BlobStore.toExpirationDays(Duration.ofHours(36)));
        assertEquals(7, S3BlobStore.toExpirationDays(Duration.ofDays(7)));
    }

    @Test
    void normalizeBasePrefixAndRejectsUnsafePaths() {
        assertEquals("", S3BlobStore.normalizeBasePrefix(null));
        assertEquals("", S3BlobStore.normalizeBasePrefix(""));
        assertEquals("", S3BlobStore.normalizeBasePrefix("  /  "));
        assertEquals("temp/", S3BlobStore.normalizeBasePrefix("temp"));
        assertEquals("temp/", S3BlobStore.normalizeBasePrefix("/temp/"));
        assertEquals("app/temp/", S3BlobStore.normalizeBasePrefix("/app//temp/"));
        assertThrows(IllegalArgumentException.class, () -> S3BlobStore.normalizeBasePrefix("../escape"));
        assertThrows(IllegalArgumentException.class, () -> S3BlobStore.normalizeBasePrefix("a/../b"));
        assertThrows(IllegalArgumentException.class, () -> S3BlobStore.normalizeBasePrefix("a\\b"));
    }

    @Test
    void lifecycleSyncDisabledByDefaultDoesNotCallBucketLifecycleApis() {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);

        S3BlobStore store = createStore(s3Client, presigner, LifecyclePolicy.builder()
                .ttl(Duration.ofDays(3))
                .build());

        assertFalse(store.getLifecyclePolicy().getCleanup().isEnabled());
        assertFalse(store.requiresScheduledCleanup());
        verify(s3Client, never()).getBucketLifecycleConfiguration(any(GetBucketLifecycleConfigurationRequest.class));
        verify(s3Client, never()).putBucketLifecycleConfiguration(any(PutBucketLifecycleConfigurationRequest.class));
    }

    @Test
    void syncBucketLifecycleRuleCreatesRuleOnNotFoundAndUsesPrefix() {
        // Case 1: AWS / MinIO NoSuchLifecycleConfiguration + 实例前缀 temp/ + 12h -> 1 天
        S3Client awsClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(awsClient.getBucketLifecycleConfiguration(any(GetBucketLifecycleConfigurationRequest.class)))
                .thenThrow(S3Exception.builder()
                        .statusCode(404)
                        .awsErrorDetails(AwsErrorDetails.builder()
                                .errorCode("NoSuchLifecycleConfiguration")
                                .errorMessage("The lifecycle configuration does not exist")
                                .build())
                        .build());

        S3BlobStore prefixedStore = new S3BlobStore(
                "temp-files", "https://s3.example.com", "shared-bucket", "temp",
                awsClient, presigner, "ak", "sk", "us-east-1");
        prefixedStore.configureLifecycle(LifecyclePolicy.builder()
                .ttl(Duration.ofHours(12))
                .cleanup(CleanupPolicy.defaults())
                .build());

        ArgumentCaptor<PutBucketLifecycleConfigurationRequest> putCaptor =
                ArgumentCaptor.forClass(PutBucketLifecycleConfigurationRequest.class);
        verify(awsClient).putBucketLifecycleConfiguration(putCaptor.capture());
        List<LifecycleRule> rules = putCaptor.getValue().lifecycleConfiguration().rules();
        assertEquals(1, rules.size());
        LifecycleRule rule = rules.get(0);
        assertEquals("polystash-lifecycle-temp-files", rule.id());
        assertEquals(ExpirationStatus.ENABLED, rule.status());
        assertEquals("temp/", rule.filter().prefix());
        assertEquals(1, rule.expiration().days());
        assertNull(rule.expiration().expiredObjectDeleteMarker());

        // Case 2: Aliyun OSS NoSuchLifecycle + 无前缀 + 36h -> 2 天
        S3Client ossClient = mock(S3Client.class);
        when(ossClient.getBucketLifecycleConfiguration(any(GetBucketLifecycleConfigurationRequest.class)))
                .thenThrow(S3Exception.builder()
                        .statusCode(404)
                        .awsErrorDetails(AwsErrorDetails.builder()
                                .errorCode("NoSuchLifecycle")
                                .errorMessage("No lifecycle rule")
                                .build())
                        .build());

        S3BlobStore rootStore = createStore(ossClient, presigner, LifecyclePolicy.builder()
                .ttl(Duration.ofHours(36))
                .cleanup(CleanupPolicy.defaults())
                .build());

        ArgumentCaptor<PutBucketLifecycleConfigurationRequest> ossPutCaptor =
                ArgumentCaptor.forClass(PutBucketLifecycleConfigurationRequest.class);
        verify(ossClient).putBucketLifecycleConfiguration(ossPutCaptor.capture());
        LifecycleRule ossRule = ossPutCaptor.getValue().lifecycleConfiguration().rules().get(0);
        assertEquals("polystash-lifecycle-s3-test", ossRule.id());
        assertEquals("", ossRule.filter().prefix());
        assertEquals(2, ossRule.expiration().days());
        assertEquals("", rootStore.getPrefix());
    }

    @Test
    void syncBucketLifecycleRulePreservesOtherRulesAndSkipsWhenEquivalent() {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);

        LifecycleRule externalRule = LifecycleRule.builder()
                .id("ops-archive-logs")
                .status(ExpirationStatus.ENABLED)
                .filter(LifecycleRuleFilter.builder().prefix("logs/").build())
                .expiration(LifecycleExpiration.builder().days(90).build())
                .build();
        LifecycleRule staleManagedRule = LifecycleRule.builder()
                .id("polystash-lifecycle-s3-test")
                .status(ExpirationStatus.ENABLED)
                .filter(LifecycleRuleFilter.builder().prefix("temp/").build())
                .expiration(LifecycleExpiration.builder().days(1).build())
                .build();

        when(s3Client.getBucketLifecycleConfiguration(any(GetBucketLifecycleConfigurationRequest.class)))
                .thenReturn(GetBucketLifecycleConfigurationResponse.builder()
                        .rules(externalRule, staleManagedRule)
                        .build());

        S3BlobStore store = new S3BlobStore(
                "s3-test", "https://s3.example.com", "shared-bucket", "temp/",
                s3Client, presigner, "ak", "sk", "us-east-1");
        store.configureLifecycle(LifecyclePolicy.builder()
                .ttl(Duration.ofDays(5))
                .cleanup(CleanupPolicy.defaults())
                .build());

        ArgumentCaptor<PutBucketLifecycleConfigurationRequest> putCaptor =
                ArgumentCaptor.forClass(PutBucketLifecycleConfigurationRequest.class);
        verify(s3Client, times(1)).putBucketLifecycleConfiguration(putCaptor.capture());
        List<LifecycleRule> merged = putCaptor.getValue().lifecycleConfiguration().rules();
        assertEquals(2, merged.size());
        assertEquals("ops-archive-logs", merged.get(0).id());
        assertEquals(90, merged.get(0).expiration().days());
        assertEquals("polystash-lifecycle-s3-test", merged.get(1).id());
        assertEquals(5, merged.get(1).expiration().days());
        assertEquals("temp/", merged.get(1).filter().prefix());

        // 幂等校验：再次同步且远端已是等价规则时，不再触发 Put
        when(s3Client.getBucketLifecycleConfiguration(any(GetBucketLifecycleConfigurationRequest.class)))
                .thenReturn(GetBucketLifecycleConfigurationResponse.builder()
                        .rules(merged)
                        .build());
        assertTrue(store.syncBucketLifecycleRule());
        verify(s3Client, times(1)).putBucketLifecycleConfiguration(any(PutBucketLifecycleConfigurationRequest.class));
    }

    @Test
    void syncBucketLifecycleRuleHandlesGetAndPutFailuresGracefully() {
        S3Presigner presigner = mock(S3Presigner.class);

        // 1. Get 返回 403 AccessDenied：记录 ERROR，不调用 Put，不抛异常
        S3Client forbiddenClient = mock(S3Client.class);
        when(forbiddenClient.getBucketLifecycleConfiguration(any(GetBucketLifecycleConfigurationRequest.class)))
                .thenThrow(S3Exception.builder()
                        .statusCode(403)
                        .awsErrorDetails(AwsErrorDetails.builder()
                                .errorCode("AccessDenied")
                                .errorMessage("Access Denied")
                                .build())
                        .build());
        S3BlobStore forbiddenStore = createStore(forbiddenClient, presigner, LifecyclePolicy.builder()
                .ttl(Duration.ofDays(1))
                .cleanup(CleanupPolicy.defaults())
                .build());
        assertFalse(forbiddenStore.syncBucketLifecycleRule());
        verify(forbiddenClient, never()).putBucketLifecycleConfiguration(any(PutBucketLifecycleConfigurationRequest.class));

        // 2. Get 返回 404 NoSuchBucket：不能当作无规则继续 Put
        S3Client noBucketClient = mock(S3Client.class);
        when(noBucketClient.getBucketLifecycleConfiguration(any(GetBucketLifecycleConfigurationRequest.class)))
                .thenThrow(S3Exception.builder()
                        .statusCode(404)
                        .awsErrorDetails(AwsErrorDetails.builder()
                                .errorCode("NoSuchBucket")
                                .errorMessage("The specified bucket does not exist")
                                .build())
                        .build());
        S3BlobStore noBucketStore = createStore(noBucketClient, presigner, LifecyclePolicy.builder()
                .ttl(Duration.ofDays(1))
                .cleanup(CleanupPolicy.defaults())
                .build());
        assertFalse(noBucketStore.syncBucketLifecycleRule());
        verify(noBucketClient, never()).putBucketLifecycleConfiguration(any(PutBucketLifecycleConfigurationRequest.class));

        // 3. Get 成功但 Put 返回 501 NotImplemented（如 Cloudflare R2）：记录 ERROR，不抛异常
        S3Client r2Client = mock(S3Client.class);
        when(r2Client.getBucketLifecycleConfiguration(any(GetBucketLifecycleConfigurationRequest.class)))
                .thenReturn(GetBucketLifecycleConfigurationResponse.builder().build());
        when(r2Client.putBucketLifecycleConfiguration(any(PutBucketLifecycleConfigurationRequest.class)))
                .thenThrow(S3Exception.builder()
                        .statusCode(501)
                        .awsErrorDetails(AwsErrorDetails.builder()
                                .errorCode("NotImplemented")
                                .errorMessage("PutBucketLifecycleConfiguration is not implemented")
                                .build())
                        .build());
        S3BlobStore r2Store = createStore(r2Client, presigner, LifecyclePolicy.builder()
                .ttl(Duration.ofDays(1))
                .cleanup(CleanupPolicy.defaults())
                .build());
        assertFalse(r2Store.syncBucketLifecycleRule());
    }

    @Test
    void instancePrefixTransparentlyMapsAllS3Operations() throws Exception {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);

        when(s3Client.headObject(any(HeadObjectRequest.class)))
                // put -> statRaw("docs/hello.txt")
                .thenReturn(HeadObjectResponse.builder()
                        .contentLength(5L)
                        .contentType("text/plain")
                        .eTag("\"e1\"")
                        .lastModified(Instant.parse("2026-01-01T00:00:00Z"))
                        .metadata(Map.of())
                        .build())
                // move -> stat("docs/hello.txt")
                .thenReturn(HeadObjectResponse.builder()
                        .contentLength(5L)
                        .contentType("text/plain")
                        .contentDisposition("attachment; filename=\"hello.txt\"")
                        .lastModified(Instant.parse("2026-01-01T00:00:00Z"))
                        .metadata(Map.of())
                        .build())
                // move -> exist(target)
                .thenThrow(NoSuchKeyException.builder().message("404").build())
                // move -> statRaw(target)
                .thenReturn(HeadObjectResponse.builder()
                        .contentLength(5L)
                        .contentType("text/plain")
                        .lastModified(Instant.parse("2026-01-01T00:00:00Z"))
                        .metadata(Map.of())
                        .build());

        S3BlobStore store = new S3BlobStore(
                "prefixed", "https://s3.example.com/", "my-bucket", "/tenant-a/temp/",
                s3Client, presigner, "ak", "sk", "us-east-1");
        assertEquals("tenant-a/temp/", store.getPrefix());

        // 1. put + statRaw
        Blob uploaded = store.put("docs/", "hello.txt",
                new ByteArrayPayload("hello".getBytes(StandardCharsets.UTF_8)),
                Map.of(), "text/plain");
        assertTrue(uploaded.getObjectName().startsWith("docs/"));
        assertFalse(uploaded.getObjectName().startsWith("tenant-a/temp/"));

        ArgumentCaptor<PutObjectRequest> putCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(putCaptor.capture(), any(RequestBody.class));
        assertEquals("tenant-a/temp/" + uploaded.getObjectName(), putCaptor.getValue().key());

        // 2. move：不会重复拼接 prefix
        Blob moved = store.move(uploaded.getObjectName(), "archive/");
        assertTrue(moved.getObjectName().startsWith("archive/"));
        assertFalse(moved.getObjectName().startsWith("tenant-a/temp/"));

        ArgumentCaptor<CopyObjectRequest> copyCaptor = ArgumentCaptor.forClass(CopyObjectRequest.class);
        verify(s3Client).copyObject(copyCaptor.capture());
        assertEquals("tenant-a/temp/" + uploaded.getObjectName(), copyCaptor.getValue().sourceKey());
        assertEquals("tenant-a/temp/" + moved.getObjectName(), copyCaptor.getValue().destinationKey());

        ArgumentCaptor<DeleteObjectRequest> deleteCaptor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3Client).deleteObject(deleteCaptor.capture());
        assertEquals("tenant-a/temp/" + uploaded.getObjectName(), deleteCaptor.getValue().key());

        // 3. list：自动过滤 placeholder 目录本身并剥离实例前缀
        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class)))
                .thenReturn(ListObjectsV2Response.builder()
                        .contents(
                                S3Object.builder().key("tenant-a/temp/").size(0L).build(),
                                S3Object.builder().key("tenant-a/temp/archive/item.txt").size(5L).build())
                        .isTruncated(false)
                        .build());
        when(s3Client.listObjectsV2Paginator(any(ListObjectsV2Request.class)))
                .thenAnswer(inv -> new ListObjectsV2Iterable(s3Client, inv.getArgument(0)));

        List<Blob> listed = StreamSupport.stream(store.list("", ListOptions.withDefault()).spliterator(), false)
                .map(r -> {
                    try {
                        return r.get();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                })
                .toList();
        assertEquals(1, listed.size());
        assertEquals("archive/item.txt", listed.get(0).getObjectName());

        ArgumentCaptor<ListObjectsV2Request> listCaptor = ArgumentCaptor.forClass(ListObjectsV2Request.class);
        verify(s3Client).listObjectsV2(listCaptor.capture());
        assertEquals("tenant-a/temp/", listCaptor.getValue().prefix());

        // 4. presign GET / PUT & POST policy
        PresignedGetObjectRequest presignedGet = mock(PresignedGetObjectRequest.class);
        when(presignedGet.url()).thenReturn(new URL("https://s3.example.com/my-bucket/tenant-a/temp/a.txt?sig=1"));
        when(presigner.presignGetObject(any(GetObjectPresignRequest.class))).thenReturn(presignedGet);
        store.presignObjectUrlToGet("a.txt", Duration.ofMinutes(5));
        ArgumentCaptor<GetObjectPresignRequest> getPresignCaptor =
                ArgumentCaptor.forClass(GetObjectPresignRequest.class);
        verify(presigner).presignGetObject(getPresignCaptor.capture());
        assertEquals("tenant-a/temp/a.txt", getPresignCaptor.getValue().getObjectRequest().key());

        PresignedPutObjectRequest presignedPut = mock(PresignedPutObjectRequest.class);
        when(presignedPut.url()).thenReturn(new URL("https://s3.example.com/my-bucket/tenant-a/temp/b.txt?sig=2"));
        when(presigner.presignPutObject(any(PutObjectPresignRequest.class))).thenReturn(presignedPut);
        store.presignObjectUrlToPut("b.txt", Duration.ofMinutes(5));
        ArgumentCaptor<PutObjectPresignRequest> putPresignCaptor =
                ArgumentCaptor.forClass(PutObjectPresignRequest.class);
        verify(presigner).presignPutObject(putPresignCaptor.capture());
        assertEquals("tenant-a/temp/b.txt", putPresignCaptor.getValue().putObjectRequest().key());

        Map<String, String> postForm = store.getPresignedPostFormData(
                "c.txt", Duration.ofMinutes(5), "text/", 1L, 1024L);
        assertEquals("tenant-a/temp/c.txt", postForm.get("key"));
    }

    static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
