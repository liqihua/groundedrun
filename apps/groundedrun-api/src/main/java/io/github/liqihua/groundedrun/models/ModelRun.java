package io.github.liqihua.groundedrun.models;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Passed explicitly across virtual threads, Reactor subscriptions and Agent callbacks. */
public final class ModelRun {
    private final WorkspaceModels.Context context;
    private final String purpose;
    private final ProviderCatalog catalog;
    private final ModelUsage usage;
    private volatile String blocked;

    ModelRun(WorkspaceModels.Context context, String purpose, ProviderCatalog catalog, ModelUsage usage) {
        this.context = context;
        this.purpose = purpose;
        this.catalog = catalog;
        this.usage = usage;
    }

    public String blocked() { return blocked; }

    public ChatModel model(String stage) {
        return model(stage, null);
    }

    public ChatModel model(String stage, String parentKey) {
        return new MeteredModel(stage, parentKey);
    }

    private final class MeteredModel implements ChatModel {
        private final String stage;
        private final String parentKey;
        MeteredModel(String stage, String parentKey) {
            this.stage = stage;
            this.parentKey = parentKey;
        }

        private ChatModel delegate() {
            try {
                return catalog.client(context.workspace(), context.policy());
            } catch (WorkspaceModels.Unavailable denied) {
                blocked = denied.getMessage();
                throw denied;
            }
        }

        @Override
        public ChatOptions getOptions() {
            var options = delegate().getOptions();
            // Only the provider client holds a credential. Never forward it as an Agent option.
            if (options instanceof OpenAiChatOptions)
                return OpenAiChatOptions.builder().model(context.policy().model()).streamUsage(true).build();
            return options;
        }

        private Prompt prepare(Prompt request) {
            if (!(request.getOptions() instanceof OllamaChatOptions options)) return request;
            if (delegate().getOptions() instanceof OpenAiChatOptions) {
                var target = OpenAiChatOptions.builder().model(context.policy().model()).temperature(0d)
                        .maxTokens(options.getNumPredict()).streamUsage(true);
                if (options.getOutputSchema() != null) target.outputSchema(options.getOutputSchema());
                return new Prompt(request.getInstructions(), target.build());
            }
            return new Prompt(request.getInstructions(), options.mutate().model(context.policy().model()).build());
        }

        private Call start() {
            try {
                if (blocked != null) throw new WorkspaceModels.Unavailable(blocked);
                return new Call(usage.begin(context, purpose + "." + stage, parentKey));
            } catch (WorkspaceModels.Unavailable denied) {
                blocked = denied.getMessage();
                throw denied;
            }
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            var client = delegate();
            var prepared = prepare(prompt);
            var call = start();
            try {
                var response = client.call(prepared);
                call.observe(response);
                call.close("COMPLETED");
                return response;
            } catch (RuntimeException error) {
                call.close("FAILED");
                throw providerFailure(error);
            }
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            return Flux.defer(() -> {
                var client = delegate();
                var prepared = prepare(prompt);
                var call = start();
                return Flux.defer(() -> client.stream(prepared))
                        .onErrorMap(ModelRun::providerFailure)
                        .publishOn(Schedulers.boundedElastic())
                        .doOnNext(call::observe)
                        .doOnComplete(() -> call.close("COMPLETED"))
                        .doOnError(error -> call.close("FAILED"))
                        .doOnCancel(() -> call.close("CANCELLED"));
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    // A provider error body may contain headers or customer data. Keep it out of graph events.
    private static RuntimeException providerFailure(Throwable error) {
        if (error instanceof io.github.liqihua.groundedrun.access.WorkAccess.Revoked revoked) return revoked;
        return new IllegalStateException("模型服务调用失败");
    }

    private final class Call {
        private final UUID id;
        private final AtomicBoolean closed = new AtomicBoolean();
        private Integer input;
        private Integer output;

        Call(UUID id) { this.id = id; }

        synchronized void observe(ChatResponse response) {
            var counts = response.getMetadata().getUsage();
            if (counts == null) return;
            // Cumulative metadata may be repeated. EmptyUsage reports zeros before the final event.
            if (counts.getPromptTokens() != null && counts.getPromptTokens() > 0) input = counts.getPromptTokens();
            if (counts.getCompletionTokens() != null && counts.getCompletionTokens() > 0) output = counts.getCompletionTokens();
        }

        synchronized void close(String status) {
            if (closed.compareAndSet(false, true)) usage.finish(id, status, input, output);
        }
    }
}
