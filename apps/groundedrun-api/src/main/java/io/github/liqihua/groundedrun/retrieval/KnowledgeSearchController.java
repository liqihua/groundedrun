package io.github.liqihua.groundedrun.retrieval;

import java.util.List;
import java.util.Map;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class KnowledgeSearchController {
    record Search(String question) {}
    record Hit(String chunkId, String text, double score, Map<String, Object> source) {}

    private final DocumentRetriever retriever;

    KnowledgeSearchController(DocumentRetriever retriever) {
        this.retriever = retriever;
    }

    @PostMapping("/knowledge/search")
    List<Hit> search(@RequestBody Search search, @RequestAttribute("scope") LibraryScope scope) {
        String question = search.question() == null ? "" : search.question().strip();
        if (question.isEmpty() || question.length() > 512) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入 1 至 512 个字符的问题");
        }
        return retriever.retrieve(scope.query(question)).stream()
            .map(d -> new Hit(d.getId(), d.getText(), d.getScore(), d.getMetadata())).toList();
    }
}
