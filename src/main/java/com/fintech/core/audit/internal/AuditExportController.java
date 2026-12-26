package com.fintech.core.audit.internal;

import com.fintech.core.audit.internal.AuditChainService.AuditExportRow;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/audit")
public class AuditExportController {

    private static final MediaType TEXT_CSV_UTF8 = new MediaType("text", "csv", StandardCharsets.UTF_8);

    private final AuditChainService auditChainService;
    private final SafeCsvExporter safeCsvExporter;

    public AuditExportController(AuditChainService auditChainService, SafeCsvExporter safeCsvExporter) {
        this.auditChainService = auditChainService;
        this.safeCsvExporter = safeCsvExporter;
    }

    @GetMapping(value = "/export", produces = "text/csv")
    @PreAuthorize("hasAnyRole('ADMIN', 'COMPLIANCE_OFFICER')")
    public ResponseEntity<String> exportAuditLogs(
            @RequestParam(name = "shardKey", required = false) String shardKey,
            @RequestParam(name = "limit", defaultValue = "1000") int limit) {
        List<AuditExportRow> rows = auditChainService.fetchForExport(shardKey, limit);
        String csv = safeCsvExporter.export(rows);
        return ResponseEntity.ok()
                .contentType(TEXT_CSV_UTF8)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"audit-export.csv\"")
                .header("X-Content-Type-Options", "nosniff")
                .body(csv);
    }
}
