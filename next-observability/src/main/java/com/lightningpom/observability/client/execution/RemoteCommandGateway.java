package com.lightningpom.observability.client.execution;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** The command channel, reached over the access gateway's internal door. */
public final class RemoteCommandGateway implements CommandGateway {

    private static final String SERVICE = "access-gateway";

    private final RestClient http;

    public RemoteCommandGateway(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
        try {
            return http.post()
                    .uri("/internal/command-gateway/dispatch")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new DispatchRequest(ref(agent), spec))
                    .retrieve()
                    .body(CommandResult.class);
        } catch (RestClientException failure) {
            throw ExecutionErrorDecoder.commandDispatch("CommandGateway.dispatch", spec, failure);
        }
    }

    @Override
    public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
        try {
            AbortResponse answer = http.post()
                    .uri("/internal/command-gateway/abort")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new AbortRequest(ref(agent), commandId, reason, at.toEpochMilli()))
                    .retrieve()
                    .body(AbortResponse.class);
            return AbortOutcome.valueOf(answer.outcome());
        } catch (RestClientException failure) {
            throw ExecutionErrorDecoder.commandAbort("CommandGateway.abort", failure);
        }
    }

    @Override
    public void disconnect(AgentId agent, String reason) {
        try {
            http.post()
                    .uri("/internal/command-gateway/disconnect-by-id")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new DisconnectByIdRequest(agent.toString(), reason))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException failure) {
            throw ExecutionErrorDecoder.commandAbort("CommandGateway.disconnect", failure);
        }
    }

    private static AgentRef ref(AgentRecord agent) {
        return new AgentRef(agent.tenant().toString(), agent.id().toString());
    }

    /** The gateway's agent reference: both halves of the roster key. */
    public record AgentRef(String tenantId, String agentId) {}

    @Override
    public String toString() {
        return "RemoteCommandGateway[" + SERVICE + "]";
    }

    public record DispatchRequest(AgentRef agent, CommandExecutionSpec spec) {}

    public record AbortRequest(AgentRef agent, String commandId, String reason, long nowEpochMillis) {}

    public record AbortResponse(String outcome) {}

    public record DisconnectByIdRequest(String agentId, String reason) {}
}
