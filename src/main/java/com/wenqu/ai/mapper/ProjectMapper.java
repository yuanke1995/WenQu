package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.Project;

/**
 * 工作区容器 Mapper
 *
 * @author yuanke
 */
@Mapper
public interface ProjectMapper extends BaseMapper<Project> {
}
