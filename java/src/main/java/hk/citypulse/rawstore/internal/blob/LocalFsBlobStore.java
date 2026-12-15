package hk.citypulse.rawstore.internal.blob;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Optional;
import hk.citypulse.shared.hash.Sha256;

/**
 * 本地文件系统实现（D03 §8.1）：先写 {@code .tmp/}，fsync 后原子移动到目标路径。
 */
public class LocalFsBlobStore implements BlobStore {

    private final Path root;

    public LocalFsBlobStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    @Override
    public void put(String key, byte[] data) {
        Path target = resolve(key);
        try {
            if (Files.exists(target)) {
                if (Arrays.equals(Files.readAllBytes(target), data)) {
                    return;
                }
                throw new IllegalStateException("对象已存在且内容不同: " + key);
            }
            Path tmp = Files.createTempFile(Files.createDirectories(root.resolve(".tmp")), "put-", ".tmp");
            try {
                try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                    ByteBuffer buffer = ByteBuffer.wrap(data);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    channel.force(true);
                }
                Files.createDirectories(target.getParent());
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("写入失败: " + key, e);
        }
    }

    @Override
    public void put(String key, Path source, String sha256) {
        Path target = resolve(key);
        try {
            if (Files.exists(target)) {
                if (Files.size(target) == Files.size(source) && Sha256.hex(target).equals(sha256)) {
                    return;
                }
                throw new IllegalStateException("对象已存在且内容不同: " + key);
            }
            Path tmp = Files.createTempFile(Files.createDirectories(root.resolve(".tmp")), "put-", ".tmp");
            try {
                Files.copy(source, tmp, StandardCopyOption.REPLACE_EXISTING);
                try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                    channel.force(true);
                }
                if (!Sha256.hex(tmp).equals(sha256)) {
                    throw new IllegalStateException("复制后 sha256 不一致: " + key);
                }
                Files.createDirectories(target.getParent());
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("写入失败: " + key, e);
        }
    }

    @Override
    public Optional<Path> localPath(String key) {
        Path p = resolve(key);
        return Files.isRegularFile(p) ? Optional.of(p) : Optional.empty();
    }

    @Override
    public void copyTo(String key, Path target) {
        try {
            Files.copy(resolve(key), target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("读取失败: " + key, e);
        }
    }

    @Override
    public byte[] get(String key) {
        try {
            return Files.readAllBytes(resolve(key));
        } catch (NoSuchFileException e) {
            throw new IllegalStateException("对象不存在: " + key, e);
        } catch (IOException e) {
            throw new UncheckedIOException("读取失败: " + key, e);
        }
    }

    @Override
    public boolean exists(String key) {
        return Files.isRegularFile(resolve(key));
    }

    @Override
    public void delete(String key) {
        try {
            Files.deleteIfExists(resolve(key));
        } catch (IOException e) {
            throw new UncheckedIOException("删除失败: " + key, e);
        }
    }

    private Path resolve(String key) {
        Path p = root.resolve(key).normalize();
        if (!p.startsWith(root) || p.equals(root)) {
            throw new IllegalArgumentException("非法的 key: " + key);
        }
        return p;
    }
}
