package io.github.liqihua.groundedrun.chat;

import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/chat")
class ChatController {
    record Ask(String question) {}
    private final ChatService chat;
    private final ChatRuns store;

    ChatController(ChatService chat, ChatRuns store) { this.chat = chat; this.store = store; }

    @GetMapping("/threads")
    List<ChatRuns.ThreadInfo> threads() { return store.threads(); }

    @GetMapping("/threads/{threadId}")
    List<ChatRuns.Run> thread(@PathVariable UUID threadId) { return store.thread(threadId); }

    @GetMapping("/runs/{runId}")
    ChatRuns.Detail detail(@PathVariable UUID runId) { return store.detail(runId); }

    @PostMapping(value="/threads/{threadId}/runs", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter ask(@PathVariable UUID threadId, @RequestBody Ask ask, HttpServletResponse response) {
        String question = ask.question() == null ? "" : ask.question().strip();
        if (question.isEmpty() || question.length() > 512) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入 1 至 512 个字符的问题");
        }
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Accel-Buffering", "no");
        return chat.ask(threadId, question);
    }
}
