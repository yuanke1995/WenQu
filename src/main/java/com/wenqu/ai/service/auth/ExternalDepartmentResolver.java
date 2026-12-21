package com.wenqu.ai.service.auth;

import org.springframework.stereotype.Component;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.DepartmentMapper;
import com.wenqu.ai.model.Department;
import com.wenqu.ai.service.org.OrgService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 外部账号落位的部门归属解析：优先 IdP 部门名，其次默认部门；不存在则按名称创建。
 */
@Slf4j
@Component
@RequiredArgsConstructor
final class ExternalDepartmentResolver {

    private final DepartmentMapper departmentMapper;
    private final OrgService orgService;

    private static final int DEPT_NAME_MAX = 50;

    /**
     * 部门归属：优先用 IdP 给的部门名（需开启「从 IdP 同步部门」），否则用配置的默认部门；
     * 部门不存在则按名称创建（按名称匹配，不维护层级）。
     */
    String resolveDepartmentId(String protocol, ExternalUserService.ProvisionSpec spec,
                               ExternalUserService.ExternalProfile profile) {
        String name = spec.fetchDepartmentInfo() ? trimToNull(profile.departmentName()) : null;
        if (name == null){ name = trimToNull(spec.defaultDepartment()); }
        if (name == null){ return null; }
        if (name.length() > DEPT_NAME_MAX){ name = name.substring(0, DEPT_NAME_MAX); }

        Department exist = departmentMapper.selectOne(new LambdaQueryWrapper<Department>()
                .eq(Department::getName, name).last("LIMIT 1"));
        if (exist != null){ return exist.getId(); }
        try {
            return orgService.createDepartment(name, name + "部门", null).id();
        } catch (BizException e) {
            // 并发创建或同名部门已存在（含软删）：退回按名称再查一次，仍无则不带部门（登录不受影响）
            Department again = departmentMapper.selectOne(new LambdaQueryWrapper<Department>()
                    .eq(Department::getName, name).last("LIMIT 1"));
            if (again != null){ return again.getId(); }
            log.warn("[{}] 部门「{}」创建失败，本次不带部门：{}", protocol, name, e.getMessage());
            return null;
        }
    }

    private static String trimToNull(String v) {
        if (v == null){ return null; }
        String s = v.trim();
        return s.isEmpty() ? null : s;
    }
}
