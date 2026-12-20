package io.github.liqihua.groundedrun.experience;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.experience.ExperienceStore.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/chat/experiences")
class ExperienceController {
    record Create(Content content, Reference source) {}
    record Edit(Integer version, Content content) {}

    private final ExperienceStore store;
    private final ExperienceExtractor extractor;
    private final String model;

    ExperienceController(ExperienceStore store, ExperienceExtractor extractor,
                         @Value("${spring.ai.ollama.chat.model}") String model) {
        this.store = store;
        this.extractor = extractor;
        this.model = model;
    }

    @GetMapping
    Page<Entry> list(@RequestAttribute("scope") LibraryScope scope, @RequestParam(defaultValue="") String q,
                     @RequestParam(defaultValue="") String state, @RequestParam(defaultValue="") String category,
                     @RequestParam(defaultValue="1") int page) {
        return store.list(scope, q, state, category, page);
    }

    @GetMapping("/sources")
    Page<Source> sources(@RequestAttribute("scope") LibraryScope scope, @RequestParam(defaultValue="") String kind,
                         @RequestParam(required=false) UUID runId, @RequestParam(defaultValue="1") int page) {
        return store.sources(scope, kind, runId, page);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Entry create(@RequestAttribute("scope") LibraryScope scope, @RequestBody Create form) {
        return store.create(scope, form.content(), form.source(), null);
    }

    @PostMapping("/extract")
    @ResponseStatus(HttpStatus.CREATED)
    Entry extract(@RequestAttribute("scope") LibraryScope scope, @RequestBody Reference ref) {
        var source = store.resolve(scope, ref);
        return store.create(scope, extractor.extract(source), ref, model);
    }

    @GetMapping("/{experience}")
    Entry get(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID experience) {
        return store.get(scope, experience);
    }

    @GetMapping("/{experience}/history")
    List<Revision> history(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID experience) {
        return store.history(scope, experience);
    }

    @PutMapping("/{experience}")
    Entry edit(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID experience, @RequestBody Edit form) {
        return store.edit(scope, experience, form.version(), form.content());
    }

    @PostMapping("/{experience}/review")
    Entry review(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID experience, @RequestBody Decision form) {
        return store.decide(scope, experience, form);
    }

    @DeleteMapping("/{experience}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID experience, @RequestParam int version) {
        store.remove(scope, experience, version);
    }
}
