package com.wenqu.ai.vo.kb;

import java.time.LocalDateTime;

/** 单库洞察的最近活动（文档或图谱构建）。 */
public record KbRecentVo(String type, String docId, String name, Integer status, LocalDateTime time) {
}
