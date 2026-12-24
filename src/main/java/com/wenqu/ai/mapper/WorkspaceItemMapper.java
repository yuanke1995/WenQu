package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.WorkspaceItem;

/**
 * 工作区事项清单：纯 CRUD，租户与归属过滤由拦截器/服务层承担。
 *
 * @author yuanke
 */
@Mapper
public interface WorkspaceItemMapper extends BaseMapper<WorkspaceItem> {
}
