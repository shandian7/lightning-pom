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
package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.asset.controlplane.application.FileStreamService;
import com.lightningpom.asset.controlplane.application.FileStreamService.Download;
import com.lightningpom.asset.core.asset.AssetFileGateway.ExtractReport;
import com.lightningpom.asset.core.asset.AssetFileGateway.Listing;
import com.lightningpom.asset.core.asset.AssetFileGateway.TextFile;
import com.lightningpom.asset.core.asset.AssetFileGateway.Written;
import com.lightningpom.asset.core.asset.AssetPath;
import com.lightningpom.asset.core.usecase.ListAssetFilesUseCase;
import com.lightningpom.asset.core.usecase.ReadAssetFileUseCase;
import com.lightningpom.asset.core.usecase.WriteAssetFileUseCase;
import com.lightningpom.core.security.Principal;
import com.lightningpom.platform.controlplane.controller.DownloadNames;
import com.lightningpom.platform.controlplane.controller.ViewTimes;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * An SSH asset's filesystem over HTTP: list one directory, read or download one file, and the write half that
 * replaces text, uploads, creates, renames, deletes and changes a mode.
 *
 * <p>Reads are authorized by {@code READ_FILES} and writes by {@code MANAGE_FILES} in the use cases rather than
 * here, and every route goes through the same gateway. The controller owns no path rule: normalization and
 * refusal live in {@code AssetPath}, so a second surface added later cannot be the one that forgets them.
 *
 * <p>A download is landed on the control plane's spool before the first response byte is written. The reason
 * is the same one the agent pull route gives: a refusal discovered halfway through a stream can no longer be
 * a status code, and a truncated body wearing a 200 is the one answer a downloader cannot notice. The spool and
 * that ordering live in {@link FileStreamService}, which the agent's file routes share - the asset face decides
 * what to read, and the service decides how it is held while it is being served.
 */
@RestController
@RequestMapping("/api/v1/assets/{assetId}/files")
public class AssetFileController {

    private final ListAssetFilesUseCase listFiles;
    private final ReadAssetFileUseCase readFile;
    private final WriteAssetFileUseCase writeFile;
    private final FileStreamService streams;
    private final Clock clock;

    public AssetFileController(
            ListAssetFilesUseCase listFiles,
            ReadAssetFileUseCase readFile,
            WriteAssetFileUseCase writeFile,
            FileStreamService streams,
            Clock clock) {
        this.listFiles = listFiles;
        this.readFile = readFile;
        this.writeFile = writeFile;
        this.streams = streams;
        this.clock = clock;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public Listing list(
            @AuthenticationPrincipal Principal caller,
            @PathVariable UUID assetId,
            @RequestParam(name = "path", defaultValue = "/") String path) {
        return listFiles.list(caller, assetId, path);
    }

    @GetMapping(path = "/text", produces = MediaType.APPLICATION_JSON_VALUE)
    public TextAnswer text(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID assetId, @RequestParam String path) {
        return TextAnswer.of(readFile.text(caller, assetId, path, clock.instant()));
    }

    @GetMapping("/content")
    public void content(
            @AuthenticationPrincipal Principal caller,
            @PathVariable UUID assetId,
            @RequestParam String path,
            HttpServletResponse response)
            throws IOException {
        Download download = streams.pullFromAsset(caller, assetId, path, clock.instant());
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setContentLengthLong(download.sizeBytes());
        response.setHeader(
                HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + DownloadNames.posix(path) + "\"");
        response.setHeader("X-File-Sha256", download.sha256().toHex());
        streams.deliver(download, response.getOutputStream());
    }

    @PutMapping(
            path = "/text",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public WrittenView writeText(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID assetId, @RequestBody WriteText body) {
        return WrittenView.of(writeFile.writeText(
                caller, assetId, body.path(), body.content(), body.expectedSha256(), clock.instant()));
    }

    /**
     * One file in, one file on the host. The part is landed on the control plane's spool first, which is where
     * its size and digest are measured; {@code replace=false} is the default so an upload cannot overwrite
     * silently. The temp file is removed in every outcome.
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public WrittenView upload(
            @AuthenticationPrincipal Principal caller,
            @PathVariable UUID assetId,
            @RequestParam String path,
            @RequestParam(name = "replace", defaultValue = "false") boolean replace,
            @RequestPart("file") MultipartFile file) {
        try (InputStream content = file.getInputStream()) {
            return WrittenView.of(streams.upload(caller, assetId, path, replace, content, clock.instant()));
        } catch (IOException unreadable) {
            throw new IllegalStateException("the uploaded file could not be read", unreadable);
        }
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal Principal caller,
            @PathVariable UUID assetId,
            @RequestParam String path,
            @RequestParam(name = "recursive", defaultValue = "false") boolean recursive) {
        writeFile.delete(caller, assetId, path, recursive, clock.instant());
    }

    @PostMapping(
            path = "/mkdir",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public PathView mkdir(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID assetId, @RequestBody Mkdir body) {
        writeFile.mkdir(caller, assetId, body.path(), clock.instant());
        return new PathView(AssetPath.normalize(body.path()));
    }

    @PostMapping(path = "/rename", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void rename(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID assetId, @RequestBody Rename body) {
        writeFile.rename(caller, assetId, body.path(), body.newName(), clock.instant());
    }

    /**
     * One entry's permission bits. The mode is the four-digit octal string the listing reports, so the editor
     * can hand back exactly what it read; {@code 0000}-{@code 0777} excludes setuid, setgid and sticky.
     */
    @PostMapping(path = "/chmod", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void chmod(@AuthenticationPrincipal Principal caller, @PathVariable UUID assetId, @RequestBody Chmod body) {
        writeFile.chmod(caller, assetId, body.path(), body.mode(), clock.instant());
    }

    /** One archive into an existing directory; {@code replace=false} refuses every existing destination first. */
    @PostMapping(
            path = "/extract",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ExtractView extract(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID assetId, @RequestBody Extract body) {
        return ExtractView.of(
                writeFile.extract(caller, assetId, body.path(), body.targetPath(), body.replace(), clock.instant()));
    }

    /** Selected entries into one zip, all names relative to the archive's parent directory. */
    @PostMapping(
            path = "/compress",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public WrittenView compress(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID assetId, @RequestBody Compress body) {
        return WrittenView.of(
                writeFile.compress(caller, assetId, body.paths(), body.targetPath(), body.replace(), clock.instant()));
    }

    /** The editor's answer: the text plus the digest the optimistic write has to present back. */
    public record TextAnswer(
            String path,
            String content,
            String sha256,
            long size,
            String mode,
            Long mtimeEpochMillis,
            String owner,
            String group) {

        static TextAnswer of(TextFile file) {
            return new TextAnswer(
                    file.path(),
                    file.content(),
                    file.sha256(),
                    file.size(),
                    file.mode(),
                    ViewTimes.epochMilli(file.mtime()),
                    file.owner(),
                    file.group());
        }
    }

    public record WriteText(String path, String content, String expectedSha256) {}

    public record Mkdir(String path) {}

    public record Rename(String path, String newName) {}

    public record Chmod(String path, String mode) {}

    public record Extract(String path, String targetPath, boolean replace) {}

    public record Compress(List<String> paths, String targetPath, boolean replace) {}

    public record ExtractView(int files, long bytes) {

        static ExtractView of(ExtractReport report) {
            return new ExtractView(report.files(), report.bytes());
        }
    }

    public record WrittenView(String path, long size, String sha256) {

        static WrittenView of(Written written) {
            return new WrittenView(written.path(), written.size(), written.sha256());
        }
    }

    public record PathView(String path) {}
}
