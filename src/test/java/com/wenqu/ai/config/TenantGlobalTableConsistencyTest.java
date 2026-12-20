package com.wenqu.ai.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 租户拦截器白名单与库表结构的一致性守卫。
 * <p>{"@link WenquTenantLineHandler#GLOBAL_TABLES"} 里的表不加租户谓词。若一张<b>有 tenant_id 列</b>
 * 的表被误列进去，查询会静默跨租户（G16 三踩教训）；若一张<b>没有 tenant_id 列</b>的表漏出白名单，
 * 拦截器会往不存在的列加谓词，启动/查询直接报错。本测试把 V1 基线当作表结构的单一真源，
 * 每次改动都强制核对两个方向。
 */
class TenantGlobalTableConsistencyTest {

    private static final Path V1 = Path.of("src/main/resources/db/migration/V1__baseline.sql");

    /** 有 tenant_id 列但按设计全局共享的已知例外，改一处必须在这里登记理由 */
    private static final Set<String> KNOWN_GLOBAL_WITH_TENANT = Set.of(
            "c_ai_tenant",           // 租户注册表自身，归属解析的入口，不能自我过滤
            "c_ai_service_account"); // 令牌全局唯一，tenant_id 只用于令牌校验通过后装载上下文，不做行级过滤

    private static final Pattern CREATE_TABLE = Pattern.compile(
            "CREATE TABLE IF NOT EXISTS `(\\w+)`\\s*\\(([\\s\\S]*?)\\)\\s*ENGINE", Pattern.CASE_INSENSITIVE);

    private record Schema(boolean hasTenantColumn) {}

    private static java.util.Map<String, Schema> parseV1() throws IOException {
        String sql = Files.readString(V1);
        java.util.Map<String, Schema> out = new java.util.LinkedHashMap<>();
        Matcher m = CREATE_TABLE.matcher(sql);
        while (m.find()) {
            String name = m.group(1).toLowerCase(Locale.ROOT);
            out.put(name, new Schema(m.group(2).toLowerCase(Locale.ROOT).contains("`tenant_id`")));
        }
        return out;
    }

    @Test
    void noTableWithoutTenantColumnIsSubjectToTenantFilter() throws IOException {
        List<String> bad = new ArrayList<>();
        for (var e : parseV1().entrySet()) {
            if (!e.getValue().hasTenantColumn() && !WenquTenantLineHandler.isGlobalTable(e.getKey())) {
                bad.add(e.getKey());
            }
        }
        assertEquals(List.of(), bad,
                "这些表没有 tenant_id 列却不在 GLOBAL_TABLES，拦截器会向不存在的列加谓词");
    }

    @Test
    void globalTablesWithTenantColumnAreAllKnownExceptions() throws IOException {
        List<String> bad = new ArrayList<>();
        for (var e : parseV1().entrySet()) {
            if (e.getValue().hasTenantColumn()
                    && WenquTenantLineHandler.isGlobalTable(e.getKey())
                    && !KNOWN_GLOBAL_WITH_TENANT.contains(e.getKey())) {
                bad.add(e.getKey());
            }
        }
        assertEquals(List.of(), bad,
                "这些表有 tenant_id 列却在 GLOBAL_TABLES（会静默跨租户）；确需如此请在 KNOWN_GLOBAL_WITH_TENANT 登记理由");
    }

    @Test
    void knownExceptionsAreStillPresent() throws IOException {
        var schema = parseV1();
        for (String t : KNOWN_GLOBAL_WITH_TENANT) {
            assertTrue(schema.containsKey(t), "已知例外表 " + t + " 在 V1 中不存在，请更新登记");
            assertTrue(WenquTenantLineHandler.isGlobalTable(t), "已知例外表 " + t + " 已不在 GLOBAL_TABLES，请更新登记");
        }
    }
}
