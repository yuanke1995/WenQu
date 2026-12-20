package com.wenqu.ai.vo.market;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 市场条目行（列表/详情/安装/上下架共用）。
 * <p>{@code installedVersion} 未安装时值为 null 但键照出（前端按它判断「装过哪一版」）；
 * MCP 专属的 {@code url/mcpType/requiresAuth/mcpState} 只对 MCP 条目出现，故这四个字段按非空下发。
 */
@Schema(description = "市场条目（列表行与详情共用）")
public record MarketItemVo(
        @Schema(description = "条目 ID") String id,
        @Schema(description = "物品类型：skill=技能 / agent=智能体 / workflow=工作流 / mcp=MCP 服务") String itemType,
        @Schema(description = "物品键（技能名/智能体名/工作流名/MCP 服务名；同作者同类型同键即同一条）") String itemKey,
        @Schema(description = "展示名") String name,
        @Schema(description = "一句话简介") String summary,
        @Schema(description = "标签列表（库里逗号分隔，这里拆成数组）") List<String> tags,
        @Schema(description = "版本号（纯展示，更新判定看内容指纹）") String version,
        @Schema(description = "状态：online=上架中 / offline=已下架") String status,
        @Schema(description = "是否上架中") boolean online,
        @Schema(description = "累计安装次数") int installCount,
        @Schema(description = "最近更新时间（ISO 字符串）") String updateTime,
        @Schema(description = "作者 uid（官方条目为 system）") String authorUid,
        @Schema(description = "作者显示名") String authorName,
        @Schema(description = "是否是本人上架的") boolean mine,
        @Schema(description = "是否已安装") boolean installed,
        @Schema(description = "已装版本（未安装为 null）") String installedVersion,
        @Schema(description = "是否有更新（按内容指纹判定，指纹缺失时退回版本号比对）") boolean hasUpdate,
        @Schema(description = "MCP 服务地址（仅 MCP 条目）")
        @JsonInclude(JsonInclude.Include.NON_NULL) String url,
        @Schema(description = "MCP 传输类型：streamable / sse（仅 MCP 条目）")
        @JsonInclude(JsonInclude.Include.NON_NULL) String mcpType,
        @Schema(description = "该 MCP 服务是否需要在安装人侧补充凭据（仅 MCP 条目）")
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean requiresAuth,
        @Schema(description = "MCP 安装四态：installed=同名同址已装 / name_conflict=同名不同址 / "
                + "quota_full=配额已满 / installable=可安装 / broken=目录条目载荷损坏（仅 MCP 条目）")
        @JsonInclude(JsonInclude.Include.NON_NULL) String mcpState) {
}
