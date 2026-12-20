package com.wenqu.ai.vo.skill;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 技能详情（行视图 + 正文 + 文件清单）。
 * <p>{@code filesError} 只在文件清单读失败时出现（正文仍可用），故按非空下发。
 */
@Schema(description = "技能详情（含正文与文件清单）")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SkillDetailVo(
        @Schema(description = "技能名") String name,
        @Schema(description = "落盘目录名") String dirName,
        @Schema(description = "全局唯一引用") String ref,
        @Schema(description = "技能描述") String description,
        @Schema(description = "来源：builtin / user / workspace") String source,
        @Schema(description = "是否已被本人停用") boolean disabled,
        @Schema(description = "能否在对话里选用") boolean selectable,
        @Schema(description = "能否编辑") boolean editable,
        @Schema(description = "能否删除") boolean deletable,
        @Schema(description = "能否停用") boolean disableable,
        @Schema(description = "SKILL.md 字节数") long size,
        @Schema(description = "最近更新时间（毫秒时间戳）") long updatedAt,
        @Schema(description = "包内文件数（含 SKILL.md）") int fileCount,
        @Schema(description = "分类") String category,
        @Schema(description = "近 7 天被读取次数") int reads7d,
        @Schema(description = "近 30 天被读取次数") int reads30d,
        @Schema(description = "最近一次被读取的时刻（毫秒时间戳）") long lastUsedAt,
        @Schema(description = "近 7 天逐日读取数") List<Object> series7d,
        @Schema(description = "正文首段摘录") String bodyExcerpt,
        @Schema(description = "SKILL.md 正文（去掉 frontmatter）") String content,
        @Schema(description = "SKILL.md 原文（含 frontmatter；仅本人技能）") String raw,
        @Schema(description = "包内文件清单") List<SkillFileVo> files,
        @Schema(description = "文件清单读取失败原因（正文仍可用；读成功时不返回）") String filesError) {
}
