package com.wenqu.ai.controller;

import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.dto.QuotaPolicyRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.quota.QuotaAdminService;
import com.wenqu.ai.service.quota.QuotaOverviewService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.quota.QuotaDenialOverviewVo;
import com.wenqu.ai.vo.quota.QuotaDenialVo;
import com.wenqu.ai.vo.quota.QuotaOverviewVo;
import com.wenqu.ai.vo.quota.QuotaPolicyVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 配额管理端接口：覆盖策略增删查 + 租户配额总览。
 * <p>只走登录态 + RBAC（{@code quota:read} / {@code quota:manage}）；API Key 通道不开放配额管理。
 */
@RestController
@RequestMapping("/api/ai/quota")
@RequiredArgsConstructor
@Tag(name = "配额管理", description = "配额覆盖策略与总览（平台管理员 / 租户管理员）")
public class QuotaController {

    private final QuotaAdminService adminService;
    private final QuotaOverviewService overviewService;

    @Operation(summary = "配额策略列表", description = "按租户列出覆盖策略；可按主体类型/主体 ID 过滤。租户管理员只能看本租户")
    @Permission("quota:read")
    @GetMapping("/policies")
    public ResultJson<List<QuotaPolicyVo>> policies(
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "subjectType", required = false) String subjectType,
            @RequestParam(value = "subjectId", required = false) String subjectId) {
        return ResultJson.ok(adminService.list(tenantId, subjectType, subjectId));
    }

    @Operation(summary = "新增/覆盖配额策略",
            description = "body: {tenantId?, subjectType, subjectId?, dimension, limitValue, windowSeconds?}；"
                    + "limitValue=0 表示不限；保存后本节点立即生效，其它节点最多 30 秒收敛")
    @Permission("quota:manage")
    @PutMapping("/policies")
    public ResultJson<QuotaPolicyVo> save(@RequestBody QuotaPolicyRequest body) {
        return ResultJson.ok(adminService.save(body, RequestUser.uid()));
    }

    @Operation(summary = "删除配额策略", description = "删除后该主体回落继承值（租户覆盖 / 平台默认）")
    @Permission("quota:manage")
    @DeleteMapping("/policies/{id}")
    public ResultJson<String> delete(@PathVariable("id") String id) {
        return ResultJson.ok(adminService.delete(id));
    }

    @Operation(summary = "租户配额总览", description = "租户聚合与各主体当前并发 / 挂起占用、上限来源与近 7 天 429 次数")
    @Permission("quota:read")
    @GetMapping("/overview")
    public ResultJson<QuotaOverviewVo> overview(@RequestParam(value = "tenantId", required = false) String tenantId) {
        return ResultJson.ok(overviewService.overview(tenantId));
    }

    @Operation(summary = "429 拒绝详情汇总", description = "近 N 天（默认 7，最长 30）拒绝总数 / 今日拒绝与主维度 / 受影响主体 / 按日柱状序列")
    @Permission("quota:read")
    @GetMapping("/denials/overview")
    public ResultJson<QuotaDenialOverviewVo> denialOverview(
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "days", required = false) Integer days) {
        return ResultJson.ok(overviewService.denialOverview(tenantId, days == null ? 7 : days));
    }

    @Operation(summary = "429 拒绝明细", description = "近 N 天（默认 7，最长 30）按日 / Key / 端点 / 原因聚合的 429 拒绝记录")
    @Permission("quota:read")
    @GetMapping("/denials")
    public ResultJson<List<QuotaDenialVo>> denials(@RequestParam(value = "tenantId", required = false) String tenantId,
                                                   @RequestParam(value = "days", required = false) Integer days) {
        return ResultJson.ok(overviewService.denials(tenantId, days == null ? 7 : days));
    }
}
