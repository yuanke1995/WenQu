package com.wenqu.ai.service.market;

import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.MarketInstallLog;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.skill.UserSkillStore;
import com.wenqu.ai.vo.market.MarketInstallVo;
import com.wenqu.ai.vo.market.MarketItemVo;
import lombok.RequiredArgsConstructor;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import com.wenqu.ai.service.workflow.WorkflowService;

/**
 * 市场一键安装（安装即复制）：按物品类型分派到技能安装、工作流/智能体 fork 或 MCP 接入。
 * 从 {@link MarketService} 拆出，收尾写入由 {@link MarketInstallRecorder} 统一完成。
 */
@RequiredArgsConstructor
class MarketInstallService {

    private final MarketAccessGuard guard;
    private final UserSkillStore skillStore;
    private final WorkflowService workflowService;
    private final MarketPayloadStore payloadStore;
    private final MarketAgentForker agentForker;
    private final MarketMcpInstallService mcpInstallService;
    private final MarketInstallRecorder installRecorder;

    /**
     * 一键安装（安装即复制）：
     * <ul>
     *   <li>skill：快照 zip → 本人技能目录（与上传 zip 同校验链），同名时按 overwrite 决定是否整包替换；</li>
     *   <li>agent / workflow：<b>每次安装都是新建一份</b>（fork），无同名冲突概念，overwrite 不参与；
     *       智能体模板里的引用（知识库 / MCP / 技能 / 绑定工作流）按安装人权限裁剪，逐项告警放进 warnings。</li>
     *   <li>mcp：落一条安装人自己的 c_ai_user_mcp（只含地址与传输类型，凭据由安装人后续补充），
     *       同名同址拒绝重复安装、同名不同址拒绝静默覆盖，超限走每人 10 个的既有配额。</li>
     * </ul>
     */
    MarketInstallVo install(String uid, String id, boolean overwrite) {
        MarketItem item = guard.requireVisible(uid, id);
        List<String> warnings = new ArrayList<>();
        MarketItemVo base;
        String skillName = null;
        String workflowId = null;
        String workflowName = null;
        String agentId = null;
        String agentName = null;
        String mcpName = null;
        String itemType = item.getItemType() == null ? MarketItem.TYPE_SKILL : item.getItemType();
        switch (itemType) {
            case MarketItem.TYPE_SKILL -> {
                Path zip = payloadStore.payloadOf(item);
                UserSkillStore.InstalledSkill skill = skillStore.installZipFile(uid, zip,
                        null, overwrite, Set.of());
                base = installRecorder.finishInstall(uid, item, overwrite
                        ? MarketInstallLog.ACTION_UPDATE : MarketInstallLog.ACTION_INSTALL);
                skillName = skill.name();
            }
            case MarketItem.TYPE_WORKFLOW -> {
                JSONObject payload = payloadStore.payloadJson(item);
                Workflow wf = workflowService.create(
                        MarketCodecs.str(payload, "name"), MarketCodecs.str(payload,
                                "description"), MarketCodecs.str(payload, "dsl"));
                base = installRecorder.finishInstall(uid, item, MarketInstallLog.ACTION_COPY);
                workflowId = wf.getId();
                workflowName = wf.getName();
            }
            case MarketItem.TYPE_AGENT -> {
                JSONObject payload = payloadStore.payloadJson(item);
                Agent created = agentForker.forkAgent(uid, payload, warnings);
                base = installRecorder.finishInstall(uid, item, MarketInstallLog.ACTION_COPY);
                agentId = created.getId();
                agentName = created.getName();
            }
            case MarketItem.TYPE_MCP -> {
                UserMcp row = mcpInstallService.installMcp(uid, item);
                base = installRecorder.finishInstall(uid, item, MarketInstallLog.ACTION_INSTALL);
                mcpName = row.getName();
            }
            default -> throw new BizException("暂不支持该物品类型：" + item.getItemType());
        }
        return MarketInstallVo.of(base, new MarketInstallVo.InstallRefs(
                skillName, workflowId, workflowName, agentId, agentName, mcpName, warnings));
    }
}
