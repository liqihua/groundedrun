package io.github.liqihua.groundedrun.sources;

import okhttp3.OkHttpClient;
import okhttp3.Request;

import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

@Component
final class SourceHttp {
    private final ObjectMapper mapper;
    private final OkHttpClient http =
            new OkHttpClient.Builder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .callTimeout(30, TimeUnit.SECONDS)
                    .build();

    SourceHttp(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    JsonNode json(Request.Builder request) {
        try {
            var node = mapper.readTree(get(request, 24 * 1024 * 1024));
            if (node == null || !node.isObject()) throw new SourceFailure("上游返回的文档信息不完整");
            return node;
        } catch (JacksonException e) {
            throw new SourceFailure("上游响应格式异常，请稍后重试");
        }
    }

    byte[] get(Request.Builder request, int limit) {
        request.header("User-Agent", "GroundedRun/1.0");
        try (var response = http.newCall(request.build()).execute()) {
            int code = response.code();
            if (code == 429
                    || (code == 403
                            && ("0".equals(response.header("X-RateLimit-Remaining"))
                                    || response.header("Retry-After") != null
                                    || response.peekBody(1024)
                                            .string()
                                            .toLowerCase(Locale.ROOT)
                                            .contains("rate limit")))) {
                throw new SourceFailure("上游请求已限流，请稍后重试或配置访问令牌", SourceFailure.Reason.LIMITED);
            }
            if (code == 401)
                throw new SourceFailure("来源令牌无效或已过期，请更新令牌后重试", SourceFailure.Reason.UNAUTHORIZED);
            if (code == 403 || code == 404) {
                throw new SourceFailure(
                        "来源不存在或访问被拒绝（HTTP " + code + "），请检查路径和令牌", SourceFailure.Reason.DENIED);
            }
            if (code != 200) throw new SourceFailure("上游请求失败（HTTP " + code + "），请检查来源后重试");
            var body = response.body();
            if (body.contentLength() > limit) throw new SourceFailure("上游响应过大，请缩小同步范围");
            byte[] bytes = body.byteStream().readNBytes(limit + 1);
            if (bytes.length > limit) throw new SourceFailure("上游响应过大，请缩小同步范围");
            return bytes;
        } catch (IOException e) {
            throw new SourceFailure("无法连接来源，请检查网络后重试");
        }
    }
}
