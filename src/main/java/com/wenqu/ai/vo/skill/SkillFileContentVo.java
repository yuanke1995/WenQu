package com.wenqu.ai.vo.skill;

import io.swagger.v3.oas.annotations.media.Schema;

/** 技能包内单个文件的正文。 */
@Schema(description = "技能包内单个文件的正文")
public record SkillFileContentVo(
        @Schema(description = "包内相对路径") String path,
        @Schema(description = "文件正文") String content) {
}
