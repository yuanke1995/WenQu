package com.wenqu.ai.service.tenant;

import com.wenqu.ai.config.ConfigKeys;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.TenantManageRequest;
import com.wenqu.ai.service.ConfigService;
import com.wenqu.ai.service.TenantDiskInventory;
import com.wenqu.ai.service.TenantService;
import com.wenqu.ai.util.RequestUser;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 平台级租户管理：清单/开通/启停/成员归属、概览/详情/用量、套餐/品牌/自动开通配置、归档恢复与落点清单。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class TenantAdminService {

    private final TenantAccessGuard guard;
    private final TenantService tenantService;
    private final TenantDiskInventory tenantInventory;
    private final ConfigService configService;

    public ResultJson<List<Map<String, Object>>> list(HttpServletRequest request) {
        if (!guard.hasPermission(request, "tenant:read")) {
            return ResultJson.error("租户管理仅管理员可查看");
        }
        List<Map<String, Object>> rows = tenantService.listWithCounts();
        if (!guard.isSuperadmin()) {
            String mine = guard.currentTenant();
            rows = rows.stream().filter(t -> mine != null && mine.equals(String.valueOf(t.get("id")))).toList();
        }
        return ResultJson.ok(rows);
    }

    public ResultJson<Map<String, Object>> create(TenantManageRequest body, HttpServletRequest request) {
        guard.requirePlatform(request);
        var t = tenantService.create(body == null ? null : body.getId(),
                body == null ? null : body.getName(),
                body == null ? null : body.getContact(),
                body == null ? null : body.getNote(),
                body == null ? null : body.getPlan(),
                body == null ? null : body.getDomain());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", t.getId());
        return ResultJson.ok(out, "已开通租户");
    }

    public ResultJson status(String id, TenantManageRequest body, HttpServletRequest request) {
        guard.requirePlatform(request);
        boolean enabled = body == null || body.getEnabled() == null || body.getEnabled();
        tenantService.setStatus(id, enabled);
        return ResultJson.ok("已更新");
    }

    public ResultJson moveMember(TenantManageRequest body, HttpServletRequest request) {
        guard.requirePlatform(request);
        tenantService.moveMember(body == null ? null : body.getUid(),
                body == null ? null : body.getTenantId());
        return ResultJson.ok("已变更归属");
    }

    public ResultJson<Map<String, Object>> overview(HttpServletRequest request) {
        guard.requireSuper(request);
        return ResultJson.ok(tenantService.overview());
    }

    public ResultJson<Map<String, Object>> detail(String id, HttpServletRequest request) {
        guard.requireTenantReadable(id, request);
        return ResultJson.ok(tenantService.detail(id));
    }

    public ResultJson<Map<String, Object>> usage(String id, HttpServletRequest request) {
        guard.requireTenantReadable(id, request);
        return ResultJson.ok(tenantService.usage(id));
    }

    public ResultJson updatePlan(String id, TenantManageRequest body, HttpServletRequest request) {
        guard.requirePlatform(request);
        tenantService.updatePlan(id, body == null ? null : body.getPlan(),
                body == null ? null : body.getDomain());
        return ResultJson.ok("已更新");
    }

    public ResultJson<Map<String, Object>> autoApprove(HttpServletRequest request) {
        guard.requireSuper(request);
        return ResultJson.ok(autoApproveView());
    }

    public ResultJson saveAutoApprove(TenantManageRequest body, HttpServletRequest request) {
        guard.requireSuper(request);
        boolean enabled = body != null && Boolean.TRUE.equals(body.getEnabled());
        String domains = body == null || body.getDomains() == null ? "" : body.getDomains();
        domains = domains.trim().toLowerCase().replaceAll("\\s+", "");
        configService.putInternal("tenant.autoApprove.enabled", String.valueOf(enabled));
        configService.putInternal("tenant.autoApprove.domains", domains);
        return ResultJson.ok(autoApproveView(), "已保存");
    }

    public ResultJson<Map<String, Object>> inventory(String id, HttpServletRequest request) {
        if (!guard.hasPermission(request, "tenant:read")) {
            return ResultJson.error("租户落点清单仅平台级管理员可查");
        }
        if (!guard.isSuperadmin()) {
            throw new com.wenqu.ai.common.BizException("租户落点清单会摊出磁盘路径与库内行数，仅平台级管理员可查");
        }
        return ResultJson.ok(tenantInventory.of(id));
    }

    public ResultJson archive(String id, HttpServletRequest request) {
        guard.requirePlatform(request);
        tenantService.setArchived(id, true);
        return ResultJson.ok("已归档");
    }

    public ResultJson restore(String id, HttpServletRequest request) {
        guard.requirePlatform(request);
        tenantService.setArchived(id, false);
        return ResultJson.ok("已恢复");
    }

    public ResultJson updateBrand(String id, TenantManageRequest body, HttpServletRequest request) {
        if (!guard.hasPermission(request, "tenant:read")) {
            throw new com.wenqu.ai.common.BizException("租户管理仅管理员可操作");
        }
        String mine = guard.currentTenant();
        if (guard.isSuperadmin()) {
            guard.requirePlatform(request);
        } else if (mine == null || !mine.equals(id)) {
            throw new com.wenqu.ai.common.BizException("只能修改本租户的品牌");
        }
        tenantService.updateBrand(id,
                body == null ? null : body.getBrandName(),
                body == null ? null : body.getBrandLogo(),
                body == null ? null : body.getBrandColor(),
                body == null ? null : body.getLoginHint());
        return ResultJson.ok("已更新");
    }

    private Map<String, Object> autoApproveView() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", configService.getBoolean(ConfigKeys.TENANT_AUTO_APPROVE_ENABLED, false));
        String domains = configService.get("tenant.autoApprove.domains");
        out.put("domains", domains == null ? "" : domains);
        return out;
    }
}
