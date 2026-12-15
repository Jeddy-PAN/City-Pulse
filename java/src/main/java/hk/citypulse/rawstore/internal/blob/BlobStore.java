package hk.citypulse.rawstore.internal.blob;

import java.nio.file.Path;
import java.util.Optional;

/**
 * 物理存储（D03 §8.1），按 S3 语义设计：不依赖重命名、追加、目录。
 * 单个文件用字节数组；存档包用本地文件路径（P01 §4.4，不把整包读进内存）。
 */
public interface BlobStore {

    /** key 已存在且内容相同时视为成功；内容不同时抛异常。 */
    void put(String key, byte[] data);

    /** 复制本地文件；key 已存在且大小与 sha256 相同时视为成功。 */
    void put(String key, Path source, String sha256);

    byte[] get(String key);

    /** 对象在本地文件系统上的路径（LocalFs 实现有；对象存储实现返回空，调用方改用 {@link #copyTo}）。 */
    Optional<Path> localPath(String key);

    void copyTo(String key, Path target);

    boolean exists(String key);

    void delete(String key);
}
