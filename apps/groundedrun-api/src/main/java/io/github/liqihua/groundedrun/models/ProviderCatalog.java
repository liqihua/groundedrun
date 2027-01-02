package io.github.liqihua.groundedrun.models;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** The operator, never an HTTP caller, binds a credential to a destination and permitted workspaces. */
@Component
final class ProviderCatalog {
    enum Protocol { OLLAMA, OPENAI }
    private record Definition(String id, Protocol protocol, String url, String keyRef,
                              List<String> models, List<String> workspaces) {}
    private record Key(String provider, String model) {}

    private final Map<String, Definition> providers = new LinkedHashMap<>();
    private final Map<Key, ChatModel> clients = new ConcurrentHashMap<>();
    private final OllamaChatModel local;

    ProviderCatalog(OllamaChatModel local, ObjectMapper json,
                    @Value("${spring.ai.ollama.chat.model}") String defaultModel,
                    @Value("${spring.ai.ollama.base-url}") String url) {
        this.local = local;
        providers.put("local", new Definition("local", Protocol.OLLAMA, url, null, List.of(defaultModel), List.of("*")));
        clients.put(new Key("local", defaultModel), local);
        try {
            var definitions = json.readerFor(Definition[].class)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(System.getenv().getOrDefault("GROUNDEDRUN_MODEL_PROVIDERS", "[]"));
            for (var d : (Definition[]) definitions) {
                var uri = URI.create(d.url());
                if (d.protocol() == null || !d.id().matches("[a-z][a-z0-9_-]{0,47}") || providers.containsKey(d.id())
                        || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                        || uri.getRawFragment() != null || !("https".equals(uri.getScheme())
                        || ("http".equals(uri.getScheme()) && Set.of("127.0.0.1", "localhost", "[::1]").contains(uri.getHost())))
                        || (d.keyRef() != null && !d.keyRef().matches("GROUNDEDRUN_MODEL_KEY_[A-Z0-9_]{1,64}"))
                        || (d.protocol() == Protocol.OPENAI && d.keyRef() == null)
                        || d.models().isEmpty() || d.models().stream().anyMatch(m -> !m.matches("[A-Za-z0-9_./:+-]{1,120}"))
                        || d.workspaces().isEmpty() || d.workspaces().stream()
                        .anyMatch(w -> !w.equals("*") && !UUID.fromString(w).toString().equals(w)))
                    throw new IllegalArgumentException();
                providers.put(d.id(), d);
            }
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("请检查 GROUNDEDRUN_MODEL_PROVIDERS 中的供应商、地址和工作空间授权");
        }
    }

    String defaultModel() {
        return providers.get("local").models().getFirst();
    }

    private boolean allowed(Definition d, UUID workspace) {
        return d != null && (d.workspaces().contains("*") || d.workspaces().contains(workspace.toString()));
    }

    private static boolean ready(Definition d) {
        return d.keyRef() == null || !System.getenv().getOrDefault(d.keyRef(), "").isBlank();
    }

    List<WorkspaceModels.Provider> available(UUID workspace) {
        return providers.values().stream().filter(d -> allowed(d, workspace))
                .map(d -> new WorkspaceModels.Provider(d.id(), d.protocol().name(), d.models(), d.keyRef() != null, ready(d)))
                .toList();
    }

    boolean contains(UUID workspace, String provider, String model) {
        var d = providers.get(provider);
        return allowed(d, workspace) && model != null && d.models().contains(model);
    }

    ChatModel client(UUID workspace, WorkspaceModels.Policy policy) {
        var d = providers.get(policy.provider());
        if (!contains(workspace, policy.provider(), policy.model()) || !ready(d))
            throw new WorkspaceModels.Unavailable("模型未授权或密钥不可用，请联系空间管理员");
        return clients.computeIfAbsent(new Key(d.id(), policy.model()), k -> create(d, k.model()));
    }

    private ChatModel create(Definition d, String model) {
        String token = d.keyRef() == null ? null : System.getenv(d.keyRef());
        if (d.protocol() == Protocol.OPENAI) {
            var options = OpenAiChatOptions.builder().baseUrl(d.url()).apiKey(token).model(model)
                    .timeout(Duration.ofSeconds(90)).maxRetries(0).streamUsage(true)
                    .temperature(0.0).maxTokens(512).build();
            return OpenAiChatModel.builder().options(options).build();
        }
        var rest = RestClient.builder();
        var web = WebClient.builder();
        if (token != null) {
            rest.defaultHeaders(headers -> headers.setBearerAuth(token));
            web.defaultHeaders(headers -> headers.setBearerAuth(token));
        }
        var api = OllamaApi.builder().baseUrl(d.url()).restClientBuilder(rest).webClientBuilder(web).build();
        return OllamaChatModel.builder().ollamaApi(api).options(local.getOptions().mutate().model(model).build()).build();
    }
}
