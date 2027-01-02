package io.github.liqihua.groundedrun.knowledge;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class LocalOriginalStore implements OriginalStore {
    private final Path root;

    LocalOriginalStore(@Value("${groundedrun.originals}") Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    private Path resolve(String key) {
        Path file = root.resolve(key).normalize();
        if (!file.startsWith(root)) throw new IllegalArgumentException("Invalid storage key");
        return file;
    }

    @Override
    public void put(String bucket, String key, byte[] bytes) {
        Path target = resolve(key);
        try {
            if (Files.isRegularFile(target)) return;
            Files.createDirectories(target.getParent());
            Path staged = Files.createTempFile(target.getParent(), ".upload-", ".tmp");
            try {
                Files.write(staged, bytes);
                // Concurrent writes to a content-addressed key carry identical bytes.
                Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(staged);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not save original", e);
        }
    }

    @Override
    public void remove(String bucket, String key) {
        try {
            Files.deleteIfExists(resolve(key));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public byte[] read(String bucket, String key) {
        try {
            return Files.readAllBytes(resolve(key));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read original", e);
        }
    }
}
