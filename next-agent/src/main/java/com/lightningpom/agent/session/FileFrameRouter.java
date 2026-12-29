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
package com.lightningpom.agent.session;

import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.agent.upgrade.AgentUpgradeWorker;
import com.lightningpom.protocol.AgentUpgradeApply;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.FileAck;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileDeleteRequest;
import com.lightningpom.protocol.FileFinished;
import com.lightningpom.protocol.FileManageRequest;
import com.lightningpom.protocol.FileOpen;
import com.lightningpom.protocol.FilePullRequest;
import com.lightningpom.protocol.FileWriteRequest;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.util.concurrent.ExecutorService;

/**
 * Routes one file frame to the role that owns its answer: the two pull roles, the browse/write faces, the delete
 * worker, and the cancel both receiving roles see. A push frame belongs to the upgrade receiver when the upgrade
 * owns it, and to the tenant file face otherwise.
 */
final class FileFrameRouter {

    private final FrameCodec codec;
    private final AgentFileRoles files;
    private final AgentUpgradeWorker upgrade;
    private final AgentFrameSender sender;
    private final ExecutorService commands;
    private final AgentUpgradeFrames upgradeFrames;

    FileFrameRouter(
            FrameCodec codec,
            AgentFileRoles files,
            AgentUpgradeWorker upgrade,
            AgentFrameSender sender,
            ExecutorService commands,
            AgentUpgradeFrames upgradeFrames) {
        this.codec = codec;
        this.files = files;
        this.upgrade = upgrade;
        this.sender = sender;
        this.commands = commands;
        this.upgradeFrames = upgradeFrames;
    }

    /** Dispatches one file or upgrade frame; returns false for frame types owned elsewhere. */
    boolean dispatchFileAndUpgrade(DecodedFrame frame) {
        return switch (frame.type()) {
            case FILE_OPEN, FILE_CHUNK, FILE_CLOSE -> {
                routePush(frame);
                yield true;
            }
            case FILE_PULL_REQUEST,
                    FILE_ACK,
                    FILE_FINISHED,
                    FILE_MANAGE_REQUEST,
                    FILE_WRITE_REQUEST,
                    FILE_DELETE_REQUEST,
                    FILE_CANCEL -> {
                handleFile(frame);
                yield true;
            }
            case AGENT_UPGRADE_OFFER -> {
                upgradeFrames.offer(codec.body(frame, AgentUpgradeOffer.class));
                yield true;
            }
            case AGENT_UPGRADE_APPLY -> {
                upgradeFrames.apply(codec.body(frame, AgentUpgradeApply.class));
                yield true;
            }
            default -> false;
        };
    }

    void handleFile(DecodedFrame frame) {
        switch (frame.type()) {
            case FILE_PULL_REQUEST, FILE_ACK, FILE_FINISHED ->
                files.serves().handle(frame.type(), codec.body(frame, pullBodyTypeFor(frame.type())), sender::send);
            case FILE_MANAGE_REQUEST -> files.browse().handle(codec.body(frame, FileManageRequest.class), sender::send);
            case FILE_WRITE_REQUEST -> files.writes().handle(codec.body(frame, FileWriteRequest.class), sender::send);
            case FILE_DELETE_REQUEST -> {
                // A worker thread rather than the reader: the unlink is one call, but the root it lands in may
                // be a network filesystem, and a reader that waits on it stops delivering heartbeats.
                FileDeleteRequest delete = codec.body(frame, FileDeleteRequest.class);
                commands.execute(() -> files.deletes().handle(frame.type(), delete, sender::send));
            }
            case FILE_CANCEL -> {
                // Both roles get it. A cancel names a transfer, not a direction, and the agent is the only
                // party that knows which role was holding that id: the receiver deletes its partial, the
                // sender stops shipping, and the role that has never heard of the id ignores the frame.
                FileCancel cancelled = codec.body(frame, FileCancel.class);
                files.receives().handle(frame.type(), cancelled, sender::send);
                files.serves().handle(frame.type(), cancelled, sender::send);
            }
            default -> throw new IllegalStateException("not a file frame: " + frame.type());
        }
    }

    /**
     * Routes a push frame to the upgrade receiver when it belongs to an upgrade (the reserved root on the open,
     * a pre-registered transfer id on the chunks and close), and to the tenant file face otherwise. The split is
     * what keeps an upgrade package out of the roots an operator exposed and out of the transfer ledger.
     */
    void routePush(DecodedFrame frame) {
        Object body = codec.body(frame, bodyTypeFor(frame.type()));
        if (upgrade != null) {
            boolean mine = switch (frame.type()) {
                case FILE_OPEN -> upgrade.isUpgradeRoot(((FileOpen) body).rootId());
                case FILE_CHUNK -> upgrade.ownsTransfer(((FileChunk) body).transferId());
                case FILE_CLOSE -> upgrade.ownsTransfer(((FileClose) body).transferId());
                default -> false;
            };
            if (mine) {
                upgrade.handleTransfer(frame.type(), body);
                return;
            }
        }
        files.receives().handle(frame.type(), body, sender::send);
    }

    static Class<?> pullBodyTypeFor(MsgType type) {
        return switch (type) {
            case FILE_PULL_REQUEST -> FilePullRequest.class;
            case FILE_ACK -> FileAck.class;
            case FILE_FINISHED -> FileFinished.class;
            default -> throw new IllegalArgumentException(type + " is not a pull frame");
        };
    }

    static Class<?> bodyTypeFor(MsgType type) {
        return switch (type) {
            case FILE_OPEN -> FileOpen.class;
            case FILE_CHUNK -> FileChunk.class;
            case FILE_CLOSE -> FileClose.class;
            default -> throw new IllegalArgumentException(type + " is not a push frame");
        };
    }
}
