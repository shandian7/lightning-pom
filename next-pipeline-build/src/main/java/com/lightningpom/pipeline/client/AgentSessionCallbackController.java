package com.lightningpom.pipeline.client;

import com.lightningpom.protocol.StageActivityAck;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The door the agent session broker knocks on.
 *
 * <p>The broker cannot hold a listener, so it holds an address instead; this controller is that address.
 * Each callback is handed straight to the listener the platform wired, so the pipeline service sees exactly
 * what it would have seen in one process.
 */
@RestController
@RequestMapping(UnwiredAgentSessionHandler.CALLBACK_PATH)
public class AgentSessionCallbackController {

    private final UnwiredAgentSessionHandler handler;

    public AgentSessionCallbackController(UnwiredAgentSessionHandler handler) {
        this.handler = handler;
    }

    /** A stage ended: the cancellation that was waiting for it may now be answered. */
    @PostMapping("/stage-exit-acks")
    public void stageExitAcks(@RequestBody UnwiredAgentSessionHandler.StageExitAckEvent event) {
        handler.stageExitAck(event);
    }

    /** An agent came back: whatever it was running has to be reconciled. */
    @PostMapping("/agent-reconnects")
    public void agentReconnects(@RequestBody UnwiredAgentSessionHandler.AgentReconnectEvent event) {
        handler.agentReconnect(event);
    }

    /** A runner says what it is still running; the acknowledgement travels back in the answer. */
    @PostMapping("/stage-activities")
    public StageActivityAck stageActivities(@RequestBody UnwiredAgentSessionHandler.StageActivityEvent event) {
        return handler.stageActivity(event);
    }
}
