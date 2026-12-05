package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.ai.AiService;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * The minimal model surface: one masked configuration read and one server-sent completion stream.
 *
 * <p>The request never carries a base URL or a model name. Those come from the tenant's own variables layered
 * over the deployment defaults, so a caller cannot turn this route into a general outbound HTTP proxy.
 */
@RestController
@RequestMapping("/api/v1/ai")
public class AiController {

    static final int MAX_PROMPT_CHARS = 8_000;

    private final AiService service;

    public AiController(AiService service) {
        this.service = service;
    }

    @GetMapping("/config")
    public AiService.ConfigView config(@AuthenticationPrincipal Principal caller) {
        return service.config(caller);
    }

    @PostMapping(
            value = "/chat",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@AuthenticationPrincipal Principal caller, @RequestBody AiChatRequest body) {
        SseEmitter emitter = new SseEmitter(-1L);
        String prompt = body == null ? null : body.prompt();
        boolean structured = body != null && Boolean.TRUE.equals(body.structured());
        Thread.ofVirtual().start(() -> {
            try {
                if (prompt == null || prompt.isBlank() || prompt.length() > MAX_PROMPT_CHARS) {
                    throw new IllegalArgumentException("a prompt is required and must be at most 8000 characters");
                }
                StringBuilder answer = new StringBuilder();
                service.chat(caller, prompt, structured, fragment -> {
                    answer.append(fragment);
                    send(emitter, "delta", fragment);
                });
                send(emitter, "done", structured ? answer.toString() : "OK");
                emitter.complete();
            } catch (IllegalArgumentException | IllegalStateException | AuthorizationException failure) {
                send(emitter, "error", failure.getClass().getSimpleName());
                emitter.complete();
            }
        });
        return emitter;
    }

    private static void send(SseEmitter emitter, String name, String data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data));
        } catch (java.io.IOException _) {
            // The client went away; the stream's own lifecycle ends here either way.
        }
    }

    /** The only caller-controlled part of a completion: the text, and whether to demand strict JSON. */
    public record AiChatRequest(String prompt, Boolean structured) {}
}
