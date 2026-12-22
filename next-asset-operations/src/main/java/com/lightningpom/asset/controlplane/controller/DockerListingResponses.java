package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.core.port.DockerListing;
import java.util.List;
import org.springframework.http.ResponseEntity;

/**
 * Wraps the Docker/Swarm list bodies in the array shape every client already reads and reports truncation
 * in the shared {@code X-LightningPom-Truncated} header, rather than a body wrapper that would break clients.
 */
final class DockerListingResponses {

    private DockerListingResponses() {}

    static <T> ResponseEntity<List<T>> ok(DockerListing<?> listing, List<T> body) {
        return ResponseEntity.ok()
                .header(DockerController.TRUNCATED_HEADER, Boolean.toString(listing.truncated()))
                .body(body);
    }
}
