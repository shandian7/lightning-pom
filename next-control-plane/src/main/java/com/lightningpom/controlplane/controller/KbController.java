package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.kb.KbService;
import com.lightningpom.core.kb.KbSourceType;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The tenant's knowledge base: document ingestion and the three retrieval modes the console compares. */
@RestController
@RequestMapping("/api/v1/kb")
public class KbController {

    private final KbService kb;

    public KbController(KbService kb) {
        this.kb = kb;
    }

    @GetMapping("/documents")
    public PageResult<KbService.DocumentView> documents(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(required = false) Integer current,
            @RequestParam(required = false) Integer size) {
        return kb.page(caller, PageRequest.of(current, size));
    }

    @PostMapping("/documents")
    @ResponseStatus(HttpStatus.CREATED)
    public KbService.DocumentView ingest(@AuthenticationPrincipal Principal caller, @RequestBody Ingest request) {
        return kb.ingest(
                caller,
                request.title(),
                KbSourceType.valueOf(request.sourceType()),
                request.sourceRef(),
                request.content());
    }

    @DeleteMapping("/documents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        kb.delete(caller, id);
    }

    @PostMapping("/search")
    public KbService.SearchView search(@AuthenticationPrincipal Principal caller, @RequestBody Search request) {
        return kb.search(caller, request.query(), KbService.Mode.valueOf(request.mode()), request.topK());
    }

    public record Ingest(String title, String sourceType, String sourceRef, String content) {}

    public record Search(String query, String mode, int topK) {}
}
