package com.wenqu.ai.service.quota;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.QuotaPolicyRequest;
import com.wenqu.ai.mapper.QuotaPolicyMapper;
import com.wenqu.ai.model.QuotaPolicy;
import com.wenqu.ai.quota.QuotaDimension;
import com.wenqu.ai.quota.QuotaPolicyResolver;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.quota.QuotaPolicyVo;
import lombok.RequiredArgsConstructor;

/**
 * 配额覆盖策略管理：列表 / upsert / 删除。
 * <p>权限：平台管理员可管全部租户；租户管理员只能读写本租户（由 {@link RequestUser#superadmin()} 与
 * 当前租户判定）；校验失败一律 400，越权 403。写后清本节点解析缓存（多副本最长 30 秒收敛）。
 */
@Service
@RequiredArgsConstructor
public class QuotaAdminService {

    private static final Set<String> SUBJECT_TYPES = Set.of("tenant", "user", "api_key", "share");

    private final QuotaPolicyMapper policyMapper;
    private final QuotaPolicyResolver policyResolver;
    private final QuotaSubjectLabelService labelService;

    public List<QuotaPolicyVo> list(String tenantId, String subjectType, String subjectId) {
        String effective = resolveTenant(tenantId);
        List<QuotaPolicy> rows = TenantContext.as(effective, () -> policyMapper.listByTenant(effective));
        List<QuotaPolicyVo> out = new ArrayList<>();
        if (rows == null) {
            return out;
        }
        for (QuotaPolicy p : rows) {
            if (notBlank(subjectType) && !subjectType.trim().equals(p.getSubjectType())) {
                continue;
            }
            if (notBlank(subjectId) && !subjectId.trim().equals(p.getSubjectId())) {
                continue;
            }
            out.add(toVo(p));
        }
        return out;
    }

    public QuotaPolicyVo save(QuotaPolicyRequest body, String operatorUid) {
        if (body == null) {
            throw new BizException(400, "请求体不能为空");
        }
        String tenantId = resolveTenant(body.tenantId());
        String subjectType = trim(body.subjectType());
        if (!SUBJECT_TYPES.contains(subjectType)) {
            throw new BizException(400, "主体类型非法（tenant / user / api_key / share）");
        }
        String subjectId = normalizeSubjectId(subjectType, trim(body.subjectId()), tenantId);
        String dimension = trim(body.dimension());
        if (!QuotaDimension.isKnown(dimension)) {
            throw new BizException(400, "未知配额维度：" + dimension);
        }
        Integer limit = body.limitValue();
        if (limit == null || limit < 0) {
            throw new BizException(400, "上限必须为非负整数（0=不限）");
        }
        Integer window = body.windowSeconds();
        if (window != null) {
            if (!QuotaDimension.isRate(dimension)) {
                throw new BizException(400, "只有速率维度可以设置窗口");
            }
            if (window <= 0) {
                throw new BizException(400, "窗口必须为正整数（秒）");
            }
        }
        LocalDateTime now = LocalDateTime.now();
        PolicySpec spec = new PolicySpec(tenantId, subjectType, subjectId, dimension,
                limit, window, operatorUid, now);
        QuotaPolicyVo vo = TenantContext.as(tenantId, () -> upsert(spec));
        policyResolver.invalidate(tenantId);
        return vo;
    }

    /** 删除覆盖（回落继承）；返回被删策略 ID。 */
    public String delete(String id) {
        if (!notBlank(id)) {
            throw new BizException(400, "缺少策略 ID");
        }
        QuotaPolicy found = TenantContext.asPlatformIfSuper(() -> policyMapper.selectById(id));
        if (found == null) {
            found = policyMapper.selectById(id);
        }
        if (found == null) {
            throw new BizException(404, "策略不存在");
        }
        final QuotaPolicy row = found;
        ensureTenantWritable(row.getTenantId());
        String tenantId = row.getTenantId();
        TenantContext.as(tenantId, () -> policyMapper.deleteById(row.getId()));
        policyResolver.invalidate(tenantId);
        return row.getId();
    }

    private String normalizeSubjectId(String subjectType, String subjectId, String tenantId) {
        if ("tenant".equals(subjectType)) {
            String id = notBlank(subjectId) ? subjectId : tenantId;
            if (!tenantId.equals(id)) {
                throw new BizException(400, "租户级策略的 subjectId 必须等于租户 ID");
            }
            return id;
        }
        if (!notBlank(subjectId)) {
            throw new BizException(400, "主体 ID 不能为空");
        }
        return subjectId;
    }

    private QuotaPolicyVo upsert(PolicySpec spec) {
        QuotaPolicy existing = policyMapper.findOne(spec.tenantId(), spec.subjectType(),
                spec.subjectId(), spec.dimension());
        QuotaPolicy row = existing == null ? new QuotaPolicy() : existing;
        if (existing == null) {
            row.setId(UUID.randomUUID().toString().replace("-", ""));
            row.setTenantId(spec.tenantId());
            row.setSubjectType(spec.subjectType());
            row.setSubjectId(spec.subjectId());
            row.setDimension(spec.dimension());
            row.setCreateTime(spec.now());
        }
        row.setLimitValue(spec.limit());
        row.setWindowSeconds(spec.window());
        row.setUpdatedBy(spec.operatorUid());
        row.setUpdateTime(spec.now());
        if (existing == null) {
            policyMapper.insert(row);
        } else {
            policyMapper.updateById(row);
        }
        return toVo(row);
    }

    /** 解析本次操作的目标租户：平台管理员可指定任意租户；租户管理员强制本租户。 */
    private String resolveTenant(String requested) {
        String own = TenantContext.current();
        boolean superAdmin = RequestUser.superadmin();
        String t = notBlank(requested) ? requested.trim() : own;
        if (!notBlank(t)) {
            throw new BizException(400, "缺少租户 ID");
        }
        ensureTenantWritable(t);
        if (!superAdmin && (own == null || !own.equals(t))) {
            throw new BizException(403, "只能管理本租户");
        }
        return t;
    }

    private void ensureTenantWritable(String tenantId) {
        if (RequestUser.superadmin()) {
            return;
        }
        String own = TenantContext.current();
        if (own == null || !own.equals(tenantId)) {
            throw new BizException(403, "只能管理本租户的配额策略");
        }
    }

    private QuotaPolicyVo toVo(QuotaPolicy p) {
        QuotaSubjectLabelService.SubjectLabel label = labelService.resolve(p.getSubjectType(), p.getSubjectId());
        return new QuotaPolicyVo(p.getId(), p.getTenantId(), p.getSubjectType(), p.getSubjectId(),
                label == null ? null : label.name(), label == null ? null : label.prefix(),
                p.getDimension(), p.getLimitValue(), p.getWindowSeconds(), p.getUpdatedBy(),
                p.getUpdateTime() == null ? null : p.getUpdateTime().toString());
    }

    private record PolicySpec(String tenantId, String subjectType, String subjectId, String dimension,
                              Integer limit, Integer window, String operatorUid, LocalDateTime now) {
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
