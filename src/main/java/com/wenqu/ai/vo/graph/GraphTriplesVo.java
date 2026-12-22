package com.wenqu.ai.vo.graph;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 三元组分页。 */
@Schema(description = "三元组分页")
public record GraphTriplesVo(
        @Schema(description = "本页三元组")
        List<GraphTripleRowVo> rows,
        @Schema(description = "总条数")
        long total,
        @Schema(description = "页码（从 1 起）")
        int page,
        @Schema(description = "每页条数（10~500）")
        int size) {
}
