package com.racpr.controller.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Thread-safe JSON Lines {@link AuditLog} implementation writing one flushed line per event
 * and reading {@link #tail(int)} from the end of the file without loading the entire file.
 */
@Component
public class FileAuditLog implements AuditLog {

    public static final int MAX_TAIL_LIMIT = 1000;
    private static final int READ_CHUNK_BYTES = 8192;
    private static final Logger log = LoggerFactory.getLogger(FileAuditLog.class);

    private final ObjectMapper objectMapper;
    private final Path auditFile;
    private final Object lock = new Object();

    @Autowired
    public FileAuditLog(
            ObjectMapper objectMapper,
            @Value("${racpr.audit.path:./racpr-audit.jsonl}") String auditPath) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.auditFile = (auditPath == null || auditPath.isBlank()) ? null : Path.of(auditPath);
    }

    public FileAuditLog(ObjectMapper objectMapper, Path auditFile) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.auditFile = auditFile;
    }

    @Override
    public void record(AuditEntry entry) {
        Objects.requireNonNull(entry, "entry must not be null");
        if (auditFile == null) {
            return;
        }
        synchronized (lock) {
            try {
                Path parent = auditFile.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                String jsonLine = objectMapper.writeValueAsString(entry);
                try (BufferedWriter writer = Files.newBufferedWriter(
                        auditFile,
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.APPEND)) {
                    writer.write(jsonLine);
                    writer.newLine();
                    writer.flush();
                }
            } catch (Exception e) {
                log.warn("Failed to write audit entry to {}: {}", auditFile, e.getMessage());
            }
        }
    }

    @Override
    public List<AuditEntry> tail(int limit) {
        if (auditFile == null || limit <= 0) {
            return List.of();
        }
        int effectiveLimit = Math.min(limit, MAX_TAIL_LIMIT);

        synchronized (lock) {
            if (!Files.exists(auditFile) || !Files.isRegularFile(auditFile)) {
                return List.of();
            }
            try (RandomAccessFile raf = new RandomAccessFile(auditFile.toFile(), "r")) {
                long fileLength = raf.length();
                if (fileLength == 0L) {
                    return List.of();
                }

                long startOffset = findTailStartOffset(raf, fileLength, effectiveLimit);
                long bytesToReadLong = fileLength - startOffset;
                if (bytesToReadLong <= 0L) {
                    return List.of();
                }
                int bytesToRead = (int) Math.min(Integer.MAX_VALUE, bytesToReadLong);
                byte[] tailBytes = new byte[bytesToRead];
                raf.seek(startOffset);
                raf.readFully(tailBytes);

                String content = new String(tailBytes, StandardCharsets.UTF_8);
                String[] rawLines = content.split("\n");
                List<AuditEntry> parsed = new ArrayList<>(Math.min(effectiveLimit, rawLines.length));
                for (String rawLine : rawLines) {
                    String trimmed = rawLine.trim();
                    if (trimmed.isEmpty()) {
                        continue;
                    }
                    try {
                        parsed.add(objectMapper.readValue(trimmed, AuditEntry.class));
                    } catch (IOException e) {
                        log.warn("Skipping malformed audit line in {}: {}", auditFile, e.getMessage());
                    }
                }
                if (parsed.size() > effectiveLimit) {
                    parsed = new ArrayList<>(parsed.subList(parsed.size() - effectiveLimit, parsed.size()));
                }
                Collections.reverse(parsed);
                return List.copyOf(parsed);
            } catch (Exception e) {
                log.warn("Failed to read audit log tail from {}: {}", auditFile, e.getMessage());
                return List.of();
            }
        }
    }

    private long findTailStartOffset(RandomAccessFile raf, long fileLength, int lineCount) throws IOException {
        long pos = fileLength;
        int newlinesSeen = 0;
        byte[] buffer = new byte[READ_CHUNK_BYTES];

        while (pos > 0) {
            long chunkStart = Math.max(0L, pos - READ_CHUNK_BYTES);
            int chunkLen = (int) (pos - chunkStart);
            raf.seek(chunkStart);
            raf.readFully(buffer, 0, chunkLen);

            for (int i = chunkLen - 1; i >= 0; i--) {
                long absolutePos = chunkStart + i;
                // Ignore a single trailing newline at the very end of the file.
                if (absolutePos == fileLength - 1 && buffer[i] == '\n') {
                    continue;
                }
                if (buffer[i] == '\n') {
                    newlinesSeen++;
                    if (newlinesSeen >= lineCount) {
                        return absolutePos + 1L;
                    }
                }
            }
            pos = chunkStart;
        }
        return 0L;
    }
}
