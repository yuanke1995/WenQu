package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.permission.ExecutionPolicy;

/**
 * 审批档位与会话帧内容的纯判定（从 {@link WenquAgentxTools} 抽出）。
 *
 * <p>无运行时状态：只认「ask 才算会问人」「off&gt;ask&gt;auto」这两条与问答侧一致的口径，
 * 以及从会话帧 JSON 里取 content。工具注册表与轮次状态留在服务类。
 */
final class AgentxApprovalRules {

    private AgentxApprovalRules() {}

    /**
     * 「这一轮会不会问人」——判据必须与 {@code ApprovalGate} 一字不差：智能体的审批档位是
     * {@code ask} 才算会问人（{@code auto}/{@code off}/未登记都算不问），档位没解析出来时按最保守的会问人处理。
     * <p>为什么单独收成一处：若只判「这把工具有没有副作用」，auto 档也会每把写操作都弹卡，
     * 与问答侧口径不一致。
     * 卡片没人答的代价不是「多问一句」而是整轮悬到确认超时、正文什么都没有。
     */
    static boolean asksHuman(com.wenqu.ai.agent.permission.ExecutionPolicy policy) {
        String approval = policy == null ? "ask" : policy.approvalMode();
        return "ask".equalsIgnoreCase(approval == null ? "auto" : approval.trim());
    }

    static boolean sameApproval(com.wenqu.ai.agent.permission.ExecutionPolicy a,
                                        com.wenqu.ai.agent.permission.ExecutionPolicy b) {
        String x = a == null || a.approvalMode() == null ? "auto" : a.approvalMode().trim();
        String y = b == null || b.approvalMode() == null ? "auto" : b.approvalMode().trim();
        return x.equalsIgnoreCase(y);
    }

    /** 审批档严格度：off（禁用副作用工具）&gt; ask（逐项确认）&gt; auto（免确认）；null 视为 auto。 */
    static String stricterApproval(String a, String b) {
        return approvalRank(a) >= approvalRank(b) ? a : b;
    }

    static int approvalRank(String mode) {
        String m = mode == null ? "auto" : mode.trim().toLowerCase();
        return switch (m) {
            case "off" -> 2;
            case "ask" -> 1;
            default -> 0;
        };
    }

    /** 从一条会话帧的原始 JSON 里取 content（tap 拿到的是整帧文本）。取不出就是 null，调用方跳过。 */
    static Object frameContentOf(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            com.alibaba.fastjson2.JSONObject o = com.alibaba.fastjson2.JSON.parseObject(raw);
            return o == null ? null : o.get("content");
        } catch (RuntimeException e) {
            return null;
        }
    }

}
