package com.fintech.core.audit.internal;

import com.fintech.core.audit.internal.AuditChainService.AuditExportRow;
import org.springframework.stereotype.Component;

import java.time.format.DateTimeFormatter;
import java.util.List;

@Component
public class SafeCsvExporter {

    private static final String HEADER =
            "id,shard_key,shard_seq,prev_hash,entry_hash,actor_id,action,payload_hash,occurred_at\n";

    public String export(List<AuditExportRow> rows) {
        StringBuilder sb = new StringBuilder(HEADER.length() + rows.size() * 256);
        sb.append(HEADER);
        for (AuditExportRow row : rows) {
            sb.append(sanitizeCell(row.id().toString())).append(',')
                    .append(sanitizeCell(row.shardKey())).append(',')
                    .append(sanitizeCell(Long.toString(row.shardSeq()))).append(',')
                    .append(sanitizeCell(row.prevHash())).append(',')
                    .append(sanitizeCell(row.entryHash())).append(',')
                    .append(sanitizeCell(row.actorId())).append(',')
                    .append(sanitizeCell(row.action())).append(',')
                    .append(sanitizeCell(row.payloadHash())).append(',')
                    .append(sanitizeCell(DateTimeFormatter.ISO_INSTANT.format(row.occurredAt())))
                    .append('\n');
        }
        return sb.toString();
    }

    public String sanitizeCell(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw;
        if (!value.isEmpty()) {
            char first = value.charAt(0);
            String trimmedLeading = value.stripLeading();
            char firstNonWs = trimmedLeading.isEmpty() ? '\0' : trimmedLeading.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@'
                    || first == '\t' || first == '\r' || first == '\n'
                    || firstNonWs == '=' || firstNonWs == '+' || firstNonWs == '-' || firstNonWs == '@') {
                value = "'" + value;
            }
        }
        boolean needsQuotes = value.indexOf(',') >= 0
                || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0;
        if (needsQuotes) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}
