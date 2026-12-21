package com.wenqu.ai.service.market;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.skill.UserSkillStore;
import lombok.RequiredArgsConstructor;

import java.nio.charset.StandardCharsets;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.workflow.WorkflowService;

/**
 * 市场上架载荷构建与版本号解析：按物品类型取出快照字节与默认展示信息。
 * 从 {@link MarketService} 拆出，供普通上架与 MCP 目录发布共用版本号口径。
 */
@RequiredArgsConstructor
class MarketPublishPayloadBuilder {

    private static final int MAX_NAME = 128;

    private final UserSkillStore skillStore;
    private final AgentService agentService;
    private final WorkflowService workflowService;
    private final MarketPayloadStore payloadStore;

    /** 上架载荷构建结果：引用键、展示名、默认简介与快照字节/扩展名 */
    record PublishPayload(String itemKey, String name, String defaultSummary, byte[] payload, String payloadExt) {
    }

    PublishPayload build(String uid, String type, String t, String ref) {
        return switch (t) {
            case MarketItem.TYPE_SKILL -> buildSkill(uid, ref);
            case MarketItem.TYPE_AGENT -> buildAgent(uid, ref);
            case MarketItem.TYPE_WORKFLOW -> buildWorkflow(ref);
            default -> throw new BizException("暂不支持该物品类型：" + type);
        };
    }

    private PublishPayload buildSkill(String uid, String ref) {
        UserSkillStore.InstalledSkill meta = skillStore.find(uid, ref);
        if (meta == null) {
            throw new BizException("技能不存在，或不是你安装的技能：" + ref
                    + "（内置技能随版本分发人人都有，无需上架；工作区技能请在对话里另存后再上架）");
        }
        String name = MarketCodecs.clean(meta.name(), MAX_NAME, "展示名");
        byte[] payload = payloadStore.skillZipBytes(uid, meta.name());
        return new PublishPayload(meta.name(), name, meta.description(), payload, ".zip");
    }

    private PublishPayload buildAgent(String uid, String ref) {
        Agent a = agentService.resolveForTurn(ref, null);
        if (a == null){ throw new BizException(404, "智能体不存在或对当前用户不可见"); }
        if (!agentService.manageable(a)){ throw new BizException("只能上架自己可管理的智能体"); }
        String name = MarketCodecs.clean(a.getName(), MAX_NAME, "展示名");
        byte[] payload = payloadStore.agentPayloadJson(a).getBytes(StandardCharsets.UTF_8);
        return new PublishPayload(a.getName(), name, a.getDescription(), payload, ".json");
    }

    private PublishPayload buildWorkflow(String ref) {
        Workflow wf = workflowService.requireManage(ref);
        String name = MarketCodecs.clean(wf.getName(), MAX_NAME, "展示名");
        byte[] payload = payloadStore.workflowPayloadJson(wf.getName(), wf.getDescription(), wf.getDsl())
                .getBytes(StandardCharsets.UTF_8);
        return new PublishPayload(wf.getName(), name, wf.getDescription(), payload, ".json");
    }

    /** 版本号：显式填的 > 技能 SKILL.md frontmatter 里的 > "1"（agent/workflow 无 frontmatter 可回落）。 */
    String resolveVersion(String uid, String type, String ref, String override) {
        String v = override == null ? "" : override.trim();
        if (v.isEmpty() && MarketItem.TYPE_SKILL.equals(type)){ v = skillStore.versionOf(uid, ref); }
        if (v.isEmpty()){ v = "1"; }
        if (v.length() > MarketCodecs.MAX_VERSION) {
            throw new BizException("版本号过长（最多 " + MarketCodecs.MAX_VERSION + " 字符）");
        }
        return v;
    }
}
