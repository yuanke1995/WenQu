package com.wenqu.ai.controller;

import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.config.EnterpriseOnly;
import com.fasterxml.jackson.databind.JsonNode;
import com.wenqu.ai.model.GroupRoleMapping;
import com.wenqu.ai.model.IdentityProvider;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.auth.ScimService;
import com.wenqu.ai.service.tenant.TenantService;
import com.wenqu.ai.vo.protocol.ScimAuthSchemeVo;
import com.wenqu.ai.vo.protocol.ScimBulkSupportVo;
import com.wenqu.ai.vo.protocol.ScimErrorVo;
import com.wenqu.ai.vo.protocol.ScimFilterSupportVo;
import com.wenqu.ai.vo.protocol.ScimGroupVo;
import com.wenqu.ai.vo.protocol.ScimListVo;
import com.wenqu.ai.vo.protocol.ScimSchemaListVo;
import com.wenqu.ai.vo.protocol.ScimSchemaResourceVo;
import com.wenqu.ai.vo.protocol.ScimServiceProviderConfigVo;
import com.wenqu.ai.vo.protocol.ScimSupportVo;
import com.wenqu.ai.vo.protocol.ScimUserVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * SCIM 2.0 入站端点（RFC 7644，供 Entra/Okta 等 IdP 推送用户与组）。
 * <p>路径挂 {@code /api/ai/scim/v2/**}——刻意不在 {@code /api/ai/auth/} 前缀下（auth 前缀
 * 只做精确枚举）；鉴权不走登录令牌：整条拦截链对本路径豁免，由 {@link ScimService#authenticate}
 * 在每个入口用独立 Bearer（认证源 config.bearerToken）强校验，认不出即 401。
 * 响应是 SCIM JSON（不是本系统的 ResultJson 包装），状态码按 RFC 7644（201/200/204/400/404/409）。
 *
 * @author yuanke
 */
@Slf4j
@EnterpriseOnly
@RestController
@RequestMapping(ScimService.BASE_PATH)
@RequiredArgsConstructor
@Tag(name = "SCIM 2.0（IdP 入站）", description = "用户与组的 SCIM 协议端点；独立 Bearer 凭据，供 Entra/Okta 推送")
public class ScimController {

    private final ScimService scimService;
    /** 租户启停判据：认证源所属租户被停用 ⇒ 整条 SCIM 通道 403（见 {@code handleStatus}） */
    private final TenantService tenantService;

    // ==================== 发现端点 ====================

    @Operation(summary = "ServiceProviderConfig", description = "SCIM 能力声明（filter 支持、PATCH 支持）")
    @GetMapping("/ServiceProviderConfig")
    public ResponseEntity<Object> serviceProviderConfig(jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> new ScimServiceProviderConfigVo(
                new ScimSupportVo(true),
                new ScimFilterSupportVo(true, 200),
                new ScimBulkSupportVo(false, 0, 0),
                new ScimSupportVo(false),
                List.of(new ScimAuthSchemeVo("oauthbearertoken", "OAuth Bearer Token",
                        "认证源配置中的 SCIM Bearer Token"))));
    }

    @Operation(summary = "Schemas", description = "支持的资源 schema 声明")
    @GetMapping("/Schemas")
    public ResponseEntity<Object> schemas(jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> new ScimSchemaListVo(2, 2, 1, List.of(
                new ScimSchemaResourceVo(ScimService.SCIM_USER_SCHEMA, "User", "/Users",
                        List.of("urn:ietf:params:scim:schemas:core:2.0:Schema")),
                new ScimSchemaResourceVo(ScimService.SCIM_GROUP_SCHEMA, "Group", "/Groups",
                        List.of("urn:ietf:params:scim:schemas:core:2.0:Schema")))));
    }

    @Operation(summary = "ResourceTypes", description = "User/Group 资源类型声明")
    @GetMapping("/ResourceTypes")
    public ResponseEntity<Object> resourceTypes(jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> new ScimSchemaListVo(2, 2, 1, List.of(
                new ScimSchemaResourceVo("User", "User", "/Users", ScimService.SCIM_USER_SCHEMA,
                        List.of("urn:ietf:params:scim:schemas:core:2.0:ResourceType")),
                new ScimSchemaResourceVo("Group", "Group", "/Groups", ScimService.SCIM_GROUP_SCHEMA,
                        List.of("urn:ietf:params:scim:schemas:core:2.0:ResourceType")))));
    }

    // ==================== Users ====================

    @Operation(summary = "查询用户列表", description = "支持 filter=userName eq \"x\" / externalId eq"
            + " \"x\"，startIndex/count 分页")
    @GetMapping("/Users")
    public ResponseEntity<Object> listUsers(
            @RequestParam(value = "filter", required = false) String filter,
            @RequestParam(value = "startIndex", defaultValue = "1") int startIndex,
            @RequestParam(value = "count", defaultValue = "100") int count,
            jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> {
            List<ScimUserVo> resources = new ArrayList<>();
            User hit = scimService.findByFilter(p, filter);
            if (hit != null){ resources.add(scimService.toScimUser(hit)); }
            return new ScimListVo<>(List.of(ScimService.SCIM_LIST_SCHEMA), startIndex,
                    resources.size(), resources.size(), resources);
        });
    }

    @Operation(summary = "按 id 查用户")
    @GetMapping("/Users/{id}")
    public ResponseEntity<Object> getUser(@PathVariable String id,
        jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> {
            User u = require(scimService, p, id);
            return scimService.toScimUser(u);
        });
    }

    @Operation(summary = "建号（POST /Users）", description = "userName 必填；不设密码；默认角色取认证源配置；active=false 直接建成禁用")
    @PostMapping("/Users")
    public ResponseEntity<Object> createUser(@RequestBody JsonNode body,
        jakarta.servlet.http.HttpServletRequest request) {
        return handleStatus(request, HttpStatus.CREATED, p ->
                scimService.toScimUser(scimService.createScimUser(p, body)));
    }

    @Operation(summary = "全量更新用户（PUT /Users/{id}）")
    @PutMapping("/Users/{id}")
    public ResponseEntity<Object> putUser(@PathVariable String id, @RequestBody JsonNode body,
                                          jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> {
            require(scimService, p, id);
            return scimService.toScimUser(scimService.updateScimUser(p, id, body));
        });
    }

    @Operation(summary = "增量更新用户（PATCH /Users/{id}）",
            description = "支持 replace active（Entra/Okta 禁用/启用走这里）与 displayName")
    @PatchMapping("/Users/{id}")
    public ResponseEntity<Object> patchUser(@PathVariable String id, @RequestBody JsonNode body,
                                            jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> {
            require(scimService, p, id);
            return scimService.toScimUser(scimService.patchScimUser(p, id, body));
        });
    }

    @Operation(summary = "销户（DELETE /Users/{id}）", description = "D4 决策：禁用（可恢复）而非物理删除；身份绑定保留")
    @DeleteMapping("/Users/{id}")
    public ResponseEntity<Object> deleteUser(@PathVariable String id,
        jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> {
            require(scimService, p, id);
            scimService.deleteScimUser(p, id);
            return null; // 204
        });
    }

    // ==================== Groups ====================

    @Operation(summary = "查询组列表")
    @GetMapping("/Groups")
    public ResponseEntity<Object> listGroups(
            @RequestParam(value = "startIndex", defaultValue = "1") int startIndex,
            @RequestParam(value = "count", defaultValue = "100") int count,
            jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> {
            List<ScimGroupVo> resources = scimService.listGroups(p).stream()
                    .map(scimService::toScimGroup).toList();
            return new ScimListVo<>(List.of(ScimService.SCIM_LIST_SCHEMA), startIndex,
                    resources.size(), resources.size(), resources);
        });
    }

    @Operation(summary = "按 id 查组", description = "组 id = IdP 侧组名（displayName）")
    @GetMapping("/Groups/{id}")
    public ResponseEntity<Object> getGroup(@PathVariable String id,
        jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> scimService.toScimGroup(scimService.requireGroup(p, id)));
    }

    @Operation(summary = "建组（幂等）：登记组名 + 成员落事实源；已配置映射则即时授角色")
    @PostMapping("/Groups")
    public ResponseEntity<Object> createGroup(@RequestBody JsonNode body,
        jakarta.servlet.http.HttpServletRequest request) {
        return handleStatus(request, HttpStatus.CREATED, p ->
                scimService.toScimGroup(scimService.createGroup(p, body)));
    }

    @Operation(summary = "全量对齐组（PUT /Groups/{id}）：members diff 增删")
    @PutMapping("/Groups/{id}")
    public ResponseEntity<Object> putGroup(@PathVariable String id, @RequestBody JsonNode body,
                                           jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> {
            requireGroup(scimService, p, id);
            return scimService.toScimGroup(scimService.updateGroup(p, id, body));
        });
    }

    @Operation(summary = "增量更新组（PATCH /Groups/{id}）：add/remove members", description = "Entra/Okta 的成员变更推送")
    @PatchMapping("/Groups/{id}")
    public ResponseEntity<Object> patchGroup(@PathVariable String id, @RequestBody JsonNode body,
                                             jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> {
            requireGroup(scimService, p, id);
            return scimService.toScimGroup(scimService.patchGroup(p, id, body));
        });
    }

    @Operation(summary = "删组：清映射与成员，回收该组授予的 idp 角色")
    @DeleteMapping("/Groups/{id}")
    public ResponseEntity<Object> deleteGroup(@PathVariable String id,
        jakarta.servlet.http.HttpServletRequest request) {
        return handle(request, p -> {
            requireGroup(scimService, p, id);
            scimService.deleteGroup(p, id);
            return null; // 204
        });
    }

    // ==================== 骨架 ====================

    private interface ScimHandler {
        Object apply(IdentityProvider p);
    }

    /** 统一入口：Bearer 鉴权 → 业务 → 200/204；异常转 SCIM error JSON */
    private ResponseEntity<Object> handle(jakarta.servlet.http.HttpServletRequest request, ScimHandler h) {
        return handleStatus(request, HttpStatus.OK, h);
    }

    private ResponseEntity<Object> handleStatus(jakarta.servlet.http.HttpServletRequest request,
                                                HttpStatus success, ScimHandler h) {
        IdentityProvider p;
        try {
            p = scimService.authenticate(request.getHeader("Authorization"));
        } catch (ScimService.ScimException e) {
            return error(e);
        }
        try {
            // 认证源所属租户被平台停用 → 整条 SCIM 通道停摆。判据与密码登录、SSO 认领、目录同步
            // 共用 TenantService.isActive：三家协议各写一遍必然漏一家，漏的那家等于「客户已经停了，
            // IdP 还在替它建号改号」。这里不查租户表就返回，SCIM 侧按 RFC 7644 出 403 错误体。
            tenantService.requireActive(p.getTenantId());
            // 整条拦截链对本路径豁免 ⇒ 线程上没有租户绑定，而「未绑定」在租户拦截器里等于「不过滤」：
            // GET/PUT/PATCH/DELETE /Users/{id} 会按 uid 直接命中别家租户的成员。认证源自己归属哪个租户，
            // 这一段就跑在哪个租户里（as() 跑完恢复原值，池化线程上不留残留）。
            Object body = com.wenqu.ai.util.TenantContext.as(
                    p.getTenantId() == null || p.getTenantId().isBlank()
                            ? com.wenqu.ai.util.TenantContext.DEFAULT_TENANT : p.getTenantId(),
                    () -> h.apply(p));
            return body == null
                    ? ResponseEntity.status(HttpStatus.NO_CONTENT).build()
                    : ResponseEntity.status(success).body(body);
        } catch (ScimService.ScimException e) {
            return error(e);
        } catch (com.wenqu.ai.common.BizException e) {
            // 业务拒绝（如所属租户被停用）按 SCIM 口径出 403，别裹成 500 让 IdP 以为我们坏了
            return error(new ScimService.ScimException(403, e.getMessage()));
        } catch (Exception e) {
            log.error("[SCIM] 处理异常 provider={}", p.getId(), e);
            return error(new ScimService.ScimException(500, "SCIM 处理异常，请稍后重试"));
        }
    }

    private static ResponseEntity<Object> error(ScimService.ScimException e) {
        ScimErrorVo body = new ScimErrorVo(List.of(ScimService.SCIM_ERROR_SCHEMA),
                String.valueOf(e.status), e.getMessage());
        return ResponseEntity.status(e.status).body(body);
    }

    private static User require(ScimService s, IdentityProvider p, String id) {
        User u = id == null ? null : s.findUserById(id);
        if (u == null){ throw new ScimService.ScimException(404, "用户不存在: " + id); }
        return u;
    }

    private static GroupRoleMapping requireGroup(ScimService s, IdentityProvider p, String id) {
        return s.requireGroup(p, id);
    }
}
