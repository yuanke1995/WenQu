package com.wenqu.ai.vo.market;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/**
 * 市场条目详情（行视图 + 装前可审阅的内容预览）。
 * <p>技能给 {@code skillMd/files}，其余给 {@code configJson}——两者互斥，故按非空下发；
 * MCP 条目同样带四态字段。
 */
@Schema(description = "市场条目详情（含内容预览）")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MarketDetailVo(
        @Schema(description = "条目 ID") String id,
        @Schema(description = "物品类型：skill / agent / workflow / mcp") String itemType,
        @Schema(description = "物品键") String itemKey,
        @Schema(description = "展示名") String name,
        @Schema(description = "一句话简介") String summary,
        @Schema(description = "标签列表") List<String> tags,
        @Schema(description = "版本号") String version,
        @Schema(description = "状态：online / offline") String status,
        @Schema(description = "是否上架中") boolean online,
        @Schema(description = "累计安装次数") int installCount,
        @Schema(description = "最近更新时间（ISO 字符串）") String updateTime,
        @Schema(description = "作者 uid") String authorUid,
        @Schema(description = "作者显示名") String authorName,
        @Schema(description = "是否是本人上架的") boolean mine,
        @Schema(description = "是否已安装") boolean installed,
        @Schema(description = "已装版本") String installedVersion,
        @Schema(description = "是否有更新") boolean hasUpdate,
        @Schema(description = "详细介绍") String description,
        @Schema(description = "SKILL.md 原文（仅技能条目）") String skillMd,
        @Schema(description = "技能包内文件清单（仅技能条目；结构 {path,size,binary}）") List<Map<String, Object>> files,
        @Schema(description = "载荷 JSON 美化文本（智能体/工作流/MCP 条目）") String configJson,
        @Schema(description = "MCP 服务地址（仅 MCP 条目）") String url,
        @Schema(description = "MCP 传输类型（仅 MCP 条目）") String mcpType,
        @Schema(description = "该 MCP 是否需要安装人补充凭据（仅 MCP 条目）") Boolean requiresAuth,
        @Schema(description = "MCP 安装四态（仅 MCP 条目）") String mcpState) {
}
