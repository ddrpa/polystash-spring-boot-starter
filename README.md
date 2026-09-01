# PolyStash Spring Boot Starter

PolyStash 是一个为 Spring Boot 项目提供统一存储抽象层的库，支持文件系统和 S3 兼容的存储系统（MinIO、AWS S3、阿里云 OSS 等）。

## 设计目标

PolyStash 解决以下场景的需求：

- **环境隔离**：开发环境使用本地文件系统，生产环境切换到 S3 存储，无需修改业务代码
- **多存储管理**：不同业务模块的文件存储到不同位置（如用户头像存本地、附件存 S3）
- **统一接口**：屏蔽底层存储差异，提供一致的 API

## 部署和迁移的注意事项

Polystash 默认使用文件扩展属性（简称 `xattr`，由 `java.nio.file.attribute.UserDefinedFileAttributeView`
实现支持）存储文件的类型、原始文件名等信息，该功能需要底层操作系统、文件系统类型以及挂载选项的配合。

> 表格由 Google Gemini AI 生成，仅供参考，具体以官方文档为准

| 操作系统 | 常见文件系统       | 是否支持 UserDefinedFileAttributeView | 实现机制                                                                            |
|----------|--------------------|---------------------------------------|-------------------------------------------------------------------------------------|
| Windows  | NTFS               | 支持                                  | 使用 ADS (Alternate Data Streams) 实现                                              |
|          | FAT32 / exFAT      | 不支持                                | 文件系统本身不支持扩展属性                                                          |
| Linux    | ext4 / XFS / Btrfs | 支持                                  | 使用内核提供的 xattr。需要挂载时开启 user_xattr（现代内核通常默认开启）             |
|          | NFS                | 部分支持                              | 取决于具体版本（如 NFSv4）和服务器配置                                              |
| macOS    | APFS / HFS+        | JDK 17+ 支持                          | 对应 macOS 的 com.apple.* 扩展属性。旧版 JDK（如 Java 8/11）在此平台上可能返回 null |

如果在不同的环境中进行数据迁移，或传输协议 / 工具未支持此功能，则有较大概率丢失数据。对此有两个推荐的解决方案：

1. 使用 `tar --xattrs` 参数

```sh
tar --xattrs -cvf archive.tar your_file
```

解压时同样使用 `--xattrs` 参数。

2. 元数据 Sidecar

实现 `cc.ddrpa.dorian.polystash.utils.filesystem.IAttributeHandler` 接口，自定义元数据的存储和读取逻辑，例如使用同名的
`.json` 或 `.meta` 文件存储属性。

## 核心概念

### 架构概览

```
┌─────────────────────────────────────────────────────────────┐
│                      Application                            │
├─────────────────────────────────────────────────────────────┤
│                       BlobStore                             │
│              (统一的存储操作抽象接口)                          │
├──────────────────────────┬──────────────────────────────────┤
│   FileSystemBlobStore    │         S3BlobStore              │
│   (本地文件系统实现)        │    (S3 兼容存储实现)              │
└──────────────────────────┴──────────────────────────────────┘
```

### 核心组件

| 组件               | 职责                                            |
|--------------------|-------------------------------------------------|
| `BlobStore`        | 存储操作抽象类，定义 put/get/list/remove 等方法 |
| `Blob`             | 存储对象的元数据和内容载体                      |
| `Payload`          | 数据载荷抽象，封装不同类型的输入数据            |
| `BlobStoreHolder`  | 管理多个 BlobStore 实例的容器                   |
| `BlobStoreBuilder` | 构建器接口，用于创建 BlobStore 实例             |

### 对象命名

存储对象使用 `objectName` 作为唯一标识：

- **S3 存储**：对应 S3 对象的 Key
- **文件系统**：相对于 `baseDir` 的路径

调用 `put()` 方法时，系统会在指定的 `prefix` 下自动生成 UUID 作为 `objectName`。如需指定名称，使用 `putOrReplace()` 方法。

## 安装

### Spring Boot 3.x

```xml

<dependency>
    <groupId>cc.ddrpa.dorian.polystash</groupId>
    <artifactId>polystash-spring-boot-starter</artifactId>
    <version>1.2.0-SNAPSHOT</version>
</dependency>
```

要求：Java 17+、Spring Boot 3.5+（兼容 3.x 应用）。

### Spring Boot 4.x

```xml

<dependency>
    <groupId>cc.ddrpa.dorian.polystash</groupId>
    <artifactId>polystash-spring-boot4-starter</artifactId>
    <version>1.2.0-SNAPSHOT</version>
</dependency>
```

要求：Java 17+、Spring Boot 4.0+。Boot 4 starter 会将各 `polystash.blobstore.<name>` **自动注册为具名 `BlobStore` Bean**（支持
`@Qualifier` 注入与 `@Primary`）。

### 纯 Java（无 Spring）

```xml

<dependency>
    <groupId>cc.ddrpa.dorian.polystash</groupId>
    <artifactId>polystash-core</artifactId>
    <version>1.2.0-SNAPSHOT</version>
</dependency>
```

使用 `S3BlobStoreBuilder` / `FileSystemBlobStoreBuilder` 或 `BlobStoreBootstrap` 手动构建实例。

### 模块结构

| 模块                             | 说明                                       |
|----------------------------------|--------------------------------------------|
| `polystash-core`                 | 存储抽象、fs/s3 实现、`BlobStoreBootstrap` |
| `polystash-spring-boot-starter`  | Spring Boot 3 自动配置                     |
| `polystash-spring-boot4-starter` | Spring Boot 4 自动配置（`BeanRegistrar`）  |
| `polystash-bom`                  | 统一版本 BOM（可选 `import`）              |

## 配置

### 配置属性

在 `application.yml` 中配置存储实例：

```yaml
polystash:
  # 存储实例配置（map key 为实例名称，必须通过 BlobStoreHolder 按名获取）
  blobstore:
    files:
      builder: fs
      baseDir: /var/www/public/files
    attachments:
      builder: s3
      endpoint: https://minio.example.com:9000
      bucket: my-bucket
      accessKey: ${MINIO_ACCESS_KEY}
      secretKey: ${MINIO_SECRET_KEY}
```

按环境切换实现时，保持同一实例名，只改 `builder` 与对应属性即可，例如：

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

| 属性      | 必填 | 说明                                   |
|-----------|------|----------------------------------------|
| `builder` | 是   | 固定值 `fs`                            |
| `baseDir` | 是   | 存储根目录路径，支持相对路径和绝对路径 |

### S3 存储配置

| 属性              | 必填 | 说明                                                                      |
|-------------------|------|---------------------------------------------------------------------------|
| `builder`         | 是   | 固定值 `s3`                                                               |
| `endpoint`        | 是   | 服务端点 URL，如 `https://s3.amazonaws.com`                               |
| `bucket`          | 是   | 存储桶名称                                                                |
| `accessKey`       | 是   | 访问密钥 ID                                                               |
| `secretKey`       | 是   | 访问密钥                                                                  |
| `region`          | 否   | 区域，默认 `us-east-1`                                                    |
| `pathStyleAccess` | 否   | 是否 path-style 访问，默认 `true`；endpoint 含 context-path 时强制 `true` |

带 context-path 的端点示例（bucket 不要写进 endpoint）：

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

未配置任何 BlobStore 时，系统自动创建一个文件系统存储，路径为工作目录下的 `blobstore` 目录。

## 使用

### 注入 BlobStoreHolder（Boot 3）

Boot 3 starter **不会**将各个 `BlobStore` 注册为独立 Spring Bean。所有实例都是具名的：名称即
`polystash.blobstore.<name>` 的 key。请注入 `BlobStoreHolder`，再按名称获取：

```java
@Service
public class FileService {

    private final BlobStore filesStore;
    private final BlobStore attachmentStore;

    public FileService(BlobStoreHolder holder) {
        // 名称与配置中 polystash.blobstore.<name> 的 key 一致
        // local / prod 保持同一名称，只切换 builder 即可
        this.filesStore = holder.getBlobStore("files");
        this.attachmentStore = holder.getBlobStore("attachments");
    }
}
```

> 不推荐在 Boot 3 中直接注入 `BlobStore`：容器中不存在对应 Bean。未配置任何实例时，会自动提供名为 `default` 的文件系统存储，可通过 `holder.getBlobStore("default")` 获取。

### 注入具名 BlobStore（Boot 4）

Boot 4 starter 会自动将每个配置的 BlobStore 注册为同名 Spring Bean，可直接注入：

```java

@Service
public class FileService {

    private final BlobStore filesStore;
    private final BlobStore attachmentStore;

    public FileService(@Qualifier("files") BlobStore filesStore,
                       @Qualifier("attachments") BlobStore attachmentStore) {
        this.filesStore = filesStore;
        this.attachmentStore = attachmentStore;
    }
}
```

仍可通过 `BlobStoreHolder` 按名获取。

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

### 读取文件

```java
public InputStream getFile(String objectName) throws GeneralPolyStashException {
    Blob blob = blobStore.get(objectName);
    return blob.getPayload().stream();
}

// 获取元数据（不读取内容）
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

### 删除文件

```java
// 文件不存在时抛出异常
public void deleteFile(String objectName) throws GeneralPolyStashException {
    blobStore.remove(objectName, false);
}

// 静默删除，文件不存在时不抛异常
public void deleteFileSilently(String objectName) throws GeneralPolyStashException {
    blobStore.remove(objectName, true);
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

- `sourceObjectName` 与 `get()/exist()` 一样，传完整对象名
- `targetPrefix` 与 `put()` 一样，只传前缀，目标对象名自动生成
- 移动后会尽可能保留源对象元数据（如 `readableName`、`contentType`、`userDefinedAttributes`）

### 检查文件是否存在

```java
public boolean fileExists(String objectName) throws GeneralPolyStashException {
    return blobStore.exist(objectName);
}
```

## API 参考

### BlobStore 方法

| 方法                                                                       | 说明                                        |
|----------------------------------------------------------------------------|---------------------------------------------|
| `put(prefix, readableName, payload, attributes, contentType)`              | 存储文件，自动生成对象名称                  |
| `putOrReplace(objectName, readableName, payload, attributes, contentType)` | 存储文件，使用指定的对象名称                |
| `get(objectName)`                                                          | 获取文件内容和元数据                        |
| `stat(objectName)`                                                         | 仅获取元数据                                |
| `list(prefix, listOptions)`                                                | 列出指定前缀下的文件                        |
| `exist(objectName)`                                                        | 检查文件是否存在                            |
| `remove(objectName, silent)`                                               | 删除文件                                    |
| `move(sourceObjectName, targetPrefix)`                                     | 移动文件，自动生成目标对象名并返回目标 Blob |

### Blob 属性

| 属性                    | 类型                  | 说明                     |
|-------------------------|-----------------------|--------------------------|
| `objectName`            | `String`              | 对象唯一标识             |
| `readableName`          | `String`              | 可读文件名               |
| `length`                | `long`                | 文件大小（字节）         |
| `contentType`           | `String`              | MIME 类型                |
| `lastModified`          | `Instant`             | 最后修改时间             |
| `etag`                  | `String`              | ETag 值                  |
| `checksum`              | `String`              | 校验和（仅文件系统存储） |
| `checksumAlgorithm`     | `String`              | 校验和算法               |
| `userDefinedAttributes` | `Map<String, String>` | 用户自定义属性           |
| `payload`               | `Payload`             | 数据载荷                 |

### Payload 类型

| 类型                   | 可重复读取 | 适用场景            |
|------------------------|------------|---------------------|
| `ByteArrayPayload`     | 是         | 内存中的字节数据    |
| `FilePayload`          | 是         | 本地文件            |
| `InputStreamPayload`   | 否         | 流式数据            |
| `MultipartFilePayload` | 否         | Spring MVC 文件上传 |

### 异常类型

| 异常                             | 说明                     |
|----------------------------------|--------------------------|
| `GeneralPolyStashException`      | 所有异常的基类           |
| `BlobNotFoundException`          | 对象不存在               |
| `AccessDeniedException`          | 访问被拒绝（如路径越界） |
| `IOErrorOccursException`         | IO 操作失败              |
| `OperationNotSupportedException` | 操作不支持               |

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

## 从 1.0.x 迁移到 1.1.x

- S3 客户端由 MinIO Java SDK 改为 **AWS SDK for Java v2**（Apache 2.0）
- `_raw()` 返回 `S3Client`，不再是 `MinioClient`
- 已移除 `polystash.blobstore.*.credentials` 凭据文件配置，请改用 `accessKey` + `secretKey`
- 已移除 `S3BlobStoreBuilder.minio()`，请直接使用 `S3BlobStoreBuilder` 链式 API

## 技术细节

### 文件系统存储

- **路径安全**：所有路径操作都会验证是否在 `baseDir` 范围内，防止路径遍历攻击
- **目录创建**：存储文件时自动创建必要的目录结构
- **校验和**：使用 xxHash64 算法计算文件校验和，存储在文件扩展属性中
- **元数据存储**：通过文件系统扩展属性（xattr）存储元数据，支持 `UserDefinedFileAttributeView` 和 `xattr` 命令

### S3 存储

- **客户端**：基于 AWS SDK for Java v2，兼容 S3 协议的对象存储（MinIO、AWS S3、阿里云 OSS 等）
- **context-path**：支持 `https://host/context-path` 形式端点，配合 `pathStyleAccess: true` 使用
- **分片上传**：未知长度的流式上传自动走 multipart，分片大小 5MB
- **Content-Disposition**：自动设置 `Content-Disposition` 头，保留原始文件名

### 自动配置

- 应用启动时根据配置创建 BlobStore 实例，并由 `BlobStoreHolder` 统一管理
- **Boot 3**：仅注册 `BlobStoreHolder`，通过 `holder.getBlobStore(name)` 获取实例
- **Boot 4**：通过 Spring Framework 7 `BeanRegistrar` 自动注册具名 `BlobStore` Bean，并支持 `polystash.primary`
- 未配置时提供默认的文件系统存储（builder: `fs`）

## 扩展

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
        // 创建 BlobStore 实例
        return new CustomBlobStore(blobStoreName, properties);
    }
}
```

在配置中使用完整类名：

```yaml
polystash:
  blobstore:
    custom-store:
      builder: com.example.CustomBlobStoreBuilder
      # 自定义配置通过 extra 传递
      extra:
        customKey: customValue
```

## 路线图

- [ ] 支持 Spring Boot Actuator 健康检查
- [ ] 添加存储监控和指标
- [ ] 添加存储策略和生命周期管理
- [ ] 支持业务层存储加密
- [ ] 添加存储迁移工具

## 许可证

Apache License 2.0
