package com.wenqu.ai.vo.graph;

import java.util.List;
import java.util.Map;

/** 修复搬迁文档图谱的结果（逐文档明细为动态块）。 */
public record GraphRepairVo(int docs, List<Map<String, Object>> details) {
}
