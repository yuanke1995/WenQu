package com.wenqu.ai.service;

import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.util.McpHeaders;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MCP 服务一览的行视图（从 {@link McpClientService#serverStatuses} 抽出的纯拼装）。
 *
 * <p>只做「记录 + 状态 + 工具清单 → 前端行」的映射，不发远程请求、不碰连接池。
 * 拆出来的理由：这一段的每个字段都有既定口径（平台行给裸名、个人行给 {@code uid/name} 引用；
 * 停用不报失败而报 disabled；凭据只回键名不回值），与连接调度混在一起时容易被顺手改坏。
 */
final class McpServerViews {

    private McpServerViews() {}

    /**
     * 一行服务视图。
     *
     * @param state      连接状态（已按 verifyOnline 翻转过的最终值）
     * @param tools      本轮取到的工具清单（没取到就是空表）
     * @param headerKeys 凭据键名（值永不出服务端）
     */
    static Map<String, Object> row(UserMcp row, String state, List<Map<String, String>> tools,
                                   String headerKeys) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", row.getId());
        m.put("name", row.getName());
        // 智能体引用串：个人资产一律带归属 {uid}/{name}（不带就会张冠李戴到别人的同名服务）；
        // 平台行反而是**裸名**——它的归属人不是任何使用者，带上前缀会让 ResourceRefs 判成
        // 「别人的资产不可用」，而按名字人人可用才是平台能力的语义（与内置技能同一条口径）。
        boolean platform = UserMcp.SCOPE_PLATFORM.equals(row.getScope());
        m.put("scope", platform ? UserMcp.SCOPE_PLATFORM : UserMcp.SCOPE_PERSONAL);
        m.put("ref", platform ? row.getName() : row.getUid() + "/" + row.getName());
        m.put("url", row.getUrl());
        m.put("type", row.getType());
        // 脱敏回显：只给「有没有凭据」与键名，值永不出服务端
        m.put("hasHeaders", row.getHeaders() != null && !row.getHeaders().isBlank());
        m.put("headerKeys", headerKeys == null ? List.of() : McpHeaders.keys(headerKeys));
        m.put("enabled", Integer.valueOf(1).equals(row.getEnabled()));
        m.put("state", state);
        m.put("connected", "connected".equals(state));
        m.put("tools", tools);
        m.put("toolCount", tools.size());
        return m;
    }

    /**
     * 最终展示状态：停用恒 disabled（停用不建连，也不该报失败）；已连接的失败翻转优先于粘性状态。
     */
    static String displayState(UserMcp row, String stickyState, String flipped) {
        if (flipped != null) return flipped;
        if (!Integer.valueOf(1).equals(row.getEnabled())) return "disabled";
        return stickyState == null ? "unknown" : stickyState;
    }

    /** 已登记且启用的服务名（智能体按名字指定 MCP 时用它判定是否存在）。 */
    static Set<String> enabledNames(List<UserMcp> rows) {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (UserMcp row : rows) {
            if (Integer.valueOf(1).equals(row.getEnabled()) && row.getName() != null) out.add(row.getName());
        }
        return out;
    }

    /** 把工具清单归一化成前端展示行（名字 + 手工中文名 + 简短描述）。 */
    static List<Map<String, String>> toolRows(List<io.modelcontextprotocol.spec.McpSchema.Tool> tools,
                                              java.util.function.BiFunction<String, String, String> labelOf) {
        List<Map<String, String>> out = new ArrayList<>();
        for (io.modelcontextprotocol.spec.McpSchema.Tool t : tools) {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("name", t.name());
            // 手工中文名（管理页工具清单里改的）；没起名就写裸名，前端按裸名展示
            m.put("label", java.util.Objects.requireNonNullElse(labelOf.apply(null, t.name()), t.name()));
            m.put("description", McpCodecs.brief(t.description()));
            out.add(m);
        }
        return out;
    }
}
