package io.github.liqihua.groundedrun.sources;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

@Component
final class SourceSecrets {
    private final SecureRandom random = new SecureRandom();
    private final String configured;
    private final Path keyFile;

    SourceSecrets(
            @Value("${groundedrun.sources.key:}") String configured,
            @Value("${groundedrun.sources.key-file:${user.home}/.groundedrun/source.key}")
                    Path keyFile) {
        this.configured = configured;
        this.keyFile = keyFile;
    }

    byte[] seal(UUID id, String token) {
        if (token.isEmpty()) return null;
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        byte[] payload =
                crypt(id, Cipher.ENCRYPT_MODE, nonce, token.getBytes(StandardCharsets.UTF_8));
        return ByteBuffer.allocate(nonce.length + payload.length).put(nonce).put(payload).array();
    }

    String open(UUID id, byte[] encrypted) {
        if (encrypted == null) return "";
        var input = ByteBuffer.wrap(encrypted);
        byte[] nonce = new byte[12];
        input.get(nonce);
        byte[] ciphertext = new byte[input.remaining()];
        input.get(ciphertext);
        return new String(
                crypt(id, Cipher.DECRYPT_MODE, nonce, ciphertext), StandardCharsets.UTF_8);
    }

    private byte[] crypt(UUID id, int mode, byte[] nonce, byte[] value) {
        try {
            byte[] key = key(mode == Cipher.ENCRYPT_MODE);
            if (key.length != 32) throw new IllegalStateException();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(id.toString().getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(value);
        } catch (Exception e) {
            throw new SourceFailure("无法使用知识源密钥，请检查密钥配置或重新设置令牌");
        }
    }

    private synchronized byte[] key(boolean create) throws Exception {
        if (!configured.isBlank()) return Base64.getDecoder().decode(configured.strip());
        if (create && Files.notExists(keyFile)) {
            Files.createDirectories(keyFile.getParent());
            byte[] key = new byte[32];
            random.nextBytes(key);
            try {
                Files.createFile(
                        keyFile,
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
                Files.writeString(keyFile, Base64.getEncoder().encodeToString(key));
            } catch (FileAlreadyExistsException concurrentCreation) {
                // Another instance provisioned the local key.
            }
        }
        return Base64.getDecoder().decode(Files.readString(keyFile).strip());
    }
}
