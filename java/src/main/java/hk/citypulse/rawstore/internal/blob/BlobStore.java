package hk.citypulse.rawstore.internal.blob;

/**
 * 物理存储（D03 §8.1），按 S3 语义设计：不依赖重命名、追加、目录。V1 用字节数组。
 */
public interface BlobStore {

    /** key 已存在且内容相同时视为成功；内容不同时抛异常。 */
    void put(String key, byte[] data);

    byte[] get(String key);

    boolean exists(String key);

    void delete(String key);
}
