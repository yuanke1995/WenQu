package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.WorkspaceRoot;

/**
 * 工作区源文件夹（{@code c_ai_workspace_root}）的 mapper：纯 CRUD，无自定义 SQL。
 *
 * @author yuanke
 */
@Mapper
public interface WorkspaceRootMapper extends BaseMapper<WorkspaceRoot> {
}
