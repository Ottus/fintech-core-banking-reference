package com.fintech.core.audit.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "audit_chain_heads", schema = "audit")
public class AuditChainHeadEntity {

    @Id
    @Column(name = "shard_key", nullable = false, length = 32)
    private String shardKey;

    @Column(name = "last_shard_seq", nullable = false)
    private long lastShardSeq;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "last_hash", nullable = false, length = 64)
    private String lastHash;

    protected AuditChainHeadEntity() {
    }

    public String getShardKey() {
        return shardKey;
    }

    public long getLastShardSeq() {
        return lastShardSeq;
    }

    public String getLastHash() {
        return lastHash;
    }
}
