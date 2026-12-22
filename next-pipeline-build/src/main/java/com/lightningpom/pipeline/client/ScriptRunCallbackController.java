package com.lightningpom.pipeline.client;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The door the script-run callbacks knock on.
 *
 * <p>A tracked run's terminal state and its collected output cannot travel in the request that started it,
 * so the run's callbacks arrive here instead and are handed to the caller that asked for them. The
 * correlation id is what finds them: it was minted before the run started, so a callback that beats the
 * answer still lands on the right run.
 */
@RestController
@RequestMapping(UnwiredRunScriptUseCase.CALLBACK_PATH)
public class ScriptRunCallbackController {

    private final UnwiredRunScriptUseCase runScript;

    public ScriptRunCallbackController(UnwiredRunScriptUseCase runScript) {
        this.runScript = runScript;
    }

    /** The tracked run reached a terminal state. */
    @PostMapping("/" + UnwiredRunScriptUseCase.TERMINAL_EVENT)
    public void terminal(@RequestBody UnwiredRunScriptUseCase.TerminalEvent event) {
        runScript.terminal(event);
    }

    /** The tracked run produced one collected output chunk. */
    @PostMapping("/" + UnwiredRunScriptUseCase.OUTPUT_EVENT)
    public void output(@RequestBody UnwiredRunScriptUseCase.OutputEvent event) {
        runScript.output(event);
    }
}
