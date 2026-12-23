package com.lightningpom.core.port;

import com.lightningpom.core.agent.AgentRecord;

/** The agent's write face (M15-9): every action is explicit, bounded, and confined to the agent's roots. */
public interface FileWriteGateway {

    String writeText(AgentRecord agent, String rootId, String path, String content);

    void mkdir(AgentRecord agent, String rootId, String path);

    void rename(AgentRecord agent, String rootId, String path, String targetPath);

    void delete(AgentRecord agent, String rootId, String path);

    void chmod(AgentRecord agent, String rootId, String path, String mode);
}
