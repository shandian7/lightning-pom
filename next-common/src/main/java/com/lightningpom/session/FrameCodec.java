/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.session;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.CommandResultCore;
import com.lightningpom.protocol.CommandResultOutput;
import com.lightningpom.protocol.CommandResultProof;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.SvcPayloadIdentity;
import com.lightningpom.protocol.SvcPayloadLaunch;
import com.lightningpom.protocol.SvcPayloadRuntime;
import com.lightningpom.protocol.SvcPayloadVersion;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Encodes and decodes the frames that cross the agent boundary.
 *
 * <p>Only the header is interpreted here. Bodies stay as a tree until a caller asks for a concrete
 * record, so adding a message type never touches the codec.
 */
public final class FrameCodec {

    /**
     * A peer may not make the control plane allocate an unbounded string before rejecting it.
     */
    public static final int MAX_FRAME_CHARS = 262_144;

    /**
     * The one code that is not merely unknown: protocol 2.0 removed {@code COMMAND_DISPATCH} rather than
     * leaving a second way to name a directory. A 1.x peer that still sends it must fail the frame instead
     * of having it silently skipped, because skipping would leave a command that was dispatched nowhere.
     */
    private static final int REMOVED_COMMAND_DISPATCH = 6;

    /**
     * Unknown body fields are ignored on purpose: the protocol grows by appending fields to an existing record,
     * and an older peer has to keep answering a frame it only partly understands. A pull request with a registry
     * address reaching an agent that predates it is the concrete case - the agent uses what it knows and the
     * control plane's pairing check still stands on the side that holds the credential.
     *
     * <p>An unknown <em>enum</em> value inside a body is a frame-level refusal, not a session event: {@link #body}
     * wraps the conversion failure in {@link InvalidFrameException}, the control plane drops that one frame and
     * keeps the session, and the agent logs it and keeps reading. That is the deliberate forward-compatibility
     * boundary - a value this build has no branch for is never guessed at or nulled into a consumer, and adding
     * one therefore rides a protocol minor whose peers refuse the single frame they cannot interpret instead of
     * half-applying it.
     */
    private final ObjectMapper mapper = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .addMixIn(CommandResult.class, CommandResultMixin.class)
            .addMixIn(ServiceDefinitionPayload.class, ServiceDefinitionPayloadMixin.class)
            .build();

    /**
     * Keeps the wire shape of {@code COMMAND_RESULT} flat after its fields were grouped in the protocol record.
     * The protocol module stays free of Jackson; the unwrap instruction lives here, where the codec owns JSON.
     */
    public abstract static class CommandResultMixin {
        @JsonUnwrapped
        public abstract CommandResultCore core();

        @JsonUnwrapped
        public abstract CommandResultOutput output();

        @JsonUnwrapped
        public abstract CommandResultProof proof();
    }

    /** Keeps the wire shape of {@code SERVICE_DEFINITION} flat after its fields were grouped. */
    public abstract static class ServiceDefinitionPayloadMixin {
        @JsonUnwrapped
        public abstract SvcPayloadIdentity identity();

        @JsonUnwrapped
        public abstract SvcPayloadLaunch launch();

        @JsonUnwrapped
        public abstract SvcPayloadRuntime runtime();

        @JsonUnwrapped
        public abstract SvcPayloadVersion versionInfo();
    }

    public String encode(ProtocolVersion version, MsgType type, long seq, Instant issuedAt, Object body) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("major", version.major());
        frame.put("minor", version.minor());
        frame.put("type", type.code());
        frame.put("seq", seq);
        frame.put("issuedAt", issuedAt.getEpochSecond());
        if (body != null) {
            frame.put("body", body);
        }
        return mapper.writeValueAsString(frame);
    }

    public String encodeBody(Object body) {
        return mapper.writeValueAsString(body);
    }

    /**
     * Reads a payload that rides the cluster task queue rather than a socket frame.
     *
     * <p>The queue message has no header, but its payload shares the frames' body conventions - the same
     * records, the same flat wire shape. Letting each transport keep its own copy of that mapping is how a
     * grouped protocol record ends up encoded nested on one side and read flat on the other, so both go
     * through this one codec.
     */
    public <T> T decodeBody(String json, Class<T> type) {
        return mapper.readValue(json, type);
    }

    public DecodedFrame decode(String json) {
        if (json == null) {
            throw new InvalidFrameException("frame is null");
        }
        if (json.length() > MAX_FRAME_CHARS) {
            throw new InvalidFrameException("frame of " + json.length() + " characters exceeds the limit");
        }

        JsonNode root;
        try {
            root = mapper.readTree(json);
        } catch (RuntimeException e) {
            throw new InvalidFrameException("frame is not parseable", e);
        }
        if (root == null || !root.isObject()) {
            throw new InvalidFrameException("frame is not a JSON object");
        }

        int typeCode = requireIntegral(root, "type").asInt();
        MsgType type;
        try {
            type = MsgType.fromCode(typeCode);
        } catch (IllegalArgumentException e) {
            if (typeCode == REMOVED_COMMAND_DISPATCH) {
                throw new InvalidFrameException("message type code " + typeCode + " was removed in protocol 2.0", e);
            }
            // Append-only: a code this build does not know belongs to a newer peer and is skipped by the
            // caller, not treated as a malformed frame. The subtype is what lets that caller tell the two
            // apart without parsing the message.
            throw new UnknownFrameTypeException(typeCode);
        }

        return new DecodedFrame(
                new ProtocolVersion(
                        requireIntegral(root, "major").asInt(),
                        requireIntegral(root, "minor").asInt()),
                type,
                requireIntegral(root, "seq").asLong(),
                Instant.ofEpochSecond(requireIntegral(root, "issuedAt").asLong()),
                root.get("body"));
    }

    public <T> T body(DecodedFrame frame, Class<T> type) {
        if (!frame.hasBody()) {
            throw new InvalidFrameException("frame of type " + frame.type() + " carries no body");
        }
        try {
            return mapper.convertValue(frame.body(), type);
        } catch (RuntimeException e) {
            // A body that cannot become its record is a frame problem, not a session problem: both peers
            // already have a path for InvalidFrameException (the control plane answers ERROR, the agent
            // ignores the frame), and neither should lose the connection because one body was malformed.
            throw new InvalidFrameException(
                    "body of frame type " + frame.type() + " is not a " + type.getSimpleName(), e);
        }
    }

    /**
     * A header field has to actually be an integer. Jackson's {@code asInt()}/{@code asLong()} silently
     * answer 0 for a string, a boolean or a floating-point node, so a malformed frame used to arrive as
     * version 0.0 with sequence 0 instead of being refused at the boundary that can still name the field.
     */
    private static JsonNode requireIntegral(JsonNode root, String field) {
        JsonNode node = require(root, field);
        if (!node.isIntegralNumber()) {
            throw new InvalidFrameException("frame field '" + field + "' must be an integer");
        }
        return node;
    }

    private static JsonNode require(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            throw new InvalidFrameException("frame is missing '" + field + "'");
        }
        return node;
    }
}
