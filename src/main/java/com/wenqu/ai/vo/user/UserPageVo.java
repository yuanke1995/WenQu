package com.wenqu.ai.vo.user;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 成员分页结果。 */
@Schema(description = "成员分页结果")
public record UserPageVo(
        @Schema(description = "符合筛选条件的总条数") long total,
        @Schema(description = "本页成员") List<UserRowVo> items,
        @Schema(description = "当前页码（1 起）") int page,
        @Schema(description = "每页条数") int size) {
}
