package com.wenqu.ai.service.tenant;

import com.wenqu.ai.config.ConfigKeys;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.TenantManageRequest;
import com.wenqu.ai.service.ConfigService;
import com.wenqu.ai.service.TenantDiskInventory;
import com.wenqu.ai.service.TenantQueryService;
import com.wenqu.ai.service.TenantService;
import com.wenqu.ai.vo.tenant.TenantAutoApproveVo;
import com.wenqu.ai.vo.tenant.TenantCreateVo;
import com.wenqu.ai.vo.tenant.TenantDetailVo;
import com.wenqu.ai.vo.tenant.TenantInventoryVo;
import com.wenqu.ai.vo.tenant.TenantOverviewVo;
import com.wenqu.ai.vo.tenant.TenantRowVo;
import com.wenqu.ai.vo.tenant.TenantUsageVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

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
    private final TenantQueryService tenantQueryService;
    private final TenantDiskInventory tenantInventory;
    private final ConfigService configService;

    public ResultJson<List<TenantRowVo>> list(HttpServletRequest request) {
        if (!guard.hasPermission(request, "tenant:read")) {
            return ResultJson.error("租户管理仅管理员可查看");
        }
        List<TenantRowVo> rows = tenantQueryService.listWithCounts();
        if (!guard.isSuperadmin()) {
            String mine = guard.currentTenant();
            rows = rows.stream().filter(t -> mine != null && mine.equals(t.id())).toList();
        }
        return ResultJson.ok(rows);
    }

    public ResultJson<TenantCreateVo> create(TenantManageRequest body, HttpServletRequest request) {
        guard.requirePlatform(request);
        var t = tenantService.create(new TenantService.TenantCreateCmd(
                body == null ? null : body.getId(),
                body == null ? null : body.getName(),
                body == null ? null : body.getContact(),
                body == null ? null : body.getNote(),
                body == null ? null : body.getPlan(),
                body == null ? null : body.getDomain()));
        return ResultJson.ok(new TenantCreateVo(t.getId()), "已开通租户");
    }

    public ResultJson<String> status(String id, TenantManageRequest body, HttpServletRequest request) {
        guard.requirePlatform(request);
        boolean enabled = body == null || body.getEnabled() == null || body.getEnabled();
        tenantService.setStatus(id, enabled);
        return ResultJson.ok("已更新");
    }

    public ResultJson<String> moveMember(TenantManageRequest body, HttpServletRequest request) {
        guard.requirePlatform(request);
        tenantService.moveMember(body == null ? null : body.getUid(),
                body == null ? null : body.getTenantId());
        return ResultJson.ok("已变更归属");
    }

    public ResultJson<TenantOverviewVo> overview(HttpServletRequest request) {
        guard.requireSuper(request);
        return ResultJson.ok(tenantQueryService.overview());
    }

    public ResultJson<TenantDetailVo> detail(String id, HttpServletRequest request) {
        guard.requireTenantReadable(id, request);
        return ResultJson.ok(tenantQueryService.detail(id));
    }

    public ResultJson<TenantUsageVo> usage(String id, HttpServletRequest request) {
        guard.requireTenantReadable(id, request);
        return ResultJson.ok(tenantQueryService.usage(id));
    }

    public ResultJson<String> updatePlan(String id, TenantManageRequest body, HttpServletRequest request) {
        guard.requirePlatform(request);
        tenantService.updatePlan(id, body == null ? null : body.getPlan(),
                body == null ? null : body.getDomain());
        return ResultJson.ok("已更新");
    }

    public ResultJson<TenantAutoApproveVo> autoApprove(HttpServletRequest request) {
        guard.requireSuper(request);
        return ResultJson.ok(autoApproveView());
    }

    public ResultJson<TenantAutoApproveVo> saveAutoApprove(TenantManageRequest body, HttpServletRequest request) {
        guard.requireSuper(request);
        boolean enabled = body != null && Boolean.TRUE.equals(body.getEnabled());
        String domains = body == null || body.getDomains() == null ? "" : body.getDomains();
        domains = domains.trim().toLowerCase().replaceAll("\\s+", "");
        configService.putInternal("tenant.autoApprove.enabled", String.valueOf(enabled));
        configService.putInternal("tenant.autoApprove.domains", domains);
        return ResultJson.ok(autoApproveView(), "已保存");
    }

    public ResultJson<TenantInventoryVo> inventory(String id, HttpServletRequest request) {
        if (!guard.hasPermission(request, "tenant:read")) {
            return ResultJson.error("租户落点清单仅平台级管理员可查");
        }
        if (!guard.isSuperadmin()) {
            throw new com.wenqu.ai.common.BizException("租户落点清单会摊出磁盘路径与库内行数，仅平台级管理员可查");
        }
        return ResultJson.ok(tenantInventory.of(id));
    }

    public ResultJson<String> archive(String id, HttpServletRequest request) {
        guard.requirePlatform(request);
        tenantService.setArchived(id, true);
        return ResultJson.ok("已归档");
    }

    public ResultJson<String> restore(String id, HttpServletRequest request) {
        guard.requirePlatform(request);
        tenantService.setArchived(id, false);
        return ResultJson.ok("已恢复");
    }

    public ResultJson<String> updateBrand(String id, TenantManageRequest body, HttpServletRequest request) {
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

    private TenantAutoApproveVo autoApproveView() {
        String domains = configService.get("tenant.autoApprove.domains");
        return new TenantAutoApproveVo(
                configService.getBoolean(ConfigKeys.TENANT_AUTO_APPROVE_ENABLED, false),
                domains == null ? "" : domains);
    }
}
