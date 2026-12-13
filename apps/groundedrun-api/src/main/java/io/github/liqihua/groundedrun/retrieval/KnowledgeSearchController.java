package io.github.liqihua.groundedrun.retrieval;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.retrieval.SearchResult.*;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
class KnowledgeSearchController {
    record Search(String question, Mode mode) {}

    record Hit(
            String chunkId,
            String text,
            double score,
            Map<String, Object> source,
            Ranking ranking) {}

    record Explained(List<Hit> hits, Trace trace) {}

    private final KnowledgeRetriever retriever;

    KnowledgeSearchController(KnowledgeRetriever retriever) {
        this.retriever = retriever;
    }

    @PostMapping("/knowledge/search")
    Object search(
            @RequestBody Search search,
            @RequestAttribute("scope") LibraryScope scope,
            @RequestParam(defaultValue = "false") boolean explain) {
        String question = search.question() == null ? "" : search.question().strip();
        if (question.isEmpty() || question.length() > 512) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入 1 至 512 个字符的问题");
        }
        // Preserve the score and response shape expected by older vector-only clients.
        var result =
                retriever.search(
                        scope.query(question), search.mode() == null ? Mode.VECTOR : search.mode());
        var hits =
                result.matches().stream()
                        .map(
                                match -> {
                                    var d = match.document();
                                    return new Hit(
                                            d.getId(),
                                            d.getText(),
                                            d.getScore(),
                                            d.getMetadata(),
                                            match.ranking());
                                })
                        .toList();
        return explain ? new Explained(hits, result.trace()) : hits;
    }
}
