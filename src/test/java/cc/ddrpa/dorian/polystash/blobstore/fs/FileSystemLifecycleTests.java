package cc.ddrpa.dorian.polystash.blobstore.fs;

import cc.ddrpa.dorian.polystash.core.blob.Blob;
import cc.ddrpa.dorian.polystash.core.blob.payload.ByteArrayPayload;
import cc.ddrpa.dorian.polystash.core.exception.BlobNotFoundException;
import cc.ddrpa.dorian.polystash.core.exception.GeneralPolyStashException;
import cc.ddrpa.dorian.polystash.core.lifecycle.CleanupPolicy;
import cc.ddrpa.dorian.polystash.core.lifecycle.CleanupReport;
import cc.ddrpa.dorian.polystash.core.lifecycle.LifecyclePolicy;
import cc.ddrpa.dorian.polystash.provider.filesystem.FileSystemBlobStore;
import cc.ddrpa.dorian.polystash.provider.filesystem.FileSystemBlobStoreBuilder;
import cc.ddrpa.dorian.polystash.springboot.autoconfigure.FullBlobStoreProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.*;

class FileSystemLifecycleTests {

    @TempDir
    Path tempDir;

    private FileSystemBlobStore createStore(LifecyclePolicy policy) throws GeneralPolyStashException {
        return (FileSystemBlobStore) new FileSystemBlobStoreBuilder()
                .name("fs-lifecycle-test")
                .properties(new FullBlobStoreProperties("fs").setBaseDir(tempDir.toString()))
                .lifecycle(policy)
                .build();
    }

    @Test
    void ttlLazyExpirationAndListFiltering() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));

        LifecyclePolicy policy = LifecyclePolicy.builder()
                .ttl(Duration.ofMinutes(10))
                .cleanup(CleanupPolicy.defaults())
                .clock(clock)
                .build();

        FileSystemBlobStore store = createStore(policy);

        Blob first = store.put("captcha/", "code.txt",
                new ByteArrayPayload("1234".getBytes(StandardCharsets.UTF_8)),
                Collections.emptyMap(), "text/plain");
        assertEquals(clock.instant().plus(Duration.ofMinutes(10)), first.getExpiresAt());

        clock.advance(Duration.ofMinutes(6));
        Blob second = store.put("docs/", "doc.txt",
                new ByteArrayPayload("doc".getBytes(StandardCharsets.UTF_8)),
                Collections.emptyMap(), "text/plain");
        assertEquals(clock.instant().plus(Duration.ofMinutes(10)), second.getExpiresAt());

        // 再推进 5 分钟（共 11 分钟），first 已过期，second 仍有效
        clock.advance(Duration.ofMinutes(5));

        assertFalse(store.exist(first.getObjectName()));
        assertThrows(BlobNotFoundException.class, () -> store.get(first.getObjectName()));
        assertFalse(Files.exists(tempDir.resolve(first.getObjectName())));

        assertTrue(store.exist(second.getObjectName()));

        // list 不返回已过期对象（这里 second 仍有效，再新增一个即将过期的验证 list 过滤）
        List<Blob> listed = StreamSupport.stream(
                        store.list("", cc.ddrpa.dorian.polystash.core.blobstore.ListOptions.withDefault()).spliterator(),
                        false)
                .map(r -> {
                    try {
                        return r.get();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                })
                .toList();
        assertEquals(1, listed.size());
        assertEquals(second.getObjectName(), listed.get(0).getObjectName());

        // 验证 list 会跳过未触发惰性删除的过期文件
        clock.advance(Duration.ofMinutes(10));
        List<Blob> afterExpire = StreamSupport.stream(
                        store.list("", cc.ddrpa.dorian.polystash.core.blobstore.ListOptions.withDefault()).spliterator(),
                        false)
                .map(r -> {
                    try {
                        return r.get();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                })
                .toList();
        assertTrue(afterExpire.isEmpty());
    }

    @Test
    void legacyObjectsWithoutExpiresMetadataHaveInfiniteTtlAndPutOrReplaceClearsOldMetadata() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        Path legacyFile = tempDir.resolve("legacy/old.txt");
        Files.createDirectories(legacyFile.getParent());
        Files.writeString(legacyFile, "legacy-data");
        Files.setLastModifiedTime(legacyFile, FileTime.from(Instant.parse("2025-01-01T00:00:00Z")));

        FileSystemBlobStore ttlStore = createStore(LifecyclePolicy.builder()
                .ttl(Duration.ofMinutes(5))
                .cleanup(CleanupPolicy.defaults())
                .clock(clock)
                .build());

        // 即使设置了 TTL 且 lastModified 很早，历史无过期元数据的对象仍然永不过期
        assertTrue(ttlStore.exist("legacy/old.txt"));
        Blob legacyStat = ttlStore.stat("legacy/old.txt");
        assertNull(legacyStat.getExpiresAt());
        CleanupReport report = ttlStore.cleanupExpired();
        assertEquals(1, report.scannedCount());
        assertEquals(0, report.expiredCount());
        assertTrue(Files.exists(legacyFile));

        // 写入一个带 TTL 的文件后，切换到无 TTL Store 使用 putOrReplace 覆盖，应清除过期元数据
        Blob temp = ttlStore.put("docs/", "temp.txt",
                new ByteArrayPayload("v1".getBytes(StandardCharsets.UTF_8)),
                Collections.emptyMap(), "text/plain");
        assertNotNull(temp.getExpiresAt());

        FileSystemBlobStore permanentStore = createStore(LifecyclePolicy.disabled());
        Blob replaced = permanentStore.putOrReplace(temp.getObjectName(), "temp.txt",
                new ByteArrayPayload("v2".getBytes(StandardCharsets.UTF_8)),
                Collections.emptyMap(), "text/plain");
        assertNull(replaced.getExpiresAt());

        clock.advance(Duration.ofDays(365));
        assertTrue(ttlStore.exist(temp.getObjectName()));
        assertNull(ttlStore.stat(temp.getObjectName()).getExpiresAt());
    }

    @Test
    void moveRefreshesTtlUsingTargetStorePolicy() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        FileSystemBlobStore ttlStore = createStore(LifecyclePolicy.builder()
                .ttl(Duration.ofMinutes(10))
                .clock(clock)
                .build());

        Blob original = ttlStore.put("temp/", "photo.png",
                new ByteArrayPayload("img".getBytes(StandardCharsets.UTF_8)),
                Collections.emptyMap(), "image/png");
        assertEquals(Instant.parse("2026-01-01T00:10:00Z"), original.getExpiresAt());

        // 推进 6 分钟后同前缀或跨前缀 move，均刷新为 now + ttl
        clock.advance(Duration.ofMinutes(6));
        Blob moved = ttlStore.move(original.getObjectName(), "temp/");
        assertEquals(Instant.parse("2026-01-01T00:16:00Z"), moved.getExpiresAt());
        assertEquals(Instant.parse("2026-01-01T00:16:00Z"), ttlStore.stat(moved.getObjectName()).getExpiresAt());

        // 在无 TTL 的 BlobStore 中 move，应清除过期元数据
        FileSystemBlobStore permanentStore = createStore(LifecyclePolicy.builder().clock(clock).build());
        Blob permanent = permanentStore.move(moved.getObjectName(), "archive/");
        assertNull(permanent.getExpiresAt());
        assertNull(permanentStore.stat(permanent.getObjectName()).getExpiresAt());

        clock.advance(Duration.ofDays(30));
        assertTrue(ttlStore.exist(permanent.getObjectName()));
    }

    @Test
    void cleanupExpiredScansWholeStorePrunesEmptyDirsAndShortCircuitsWhenInactive() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));

        // 未启用生命周期时短路返回空报告
        FileSystemBlobStore inactiveStore = createStore(LifecyclePolicy.disabled());
        inactiveStore.put("keep/", "k.txt",
                new ByteArrayPayload("keep".getBytes(StandardCharsets.UTF_8)),
                Collections.emptyMap(), "text/plain");
        CleanupReport inactiveReport = inactiveStore.cleanupExpired();
        assertEquals(0, inactiveReport.scannedCount());
        assertEquals(0, inactiveReport.deletedCount());

        FileSystemBlobStore store = createStore(LifecyclePolicy.builder()
                .ttl(Duration.ofMinutes(5))
                .cleanup(CleanupPolicy.defaults())
                .clock(clock)
                .build());

        Blob t1 = store.put("temp/2026/01/", "a.txt",
                new ByteArrayPayload("12345".getBytes(StandardCharsets.UTF_8)),
                Collections.emptyMap(), "text/plain");
        Blob t2 = store.put("other/", "b.txt",
                new ByteArrayPayload("12345".getBytes(StandardCharsets.UTF_8)),
                Collections.emptyMap(), "text/plain");

        clock.advance(Duration.ofMinutes(10));
        CleanupReport report = store.cleanupExpired();

        assertEquals(3, report.scannedCount()); // keep/k.txt (无元数据历史文件) + t1 + t2
        assertEquals(2, report.expiredCount());
        assertEquals(2, report.deletedCount());
        assertEquals(10, report.reclaimedBytes());
        assertFalse(report.truncated());

        // 过期文件及空子目录应被清理，但 baseDir 与无元数据历史文件必须保留
        assertFalse(Files.exists(tempDir.resolve(t1.getObjectName())));
        assertFalse(Files.exists(tempDir.resolve(t2.getObjectName())));
        assertFalse(Files.exists(tempDir.resolve("temp/2026/01")));
        assertFalse(Files.exists(tempDir.resolve("temp")));
        assertFalse(Files.exists(tempDir.resolve("other")));
        assertTrue(Files.isDirectory(tempDir));
        assertTrue(store.exist("keep/" + Files.list(tempDir.resolve("keep")).findFirst().orElseThrow().getFileName()));
    }

    static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void advance(Duration delta) {
            current.updateAndGet(t -> t.plus(delta));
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
