package cc.ddrpa.dorian.polystash.provider.filesystem;

import cc.ddrpa.dorian.polystash.springboot.autoconfigure.FullBlobStoreProperties;

import java.util.Objects;

public class FileSystemBlobStoreProperties {

    private static final String BUILDER = "fs";

    private String baseDir;

    /**
     * 校验并转换为文件系统专用配置。
     *
     * @param fullProperties 完整配置
     * @return 文件系统配置
     */
    public static FileSystemBlobStoreProperties validate(FullBlobStoreProperties fullProperties) {
        if (!fullProperties.getBuilder().equalsIgnoreCase(BUILDER)) {
            throw new RuntimeException(
                    String.format("Configuration type mismatch: expected FileSystemBlobStoreProperties (builder='%s') but got builder='%s'",
                            BUILDER, fullProperties.getBuilder()));
        }
        FileSystemBlobStoreProperties properties = new FileSystemBlobStoreProperties();
        properties.setBaseDir(fullProperties.getBaseDir());
        return properties;
    }

    public String getBaseDir() {
        return baseDir;
    }

    public void setBaseDir(String baseDir) {
        this.baseDir = baseDir;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        FileSystemBlobStoreProperties that = (FileSystemBlobStoreProperties) o;
        return Objects.equals(baseDir, that.baseDir);
    }

    @Override
    public int hashCode() {
        return Objects.hash(baseDir);
    }

    @Override
    public String toString() {
        return "FileSystemBlobStoreProperties{" +
                "baseDir='" + baseDir + '\'' +
                '}';
    }
}
