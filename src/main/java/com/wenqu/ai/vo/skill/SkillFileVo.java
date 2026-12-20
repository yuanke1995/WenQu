package com.wenqu.ai.vo.skill;

import io.swagger.v3.oas.annotations.media.Schema;

/** 技能包内的一个文件。 */
@Schema(description = "技能包内的文件")
public record SkillFileVo(
        @Schema(description = "包内相对路径") String path,
        @Schema(description = "字节数") long size,
        @Schema(description = "是否二进制文件") boolean binary) {
}
