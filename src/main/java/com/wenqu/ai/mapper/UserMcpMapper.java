package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.UserMcp;

/**
 * 个人 MCP Server Mapper
 *
 * @author yuanke
 */
@Mapper
public interface UserMcpMapper extends BaseMapper<UserMcp> {
}
