package hk.citypulse.rawstore.internal.blob;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hk.citypulse.rawstore.internal.codec.Codec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalFsBlobStoreTests {

    @Test
    void putAndGet(@TempDir Path root) {
        var store = new LocalFsBlobStore(root);
        store.put("raw/a/b/x.csv", bytes("hello"));

        assertThat(store.exists("raw/a/b/x.csv")).isTrue();
        assertThat(store.get("raw/a/b/x.csv")).isEqualTo(bytes("hello"));
        assertThat(root.resolve(".tmp")).isEmptyDirectory();
    }

    @Test
    void putSameContentTwiceIsIdempotent(@TempDir Path root) {
        var store = new LocalFsBlobStore(root);
        store.put("k", bytes("same"));
        store.put("k", bytes("same"));

        assertThat(store.get("k")).isEqualTo(bytes("same"));
    }

    @Test
    void putDifferentContentToExistingKeyFails(@TempDir Path root) {
        var store = new LocalFsBlobStore(root);
        store.put("k", bytes("one"));

        assertThatThrownBy(() -> store.put("k", bytes("two"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void keyCannotEscapeRoot(@TempDir Path root) {
        var store = new LocalFsBlobStore(root.resolve("store"));

        assertThatThrownBy(() -> store.put("../outside", bytes("x"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void deleteRemovesObject(@TempDir Path root) {
        var store = new LocalFsBlobStore(root);
        store.put("k", bytes("x"));
        store.delete("k");

        assertThat(Files.exists(root.resolve("k"))).isFalse();
    }

    @Test
    void zstdRoundTripAndCompresses() {
        byte[] raw = bytes("Date time,Automatic Weather Station,Air Temperature\n".repeat(200));
        byte[] stored = Codec.ZSTD.encode(raw);

        assertThat(stored.length).isLessThan(raw.length / 5);
        assertThat(Codec.ZSTD.decode(stored, raw.length)).isEqualTo(raw);
    }

    @Test
    void textFormatsAreCompressedOthersAreNot() {
        assertThat(Codec.forFormat("csv")).isEqualTo(Codec.ZSTD);
        assertThat(Codec.forFormat("JSON")).isEqualTo(Codec.ZSTD);
        assertThat(Codec.forFormat("zip")).isEqualTo(Codec.NONE);
        assertThat(Codec.forFormat("xlsx")).isEqualTo(Codec.NONE);
    }

    static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
