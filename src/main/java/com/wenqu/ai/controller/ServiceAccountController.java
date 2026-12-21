package com.wenqu.ai.controller;

import com.wenqu.ai.vo.serviceaccount.ServiceAccountCreatedVo;
import com.wenqu.ai.vo.serviceaccount.ServiceAccountTokenVo;
import com.wenqu.ai.vo.serviceaccount.ServiceAccountVo;
import com.wenqu.ai.config.EnterpriseOnly;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.ServiceAccountCreateRequest;
import com.wenqu.ai.dto.ServiceAccountUpdateRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.serviceaccountapi.ServiceAccountWebService;
import io.swagger.v3.oas.annotations.Operation;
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

/**
 * 服务账号管理接口（批次 C3）：非人类身份的 CRUD / 令牌签发与轮换 / 角色绑定。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；逻辑在 service.serviceaccountapi.ServiceAccountWebService。
 *
 * @author yuanke
 */
@EnterpriseOnly
@RestController
@RequestMapping("/api/ai/service-account")
@RequiredArgsConstructor
@Tag(name = "服务账号", description = "非人类身份：外部系统调用管理面的账号与令牌（RBAC 批次 C3）")
public class ServiceAccountController {

    private final ServiceAccountWebService webService;

    @Operation(summary = "服务账号清单", description = "全量（含停用）；角色绑定在成员口径里按 uid=svc:{id} 反查")
    @Permission("service-account:read")
    @GetMapping("/list")
    public ResultJson<List<ServiceAccountVo>> list() {
        return webService.list();
    }

    @Operation(summary = "创建服务账号", description = "body: {name, description?, roles:[角色编码],"
            + " expireAt?(ISO)}；响应含明文令牌（只此一次），角色绑定 granted_by='service'")
    @Permission("service-account:manage")
    @PostMapping
    public ResultJson<ServiceAccountCreatedVo> create(@RequestBody ServiceAccountCreateRequest body) {
        return webService.create(body);
    }

    @Operation(summary = "编辑服务账号", description = "body: {name?, description?, status?(0/1),"
            + " expireAt?(ISO；传空串=改回永久，不带这个键=不改到期)}；停用即全部调用 401")
    @Permission("service-account:manage")
    @PutMapping("/{id}")
    public ResultJson<String> update(@PathVariable("id") String id, @RequestBody ServiceAccountUpdateRequest body) {
        return webService.update(id, body);
    }

    @Operation(summary = "轮换令牌", description = "旧明文立刻作废，响应含新明文令牌（只此一次）")
    @Permission("service-account:manage")
    @PostMapping("/{id}/rotate")
    public ResultJson<ServiceAccountTokenVo> rotate(@PathVariable("id") String id) {
        return webService.rotate(id);
    }

    @Operation(summary = "删除服务账号", description = "角色绑定行级联清理（uid=svc:{id} 的 c_ai_user_role 行）")
    @Permission("service-account:manage")
    @DeleteMapping("/{id}")
    public ResultJson<String> delete(@PathVariable("id") String id) {
        return webService.delete(id);
    }

    @Operation(summary = "服务账号的角色绑定", description = "该账号挂的角色（与成员管理同口径；granted_by=service）")
    @Permission("service-account:read")
    @GetMapping("/{id}/roles")
    public ResultJson<List<String>> roles(@PathVariable("id") String id) {
        return webService.roles(id);
    }
}
