package com.aether.trigger.state;

import com.aether.database.annotation.Column;
import com.aether.database.annotation.Id;
import com.aether.database.annotation.Index;
import com.aether.database.annotation.Table;
import com.aether.database.annotation.TextSize;
import org.jetbrains.annotations.Nullable;

@Table("aether_state_kv")
@Index(name = "expires", columns = "expires_at")
public record StateKvRow(
        @Id @Column(value = "scope_type", length = 16) String scopeType,
        @Id @Column(value = "scope_id", length = 64) String scopeId,
        @Id @Column(value = "state_key", length = 96) String stateKey,
        @Column(value = "value_type", length = 12) String valueType,
        @Column("num_val") double numVal,
        @Column(value = "str_val", text = TextSize.NORMAL) @Nullable String strVal,
        @Column("expires_at") long expiresAt,
        @Column("updated_at") long updatedAt
) {
}
