package io.github.liqihua.groundedrun.memory;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.memory.PersonalMemory.*;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.NO_CONTENT;

@RestController
@RequestMapping("/chat/memories")
class MemoryController {
    private final PersonalMemory memory;

    MemoryController(PersonalMemory memory) { this.memory = memory; }

    @GetMapping
    List<Entry> list(@RequestAttribute("scope") LibraryScope scope, @ModelAttribute Target target) {
        return memory.list(scope,target);
    }

    @PostMapping
    @ResponseStatus(NO_CONTENT)
    void create(@RequestAttribute("scope") LibraryScope scope, @ModelAttribute Target target, @RequestBody Fact fact) {
        memory.fact(scope,target,null,fact);
    }

    @PutMapping("/{memoryId}")
    @ResponseStatus(NO_CONTENT)
    void update(@RequestAttribute("scope") LibraryScope scope, @ModelAttribute Target target,
                @PathVariable UUID memoryId, @RequestBody Fact fact) {
        memory.fact(scope,target,memoryId,fact);
    }

    @PostMapping("/summary")
    @ResponseStatus(NO_CONTENT)
    void summary(@RequestAttribute("scope") LibraryScope scope, @ModelAttribute Target target, @RequestBody Summary summary) {
        memory.summarize(scope,target,summary);
    }

    @PutMapping("/{memoryId}/state")
    @ResponseStatus(NO_CONTENT)
    void state(@RequestAttribute("scope") LibraryScope scope, @ModelAttribute Target target,
               @PathVariable UUID memoryId, @RequestBody Setting setting) {
        memory.change(scope,target,memoryId,setting,false);
    }

    @DeleteMapping("/{memoryId}")
    @ResponseStatus(NO_CONTENT)
    void remove(@RequestAttribute("scope") LibraryScope scope, @ModelAttribute Target target,
                @PathVariable UUID memoryId, @RequestParam UUID revision) {
        memory.change(scope,target,memoryId,new Setting(revision,null),true);
    }

    record Preview(String query) {}

    @PostMapping("/preview")
    List<Hit> preview(@RequestAttribute("scope") LibraryScope scope, @ModelAttribute Target target,
                      @RequestBody Preview preview) {
        return memory.rank(scope,target,preview.query(),null);
    }
}
