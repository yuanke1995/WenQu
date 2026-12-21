package com.wenqu.ai.controller;

import com.wenqu.ai.vo.org.IdentityMappingVo;
import com.wenqu.ai.vo.org.IdentityProviderVo;
import com.wenqu.ai.vo.org.IdentityTestVo;
import com.wenqu.ai.vo.org.SyncLogVo;
import com.wenqu.ai.dto.IdentityMappingRequest;
import com.wenqu.ai.dto.IdentityProviderRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.identityapi.IdentityAdminWebService;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 认证源与身份同步管理（管理员端点，RBAC fail-closed）：统一认证源 CRUD、组映射规则、手动同步、同步日志。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；逻辑在 service.identityapi.IdentityAdminWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/identity")
@RequiredArgsConstructor
@Tag(name = "认证源与身份同步", description = "SAML/SCIM/LDAP 认证源管理、组→角色映射规则、目录同步")
public class IdentityAdminController {

    private final IdentityAdminWebService webService;

    @Operation(summary = "认证源清单", description = "SAML/SCIM/LDAP；config 敏感字段掩码回显；含绑定账号数")
    @Permission("identity:read")
    @GetMapping("/providers")
    public ResultJson<List<IdentityProviderVo>> list() {
        return webService.list();
    }

    @Operation(summary = "新建认证源", description = "type=saml|scim|ldap；config 敏感字段整块 RSA 加密入库；"
            + "tenantId 留空＝归当前管理员的租户，归到别的租户仅平台级管理员可执行")
    @Permission("identity:manage")
    @PostMapping("/providers")
    public ResultJson<IdentityProviderVo> create(@RequestBody IdentityProviderRequest body) {
        return webService.create(body);
    }

    @Operation(summary = "编辑认证源", description = "config 中敏感字段为 \"******\" 时保留原值不覆盖；tenantId 留空＝归属不动")
    @Permission("identity:manage")
    @PutMapping("/providers/{id}")
    public ResultJson<IdentityProviderVo> update(@PathVariable String id, @RequestBody IdentityProviderRequest body) {
        return webService.update(id, body);
    }

    @Operation(summary = "删除认证源", description = "仍有用户绑定即拒")
    @Permission("identity:manage")
    @DeleteMapping("/providers/{id}")
    public ResultJson<String> delete(@PathVariable String id) {
        return webService.delete(id);
    }

    @Operation(summary = "测试 LDAP 连接", description = "bind + baseDn 可搜索即通过；仅 ldap 类型")
    @Permission("identity:manage")
    @PostMapping("/providers/{id}/test")
    public ResultJson<IdentityTestVo> test(@PathVariable String id) {
        return webService.test(id);
    }

    @Operation(summary = "组映射规则清单", description = "某认证源下的 组→角色/部门 规则（priority 大者优先）")
    @Permission("identity:read")
    @GetMapping("/mappings")
    public ResultJson<List<IdentityMappingVo>> mappings(@RequestParam("providerId") String providerId) {
        return webService.mappings(providerId);
    }

    @Operation(summary = "新建映射规则", description = "roleCode 可空（组先登记、规则后配）；同认证源下组名唯一")
    @Permission("identity:manage")
    @PostMapping("/mappings")
    public ResultJson<IdentityMappingVo> createMapping(@RequestBody IdentityMappingRequest body) {
        return webService.createMapping(body);
    }

    @Operation(summary = "编辑映射规则", description = "角色/部门变更只影响之后的裁决；要立即重算请触发手动同步")
    @Permission("identity:manage")
    @PutMapping("/mappings/{id}")
    public ResultJson<IdentityMappingVo> updateMapping(@PathVariable String id,
        @RequestBody IdentityMappingRequest body) {
        return webService.updateMapping(id, body);
    }

    @Operation(summary = "删除映射规则", description = "顺带回收按该规则拿到角色的用户的 idp 角色行（手动角色不动）")
    @Permission("identity:manage")
    @DeleteMapping("/mappings/{id}")
    public ResultJson<String> deleteMapping(@PathVariable String id) {
        return webService.deleteMapping(id);
    }

    @Operation(summary = "立即同步（LDAP）", description = "diff：远端建号/恢复/离员禁用 + 组映射裁决；返回本轮日志")
    @Permission("identity:manage")
    @PostMapping("/sync/{providerId}")
    public ResultJson<SyncLogVo> syncNow(@PathVariable String providerId) {
        return webService.syncNow(providerId);
    }

    @Operation(summary = "同步日志", description = "某认证源的 c_ai_sync_job_log 最近记录（新→旧，默认 20 条）")
    @Permission("identity:read")
    @GetMapping("/sync/logs")
    public ResultJson<List<SyncLogVo>> syncLogs(@RequestParam("providerId") String providerId,
                               @RequestParam(value = "limit", defaultValue = "20") int limit) {
        return webService.syncLogs(providerId, limit);
    }
}
