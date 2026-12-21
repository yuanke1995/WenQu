package com.wenqu.ai.service.ops;

import com.wenqu.ai.model.AuditEvent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 审计事件行哈希：把一行业务字段按固定顺序拼成规范串后取 SHA-256。
 *
 * <p>抽取自 {@link AuditService}，口径不变：写侧与校验侧共用同一份规范串与格式化器。
 */
final class AuditEventHasher {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private AuditEventHasher() {
    }

    /**
     * 这行的内容哈希对不对。
     * <p>写侧已把 ts 截到毫秒，与 DATETIME(3) 存值一致，
     * 因此这里直接比对即可。{@code detail}/{@code action} 等任一字段被改，
     * 哈希都对不上。
     */
    static boolean matchesStored(AuditEvent row) {
        return hash(row).equals(row.getRowHash());
    }

    static String hash(AuditEvent row) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalOf(row).getBytes(StandardCharsets.UTF_8));
            return toHex(d);
        } catch (Exception e) {
            return "HASH_ERROR";
        }
    }

    private static String canonicalOf(AuditEvent row) {
        List<String> parts = new ArrayList<>();
        parts.add(nullToEmpty(row.getReplica()));
        parts.add(String.valueOf(row.getSeq()));
        parts.add(row.getTs() == null ? "" : row.getTs().format(TS));
        parts.add(nullToEmpty(row.getLevel()));
        parts.add(nullToEmpty(row.getAction()));
        parts.add(nullToEmpty(row.getActorUid()));
        parts.add(nullToEmpty(row.getActorIp()));
        parts.add(nullToEmpty(row.getTargetType()));
        parts.add(nullToEmpty(row.getTargetId()));
        parts.add(nullToEmpty(row.getSessionId()));
        parts.add(nullToEmpty(row.getDetail()));
        parts.add(nullToEmpty(row.getPrevHash()));
        return String.join("|", parts);
    }

    private static String nullToEmpty(String v) {
        return v == null ? "" : v;
    }

    private static String toHex(byte[] d) {
        StringBuilder hex = new StringBuilder(64);
        for (byte b : d) {
            hex.append(Character.forDigit((b >> 4) & 0xF, 16))
                    .append(Character.forDigit(b & 0xF, 16));
        }
        return hex.toString();
    }
}
