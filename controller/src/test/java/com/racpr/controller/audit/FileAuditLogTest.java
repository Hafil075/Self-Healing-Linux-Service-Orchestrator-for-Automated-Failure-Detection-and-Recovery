package com.racpr.controller.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.racpr.controller.api.AuditController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileAuditLogTest {

    private static final Instant T0 = Instant.parse("2026-12-13T12:00:00Z");

    private final ObjectMapper objectMapper = Jackson2ObjectMapperBuilder.json()
            .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    @Test
    void appendsOrderedJsonLinesTruncatesDetailReadsNewestTailAndCapsLimit(@TempDir Path tempDir) throws Exception {
        Path auditFile = tempDir.resolve("nested/audit.jsonl");
        FileAuditLog auditLog = new FileAuditLog(objectMapper, auditFile);

        // Append 1100 entries
        for (int i = 1; i <= 1100; i++) {
            String type = (i == 1099) ? "APPROVAL_GRANTED" : "SNAPSHOT_OBSERVED";
            String actor = type.startsWith("APPROVAL_") ? "admin" : "system";
            auditLog.record(new AuditEntry(
                    T0.plusSeconds(i),
                    "inc-" + i,
                    "vm-1",
                    type,
                    "detail-" + i + "-" + "x".repeat(2500),
                    actor));
        }

        assertTrue(Files.exists(auditFile));
        List<String> rawLines = Files.readAllLines(auditFile);
        assertEquals(1100, rawLines.size());

        // Tail N returns newest N
        List<AuditEntry> tail5 = auditLog.tail(5);
        assertEquals(5, tail5.size());
        assertEquals("inc-1100", tail5.get(0).incidentId());
        assertEquals("inc-1099", tail5.get(1).incidentId());
        assertEquals("admin", tail5.get(1).actor());
        assertEquals("system", tail5.get(0).actor());
        assertEquals(AuditEntry.MAX_DETAIL_LENGTH, tail5.get(0).detail().length());

        // Limit capped at 1000 both directly and via AuditController
        assertEquals(1000, auditLog.tail(5000).size());
        AuditController controller = new AuditController(auditLog);
        ResponseEntity<List<AuditEntry>> apiResp = controller.getAuditEntries(5000);
        assertEquals(200, apiResp.getStatusCode().value());
        assertEquals(1000, apiResp.getBody().size());
        assertEquals("inc-1100", apiResp.getBody().getFirst().incidentId());
    }

    @Test
    void unwritablePathNeverThrowsAndEmptyPathDisablesOutput(@TempDir Path tempDir) throws Exception {
        // Parent is a regular file instead of directory -> createDirectories / write fails gracefully
        Path regularFile = tempDir.resolve("not-a-directory");
        Files.writeString(regularFile, "blocker");
        FileAuditLog unwritable = new FileAuditLog(objectMapper, regularFile.resolve("sub/audit.jsonl"));

        assertDoesNotThrow(() -> unwritable.record(
                new AuditEntry(T0, "inc-1", "vm-1", "INCIDENT_OPENED", "detail", "system")));
        assertTrue(unwritable.tail(10).isEmpty());

        FileAuditLog disabled = new FileAuditLog(objectMapper, "");
        assertDoesNotThrow(() -> disabled.record(
                new AuditEntry(T0, "inc-1", "vm-1", "INCIDENT_OPENED", "detail", "system")));
        assertTrue(disabled.tail(10).isEmpty());
    }
}
