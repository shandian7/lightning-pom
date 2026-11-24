package com.lightningpom.agent.file;

import com.lightningpom.protocol.ServiceLogResult;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The services' output files on this machine (M14-4). Each service owns a directory of segments: the current
 * {@code service.log} plus {@code service.log.1} … up to the definition's keep count. A segment is capped at the
 * definition's {@code logMaxBytes}; the oldest archive is dropped when a new one is needed, and a global quota
 * across every service on this agent deletes the least recently written archives first.
 *
 * <p>The writer is ours rather than {@code ProcessBuilder.redirectOutput(file)} because a redirect cannot rotate:
 * the child holds the descriptor and a rename on Windows fails, so a single run that outgrew its file would
 * either grow without bound or lose output. Two pump threads read the process streams and append through
 * {@link Sink#write}, which is the only place that opens, rotates or deletes a file.
 *
 * <p>A disabled store is what a client that was not given a data directory gets: writes are dropped and a tail
 * is empty, which keeps every older test and embedding working without inventing a temp directory.
 */
public final class ServiceLogStore {

    public static final long DEFAULT_GLOBAL_QUOTA_BYTES = 512L * 1024 * 1024;

    static final String CURRENT_NAME = "service.log";

    /** How many bytes one tail reads at most across all segments; the frame's own ceiling is chars. */
    static final int MAX_TAIL_BYTES = ServiceLogResult.MAX_TEXT_CHARS;

    private static final int READ_BUFFER = 8 * 1024;

    private static final Pattern SERVICE_ID = Pattern.compile("[A-Za-z0-9-]{1,64}");

    private final Path root;
    private final long globalQuotaBytes;
    private final boolean enabled;

    /** One lock for the whole store: rotation, clear and the quota scan must not race each other. */
    private final Object lock = new Object();

    public ServiceLogStore(Path root, long globalQuotaBytes) {
        if (globalQuotaBytes <= 0) {
            throw new IllegalArgumentException("the service log quota must be positive");
        }
        this.root = root;
        this.globalQuotaBytes = globalQuotaBytes;
        this.enabled = root != null;
    }

    /** The store a client with no data directory gets: output is discarded and every tail is empty. */
    public static ServiceLogStore disabled() {
        return new ServiceLogStore(null, DEFAULT_GLOBAL_QUOTA_BYTES);
    }

    public boolean enabled() {
        return enabled;
    }

    /**
     * Opens the current segment for one service. The definition's quota is applied here rather than at each
     * append, so a changed definition takes effect on the next launch without a second source of truth.
     */
    public Sink open(String serviceId, long maxBytes, int keepFiles) {
        if (!enabled) {
            return Sink.disabled();
        }
        if (maxBytes < 1 || keepFiles < 1) {
            throw new IllegalArgumentException("a log quota needs a positive size and keep count");
        }
        Path directory = directory(serviceId);
        synchronized (lock) {
            try {
                Files.createDirectories(directory);
            } catch (IOException e) {
                throw new UncheckedIOException("cannot create the service log directory " + directory, e);
            }
            return new Sink(this, directory, maxBytes, keepFiles);
        }
    }

    /**
     * The newest lines of one service, in chronological order. Reading walks the segments newest first and stops
     * as soon as the requested line count is filled or the byte budget is spent; {@code truncated} says older
     * lines exist beyond what the answer carries.
     */
    public Tail tail(String serviceId, int tailLines) {
        if (!enabled) {
            return new Tail("", false, 0);
        }
        synchronized (lock) {
            return tailLocked(serviceId, tailLines);
        }
    }

    private Tail tailLocked(String serviceId, int tailLines) {
        Path directory = directory(serviceId);
        List<Path> segments = segmentsNewestFirst(directory);
        if (segments.isEmpty()) {
            return new Tail("", false, 0);
        }
        List<String> collected = new ArrayList<>();
        long remainingBytes = MAX_TAIL_BYTES;
        boolean truncated = false;
        for (int index = 0; index < segments.size(); index++) {
            Path segment = segments.get(index);
            long length;
            try {
                length = Files.size(segment);
            } catch (IOException e) {
                throw new UncheckedIOException("cannot size the service log " + segment, e);
            }
            if (length == 0) {
                continue;
            }
            int want = (int) Math.min(length, remainingBytes);
            long from = length - want;
            String chunk = readRange(segment, from, want);
            remainingBytes -= want;
            List<String> lines = splitLines(chunk, from > 0);
            if (lines.isEmpty()) {
                continue;
            }
            collected.addAll(0, lines);
            boolean olderInThisFile = from > 0;
            boolean olderFile = index < segments.size() - 1;
            if (collected.size() > tailLines) {
                collected = new ArrayList<>(collected.subList(collected.size() - tailLines, collected.size()));
                truncated = true;
            }
            if (collected.size() >= tailLines) {
                truncated |= olderInThisFile || olderFile;
                break;
            }
            if (remainingBytes <= 0) {
                truncated = olderInThisFile || olderFile;
                break;
            }
        }
        String text = String.join("\n", collected);
        if (text.length() > ServiceLogResult.MAX_TEXT_CHARS) {
            text = text.substring(text.length() - ServiceLogResult.MAX_TEXT_CHARS);
            truncated = true;
        }
        int lines = collected.size();
        return new Tail(text, truncated, lines);
    }

    /** Deletes every segment of one service and answers how many files were removed. */
    public int clear(String serviceId) {
        if (!enabled) {
            return 0;
        }
        synchronized (lock) {
            return deleteTree(directory(serviceId));
        }
    }

    /** The same delete on the definition's own removal; a service that is gone keeps no output. */
    public int deleteAll(String serviceId) {
        return clear(serviceId);
    }

    Path directory(String serviceId) {
        if (!SERVICE_ID.matcher(serviceId).matches()) {
            throw new IllegalArgumentException("a service id is not a safe directory name");
        }
        return root.resolve(serviceId);
    }

    private List<Path> segmentsNewestFirst(Path directory) {
        List<Path> segments = new ArrayList<>();
        Path current = directory.resolve(CURRENT_NAME);
        if (Files.isRegularFile(current)) {
            segments.add(current);
        }
        for (int index = 1; Files.isRegularFile(directory.resolve(CURRENT_NAME + "." + index)); index++) {
            segments.add(directory.resolve(CURRENT_NAME + "." + index));
        }
        return segments;
    }

    private static String readRange(Path file, long from, int bytes) {
        try (RandomAccessFile handle = new RandomAccessFile(file.toFile(), "r")) {
            handle.seek(from);
            byte[] buffer = new byte[bytes];
            int read = handle.read(buffer);
            if (read < 0) {
                return "";
            }
            return new String(buffer, 0, read, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the service log " + file, e);
        }
    }

    /** Splits one chunk into lines; a chunk that starts mid-file drops its partial first line. */
    private static List<String> splitLines(String text, boolean dropFirstPartial) {
        if (text.isEmpty()) {
            return List.of();
        }
        String normal = text.replace("\r\n", "\n").replace('\r', '\n');
        String[] raw = normal.split("\n", -1);
        List<String> lines = new ArrayList<>();
        for (int index = 0; index < raw.length; index++) {
            if (index == 0 && dropFirstPartial) {
                continue;
            }
            lines.add(raw[index]);
        }
        if (!lines.isEmpty() && lines.getLast().isEmpty()) {
            lines.removeLast();
        }
        return lines;
    }

    private static int deleteTree(Path directory) {
        if (!Files.isDirectory(directory)) {
            return 0;
        }
        int removed = 0;
        try (Stream<Path> walk = Files.walk(directory)) {
            List<Path> files = walk.filter(Files::isRegularFile).toList();
            for (Path file : files) {
                Files.deleteIfExists(file);
                removed++;
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot clear the service logs under " + directory, e);
        }
        try {
            Files.deleteIfExists(directory);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot remove the service log directory " + directory, e);
        }
        return removed;
    }

    private void append(Sink sink, byte[] bytes) {
        synchronized (lock) {
            if (sink.closed) {
                return;
            }
            if (sink.size > 0 && sink.size + bytes.length > sink.maxBytes) {
                sink.rotate();
            }
            try {
                sink.out.write(bytes);
                // Flushed per chunk: a tail reads the file, not the writer's buffer, and an operator asking
                // "what did it print" must not see a line that is already written but still in memory.
                sink.out.flush();
                sink.size += bytes.length;
            } catch (IOException e) {
                throw new UncheckedIOException("cannot append to the service log under " + sink.directory, e);
            }
            if (sink.size >= sink.maxBytes) {
                sink.rotate();
            }
        }
    }

    /** Drops the oldest archives until this agent's service logs fit the global quota. */
    private void enforceQuota() {
        if (!Files.isDirectory(root)) {
            return;
        }
        List<FileSize> archives = new ArrayList<>();
        long total = 0;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                long size = Files.size(file);
                total += size;
                String name = file.getFileName().toString();
                if (name.startsWith(CURRENT_NAME + ".")) {
                    archives.add(new FileSize(
                            file, size, Files.getLastModifiedTime(file).toMillis()));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot measure the service log quota under " + root, e);
        }
        archives.sort(Comparator.comparingLong(FileSize::lastModified));
        for (FileSize archive : archives) {
            if (total <= globalQuotaBytes) {
                return;
            }
            try {
                if (Files.deleteIfExists(archive.path())) {
                    total -= archive.size();
                }
            } catch (IOException e) {
                throw new UncheckedIOException("cannot evict the oldest service log " + archive.path(), e);
            }
        }
    }

    private record FileSize(Path path, long size, long lastModified) {}

    /** One service's writer. Writes are serialized through the store's lock, which is also the rotation lock. */
    public static final class Sink implements AutoCloseable {

        private final ServiceLogStore store;
        private final Path directory;
        private final long maxBytes;
        private final int keepFiles;
        private OutputStream out;
        private long size;
        private boolean closed;

        private Sink(ServiceLogStore store, Path directory, long maxBytes, int keepFiles) {
            this.store = store;
            this.directory = directory;
            this.maxBytes = maxBytes;
            this.keepFiles = keepFiles;
            open();
        }

        private Sink() {
            this.store = null;
            this.directory = null;
            this.maxBytes = 0;
            this.keepFiles = 0;
            this.closed = true;
        }

        static Sink disabled() {
            return new Sink();
        }

        public void write(byte[] bytes, int offset, int length) {
            if (store == null || length <= 0) {
                return;
            }
            byte[] copy = new byte[length];
            System.arraycopy(bytes, offset, copy, 0, length);
            store.append(this, copy);
        }

        public void write(String text) {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            write(bytes, 0, bytes.length);
        }

        private void open() {
            Path current = directory.resolve(CURRENT_NAME);
            try {
                this.out = new BufferedOutputStream(Files.newOutputStream(current), READ_BUFFER);
                this.size = Files.size(current);
            } catch (IOException e) {
                throw new UncheckedIOException("cannot open the service log " + current, e);
            }
        }

        /**
         * Moves the current file to {@code .1}, shifts the archives down and opens a fresh current. Called under
         * the store's lock, so the two pump threads cannot rotate twice for the same boundary.
         */
        private void rotate() {
            try {
                out.close();
                Path current = directory.resolve(CURRENT_NAME);
                Files.deleteIfExists(directory.resolve(CURRENT_NAME + "." + (keepFiles - 1)));
                for (int index = keepFiles - 2; index >= 1; index--) {
                    Path from = directory.resolve(CURRENT_NAME + "." + index);
                    Path to = directory.resolve(CURRENT_NAME + "." + (index + 1));
                    if (Files.exists(from)) {
                        Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                if (keepFiles == 1) {
                    Files.deleteIfExists(current);
                } else {
                    Files.move(current, directory.resolve(CURRENT_NAME + ".1"), StandardCopyOption.REPLACE_EXISTING);
                }
                open();
                store.enforceQuota();
            } catch (IOException e) {
                throw new UncheckedIOException("cannot rotate the service log under " + directory, e);
            }
        }

        @Override
        public void close() {
            if (store == null) {
                return;
            }
            synchronized (store.lock) {
                if (closed) {
                    return;
                }
                closed = true;
                try {
                    out.close();
                } catch (IOException e) {
                    throw new UncheckedIOException("cannot close the service log under " + directory, e);
                }
            }
        }
    }

    /** One bounded answer: the text, whether older lines exist beyond it, and how many lines it carries. */
    public record Tail(String text, boolean truncated, int lines) {}
}
