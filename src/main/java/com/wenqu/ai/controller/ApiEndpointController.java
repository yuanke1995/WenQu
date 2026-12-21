package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ApiEndpointRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.apiendpointapi.ApiEndpointWebService;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 接口管理接口（权限管理页）：RBAC 鉴权数据源的维护。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；逻辑在 service.apiendpointapi.ApiEndpointWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/api")
@RequiredArgsConstructor
@Tag(name = "接口管理", description = "RBAC 接口清单（启动期自动扫描 + 手工维护）")
public class ApiEndpointController {

    private final ApiEndpointWebService webService;

    @Operation(summary = "接口列表", description = "module 传模块名过滤（all=全部）；keyword 模糊匹配路径/名称；返回含 menuIds 归属")
    @Permission("api-endpoint:read")
    @GetMapping("/list")
    public ResultJson<Map<String, Object>> list(@RequestParam(value = "module", required = false) String module,
                           @RequestParam(value = "keyword", required = false) String keyword) {
        return webService.list(module, keyword);
    }

    @Operation(summary = "手工登记接口",
            
            description = "body: method(GET/POST/PUT/DELETE/PATCH/ALL)/path(以 /api/ 开头)"
                    + "/name/module/menuIds(归属菜单多值，可选)")
    @Permission("api-endpoint:manage")
    @PostMapping
    public ResultJson<Object> create(@RequestBody ApiEndpointRequest body) {
        return webService.create(body);
    }

    @Operation(summary = "编辑接口", description = "扫描登记的仅可改名称/模块/归属；手工的可全改；menuIds 不传=归属不变，传 []=清空")
    @Permission("api-endpoint:manage")
    @PutMapping("/{id}")
    public ResultJson<Object> update(@PathVariable("id") String id, @RequestBody ApiEndpointRequest body) {
        return webService.update(id, body);
    }

    @Operation(summary = "删除接口", description = "级联清理角色绑定；代码中仍存在的端点重启后会重新登记")
    @Permission("api-endpoint:manage")
    @DeleteMapping("/{id}")
    public ResultJson<Void> delete(@Parameter(description = "接口 ID") @PathVariable("id") String id) {
        return webService.delete(id);
    }
}
