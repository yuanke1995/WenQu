package com.wenqu.ai.controller;

import com.wenqu.ai.vo.org.DepartmentVo;
import com.wenqu.ai.dto.DepartmentRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.orgapi.DepartmentWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 部门管理：本类只做 HTTP 路由与 DTO 绑定；逻辑在 service.orgapi.DepartmentWebService。 */
@RestController
@RequestMapping("/api/ai/department")
@RequiredArgsConstructor
@Tag(name = "部门管理", description = "部门增删改查")
public class DepartmentController {

    private final DepartmentWebService webService;

    @Operation(summary = "部门列表", description = "返回全部部门（按名称升序，平铺；含 parentId，前端组树/TreeSelect）")
    @Permission("department:read")
    @GetMapping("/list")
    public ResultJson<List<DepartmentVo>> list() {
        return webService.list();
    }

    @Operation(summary = "新建部门", description = "{\"name\": \"研发部\", \"description\": \"可选\","
            + " \"parentId\": \"可选，父部门ID\"}")
    @Permission("department:manage")
    @PostMapping
    public ResultJson<DepartmentVo> create(@RequestBody DepartmentRequest body) {
        return webService.create(body);
    }

    @Operation(summary = "修改部门", description = "{\"name\": \"研发部\", \"description\": \"可选\","
            + " \"parentId\": \"可选，父部门ID（变更做环检测）\"}")
    @Permission("department:manage")
    @PutMapping("/{id}")
    public ResultJson<String> update(
            @Parameter(description = "部门 ID")
            @PathVariable("id") String id,
            @RequestBody DepartmentRequest body) {
        return webService.update(id, body);
    }

    @Operation(summary = "删除部门", description = "部门下仍有用户时拒绝删除")
    @Permission("department:manage")
    @DeleteMapping("/{id}")
    public ResultJson<String> delete(@Parameter(description = "部门 ID") @PathVariable("id") String id) {
        return webService.delete(id);
    }
}
