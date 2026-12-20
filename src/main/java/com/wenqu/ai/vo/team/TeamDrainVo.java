package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 收起团队的结果。 */
@Schema(description = "收起团队的结果")
public record TeamDrainVo(
        @Schema(description = "被叫停的在线成员数（0=当时没有在跑的成员）") int stopped) {
}
