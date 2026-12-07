package io.github.liqihua.groundedrun.knowledge;

import io.github.liqihua.groundedrun.retrieval.IndexCatalog;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/knowledge/documents")
class KnowledgeController {
    private final KnowledgeService service;

    private final OriginalFiles originals;
    private final IndexCatalog indexes;

    KnowledgeController(KnowledgeService service, OriginalFiles originals, IndexCatalog indexes) {
        this.originals = originals;
        this.indexes = indexes;
        this.service = service;
    }

    @GetMapping
    List<KnowledgeService.Document> list() {
        return service.list();
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<KnowledgeService.Upload> upload(
            @RequestParam MultipartFile file,
            @RequestParam(defaultValue = "false") boolean createOnly)
            throws IOException {
        var result =
                service.importFile(null, createOnly, file.getOriginalFilename(), file.getBytes());
        return ResponseEntity.status(result.reused() ? 200 : 201).body(result);
    }

    @PostMapping(value = "/{id}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<KnowledgeService.Upload> uploadVersion(
            @PathVariable UUID id, @RequestParam MultipartFile file) throws IOException {
        var result = service.importFile(id, false, file.getOriginalFilename(), file.getBytes());
        return ResponseEntity.status(result.reused() ? 200 : 201).body(result);
    }

    @GetMapping("/{id}/versions/{versionId}/original")
    ResponseEntity<byte[]> download(@PathVariable UUID id, @PathVariable UUID versionId) {
        var file = originals.read(id, versionId);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(file.originalName(), StandardCharsets.UTF_8)
                                .build()
                                .toString())
                .body(file.bytes());
    }

    @PostMapping("/{id}/versions/{versionId}/migrate-original")
    ResponseEntity<Void> migrate(@PathVariable UUID id, @PathVariable UUID versionId) {
        originals.migrate(id, versionId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/index-status")
    IndexCatalog.Status indexStatus() {
        return indexes.status();
    }

    @PostMapping("/index-status/retry")
    Map<String, Integer> retryTarget() {
        return Map.of("retried", indexes.retryTarget());
    }

    @GetMapping("/{id}/versions")
    List<KnowledgeService.Version> versions(@PathVariable UUID id) {
        return service.versions(id);
    }

    @PostMapping("/{id}/versions/{versionId}/retry-index")
    ResponseEntity<Map<String, String>> retryIndex(
            @PathVariable UUID id, @PathVariable UUID versionId) {
        service.retryIndex(id, versionId);
        return ResponseEntity.accepted().body(Map.of("indexState", "pending"));
    }

    @GetMapping("/{id}/versions/{versionId}")
    KnowledgeService.Snapshot snapshot(@PathVariable UUID id, @PathVariable UUID versionId) {
        return service.snapshot(id, versionId);
    }
}
