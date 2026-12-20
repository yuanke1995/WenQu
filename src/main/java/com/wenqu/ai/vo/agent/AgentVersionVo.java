package com.wenqu.ai.vo.agent;

import java.util.List;
import java.util.Map;

/** 智能体配置版本历史行（config/changes 是动态键值，保持 Map）。 */
public record AgentVersionVo(
        Integer version,
        String reason,
        String operator,
        String createTime,
        Map<String, Object> config,
        List<Map<String, Object>> changes,
        boolean current,
        boolean identical) {
}
