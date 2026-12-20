package com.wenqu.ai.vo.kb;

import java.util.List;

/** 知识库概览（汇总 + 逐库行）。 */
public record KbOverviewVo(KbOverviewStatsVo stats, List<KbOverviewRowVo> knowledgeBases) {
}
