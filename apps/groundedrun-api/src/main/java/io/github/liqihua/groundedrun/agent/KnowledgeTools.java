package io.github.liqihua.groundedrun.agent;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.knowledge.KnowledgeService;
import io.github.liqihua.groundedrun.knowledge.KnowledgeService.Document;
import io.github.liqihua.groundedrun.retrieval.KnowledgeRetriever;
import io.github.liqihua.groundedrun.retrieval.SupportQuestion;
import io.github.liqihua.groundedrun.retrieval.SearchResult.Mode;
import io.github.liqihua.groundedrun.sources.SourceManager;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
class KnowledgeTools {
    record Observation(String summary, List<?> items, List<UUID> documents) {}
    record FileInfo(UUID documentId, String name, String sourceType, String sourceName, boolean withdrawn) {}
    record Status(FileInfo file, int latestVersion, Integer searchableVersion, String parseState,
                  String indexState, int indexedCount, int totalChunks) {}
    record Revision(@JsonIgnore UUID documentId, @JsonIgnore String documentName, UUID versionId,
                    int number, OffsetDateTime createdAt, String parseState) {}
    record Hit(UUID documentId, String name, int version, String versionId, String chunkId, String excerpt) {}

    private final KnowledgeService knowledge;
    private final KnowledgeRetriever retriever;
    private final SourceManager sources;
    private final LibraryAccess access;

    KnowledgeTools(KnowledgeService knowledge, KnowledgeRetriever retriever, SourceManager sources, LibraryAccess access) {
        this.knowledge = knowledge;
        this.retriever = retriever;
        this.sources = sources;
        this.access = access;
    }

    Observation execute(AgentTool tool, LibraryScope scope, String value, boolean fromAgent, boolean exactName, boolean support, UUID run, int sequence) {
        return switch (tool) {
            case DOCUMENTS -> {
                var files = knowledge.find(scope.library(), value, 10).stream().map(KnowledgeTools::info).toList();
                String summary = files.isEmpty() ? "未找到匹配的文档。" : "匹配文档：" +
                        files.stream().map(FileInfo::name).collect(Collectors.joining("、")) + "。";
                yield new Observation(summary, files, files.stream().map(FileInfo::documentId).toList());
            }
            case STATUS -> {
                var doc = resolve(scope, value, exactName);
                var status = new Status(info(doc), doc.latestVersion(), doc.searchableVersion(), doc.parseState(),
                        doc.indexState(), doc.indexedCount(), doc.totalChunks());
                yield new Observation(diagnose(status), List.of(status), List.of(doc.id()));
            }
            case VERSIONS -> {
                var doc = resolve(scope, value, exactName);
                var revisions = knowledge.versions(doc.id(), 10).stream()
                        .map(v -> new Revision(doc.id(), doc.name(), v.id(), v.number(), v.createdAt(), v.parseState())).toList();
                String summary = doc.name() + " 最近版本：" + revisions.stream().map(v -> "V" + v.number())
                        .collect(Collectors.joining("、")) + "。";
                yield new Observation(summary, revisions, List.of(doc.id()));
            }
            case SEARCH -> {
                var question = support ? SupportQuestion.detect(value) : null;
                var hits = retriever.search(scope.query(support ? SupportQuestion.lookup(value) : value, run, "tool:" + sequence), Mode.HYBRID).matches().stream().limit(5).map(m -> {
                    var doc = m.document();
                    var meta = doc.getMetadata();
                    String text = doc.getText();
                    return new Hit(UUID.fromString((String) meta.get("documentId")), (String) meta.get("documentName"),
                            (Integer) meta.get("versionNumber"), (String) meta.get("versionId"), doc.getId(),
                            question != null ? question.excerpt(text) : text.length() <= 240 ? text : text.substring(0, 240) + "…");
                }).toList();
                String summary = hits.isEmpty() ? "当前检索没有命中。" : "检索命中：" +
                        hits.stream().map(hit -> hit.name() + " V" + hit.version()).distinct()
                                .collect(Collectors.joining("、")) + "。";
                yield new Observation(summary, hits, hits.stream().map(Hit::documentId).distinct().toList());
            }
            case SYNC -> {
                var rows = sources.syncStatus(scope, value);
                // Named requests must never expand to every source, even if the name is absent.
                if (fromAgent && !value.isBlank() && rows.size() > 1) {
                    var exact = rows.stream().filter(r -> r.name().equalsIgnoreCase(value)).toList();
                    if (exact.size() != 1) throw new ResponseStatusException(HttpStatus.CONFLICT);
                    rows = exact;
                }
                String summary = rows.isEmpty() ? "未找到匹配的在线知识源。" : rows.stream()
                        .map(KnowledgeTools::syncSummary)
                        .collect(Collectors.joining());
                yield new Observation(summary, rows, List.of());
            }
        };
    }

    private static String syncSummary(SourceManager.SyncStatus source) {
        String state = switch (source.status()) {
            case "never" -> "尚未同步";
            case "queued" -> "等待同步";
            case "running" -> "正在同步";
            case "success" -> "最近一次同步成功";
            case "failed" -> "最近一次同步失败，失败 " + source.failures() + " 项";
            default -> "同步状态未知";
        };
        return source.name() + (source.enabled() ? "" : "（已停用）") + state + "。";
    }

    private static FileInfo info(Document doc) {
        return new FileInfo(doc.id(), doc.name(), doc.sourceType(), doc.sourceName(), doc.withdrawnAt() != null);
    }

    private Document resolve(LibraryScope scope, String value, boolean exactName) {
        // Exact matches sort first. Never silently select the newest of two equally plausible files.
        var docs = knowledge.find(scope.library(), value, 2);
        if (docs.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var doc = docs.getFirst();
        if (exactName && !doc.name().equalsIgnoreCase(value)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (docs.size() > 1 && !doc.id().toString().equals(value)
                && (!doc.name().equalsIgnoreCase(value) || docs.getLast().name().equalsIgnoreCase(value))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        access.requireDocument(scope, doc.id());
        return doc;
    }

    static String diagnose(Status status) {
        String title = status.file().name() + " 最新版本为 V" + status.latestVersion() + "。";
        if (status.file().withdrawn()) return title + "文档已下架，无法用于新检索。";
        String published = status.searchableVersion() == null ? "当前没有可检索版本。"
                : "当前可检索版本为 V" + status.searchableVersion() + "。";
        String reason = switch (status.parseState()) {
            case "failed" -> "最新版本解析失败，请检查原件后重试解析。";
            case "pending" -> "最新版本等待解析完成。";
            default -> switch (status.indexState()) {
                case "failed" -> "最新版本索引失败，请检查索引服务后重试索引。";
                case "ready" -> "最新版本索引已就绪。";
                default -> "最新版本正在等待索引完成。";
            };
        };
        return title + reason + published;
    }
}
