package com.wenqu.ai.vo.market;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 一键安装结果（行视图 + 类型相关的落地标识 + 裁剪告警）。
 * <p>{@code skillName/workflowId+workflowName/agentId+agentName/mcpName} 按类型出现，故按非空下发；
 * {@code warnings} 恒出（无告警为空数组）。
 */
@Schema(description = "市场条目安装结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MarketInstallVo(
        @Schema(description = "条目 ID") String id,
        @Schema(description = "物品类型") String itemType,
        @Schema(description = "物品键") String itemKey,
        @Schema(description = "展示名") String name,
        @Schema(description = "一句话简介") String summary,
        @Schema(description = "标签列表") List<String> tags,
        @Schema(description = "版本号") String version,
        @Schema(description = "状态") String status,
        @Schema(description = "是否上架中") boolean online,
        @Schema(description = "累计安装次数（安装后已 +1）") int installCount,
        @Schema(description = "最近更新时间（ISO 字符串）") String updateTime,
        @Schema(description = "作者 uid") String authorUid,
        @Schema(description = "作者显示名") String authorName,
        @Schema(description = "是否是本人上架的") boolean mine,
        @Schema(description = "是否已安装（安装成功后恒为 true）") boolean installed,
        @Schema(description = "已装版本") String installedVersion,
        @Schema(description = "是否有更新（刚装完恒为 false）") boolean hasUpdate,
        @Schema(description = "落地的技能名（仅技能条目）") String skillName,
        @Schema(description = "新建的工作流 ID（仅工作流条目）") String workflowId,
        @Schema(description = "新建的工作流名（仅工作流条目）") String workflowName,
        @Schema(description = "新建的智能体 ID（仅智能体条目）") String agentId,
        @Schema(description = "新建的智能体名（仅智能体条目）") String agentName,
        @Schema(description = "落地的 MCP 服务名（仅 MCP 条目）") String mcpName,
        @Schema(description = "引用裁剪告警（知识库/MCP/技能按安装人权限剔除时的说明；无告警为空数组）")
        List<String> warnings) {

    /** 安装落地标识包：技能/工作流/智能体/MCP 的名称与引用，以及安装告警。 */
    public record InstallRefs(String skillName, String workflowId, String workflowName,
                              String agentId, String agentName, String mcpName, List<String> warnings) {
    }

    /** 用行视图打底 + 类型相关的落地标识拼出安装结果（flat 形状，与改造前逐键一致）。 */
    public static MarketInstallVo of(MarketItemVo base, InstallRefs refs) {
        String skillName = refs.skillName();
        String workflowId = refs.workflowId();
        String workflowName = refs.workflowName();
        String agentId = refs.agentId();
        String agentName = refs.agentName();
        String mcpName = refs.mcpName();
        List<String> warnings = refs.warnings();
        return new MarketInstallVo(
                base.id(), base.itemType(), base.itemKey(), base.name(), base.summary(), base.tags(),
                base.version(), base.status(), base.online(), base.installCount(), base.updateTime(),
                base.authorUid(), base.authorName(), base.mine(), base.installed(), base.installedVersion(),
                base.hasUpdate(), skillName, workflowId, workflowName, agentId, agentName, mcpName,
                warnings == null ? List.of() : warnings);
    }
}
