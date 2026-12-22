package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.Agent;

/**
 * AI 智能体 Mapper
 *
 * @author yuanke
 */
@Mapper
public interface AgentMapper extends BaseMapper<Agent> {
}
