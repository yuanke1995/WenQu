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

    /**
     * 纯函数：成员策略 ∩ 根策略（沙盒取更严、审批取更严、deny 并集、writableRoot 取成员自身）。
     * 抽成静态便于单测覆盖，不依赖会话/DB。
     */
    static com.wenqu.ai.agent.permission.ExecutionPolicy capPolicy(
            com.wenqu.ai.agent.permission.ExecutionPolicy memberPolicy,
            com.wenqu.ai.agent.permission.ExecutionPolicy rootPolicy) {
        var mSm = memberPolicy.sandboxMode();
        var rSm = rootPolicy.sandboxMode();
        var sm = mSm.rank() <= rSm.rank() ? mSm : rSm;
        var preset = rSm.rank() < mSm.rank() ? rootPolicy.preset() : memberPolicy.preset();
        String approval = AgentxApprovalRules.stricterApproval(memberPolicy.approvalMode(), rootPolicy.approvalMode());
        java.util.Set<String> deny = new java.util.LinkedHashSet<>(memberPolicy.deny());
        deny.addAll(rootPolicy.deny());
        var enforcement = (sm == com.wenqu.ai.agent.permission.SandboxMode.WORKSPACE_WRITE && sm.executable())
                ? com.wenqu.ai.agent.permission.SandboxEnforcement.PARTIAL
                : com.wenqu.ai.agent.permission.SandboxEnforcement.FULL;
        return new com.wenqu.ai.agent.permission.ExecutionPolicy(
                preset, sm, approval, enforcement, memberPolicy.writableRoot(),
                java.util.Set.copyOf(deny));
    }

    /**
     * 根会话是否「根本没有自己的策略」——没有作答方，也没选过会话档位。
     * <p>与「根配的是 ask」必须分开：前者该原样返回成员策略，后者才该封顶。
     * 判错的后果不对称——把「没配置」当成 ask，成员显式配的 auto 就被一个不存在的策略压死
     * （线上实测：新建会话首轮派遣必弹审批卡）；反过来把「配了 ask」当成没配置，则委派会放大权限。
     * 所以这里只认「两样都空」这一种情形，且必须由单测钉住。
     */
    static boolean rootHasNoPolicy(com.wenqu.ai.model.Agent rootAgent, String rootPreset) {
        return rootAgent == null && (rootPreset == null || rootPreset.isBlank());
    }
}
