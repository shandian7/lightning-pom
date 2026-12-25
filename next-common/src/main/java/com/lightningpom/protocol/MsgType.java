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
package com.lightningpom.protocol;

/**
 * Message discriminators on the agent session. Codes are part of the wire contract: append only, so a peer
 * that meets an unknown code ignores it rather than misreads it. The one exception is a major version: 2.0
 * removed {@code COMMAND_DISPATCH}(6) rather than leaving a second way to name a directory, and a peer from
 * before that cut fails to decode it instead of silently accepting a frame it can no longer honour.
 */
public enum MsgType {
    HELLO(1),
    HELLO_ACK(2),
    CHALLENGE(3),
    CHALLENGE_ANSWER(4),
    HEARTBEAT(5),
    COMMAND_ABORT(7),
    COMMAND_RESULT(8),
    ERROR(9),
    FILE_OPEN(10),
    FILE_OPEN_ACK(11),
    FILE_CHUNK(12),
    FILE_ACK(13),
    FILE_CLOSE(14),
    FILE_FINISHED(15),
    FILE_PULL_REQUEST(16),
    FILE_PULL_AVAILABLE(17),
    FILE_CANCEL(18),
    /*
     * Docker reads. One request frame names which list is wanted; four result frames keep the
     * payloads typed, and one failure frame carries the answer an ERROR frame cannot: the control plane
     * refuses ERROR on the agent endpoint, and a listing that failed is not a protocol violation.
     */
    DOCKER_LIST_REQUEST(19),
    DOCKER_CONTAINERS_RESULT(20),
    DOCKER_IMAGES_RESULT(21),
    DOCKER_NETWORKS_RESULT(22),
    DOCKER_VOLUMES_RESULT(23),
    DOCKER_FAILED(24),
    /* Container actions: one request names the action, one result says it was carried out. */
    DOCKER_ACTION_REQUEST(25),
    DOCKER_ACTION_RESULT(26),
    /*
     * Images. A pull is the one long Docker action, so its answer is three frames: the request, any
     * number of advisory progress frames, and one result. Image removal reuses the failure frame and needs
     * only its own request/result pair because there is nothing to watch.
     */
    DOCKER_PULL_REQUEST(27),
    DOCKER_PULL_PROGRESS(28),
    DOCKER_PULL_RESULT(29),
    DOCKER_IMAGE_REMOVE_REQUEST(30),
    DOCKER_IMAGE_REMOVE_RESULT(31),
    /**
     * Stops a pull the control plane no longer waits for. An older agent does not know the code, fails to
     * decode it, and ignores the frame - the pull keeps running there, which is the behaviour that existed before
     * this frame and the reason the cancellation is an optimisation of the engine's work rather than a safety
     * property of the control plane.
     */
    DOCKER_PULL_CANCEL(32),
    /*
     * Container logs. One request opens a stream, any number of chunks follow it, and one close ends it;
     * a cancel stops a follow stream the control plane no longer reads. A snapshot is the same conversation: it
     * sends its tail as chunks and closes, so the control plane has one shape to consume. An engine failure keeps
     * using DOCKER_FAILED, correlated by the same request id, because "the stream ended" and "the engine broke"
     * are different next steps.
     */
    DOCKER_LOG_OPEN(33),
    DOCKER_LOG_CHUNK(34),
    DOCKER_LOG_CLOSE(35),
    DOCKER_LOG_CANCEL(36),
    /*
     * Interactive exec. One OPEN starts a process with argv, any number of INPUT frames feed its stdin,
     * OUTPUT frames carry its two pipes back, CLOSE ends stdin without ending the process, and EXIT ends the
     * conversation with the code the engine reported. CANCEL is the control plane giving up early; it still
     * ends with EXIT, because a terminated process is an outcome rather than a protocol failure. An engine
     * that never started the process answers with DOCKER_FAILED, correlated by the same request id.
     */
    DOCKER_EXEC_OPEN(37),
    DOCKER_EXEC_OUTPUT(38),
    DOCKER_EXEC_INPUT(39),
    DOCKER_EXEC_CLOSE(40),
    DOCKER_EXEC_EXIT(41),
    DOCKER_EXEC_CANCEL(42),
    /*
     * Build sessions. One OPEN asks a runner to clone and execute one configuration, any number of
     * LOG_CHUNK frames carry the command's two pipes back in write order, and one END closes the session
     * with the exit code or the platform's own reason. CANCEL stops a build early and still ends with END,
     * because a stopped build is an outcome. The runner answers a second OPEN while one is running with
     * END(failed=BUSY): one build per machine, the same cap the log stream and the exec terminal take.
     */
    BUILD_OPEN(43),
    BUILD_LOG_CHUNK(44),
    BUILD_END(45),
    BUILD_CANCEL(46),

    /*
     * Container builds. A sibling of BUILD_OPEN rather than a field on it: the context is the same
     * cloned workspace, but the payload is a Dockerfile path and a tag, not a command. The answer is the
     * same LOG_CHUNK stream and the same one END, and CANCEL stops it the same way - one build per machine
     * whichever kind it is, so the slot and the terminal frames are shared.
     */
    DOCKER_BUILD_OPEN(47),

    /*
     * Swarm reads. One request frame names which list is wanted and three result frames keep the
     * payloads typed, the same shape the Docker lists use. The failure frame is the one Docker already has:
     * the engine was asked and did not answer, and a machine that is not a Swarm manager is not a protocol
     * violation either - it is an answer, with a reason that says which one.
     */
    SWARM_LIST_REQUEST(48),
    SWARM_NODES_RESULT(49),
    SWARM_SERVICES_RESULT(50),
    SWARM_TASKS_RESULT(51),
    /*
     * Service lifecycle. One request names the action and carries its own bounded arguments, one result
     * says the engine accepted it. A service that stopped is an outcome the caller reads back on the service
     * list, so there is no state in the answer - the same shape the container action frame has. The confirmation
     * a destructive action needs travels in the request and is checked on the agent before the engine is asked.
     */
    SWARM_SERVICE_ACTION_REQUEST(52),
    SWARM_SERVICE_ACTION_RESULT(53),
    /*
     * Full service specification. One request carries the whole spec to create or rewrite a service;
     * one result says the engine accepted it and carries the id it assigned on create. The spec is one typed
     * record, never a JSON string, so every field group is validated at the edge before it reaches the engine.
     */
    SWARM_SERVICE_UPSERT_REQUEST(54),
    SWARM_SERVICE_UPSERT_RESULT(55),
    /*
     * Service and task logs. The container log shape is reused - one OPEN, any number of CHUNK frames and
     * exactly one CLOSE, with CANCEL stopping it - because the operator's actions are the same; only the target
     * changes from a container id to a (service|task, id) pair. The bodies of CHUNK/CLOSE/CANCEL are the log
     * records already defined for container logs, so the sequence and close-reason vocabularies do not fork.
     */
    SWARM_LOG_OPEN(56),
    SWARM_LOG_CHUNK(57),
    SWARM_LOG_CLOSE(58),
    SWARM_LOG_CANCEL(59),
    /*
     * Host resource samples. Unsolicited after the handshake, one frame per interval, no request/answer
     * pair: a sample is a fact about the machine, and a control plane that misses one simply waits for the next.
     */
    NODE_METRICS(60),
    /*
     * File deletion. One request names the root and the relative path of one file, one result says
     * whether it is gone. The pair is separate from the transfer frames because no bytes move: a rollback
     * that removes a file the release created has to reach the machine by some door, and the command channel
     * would be a shell in the middle of a data path.
     */
    FILE_DELETE_REQUEST(61),
    FILE_DELETE_RESULT(62),
    /*
     * SVN builds. A sibling of BUILD_OPEN, like the container frame: the same workspace, command and
     * one-end session, but the source is checked out by the system svn client at an optional revision. The
     * reserved SVN range starts here; the control plane only sends it to a runner advertising build.svn.
     */
    SVN_BUILD_OPEN(63),
    /*
     * The SVN revision poll. One request asks what a URL currently resolves to, one result answers
     * with the revision or the platform reason the client failed. It is a pair of its own rather than a field
     * on the build frame: a poll has no workspace, command, run row or transcript, and an old runner that
     * ignored an unknown field on SVN_BUILD_OPEN would silently turn a poll into a build.
     */
    SVN_INFO_REQUEST(64),
    SVN_INFO_RESULT(65),
    /*
     * Constant services. One definition frame carries the full definition/version (or a delete), the
     * ack says whether the agent cached it, desired-state asks for start/stop/restart, and the action/result
     * plus runtime report are the supervisor's answer. 75-76 carry logs; 77 is the post-reconcile snapshot
     * 78-79 stay reserved for a later runAs dimension.
     */
    SERVICE_DEFINITION(70),
    SERVICE_DEFINITION_ACK(71),
    SERVICE_DESIRED_STATE(72),
    SERVICE_ACTION_RESULT(73),
    SERVICE_RUNTIME(74),
    /*
     * Logs. One request asks for a bounded tail or for the service's files to be cleared; one result
     * carries the text (or the clear count) and whether older lines were left behind. 77-79 stay reserved for
     * a later health/runAs dimension.
     */
    SERVICE_LOG_REQUEST(75),
    SERVICE_LOG_RESULT(76),
    /*
     * The reconcile boundary. After an agent authenticates, the control plane re-delivers every
     * definition it still owns, then names the complete set. Anything the agent cached that is not named is a
     * definition deleted while the machine was offline; the agent stops it and keeps a tombstone so a stale
     * frame cannot bring it back.
     */
    SERVICE_SNAPSHOT(77),
    /*
     * Read-only file management. One request names ROOTS, LIST or READ_TEXT for a path relative to
     * a root the agent configured; one result carries the listing or a bounded text preview. No frame here
     * can write: the write half is a separate family, and the separation is what lets the read face be promised safely.
     */
    FILE_MANAGE_REQUEST(78),
    FILE_MANAGE_RESULT(79),
    /* The write half: one explicit action, one bounded answer. No shell and no archive plumbing here. */
    FILE_WRITE_REQUEST(80),
    FILE_WRITE_RESULT(81),
    /*
     * Agent signed self-upgrade. The package bytes ride the existing FILE_OPEN/FILE_CHUNK/FILE_CLOSE
     * frames under a reserved upgrade root, so no new frame carries bytes; these five carry the conversation
     * around them. OFFER names the package, digest, signature and a public-key copy the agent compares against
     * its LOCAL anchor; OFFER_ACK accepts or refuses before a byte moves. The agent stages and verifies, reports
     * STAGED, and only APPLY crosses the point of no return: the agent writes a detached helper, answers
     * APPLY_ACK and exits 0. REPORT also carries the helper's own outcome (ROLLED_BACK/LOCAL_FAILED) read from
     * its result file after the restart, so the control plane reads what happened rather than guessing.
     */
    AGENT_UPGRADE_OFFER(82),
    AGENT_UPGRADE_OFFER_ACK(83),
    AGENT_UPGRADE_REPORT(84),
    AGENT_UPGRADE_APPLY(85),
    AGENT_UPGRADE_APPLY_ACK(86),
    /**
     * Byte-level progress while the package moves and is staged. REPORT stays the phase verdict; this frame
     * is the percentage in between, so the console's job row can move while a quarter-gibibyte push runs.
     */
    AGENT_UPGRADE_PROGRESS(87),

    /** Correlated confirmation that a cancelled build or command process tree has exited. */
    STAGE_EXIT_ACK(88),

    /*
     * The runner's half of the reconnect reconciliation (§14.4). The control plane already re-sends every
     * cancellation it still holds; this pair lets the machine say what it is still running, including an
     * empty list, and read back that the platform recorded it. Without it, a process the platform has already
     * written off is invisible until somebody looks at the machine.
     */
    STAGE_ACTIVITY(89),
    STAGE_ACTIVITY_ACK(90),

    /** Ordered stdout/stderr chunks for a dispatched command. */
    COMMAND_OUTPUT(91),
    /**
     * The agent refused to run a command. Its own frame rather than a result with a null exit code, because
     * a null exit code already means "stopped" here and a refusal means "never started".
     */
    COMMAND_REFUSED(92),
    /**
     * A command whose working directory is a root id and a relative path - or neither, for a definition that has
     * no directory - and whose environment is assembled locally on the agent. The only dispatch frame: protocol
     * 2.0 removed the absolute-path shape rather than keeping two ways to name a directory.
     */
    COMMAND_DISPATCH_V2(93);

    private final int code;

    MsgType(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static MsgType fromCode(int code) {
        for (MsgType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        throw new IllegalArgumentException("unknown message code " + code);
    }
}
