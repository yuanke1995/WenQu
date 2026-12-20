package com.wenqu.ai.vo.graph;

import java.util.List;

/** 实体摘要（详情/邻域中心）。 */
public record GraphEntityVo(String id, String name, String type, List<String> aliases, Integer mentionCount) {
}
