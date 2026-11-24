package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.application.FileStreamService;
import com.lightningpom.controlplane.application.FileStreamService.Download;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.port.FilePushGateway.Pushed;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.BrowseAgentFilesUseCase;
import com.lightningpom.core.usecase.WriteAgentFileUseCase;
import com.lightningpom.protocol.FileEntry;
import com.lightningpom.protocol.FileManageRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * The two directions a file can cross the management boundary, as one endpoint pair.
 *
 * <p>Both go through a use case, so authorization and the audit pair happen whether the caller is this HTTP
 * surface or a scheduler added later - the reason LightningPom's file manager was unsafe was that its path checks
 * lived in the controller that served it.
 *
 * <p>Neither streams past the point of decision. An upload is landed on the control plane's own disk before
 * the agent is told anything, because a push declares a size and a digest that a stream nobody has read
 * cannot answer for; a download is fully received and verified before the first response byte is written, so
 * a refusal is still a status code rather than a truncated file wearing a 200.
 *
 * <p>None of that staging is this class's work any more: {@link FileStreamService} holds the spool and the
 * order it enforces, and the controller says which operation the request is. The two things that stay here are
 * the two things HTTP owns - opening the multipart part as a stream, and writing the headers that describe the
 * download before its body.
 *
 * <p>The split is worth naming because both halves have a refusal to keep. The service can still refuse - an
 * upload past the ceiling, a pull the agent refused - and every one of those leaves this method before a
 * response byte exists, so the advice's status is the only answer the caller sees. What this class adds is the
 * part a service cannot own: a servlet response that has been committed cannot describe its own failure, so the
 * order is always "decide, then write".
 */
@RestController
@RequestMapping("/api/v1/agents/{agentId}/files")
public class FileController {

    /** Everything the person downloading does not need is replaced. A name is not a place to put a header. */
    private static final Pattern UNSAFE_NAME = Pattern.compile("[^A-Za-z0-9._-]");

    private static final int MAX_FILENAME_CHARS = 128;

    /**
     * {@code true} when the agent stopped at the listing window, so the client can say so.
     *
     * <p>The body keeps the array shape every client already reads and the fact travels in a header, the
     * same way the docker listings carry it: a truncated directory that looked complete would be a lie the
     * UI cannot detect, and a body wrapper would break every client for a fact that is advisory.
     */
    public static final String TRUNCATED_HEADER = "X-LightningPom-Truncated";

    private final FileStreamService streams;
    private final BrowseAgentFilesUseCase browser;
    private final WriteAgentFileUseCase writes;
    private final Clock clock;

    public FileController(
            FileStreamService streams, BrowseAgentFilesUseCase browser, WriteAgentFileUseCase writes, Clock clock) {
        this.streams = streams;
        this.browser = browser;
        this.writes = writes;
        this.clock = clock;
    }

    /**
     * Uploads one file and writes it onto the agent. {@code path} is relative to a root the agent itself
     * exposed; this endpoint has no way to name a file outside one, and the agent is the one that decides.
     *
     * <p>{@code transferId} is optional and, when present, has to be a transfer this tenant already owns with
     * the same size, digest and target: that is a resume, and the guard is in the use case, not here. It stays a
     * parameter rather than a separate route because the caller's job is identical either way - hand over the
     * bytes and name where they go; only the socket leg below differs, and it sends just the holes.
     *
     * <p>The upload is spooled before the id is checked, which is the order the servlet container forces on us
     * anyway: it has already written the part to its own temp directory before this method runs. What is guarded
     * is that nobody else's transfer id can make the platform write somewhere, or
     * touch a machine, which the use case decides before it opens any socket.
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public PushView push(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @RequestParam String rootId,
            @RequestParam String path,
            @RequestParam(name = "replace", defaultValue = "false") boolean replace,
            @RequestParam(name = "transferId", required = false) String transferId,
            @RequestPart("file") MultipartFile file) {
        try (InputStream content = file.getInputStream()) {
            Pushed pushed = streams.push(
                    caller,
                    caller.tenant(),
                    AgentId.parse(agentId),
                    transferId,
                    rootId,
                    path,
                    replace,
                    content,
                    clock.instant());
            return new PushView(
                    pushed.transferId(), pushed.sizeBytes(), pushed.sha256().toHex());
        } catch (IOException unreadable) {
            throw new IllegalStateException("the uploaded file could not be read", unreadable);
        }
    }

    /** The root ids this agent exposes, for the browser's root selector. */
    @GetMapping("/roots")
    public List<FileEntry> roots(@AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        return browser.roots(caller, caller.tenant(), AgentId.parse(agentId));
    }

    /**
     * One directory listing; {@code path} is empty for the root itself.
     *
     * <p>The listing is a window, not a page: the protocol has no paging for a directory, so a directory
     * longer than the window comes back cut and marked, never silently short.
     */
    @GetMapping("/browse")
    public ResponseEntity<List<FileEntry>> browse(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @RequestParam String rootId,
            @RequestParam(name = "path", defaultValue = "") String path,
            @RequestParam(name = "limit", defaultValue = "200") int limit) {
        if (limit < 1 || limit > FileManageRequest.MAX_LIST_ENTRIES) {
            throw new IllegalArgumentException("limit must be between 1 and " + FileManageRequest.MAX_LIST_ENTRIES);
        }
        FileBrowseGateway.Listing listing =
                browser.list(caller, caller.tenant(), AgentId.parse(agentId), rootId, path, limit);
        return ResponseEntity.ok()
                .header(TRUNCATED_HEADER, Boolean.toString(listing.truncated()))
                .body(listing.entries());
    }

    /** A bounded text preview; binary files answer with {@code binary=true} and no text. */
    @GetMapping("/text")
    public TextView text(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @RequestParam String rootId,
            @RequestParam String path,
            @RequestParam(name = "offset", defaultValue = "0") long offset,
            @RequestParam(name = "limit", defaultValue = "65536") int limit) {
        if (offset < 0) {
            throw new IllegalArgumentException("offset cannot be negative");
        }
        if (limit < 1 || limit > FileManageRequest.MAX_TEXT_BYTES) {
            throw new IllegalArgumentException("limit must be between 1 and " + FileManageRequest.MAX_TEXT_BYTES);
        }
        FileBrowseGateway.Text read =
                browser.readText(caller, caller.tenant(), AgentId.parse(agentId), rootId, path, offset, limit);
        return new TextView(read.text(), read.sizeBytes(), read.truncated(), read.binary());
    }

    /** Replaces a text file atomically; the previous bytes are kept in the agent's backup directory. */
    @PutMapping("/text")
    public WriteView writeText(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody TextWriteBody body) {
        String backup = writes.writeText(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                body.rootId(),
                body.path(),
                body.content(),
                clock.instant());
        return new WriteView(backup);
    }

    @PostMapping("/mkdir")
    public ResponseEntity<Void> mkdir(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody PathBody body) {
        writes.mkdir(caller, caller.tenant(), AgentId.parse(agentId), body.rootId(), body.path(), clock.instant());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/rename")
    public ResponseEntity<Void> rename(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody RenameBody body) {
        writes.rename(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                body.rootId(),
                body.path(),
                body.targetPath(),
                clock.instant());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @RequestParam String rootId,
            @RequestParam String path) {
        writes.delete(caller, caller.tenant(), AgentId.parse(agentId), rootId, path, clock.instant());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/chmod")
    public ResponseEntity<Void> chmod(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody ChmodBody body) {
        writes.chmod(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                body.rootId(),
                body.path(),
                body.mode(),
                clock.instant());
        return ResponseEntity.noContent().build();
    }

    /**
     * Takes one file off the agent and returns its content. The bytes travel as a file on the control plane's
     * disk and are deleted on the way out: a pull that has been answered has no reason to leave a copy of a
     * customer's file sitting in a temp directory.
     *
     * <p>The status and the four headers are decided before the body starts, because the file has already been
     * received and verified by the time this method has something to serve; that is the whole difference between
     * a refusal here and a truncated download.
     */
    @GetMapping("/content")
    public void content(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @RequestParam String rootId,
            @RequestParam String path,
            HttpServletResponse response)
            throws IOException {
        Download download =
                streams.pullFromAgent(caller, caller.tenant(), AgentId.parse(agentId), rootId, path, clock.instant());
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setContentLengthLong(download.sizeBytes());
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + downloadName(path) + "\"");
        response.setHeader("X-File-Sha256", download.sha256().toHex());
        streams.deliver(download, response.getOutputStream());
    }

    /**
     * The name a browser may see. It is the only part of a peer-supplied path that reaches a response header,
     * so it is reduced to characters that cannot close the quote it sits in; a path whose last segment is not a
     * name at all answers the literal {@code file}.
     */
    private static String downloadName(String relativePath) {
        int lastSlash = Math.max(relativePath.lastIndexOf('/'), relativePath.lastIndexOf('\\'));
        String name = UNSAFE_NAME.matcher(relativePath.substring(lastSlash + 1)).replaceAll("_");
        if (name.isBlank() || name.chars().allMatch(c -> c == '.')) {
            return "file";
        }
        return name.length() <= MAX_FILENAME_CHARS ? name : name.substring(0, MAX_FILENAME_CHARS);
    }

    public record PushView(String transferId, long sizeBytes, String sha256) {}

    public record TextView(String text, long sizeBytes, boolean truncated, boolean binary) {}

    public record WriteView(String backupPath) {}

    public record TextWriteBody(String rootId, String path, String content) {}

    public record PathBody(String rootId, String path) {}

    public record RenameBody(String rootId, String path, String targetPath) {}

    public record ChmodBody(String rootId, String path, String mode) {}
}
