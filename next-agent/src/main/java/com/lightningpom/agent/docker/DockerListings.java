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
package com.lightningpom.agent.docker;

import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerVolumesResult;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * The non-Swarm listings: containers, images, networks and volumes, each mapped into the wire shape the control
 * plane stores. A null from the engine becomes the empty string the protocol uses; the client's own nulls never
 * reach the frame.
 */
final class DockerListings {

    private DockerListings() {}

    static List<DockerContainersResult.Container> containers(DockerClientPool clients) {
        return DockerGuard.reading(
                "containers",
                () -> clients.listing().listContainersCmd().withShowAll(true).exec().stream()
                        .map(container -> new DockerContainersResult.Container(
                                text(container.getId()),
                                firstName(container.getNames()),
                                text(container.getImage()),
                                text(container.getState()),
                                text(container.getStatus())))
                        .toList());
    }

    static List<DockerImagesResult.Image> images(DockerClientPool clients) {
        return DockerGuard.reading(
                "images",
                () -> clients.listing().listImagesCmd().exec().stream()
                        .map(image -> new DockerImagesResult.Image(
                                text(image.getId()),
                                tags(image.getRepoTags()),
                                image.getSize() == null ? 0L : image.getSize(),
                                image.getCreated() == null ? 0L : image.getCreated()))
                        .toList());
    }

    static List<DockerNetworksResult.Network> networks(DockerClientPool clients) {
        return DockerGuard.reading(
                "networks",
                () -> clients.listing().listNetworksCmd().exec().stream()
                        .map(network -> new DockerNetworksResult.Network(
                                text(network.getId()),
                                text(network.getName()),
                                text(network.getDriver()),
                                text(network.getScope())))
                        .toList());
    }

    static List<DockerVolumesResult.Volume> volumes(DockerClientPool clients) {
        return DockerGuard.reading("volumes", () -> {
            var response = clients.listing().listVolumesCmd().exec();
            if (response.getVolumes() == null) {
                return List.<DockerVolumesResult.Volume>of();
            }
            return response.getVolumes().stream()
                    .map(volume -> new DockerVolumesResult.Volume(
                            text(volume.getName()), text(volume.getDriver()), text(volume.getMountpoint())))
                    .toList();
        });
    }

    /** The engine's first name with the leading slash its API adds; empty rather than null when it has none. */
    static String firstName(String[] names) {
        if (names == null || names.length == 0 || names[0] == null) {
            return "";
        }
        String first = names[0];
        return first.startsWith("/") ? first.substring(1) : first;
    }

    /** Tags can be absent (dangling images) and can contain nulls; neither should reach the wire. */
    static List<String> tags(String[] repoTags) {
        if (repoTags == null) {
            return List.of();
        }
        return Arrays.stream(repoTags).filter(Objects::nonNull).toList();
    }

    static String text(String value) {
        return value == null ? "" : value;
    }
}
