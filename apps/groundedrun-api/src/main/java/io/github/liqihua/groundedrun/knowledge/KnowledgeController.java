package io.github.liqihua.groundedrun.knowledge;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/knowledge/documents")
class KnowledgeController {
    private final KnowledgeService service;

    KnowledgeController(KnowledgeService service) {
        this.service = service;
    }

    @GetMapping
    List<KnowledgeService.Document> list() {
        return service.list();
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<KnowledgeService.Upload> upload(@RequestParam MultipartFile file) throws IOException {
        var result = service.importFile(file.getOriginalFilename(), file.getBytes());
        return ResponseEntity.status(result.reused() ? 200 : 201).body(result);
    }

    @GetMapping("/{id}/versions")
    List<KnowledgeService.Version> versions(@PathVariable UUID id) {
        return service.versions(id);
    }

    @PostMapping("/{id}/versions/{versionId}/retry-index")
    ResponseEntity<Map<String, String>> retryIndex(@PathVariable UUID id, @PathVariable UUID versionId) {
        service.retryIndex(id, versionId);
        return ResponseEntity.accepted().body(Map.of("indexState", "pending"));
    }

    @GetMapping("/{id}/versions/{versionId}")
    KnowledgeService.Snapshot snapshot(@PathVariable UUID id, @PathVariable UUID versionId) {
        return service.snapshot(id, versionId);
    }
}
