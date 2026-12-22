# PolyStash Spring Boot Starter

**PolyStash** 是一个为 Spring Boot 项目提供统一对象存储抽象层的 Starter，支持**本地文件系统**与 **S3 兼容对象存储**（AWS S3、MinIO、阿里云 OSS 等）。只需修改配置，即可在不同环境与多个业务存储之间无缝切换，无需改动业务代码。

## 核心特性

- **统一存储接口**：屏蔽底层文件系统与 S3 协议差异，提供一致的 `put` / `get` / `stat` / `list` / `move` / `remove` / `exist` API
- **环境隔离与多存储管理**：通过具名 `BlobStore` 轻松实现本地开发用文件系统、生产用 S3，或同一应用内按业务拆分多个存储实例
- **基于 AWS SDK for Java v2**：完整兼容 AWS S3、MinIO、阿里云 OSS 等对象存储，支持 `prefix` 桶内隔离、context-path 端点、分片上传、预签名 URL 与 POST 直传
- **生命周期管理（TTL 与过期清理）**：为任意存储实例配置独立 TTL，本地文件系统内置定时/手动清理与惰性删除，S3 支持逻辑过期与可选的 Bucket Lifecycle Rule 同步
- **开箱即用且易于扩展**：零配置自动回退到本地 `default` 文件系统存储；支持通过 `BlobStoreBuilder` 扩展自定义后端、通过 `IAttributeHandler` 自定义本地元数据存储

## 快速开始

### 环境要求

- Java 17+
- Spring Boot 3.x（基于 Spring Boot 3.5.16 构建）

### 1. 添加依赖

在 `pom.xml` 中引入：

```xml
<dependency>
    <groupId>cc.ddrpa.dorian.polystash</groupId>
    <artifactId>polystash-spring-boot-starter</artifactId>
    <version>1.2.0</version>
</dependency>
```

### 2. 配置存储实例

在 `application.yml` 中声明具名 `BlobStore`：

```yaml
polystash:
  blobstore:
    files:
      builder: fs
      baseDir: ./data/files
    attachments:
      builder: s3
      endpoint: https://minio.example.com:9000
      bucket: my-bucket
      accessKey: ${MINIO_ACCESS_KEY}
      secretKey: ${MINIO_SECRET_KEY}
```

### 3. 注入并使用

通过 `BlobStoreHolder` 按名称获取 `BlobStore` 实例：

```java
@Service
public class FileService {

    private final BlobStore filesStore;

    public FileService(BlobStoreHolder holder) {
        this.filesStore = holder.getBlobStore("files");
    }

    public String upload(byte[] data, String filename) throws GeneralPolyStashException {
        Blob blob = filesStore.put(
            "uploads/",
            filename,
            new ByteArrayPayload(data),
            Map.of("source", "web"),
            "application/octet-stream"
        );
        return blob.getObjectName();
    }

    public InputStream download(String objectName) throws GeneralPolyStashException {
        return filesStore.get(objectName).getPayload().stream();
    }
}
```

## 架构与核心概念

```mermaid
flowchart TB
    App["Application"]
    Holder["BlobStoreHolder"]
    Lifecycle["BlobStoreLifecycleManager"]
    BS["BlobStore（统一存储抽象）"]
    FS["FileSystemBlobStore（本地文件系统）"]
    S3["S3BlobStore（AWS SDK v2 / S3 兼容）"]

    App --> Holder
    App --> Lifecycle
    Holder --> BS
    Lifecycle --> BS
    BS --> FS
    BS --> S3
```

### 核心组件

| 组件 | 职责 |
|------|------|
| `BlobStore` | 存储操作抽象类，定义 `put` / `get` / `stat` / `list` / `move` / `remove` / `exist` / `cleanupExpired` 等方法 |
| `Blob` | 存储对象的元数据和内容载体 |
| `Payload` | 数据载荷抽象，封装字节数组、文件、流及 `MultipartFile` 等输入 |
| `BlobStoreHolder` | 管理所有具名 `BlobStore` 实例的容器 |
| `BlobStoreBuilder` | 构建器接口，用于创建并校验 `BlobStore` 实例 |
| `BlobStoreLifecycleManager` | 管理过期定时清理调度与手动触发清理 |

### 对象命名

存储对象使用 `objectName` 作为唯一标识：

- **S3 存储**：相对于实例级 `prefix`（若配置）的 S3 对象 Key
- **文件系统**：相对于 `baseDir` 的路径

调用 `put()` 方法时，系统会在指定的 `prefix` 下自动生成 UUID 作为 `objectName`。如需指定名称，请使用 `putOrReplace()` 方法。

## 配置参考

### 多存储与环境切换

按环境切换存储后端时，保持同一实例名，只修改 `builder` 与对应属性即可：

```yaml
# application-local.yml
polystash:
  blobstore:
    files:
      builder: fs
      baseDir: ./data/blobstore

# application-prod.yml
polystash:
  blobstore:
    files:
      builder: s3
      endpoint: https://oss-cn-hangzhou.aliyuncs.com
      bucket: my-bucket
      accessKey: ${OSS_ACCESS_KEY}
      secretKey: ${OSS_SECRET_KEY}
```

### 文件系统存储配置

| 属性 | 必填 | 默认值 | 说明 |
|------|------|--------|------|
| `builder` | 是 | - | 固定值 `fs` |
| `baseDir` | 是 | - | 存储根目录路径，支持相对路径和绝对路径 |
| `lifecycle` | 否 | - | 生命周期配置（参见[生命周期管理](#生命周期管理)） |

### S3 存储配置

| 属性 | 必填 | 默认值 | 说明 |
|------|------|--------|------|
| `builder` | 是 | - | 固定值 `s3` |
| `endpoint` | 是 | - | 服务端点 URL，如 `https://s3.amazonaws.com` 或 `https://minio.example.com:9000` |
| `bucket` | 是 | - | 存储桶名称 |
| `prefix` | 否 | 空（整桶） | 实例级对象键前缀（如 `temp/`）；多个 `BlobStore` 共享同一 Bucket 时可用于目录隔离，对业务透明且会同步作为 S3 Lifecycle Rule 的匹配前缀 |
| `accessKey` | 是 | - | 访问密钥 ID |
| `secretKey` | 是 | - | 访问密钥 |
| `region` | 否 | `us-east-1` | 区域 |
| `pathStyleAccess` | 否 | `true` | 是否使用 path-style 访问（`https://host/bucket/key`）；endpoint 含 context-path 时强制 `true`；访问 AWS S3 且需要 virtual-hosted 风格时可设为 `false` |
| `lifecycle` | 否 | - | 生命周期配置（参见[生命周期管理](#生命周期管理)） |

#### 共享同一个 Bucket 的多实例隔离

等价于本地磁盘不同的 `baseDir`：

```yaml
polystash:
  blobstore:
    avatars:
      builder: s3
      endpoint: https://minio.example.com:9000
      bucket: app-bucket
      prefix: avatars/
      accessKey: ${S3_ACCESS_KEY}
      secretKey: ${S3_SECRET_KEY}
    temp-files:
      builder: s3
      endpoint: https://minio.example.com:9000
      bucket: app-bucket
      prefix: temp/
      accessKey: ${S3_ACCESS_KEY}
      secretKey: ${S3_SECRET_KEY}
      lifecycle:
        ttl: 24h
```

#### 带 context-path 的端点

不要将 bucket 写入 `endpoint`：

```yaml
polystash:
  blobstore:
    gateway-s3:
      builder: s3
      endpoint: https://example.net/context-path
      bucket: my-bucket
      accessKey: ${S3_ACCESS_KEY}
      secretKey: ${S3_SECRET_KEY}
      pathStyleAccess: true
```

### 默认配置

未配置任何 `BlobStore` 时，系统自动创建一个名为 `default` 的文件系统存储，路径为工作目录下的 `blobstore` 目录，可通过 `holder.getBlobStore("default")` 获取。

## 使用指南

### 注入 BlobStoreHolder（推荐）

PolyStash **不会**将各个 `BlobStore` 注册为独立 Spring Bean，也没有 primary / 非 primary 之分。所有实例均为具名实例，名称即 `polystash.blobstore.<name>` 的 key，请注入 `BlobStoreHolder` 后按名获取：

```java
@Service
public class FileService {

    private final BlobStore filesStore;
    private final BlobStore attachmentStore;

    public FileService(BlobStoreHolder holder) {
        // 名称与配置中 polystash.blobstore.<name> 的 key 一致
        this.filesStore = holder.getBlobStore("files");
        this.attachmentStore = holder.getBlobStore("attachments");
    }
}
```

### 存储文件

```java
// 使用 MultipartFile
public String saveUpload(MultipartFile file) throws GeneralPolyStashException {
    Blob blob = blobStore.put(
        "uploads/",                              // 前缀路径
        file.getOriginalFilename(),              // 可读文件名
        new MultipartFilePayload(file),          // 数据载荷
        Map.of("uploader", "user123"),           // 自定义属性
        file.getContentType()                    // MIME 类型
    );
    return blob.getObjectName();
}

// 使用字节数组
public String saveBytes(byte[] data, String filename) throws GeneralPolyStashException {
    Blob blob = blobStore.put(
        "data/",
        filename,
        new ByteArrayPayload(data),
        Collections.emptyMap(),
        "application/octet-stream"
    );
    return blob.getObjectName();
}
```

### 指定对象名称存储

```java
public void saveWithName(String objectName, byte[] data) throws GeneralPolyStashException {
    blobStore.putOrReplace(
        objectName,                              // 指定的对象名称
        "config.json",
        new ByteArrayPayload(data),
        Collections.emptyMap(),
        "application/json"
    );
}
```

### 读取文件与元数据

```java
public InputStream getFile(String objectName) throws GeneralPolyStashException {
    Blob blob = blobStore.get(objectName);
    return blob.getPayload().stream();
}

// 仅获取元数据（不读取内容）
public Blob getMetadata(String objectName) throws GeneralPolyStashException {
    return blobStore.stat(objectName);
}
```

### 列出文件

```java
public List<String> listFiles(String prefix) throws GeneralPolyStashException {
    List<String> names = new ArrayList<>();
    for (BlobResult result : blobStore.list(prefix, ListOptions.withDefault())) {
        if (result.isSuccess()) {
            names.add(result.blob().getObjectName());
        }
    }
    return names;
}
```

### 移动文件

`move(sourceObjectName, targetPrefix)` 会把源对象移动到目标前缀下，并自动生成新的对象名（UUID）。

```java
public Blob moveFile(String sourceObjectName) throws GeneralPolyStashException {
    Blob moved = blobStore.move(sourceObjectName, "archive/2026/");
    // moved.getObjectName() 是新对象名
    return moved;
}
```

说明：

- `sourceObjectName` 与 `get()` / `exist()` 一样，传完整对象名
- `targetPrefix` 与 `put()` 一样，只传前缀，目标对象名自动生成
- 移动后会尽可能保留源对象元数据（如 `readableName`、`contentType`、`userDefinedAttributes`）

### 删除文件

```java
// 文件不存在时抛出 BlobNotFoundException
public void deleteFile(String objectName) throws GeneralPolyStashException {
    blobStore.remove(objectName, false);
}

// 静默删除，文件不存在时不抛异常
public void deleteFileSilently(String objectName) throws GeneralPolyStashException {
    blobStore.remove(objectName, true);
}
```

### 检查文件是否存在

```java
public boolean fileExists(String objectName) throws GeneralPolyStashException {
    return blobStore.exist(objectName);
}
```

## 生命周期管理

可以为任意具名 `BlobStore` 配置独立的生命周期策略，由每个 `BlobStore` 统一决定其管理对象的 TTL（不同生命周期需求请拆分到不同的具名 `BlobStore` 中；S3 共享同一 Bucket 时请配合不同的 `prefix` 隔离，框架不处理重叠目录或未隔离前缀的情况）。

- **文件系统存储（`fs`）**：由框架内置逻辑清理过期文件，未配置 `lifecycle` 或未开启 `cleanup.enabled` 时不会启动后台线程。
- **S3 存储（`s3`）**：**框架永远不会主动删除 S3 对象，也不会启动任何后台定时清理线程**。读取到过期对象时仅在逻辑上返回不存在，实际物理删除交由 S3 Bucket Lifecycle Rule（由用户在控制台 / Terraform 配置，或显式开启 `cleanup.enabled: true` 由库在启动时尝试代为提交）完成。

### 配置示例

```yaml
polystash:
  blobstore:
    local-temp:
      builder: fs
      baseDir: ./data/temp
      lifecycle:
        ttl: 24h
        cleanup:
          enabled: true    # fs：配置了 ttl 时默认 true；多节点集群可设为 false 并由外部调度触发
          interval: 8h     # fs：默认 8h
    s3-temp:
      builder: s3
      endpoint: https://minio.example.com:9000
      bucket: app-bucket
      prefix: temp/        # 可选：共享桶时限定读写与 Lifecycle Rule 范围
      accessKey: ${S3_ACCESS_KEY}
      secretKey: ${S3_SECRET_KEY}
      lifecycle:
        ttl: 24h
        cleanup:
          enabled: false   # s3：默认 false（不提交 Bucket Lifecycle Rule，仅逻辑过期）；设为 true 时启动时尝试提交规则
```

### 行为说明

- **统一 TTL 与历史对象语义**：写入对象时根据所在 `BlobStore` 的 `ttl` 写入过期时间元数据；历史未携带过期时间元数据的对象在逻辑读取与本地清理中视为永不过期，框架不做倒推与元数据回写。
- **读取过期判定**：调用 `get()`、`stat()` 或 `exist()` 发现对象已过期时，均抛出 `BlobNotFoundException`（`exist()` 返回 `false`）。其中 `fs` 会立即执行惰性物理删除；`s3` **不会主动调用 `DeleteObject`**（仅在 `get()` 时关闭响应流避免连接泄漏），对象保留在桶内等待 Bucket Lifecycle Rule 异步清理。
- **移动刷新 TTL**：调用 `move(sourceObjectName, targetPrefix)` 时，统一按当前 `BlobStore` 的 `ttl` 重新计算目标对象的过期时间；在 S3 中底层执行 `CopyObject + DeleteObject`，目标对象的 `LastModified` 也会同步更新，因此 S3 服务端生命周期同样重新计时。
- **定时与手动清理（仅 `fs`）**：`fs` 后台定时清理默认每次最多删除 1000 个过期对象，并自动回收产生的空子目录（保留 `baseDir`）；对 `s3` 调用 `cleanupExpired()` 会直接短路返回空 `CleanupReport`，不产生任何 S3 请求。

### 手动清理

```java
@Service
public class StorageMaintenanceService {
    private final BlobStoreLifecycleManager lifecycleManager;

    public StorageMaintenanceService(BlobStoreLifecycleManager lifecycleManager) {
        this.lifecycleManager = lifecycleManager;
    }

    public CleanupReport cleanTempNow() throws GeneralPolyStashException {
        return lifecycleManager.cleanupExpired("local-temp");
    }
}
```

### 自定义清理调度线程池（仅 `fs`）

默认情况下，`BlobStoreLifecycleManager` 仅在存在开启了定时清理的 `fs` 存储时按需创建独立的后台守护线程池（线程名 `polystash-lifecycle-cleanup-*`），不会自动抓取或占用宿主应用中通用的 `ScheduledExecutorService` / `TaskScheduler`。若应用中仅有 S3 存储（即使开启了 `cleanup.enabled: true`），也不会创建任何调度线程。

如需由宿主应用统一管理线程资源（如虚拟线程、链路追踪包装或集中治理线程数），可显式注册名为或限定为 `PolyStashAutoConfiguration.LIFECYCLE_SCHEDULER_BEAN_NAME`（`"polyStashLifecycleScheduler"`）的 `ScheduledExecutorService` Bean：

```java
@Configuration
public class PolyStashSchedulerConfig {

    @Bean(name = PolyStashAutoConfiguration.LIFECYCLE_SCHEDULER_BEAN_NAME)
    public ScheduledExecutorService polyStashLifecycleScheduler() {
        return Executors.newScheduledThreadPool(2);
    }
}
```

也可以使用 `@Qualifier(PolyStashAutoConfiguration.LIFECYCLE_SCHEDULER_BEAN_NAME)` 标注不同名称的 Bean。对于外部注入的调度器，`BlobStoreLifecycleManager.close()` 仅会取消已提交的清理任务，不会调用 `shutdown()`，线程池生命周期仍由宿主应用自行管理。

### S3 与文件系统差异说明

- **TTL 元数据**：文件系统通过 `IAttributeHandler`（`forvariz.meta.expires-at`）持久化；S3 通过对象用户元数据 `polystash-expires-at` 持久化，并在读取时自动从 `Blob.getUserDefinedAttributes()` 中剥离。
- **S3 列举**：`list()` 不额外发起 `HeadObject` 请求，仅返回对象基本信息；精确过期判定发生在 `get()`、`stat()`、`exist()` 中。
- **S3 Bucket Lifecycle Rule 同步策略**：
  - 默认情况下 S3 的 `lifecycle.cleanup.enabled` 为 `false`，框架**不会**调用 `GetBucketLifecycleConfiguration` / `PutBucketLifecycleConfiguration`，由用户在 S3 控制台或 Terraform 中自行管理桶过期规则。
  - 显式设置 `lifecycle.cleanup.enabled: true` 后，启动时（`configureLifecycle`）会尝试为该 `BlobStore` 同步规则 `polystash-lifecycle-<blobStoreName>`：
    - 规则的 `Filter.Prefix` 自动使用该 `BlobStore` 配置的 `prefix`（未配置时为空字符串，作用于整桶）；
    - 由于 S3 协议的 `Expiration.Days` 仅支持正整数天，`ttl` 会**向上取整**为整天（例如 `12h` -> `1` 天，`36h` -> `2` 天）；又因 S3 会在 `LastModified + Days` 后的下一个 UTC 00:00 才触发异步删除，物理删除不会早于逻辑 `polystash-expires-at` 过期；
    - 同步前先读取现有规则并保留其它非本实例管理的规则，若桶内已存在等价规则则幂等跳过提交；若部分 S3 兼容后端不支持该接口（如 Cloudflare R2）或凭据缺少 `s3:GetLifecycleConfiguration` / `s3:PutLifecycleConfiguration` 权限，框架会记录 **`ERROR` 级别日志**并继续启动，不影响读写与逻辑过期；
    - **注意事项**：S3 Bucket Lifecycle Rule 基于 `LastModified` 生效，一旦开启同步，对应 `prefix`（或整桶）下早于规则下发前写入的历史对象也会按规则过期；若存储桶开启了版本控制（Versioning），覆盖或删除产生的历史版本需另行配置 `NoncurrentVersionExpiration`。

## S3 扩展功能

`S3BlobStore` 提供额外的 S3 特有方法：

### 预签名 URL

```java
S3BlobStore s3Store = (S3BlobStore) blobStore;

// 生成下载 URL，默认 7 天有效
String downloadUrl = s3Store.presignObjectUrlToGet("path/to/file", null);

// 指定有效期
String downloadUrl = s3Store.presignObjectUrlToGet(
    "path/to/file",
    Duration.ofHours(1)
);

// 生成上传 URL
String uploadUrl = s3Store.presignObjectUrlToPut(
    "path/to/new-file",
    Duration.ofMinutes(30)
);
```

### POST 表单上传

```java
// 生成 POST 表单数据，用于浏览器直传
Map<String, String> formData = s3Store.getPresignedPostFormData(
    "uploads/image.jpg",           // 对象名称
    Duration.ofHours(1),           // 有效期
    "image/",                      // Content-Type 前缀限制
    1024L,                         // 最小文件大小
    10 * 1024 * 1024L              // 最大文件大小
);
```

### 访问底层客户端

```java
import software.amazon.awssdk.services.s3.S3Client;

S3Client s3Client = (S3Client) s3Store._raw();
```

## API 参考

### BlobStore 方法

| 方法 | 说明 |
|------|------|
| `put(prefix, readableName, payload, attributes, contentType)` | 存储文件，自动生成对象名称 |
| `putOrReplace(objectName, readableName, payload, attributes, contentType)` | 存储文件，使用指定的对象名称（已存在则覆盖） |
| `get(objectName)` | 获取文件内容和元数据 |
| `stat(objectName)` | 仅获取元数据 |
| `list(prefix, listOptions)` | 列出指定前缀下的文件 |
| `exist(objectName)` | 检查文件是否存在 |
| `remove(objectName, silent)` | 删除文件 |
| `move(sourceObjectName, targetPrefix)` | 移动文件，自动生成目标对象名并返回目标 `Blob` |
| `cleanupExpired()` | 手动执行当前存储实例的过期清理并返回 `CleanupReport` |
| `configureLifecycle(policy)` | 配置当前实例的生命周期策略 |
| `replacePublicAccessIdentifierHandler(handler)` | 自定义公开访问 URL 生成处理器 |
| `_raw()` | 返回底层存储原生客户端/对象（如 `S3Client`、`Path`） |

### Blob 属性

| 属性 | 类型 | 说明 |
|------|------|------|
| `objectName` | `String` | 对象唯一标识 |
| `readableName` | `String` | 可读文件名 |
| `length` | `long` | 文件大小（字节），默认 `-1` |
| `contentType` | `String` | MIME 类型 |
| `lastModified` | `Instant` | 最后修改时间 |
| `expiresAt` | `Instant` (`@Nullable`) | 过期时间点；`null` 表示永不过期 |
| `etag` | `String` | ETag 值 |
| `checksum` | `String` | 校验和（仅文件系统存储） |
| `checksumAlgorithm` | `String` | 校验和算法 |
| `userDefinedAttributes` | `Map<String, String>` | 用户自定义属性 |
| `payload` | `Payload` | 数据载荷 |
| `isRepeatable` | `boolean` | 载荷是否可重复读取 |

### Payload 类型

| 类型 | 可重复读取 | 适用场景 |
|------|------------|----------|
| `ByteArrayPayload` | 是 | 内存中的字节数据 |
| `FilePayload` | 是 | 本地文件 |
| `InputStreamPayload` | 否 | 流式数据 |
| `MultipartFilePayload` | 否 | Spring MVC 文件上传 |

### 异常类型

| 异常 | 说明 |
|------|------|
| `GeneralPolyStashException` | 所有异常的基类 |
| `BlobNotFoundException` | 对象不存在或已过期 |
| `AccessDeniedException` | 访问被拒绝（如路径越界） |
| `IOErrorOccursException` | IO 操作失败 |
| `OperationNotSupportedException` | 操作不支持 |
| `DataCorruptionException` | 数据在处理过程中被破坏或不完整 |
| `StorageQuotaExceededException` | 存储空间已满或超过限制 |

## 部署与迁移注意事项

PolyStash 本地文件系统存储默认使用文件扩展属性（`xattr`，由 `java.nio.file.attribute.UserDefinedFileAttributeView` 实现支持）存储文件的类型、原始文件名、校验和与过期时间等元数据，该功能需要底层操作系统、文件系统类型以及挂载选项的配合。

| 操作系统 | 常见文件系统 | 是否支持 UserDefinedFileAttributeView | 实现机制 |
|----------|--------------|---------------------------------------|----------|
| Windows | NTFS | 支持 | 使用 ADS (Alternate Data Streams) 实现 |
| | FAT32 / exFAT | 不支持 | 文件系统本身不支持扩展属性 |
| Linux | ext4 / XFS / Btrfs | 支持 | 使用内核提供的 xattr，需要挂载时开启 `user_xattr`（现代内核通常默认开启） |
| | NFS | 部分支持 | 取决于具体版本（如 NFSv4）和服务器配置 |
| macOS | APFS / HFS+ | JDK 17+ 支持 | 对应 macOS 的 `com.apple.*` 扩展属性；旧版 JDK（如 Java 8/11）在此平台上可能返回 `null` |

如果在不同的环境中进行数据迁移，或传输协议 / 工具未支持扩展属性，则有较大概率丢失元数据。推荐方案：

1. **使用 `tar --xattrs` 归档迁移**

```sh
tar --xattrs -cvf archive.tar your_file
```

解压时同样携带 `--xattrs` 参数。

2. **实现元数据 Sidecar**

实现 `cc.ddrpa.dorian.polystash.utils.filesystem.IAttributeHandler` 接口，自定义元数据的存储和读取逻辑（例如使用同名的 `.json` 或 `.meta` 文件存储属性）。

## 扩展与技术细节

### 自定义 BlobStoreBuilder

实现 `BlobStoreBuilder` 接口以支持其他存储后端：

```java
public class CustomBlobStoreBuilder implements BlobStoreBuilder {

    public static final String TYPE = "custom";

    private String blobStoreName;
    private FullBlobStoreProperties properties;

    @Override
    public BlobStoreBuilder name(String blobStoreName) {
        this.blobStoreName = blobStoreName;
        return this;
    }

    @Override
    public BlobStoreBuilder properties(FullBlobStoreProperties properties) {
        this.properties = properties;
        return this;
    }

    @Override
    public void validate(FullBlobStoreProperties properties) {
        // 验证配置
    }

    @Override
    public BlobStore build() throws GeneralPolyStashException {
        return new CustomBlobStore(blobStoreName, properties);
    }
}
```

在配置中使用完整类名，自定义参数通过 `extra` 传递：

```yaml
polystash:
  blobstore:
    custom-store:
      builder: com.example.CustomBlobStoreBuilder
      extra:
        customKey: customValue
```

### 实现细节

#### 文件系统存储

- **路径安全**：所有路径操作都会校验是否在 `baseDir` 范围内，防止路径遍历攻击
- **目录创建**：存储文件时自动创建必要的目录结构
- **校验和**：使用 xxHash64 算法（`lz4-pure-java`）计算文件校验和，并保存在文件扩展属性中
- **元数据存储**：通过 `UserDefinedFileAttributeView` 与 `xattr` 持久化元数据

#### S3 存储

- **客户端**：基于 AWS SDK for Java v2，兼容 MinIO、AWS S3、阿里云 OSS 等对象存储
- **context-path**：支持 `https://host/context-path` 形式端点，配合 `pathStyleAccess: true` 使用
- **分片上传**：未知长度的流式上传自动走 multipart，分片大小 5MB
- **Content-Disposition**：自动设置 `Content-Disposition` 头，保留原始文件名

## 路线图

- [ ] 支持 Spring Boot Actuator 健康检查
- [ ] 添加存储监控和指标
- [ ] 支持业务层存储加密
- [ ] 添加存储迁移工具

## 开发与构建

项目使用 Maven Wrapper 管理构建，要求 JDK 17+：

```sh
# 运行单元测试
./mvnw test

# 编译打包（跳过 GPG 签名）
./mvnw clean package -Dgpg.skip
```

> 部分 S3 集成测试（如 MinIO / 阿里云 OSS）需要对应的测试环境或凭据。

## 许可证

本项目基于 [Apache License 2.0](./LICENSE) 开源。
