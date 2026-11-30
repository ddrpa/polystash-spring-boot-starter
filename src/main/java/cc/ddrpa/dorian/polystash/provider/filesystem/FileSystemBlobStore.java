package cc.ddrpa.dorian.polystash.provider.filesystem;

import cc.ddrpa.dorian.polystash.core.blob.Blob;
import cc.ddrpa.dorian.polystash.core.blob.BlobResult;
import cc.ddrpa.dorian.polystash.core.blob.payload.FilePayload;
import cc.ddrpa.dorian.polystash.core.blob.payload.Payload;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.blobstore.ListOptions;
import cc.ddrpa.dorian.polystash.core.exception.AccessDeniedException;
import cc.ddrpa.dorian.polystash.core.exception.BlobNotFoundException;
import cc.ddrpa.dorian.polystash.core.exception.GeneralPolyStashException;
import cc.ddrpa.dorian.polystash.core.exception.IOErrorOccursException;
import cc.ddrpa.dorian.polystash.core.exception.OperationNotSupportedException;
import cc.ddrpa.dorian.polystash.core.lifecycle.CleanupPolicy;
import cc.ddrpa.dorian.polystash.core.lifecycle.CleanupReport;
import cc.ddrpa.dorian.polystash.core.lifecycle.LifecyclePolicy;
import cc.ddrpa.dorian.polystash.utils.StringPool;
import cc.ddrpa.dorian.polystash.utils.digest.SupportedChecksumAlgorithm;
import cc.ddrpa.dorian.polystash.utils.digest.XXHash64MessageDigest;
import cc.ddrpa.dorian.polystash.utils.filesystem.IAttributeHandler;
import cc.ddrpa.dorian.polystash.utils.filesystem.NOPHandler;
import org.apache.commons.io.input.BoundedInputStream;
import org.apache.commons.lang3.tuple.Pair;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public class FileSystemBlobStore extends BlobStore {

    private static final Logger logger = LoggerFactory.getLogger(FileSystemBlobStore.class);

    private final Path baseDir;
    private final String baseDirAsString;
    private final IAttributeHandler attributeHandler;
    private final Pattern directoryPattern = Pattern.compile("^/");

    protected FileSystemBlobStore(String blobStoreName, Path baseDir, IAttributeHandler attributeHandler) {
        super(new FileSystemBlobStoreContext(blobStoreName, baseDir));
        this.baseDir = baseDir;
        this.baseDirAsString = this.baseDir.toString();
        this.attributeHandler = attributeHandler;
    }

    @Override
    public BlobStore configureLifecycle(LifecyclePolicy policy) {
        super.configureLifecycle(policy);
        if (attributeHandler instanceof NOPHandler && this.lifecyclePolicy.hasTtl()) {
            logger.warn("FileSystemBlobStore '{}' uses NOPHandler (xattr unsupported on '{}') with TTL configured; "
                            + "expiration metadata cannot be persisted and objects will be treated as never expiring.",
                    getBlobStoreName(), baseDir);
        }
        return this;
    }

    /**
     * 生成一个对象名称，通常用于创建新的对象
     */
    protected Pair<Path, String> generateObjectName(String prefix) throws AccessDeniedException, IOErrorOccursException {
        Path targetPath = this.baseDir.resolve(prefix).normalize();
        if (!targetPath.startsWith(this.baseDir)) {
            throw new AccessDeniedException(
                    String.format("Access denied: path '%s' is outside of base directory '%s'", targetPath, this.baseDir));
        }
        if (Files.notExists(targetPath)) {
            try {
                Files.createDirectories(targetPath);
            } catch (IOException e) {
                throw new IOErrorOccursException(
                        String.format("Failed to create directory structure for prefix '%s' at path '%s'", prefix, targetPath),
                        e);
            }
        } else if (!Files.isDirectory(targetPath)) {
            throw new IOErrorOccursException(
                    String.format("Target path '%s' exists but is not a directory. Expected directory for prefix '%s'", targetPath, prefix));
        }
        String randomFilename = UUID.randomUUID().toString();
        Path relativePath = Path.of(prefix).resolve(randomFilename);
        Path absoluteFilePath = targetPath.resolve(randomFilename);
        return Pair.of(absoluteFilePath, normalizeRelativeObjectName(relativePath));
    }

    /**
     * 解构对象名称并确保其父目录存在。
     *
     * @param objectName 应当可以指向磁盘上的具体文件
     */
    protected Pair<Path, String> deconstructObjectName(String objectName) throws AccessDeniedException, IOErrorOccursException {
        Path targetFilePath = this.baseDir.resolve(objectName).normalize();
        if (!targetFilePath.startsWith(this.baseDir)) {
            throw new AccessDeniedException(
                    String.format("Access denied: object '%s' is outside of base directory '%s'", targetFilePath, this.baseDir));
        }
        if (Files.notExists(targetFilePath)) {
            Path parent = targetFilePath.getParent();
            if (Files.notExists(parent)) {
                try {
                    Files.createDirectories(parent);
                } catch (IOException e) {
                    throw new IOErrorOccursException(
                            String.format("Failed to create parent directories for object '%s' at path '%s'", objectName, targetFilePath), e);
                }
            } else if (!Files.isDirectory(parent)) {
                throw new IOErrorOccursException(
                        String.format("Parent path '%s' exists but is not a directory. Expected directory for object '%s'", parent, objectName));
            }
        } else if (!Files.isRegularFile(targetFilePath)) {
            throw new IOErrorOccursException(
                    String.format("Target path '%s' exists but is not a regular file. Expected file for object '%s'", targetFilePath, objectName));
        }
        Path relativePath = Path.of(objectName);
        return Pair.of(targetFilePath, normalizeRelativeObjectName(relativePath));
    }

    /**
     * 检查目标路径
     */
    protected Path objectCheck(String objectName, boolean expectExist) throws AccessDeniedException, IOErrorOccursException, BlobNotFoundException {
        Path targetObjectPath = this.baseDir.resolve(objectName).normalize();
        if (!targetObjectPath.startsWith(this.baseDir)) {
            throw new AccessDeniedException(
                    String.format("Access denied: object path '%s' is outside of base directory '%s'", targetObjectPath, this.baseDir));
        }
        if (expectExist) {
            if (!Files.exists(targetObjectPath) || !Files.isRegularFile(targetObjectPath)) {
                throw new BlobNotFoundException(
                        String.format("Blob not found: object '%s' does not exist or is not a regular file at path '%s'", objectName, targetObjectPath));
            }
        } else {
            if (Files.exists(targetObjectPath)) {
                throw new AccessDeniedException(
                        String.format("Access denied: object '%s' already exists at path '%s'", objectName, targetObjectPath));
            }
            if (Files.notExists(targetObjectPath.getParent())) {
                try {
                    Files.createDirectories(targetObjectPath.getParent());
                } catch (IOException e) {
                    throw new IOErrorOccursException(
                            String.format("Failed to create parent directories for object '%s' at path '%s'", objectName, targetObjectPath), e);
                }
            }
        }
        return targetObjectPath;
    }

    protected String cleanObjectName(Path targetPath) {
        return directoryPattern.matcher(
                        targetPath.toString().replace(baseDirAsString, StringPool.EMPTY))
                .replaceFirst(StringPool.EMPTY)
                .replace("\\", "/");
    }

    private String normalizeRelativeObjectName(Path relativePath) {
        String raw = relativePath.toString().replace("\\", "/");
        return directoryPattern.matcher(raw).replaceFirst(StringPool.EMPTY);
    }

    @Override
    public Iterable<BlobResult> list(String prefix, ListOptions listOptions) throws GeneralPolyStashException {
        Path targetPath = baseDir.resolve(prefix).normalize();
        if (!targetPath.startsWith(this.baseDir)) {
            throw new AccessDeniedException(
                    String.format("Access denied: list path '%s' is outside of base directory '%s'", targetPath, this.baseDir));
        }
        if (!Files.isDirectory(targetPath)) {
            throw new OperationNotSupportedException(String.format(
                    "List operation failed: path '%s' is not a directory, cannot list objects. Base directory: '%s'", prefix, this.baseDir));
        }

        List<Blob> blobs = new ArrayList<>();
        try (Stream<Path> filesWalkStream = listOptions.recursive()
                ? Files.walk(targetPath, Integer.MAX_VALUE)
                : Files.walk(targetPath, 1)) {
            for (Path filePath : filesWalkStream
                    .filter(Files::isRegularFile)
                    .toList()) {
                String objectName = cleanObjectName(filePath);
                Blob blob = readBlob(filePath, objectName, false);
                if (lifecyclePolicy.isExpired(blob.getExpiresAt())) {
                    continue;
                }
                blobs.add(blob);
            }
        } catch (IOException e) {
            throw new IOErrorOccursException(
                    String.format("IO error occurred while walking through directory '%s' at path '%s'. Recursive: %s",
                            prefix, targetPath, listOptions.recursive()),
                    e);
        }

        return () -> new Iterator<>() {
            private final Iterator<Blob> blobIterator = blobs.iterator();

            @Override
            public boolean hasNext() {
                return blobIterator.hasNext();
            }

            @Override
            public BlobResult next() {
                return new BlobResult(blobIterator.next());
            }
        };
    }

    @Override
    public Blob get(String objectName) throws GeneralPolyStashException {
        Path filePath = objectCheck(objectName, true);
        String cleanName = cleanObjectName(filePath);
        return loadActiveBlob(filePath, cleanName, true);
    }

    @Override
    public Blob put(String prefix, String readableName, Payload<?> payload, Map<String, String> userDefinedAttributes, String contentType) throws GeneralPolyStashException {
        Pair<Path, String> pair = generateObjectName(prefix);
        Path targetFilePath = pair.getLeft();
        String objectName = pair.getRight();
        return save(targetFilePath, objectName, readableName, payload, userDefinedAttributes, contentType);
    }

    @Override
    public Blob putOrReplace(String objectName, String readableName, Payload<?> payload, Map<String, String> userDefinedAttributes, String contentType) throws GeneralPolyStashException {
        Pair<Path, String> pair = deconstructObjectName(objectName);
        Path targetFilePath = pair.getLeft();
        String normalizedName = pair.getRight();
        return save(targetFilePath, normalizedName, readableName, payload, userDefinedAttributes, contentType);
    }

    protected Blob save(Path targetFilePath, String objectName, String readableName, Payload<?> payload, Map<String, String> userDefinedAttributes, String contentType) throws GeneralPolyStashException {
        long contentLength;
        byte[] digest;
        Instant expiresAt = lifecyclePolicy.calculateExpiresAt();
        if (expiresAt != null && attributeHandler instanceof NOPHandler) {
            logger.warn("Writing object '{}' with expiration {} on FileSystemBlobStore '{}' using NOPHandler; expiration metadata will not persist.",
                    objectName, expiresAt, getBlobStoreName());
        }

        Blob blob = new Blob()
                .setObjectName(objectName)
                .setLastModified(lifecyclePolicy.getClock().instant())
                .setReadableName(readableName)
                .setContentType(contentType)
                .setExpiresAt(expiresAt)
                .setRepeatable(true);

        MessageDigest messageDigest = new XXHash64MessageDigest();
        try (BoundedInputStream boundedInputStream = BoundedInputStream.builder()
                .setInputStream(payload.stream())
                .setPropagateClose(true)
                .get();
             DigestInputStream digestInputStream = new DigestInputStream(boundedInputStream, messageDigest);
             FileOutputStream fos = new FileOutputStream(targetFilePath.toFile())) {
            contentLength = digestInputStream.transferTo(fos);
            digest = messageDigest.digest();
        } catch (IOException e) {
            throw new IOErrorOccursException(
                    String.format("Failed to write blob data to file '%s' at path '%s'",
                            objectName, targetFilePath), e);
        }

        String digestAsHexString = HexFormat.of().formatHex(digest);
        blob.setLength(contentLength)
                .setETag(digestAsHexString)
                .setChecksum(digestAsHexString)
                .setChecksumAlgorithm(SupportedChecksumAlgorithm.ALG_XXHASH_64);
        if (userDefinedAttributes != null && !userDefinedAttributes.isEmpty()) {
            attributeHandler.writeUserDefinedAttributes(targetFilePath, userDefinedAttributes);
            blob.setUserDefinedAttributes(userDefinedAttributes);
        }

        Map<String, String> metadataAttributes = new HashMap<>();
        metadataAttributes.put(IAttributeHandler.ATTR_ETAG, digestAsHexString);
        metadataAttributes.put(IAttributeHandler.ATTR_CHECKSUM, digestAsHexString);
        metadataAttributes.put(IAttributeHandler.ATTR_CHECKSUM_ALGORITHM, SupportedChecksumAlgorithm.ALG_XXHASH_64);
        metadataAttributes.put(IAttributeHandler.ATTR_READABLE_FILENAME, readableName);
        metadataAttributes.put(IAttributeHandler.ATTR_CONTENT_TYPE, contentType);
        if (expiresAt != null) {
            metadataAttributes.put(IAttributeHandler.ATTR_EXPIRES_AT, String.valueOf(expiresAt.toEpochMilli()));
        } else {
            attributeHandler.removeMetadataAttribute(targetFilePath, IAttributeHandler.ATTR_EXPIRES_AT);
        }
        attributeHandler.writeMetadataAttributes(targetFilePath, metadataAttributes);
        return blob;
    }

    @Override
    public Blob stat(String objectName) throws GeneralPolyStashException {
        Path filePath = objectCheck(objectName, true);
        String cleanName = cleanObjectName(filePath);
        return loadActiveBlob(filePath, cleanName, false);
    }

    @Override
    public boolean exist(String objectName) throws GeneralPolyStashException {
        try {
            Path filePath = objectCheck(objectName, true);
            String cleanName = cleanObjectName(filePath);
            loadActiveBlob(filePath, cleanName, false);
            return true;
        } catch (BlobNotFoundException e) {
            return false;
        }
    }

    @Override
    public void remove(String objectName, boolean silent) throws GeneralPolyStashException {
        Path targetPath;
        try {
            targetPath = objectCheck(objectName, true);
        } catch (BlobNotFoundException e) {
            return;
        } catch (Exception ex) {
            if (!silent) {
                throw ex;
            }
            return;
        }
        try {
            Files.deleteIfExists(targetPath);
        } catch (IOException e) {
            if (!silent) {
                throw new IOErrorOccursException(
                        String.format("Failed to delete blob file '%s' at path '%s'", objectName, targetPath),
                        e);
            }
        }
    }

    @Override
    public Blob move(String sourceObjectName, String targetPrefix) throws GeneralPolyStashException {
        Path sourcePath = objectCheck(sourceObjectName, true);
        String cleanSourceName = cleanObjectName(sourcePath);
        // 校验源对象存在且未过期
        loadActiveBlob(sourcePath, cleanSourceName, false);

        Pair<Path, String> targetPair = generateObjectName(targetPrefix);
        Path targetPath = targetPair.getLeft();
        String targetObjectName = targetPair.getRight();

        Map<String, String> metadataAttributes = new HashMap<>(attributeHandler.readMetadataAttributes(sourcePath));
        Map<String, String> userDefinedAttributes = attributeHandler.readUserDefinedAttributes(sourcePath);

        Instant newExpiresAt = lifecyclePolicy.calculateExpiresAt();
        if (newExpiresAt != null) {
            metadataAttributes.put(IAttributeHandler.ATTR_EXPIRES_AT, String.valueOf(newExpiresAt.toEpochMilli()));
        } else {
            metadataAttributes.remove(IAttributeHandler.ATTR_EXPIRES_AT);
        }

        try {
            Files.move(sourcePath, targetPath);
        } catch (FileAlreadyExistsException e) {
            throw new AccessDeniedException(
                    String.format("Failed to move object '%s': target object '%s' already exists",
                            sourceObjectName, targetObjectName), e);
        } catch (IOException e) {
            throw new IOErrorOccursException(
                    String.format("Failed to move object '%s' to target object '%s'",
                            sourceObjectName, targetObjectName), e);
        }

        if (!metadataAttributes.isEmpty()) {
            attributeHandler.writeMetadataAttributes(targetPath, metadataAttributes);
        }
        if (newExpiresAt == null) {
            attributeHandler.removeMetadataAttribute(targetPath, IAttributeHandler.ATTR_EXPIRES_AT);
        }
        if (!userDefinedAttributes.isEmpty()) {
            attributeHandler.writeUserDefinedAttributes(targetPath, userDefinedAttributes);
        }

        return readBlob(targetPath, targetObjectName, false).setExpiresAt(newExpiresAt);
    }

    @Override
    public CleanupReport cleanupExpired() throws GeneralPolyStashException {
        Instant startedAt = lifecyclePolicy.getClock().instant();
        if (!lifecyclePolicy.isActive()) {
            return CleanupReport.empty(getBlobStoreName(), startedAt);
        }
        if (!cleanupRunning.compareAndSet(false, true)) {
            return CleanupReport.empty(getBlobStoreName(), startedAt);
        }
        int maxDeletes = CleanupPolicy.DEFAULT_MAX_DELETES_PER_RUN;
        long scanned = 0;
        long expired = 0;
        long deleted = 0;
        long failed = 0;
        long reclaimed = 0;
        boolean truncated = false;
        Set<Path> candidateDirsForPruning = new HashSet<>();

        try {
            if (Files.exists(baseDir) && Files.isDirectory(baseDir)) {
                List<Path> filesInRoot = null;
                try (Stream<Path> walk = Files.walk(baseDir)) {
                    filesInRoot = walk.filter(Files::isRegularFile).toList();
                } catch (IOException e) {
                    failed++;
                }

                if (filesInRoot != null) {
                    for (Path filePath : filesInRoot) {
                        scanned++;
                        String objectName = cleanObjectName(filePath);
                        Blob blob = readBlob(filePath, objectName, false);
                        if (lifecyclePolicy.isExpired(blob.getExpiresAt())) {
                            expired++;
                            if (maxDeletes > 0 && deleted >= maxDeletes) {
                                truncated = true;
                                break;
                            }
                            long size = Math.max(0L, blob.getLength());
                            try {
                                if (Files.deleteIfExists(filePath)) {
                                    deleted++;
                                    reclaimed += size;
                                    if (filePath.getParent() != null) {
                                        candidateDirsForPruning.add(filePath.getParent());
                                    }
                                }
                            } catch (IOException e) {
                                failed++;
                            }
                        }
                    }
                }
            }

            if (!candidateDirsForPruning.isEmpty()) {
                pruneEmptyDirectories(candidateDirsForPruning);
            }

            CleanupReport report = new CleanupReport(
                    getBlobStoreName(),
                    scanned,
                    expired,
                    deleted,
                    failed,
                    reclaimed,
                    truncated,
                    startedAt,
                    Duration.between(startedAt, lifecyclePolicy.getClock().instant()));
            return report;
        } finally {
            cleanupRunning.set(false);
        }
    }

    @Override
    public Object _raw() {
        throw new UnsupportedOperationException("Raw blob store access is not supported in FileSystemBlobStore implementation.");
    }

    private Blob loadActiveBlob(Path filePath, String objectName, boolean acquirePayload) throws BlobNotFoundException {
        Blob blob = readBlob(filePath, objectName, acquirePayload);
        if (lifecyclePolicy.isExpired(blob.getExpiresAt())) {
            deleteSilently(filePath);
            throw new BlobNotFoundException(
                    String.format("Blob '%s' has expired at '%s'", objectName, blob.getExpiresAt()));
        }
        return blob;
    }

    private Blob readBlob(Path filePath, String objectName, boolean acquirePayload) {
        Map<String, String> metadata = attributeHandler.readMetadataAttributes(filePath);
        Map<String, String> userDefinedAttributes = attributeHandler.readUserDefinedAttributes(filePath);
        File file = filePath.toFile();
        Instant lastModified = Instant.ofEpochMilli(file.lastModified());
        Instant expiresAt = IAttributeHandler.parseExpiresAt(metadata).orElse(null);

        Blob blob = new Blob()
                .setObjectName(objectName)
                .setRepeatable(true)
                .setLastModified(lastModified)
                .setLength(file.length())
                .setExpiresAt(expiresAt)
                .setETag(IAttributeHandler.parseETag(metadata).orElse(null))
                .setReadableName(IAttributeHandler.parseReadableFilename(metadata).orElse(null))
                .setContentType(IAttributeHandler.parseContentType(metadata).orElse(null))
                .setChecksum(IAttributeHandler.parseChecksum(metadata).orElse(null))
                .setChecksumAlgorithm(IAttributeHandler.parseChecksumAlgorithm(metadata).orElse(null))
                .setUserDefinedAttributes(userDefinedAttributes);
        if (acquirePayload) {
            blob.setPayload(new FilePayload(file));
        }
        return blob;
    }

    private void pruneEmptyDirectories(Set<Path> candidateDirs) {
        List<Path> sortedByDepthDesc = candidateDirs.stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingInt(Path::getNameCount).reversed())
                .toList();
        for (Path startDir : sortedByDepthDesc) {
            Path current = startDir.normalize();
            while (current != null && current.startsWith(baseDir) && !current.equals(baseDir)) {
                if (!Files.isDirectory(current)) {
                    current = current.getParent();
                    continue;
                }
                try (Stream<Path> entries = Files.list(current)) {
                    if (entries.findAny().isPresent()) {
                        break;
                    }
                    Files.deleteIfExists(current);
                    current = current.getParent();
                } catch (IOException ignored) {
                    break;
                }
            }
        }
    }

    private static void deleteSilently(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }
}
