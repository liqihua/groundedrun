package io.github.liqihua.groundedrun.knowledge;

import io.minio.*;
import io.minio.errors.ErrorResponseException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.util.concurrent.TimeUnit;

@Component
final class MinioOriginalStore implements OriginalStore {
    private final MinioClient client;

    MinioOriginalStore(
            @Value("${groundedrun.minio.endpoint}") String endpoint,
            @Value("${groundedrun.minio.access-key}") String access,
            @Value("${groundedrun.minio.secret-key}") String secret) {
        var http = new okhttp3.OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build();
        client =
                MinioClient.builder()
                        .endpoint(endpoint)
                        .credentials(access, secret)
                        .httpClient(http)
                        .build();
    }

    @Override
    public void put(String bucket, String key, byte[] bytes) {
        try {
            if (!client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
                try {
                    client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                } catch (ErrorResponseException e) {
                    if (!"BucketAlreadyOwnedByYou".equals(e.errorResponse().code())) throw e;
                }
            }
            client.putObject(
                    PutObjectArgs.builder().bucket(bucket).object(key).stream(
                                    new ByteArrayInputStream(bytes), bytes.length, -1)
                            .contentType("application/octet-stream")
                            .build());
        } catch (Exception e) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "MinIO 写入失败，请检查存储服务、桶和权限", e);
        }
    }

    @Override
    public void remove(String bucket, String key) {
        try {
            client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(key).build());
        } catch (Exception e) {
            throw new IllegalStateException("无法清理未提交的原件", e);
        }
    }

    @Override
    public byte[] read(String bucket, String key) {
        try (var stream =
                client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build())) {
            return stream.readAllBytes();
        } catch (Exception e) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "MinIO 原件读取失败，请检查存储服务和对象", e);
        }
    }
}
