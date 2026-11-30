package cc.ddrpa.dorian.polystash.core.lifecycle;

import java.time.Duration;
import java.time.Instant;

/**
 * 过期清理执行报告。
 *
 * @param blobStoreName  BlobStore 名称
 * @param scannedCount   扫描的对象数量
 * @param expiredCount   发现已过期的对象数量
 * @param deletedCount   成功删除的对象数量
 * @param failedCount    删除或检查失败的对象数量
 * @param reclaimedBytes 回收的字节总数
 * @param truncated      是否因达到单次删除上限（maxDeletesPerRun）而提前截断
 * @param startedAt      清理开始时间
 * @param elapsed        本次清理耗时
 */
public record CleanupReport(
        String blobStoreName,
        long scannedCount,
        long expiredCount,
        long deletedCount,
        long failedCount,
        long reclaimedBytes,
        boolean truncated,
        Instant startedAt,
        Duration elapsed
) {
    public static CleanupReport empty(String blobStoreName, Instant startedAt) {
        return new CleanupReport(blobStoreName, 0, 0, 0, 0, 0, false, startedAt, Duration.ZERO);
    }
}
