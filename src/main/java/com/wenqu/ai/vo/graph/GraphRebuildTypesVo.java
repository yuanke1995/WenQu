package com.wenqu.ai.vo.graph;

/** 补全实体类型：构建启动结果 + 清空的抽取账本条数。 */
public record GraphRebuildTypesVo(boolean started, int total, int clearedLedger) {
}
