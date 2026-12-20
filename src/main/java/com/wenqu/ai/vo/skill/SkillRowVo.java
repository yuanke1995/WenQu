package com.wenqu.ai.vo.skill;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 技能行视图（列表/可用清单/写操作回包共用）。
 * <p>{@code content} 只在详情里出现（withContent=true），故按非空下发。
 */
@Schema(description = "技能行视图")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SkillRowVo(
        @Schema(description = "技能名（目录名）") String name,
        @Schema(description = "落盘目录名（内置/工作区技能与 name 相同）") String dirName,
        @Schema(description = "全局唯一引用：builtin:名 / user:uid:名 / workspace:skill-list:名") String ref,
        @Schema(description = "技能描述（frontmatter description）") String description,
        @Schema(description = "来源：builtin=内置 / user=本人安装 / workspace=工作区沉淀") String source,
        @Schema(description = "是否已被本人停用") boolean disabled,
        @Schema(description = "能否在对话里选用（工作区技能随会话走，不可手选）") boolean selectable,
        @Schema(description = "能否编辑（仅本人安装的技能）") boolean editable,
        @Schema(description = "能否删除（仅本人安装的技能）") boolean deletable,
        @Schema(description = "能否停用（工作区技能不能单独停用）") boolean disableable,
        @Schema(description = "SKILL.md 字节数") long size,
        @Schema(description = "最近更新时间（毫秒时间戳；内置技能为 0）") long updatedAt,
        @Schema(description = "包内文件数（含 SKILL.md）") int fileCount,
        @Schema(description = "分类（用户技能取 frontmatter，缺省按名称推断）") String category,
        @Schema(description = "近 7 天被读取次数") int reads7d,
        @Schema(description = "近 30 天被读取次数") int reads30d,
        @Schema(description = "最近一次被读取的时刻（毫秒时间戳；从未为 0）") long lastUsedAt,
        @Schema(description = "近 7 天逐日读取数（结构由统计存储决定，原样透出）") List<Object> series7d,
        @Schema(description = "正文首段摘录（≤120 字，列表页短描述补显）") String bodyExcerpt,
        @Schema(description = "SKILL.md 正文（仅详情请求时返回）") String content) {
}
