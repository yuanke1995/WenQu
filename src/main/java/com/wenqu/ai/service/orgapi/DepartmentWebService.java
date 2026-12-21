package com.wenqu.ai.service.orgapi;

import com.wenqu.ai.dto.DepartmentRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.org.OrgService;
import com.wenqu.ai.vo.org.DepartmentVo;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 部门增删改查编排。 */
@Service
@RequiredArgsConstructor
public class DepartmentWebService {

    private final OrgService orgService;

    public ResultJson<List<DepartmentVo>> list() {
        return ResultJson.ok(orgService.listDepartments());
    }

    public ResultJson<DepartmentVo> create(DepartmentRequest body) {
        return ResultJson.ok(orgService.createDepartment(body == null ? null : body.getName(),
                body == null ? null : body.getDescription(),
                body == null ? null : body.getParentId()), "已创建");
    }

    public ResultJson<String> update(String id, DepartmentRequest body) {
        orgService.updateDepartment(id, body == null ? null : body.getName(),
                body == null ? null : body.getDescription(),
                body == null ? null : body.getParentId());
        return ResultJson.ok("已保存");
    }

    public ResultJson<String> delete(String id) {
        orgService.deleteDepartment(id);
        return ResultJson.ok("已删除");
    }
}
