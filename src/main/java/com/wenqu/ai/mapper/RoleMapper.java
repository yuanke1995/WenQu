package com.wenqu.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.Role;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * AI 角色 Mapper
 *
 * @author yuanke
 */
@Mapper
public interface RoleMapper extends BaseMapper<Role> {

    /** code → tenant_id 全量映射（角色列表跨租户标注用；必须在平台视图里调用，否则被租户谓词过滤成空集） */
    @Select("SELECT tenant_id, code FROM c_ai_role")
    List<Map<String, Object>> codeTenantRows();
}
