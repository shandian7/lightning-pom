package com.lightningpom.session;

import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import java.time.Instant;
import tools.jackson.databind.JsonNode;

/**
 * A decoded frame. The body stays a tree until a caller names the type it expects, which keeps the
 * codec free of a message registry that would have to change on every new record.
 */
public record DecodedFrame(ProtocolVersion version, MsgType type, long seq, Instant issuedAt, JsonNode body) {

    public boolean hasBody() {
        return body != null && !body.isNull();
    }
}
