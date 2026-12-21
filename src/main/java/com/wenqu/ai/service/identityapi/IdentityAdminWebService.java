package com.wenqu.ai.service.identityapi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.IdentityMappingRequest;
import com.wenqu.ai.dto.IdentityProviderRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.SyncJobLogMapper;
import com.wenqu.ai.model.IdentityProvider;
import com.wenqu.ai.model.SyncJobLog;
import com.wenqu.ai.service.DirectorySyncService;
import com.wenqu.ai.service.IdentityMappingService;
import com.wenqu.ai.service.IdentityProviderService;
import com.wenqu.ai.service.LdapDirectoryService;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.org.IdentityMappingVo;
import com.wenqu.ai.vo.org.IdentityProviderVo;
import com.wenqu.ai.vo.org.IdentityTestVo;
import com.wenqu.ai.vo.org.SyncLogVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/** 认证源、组映射与目录同步管理编排。 */
@Service
@RequiredArgsConstructor
public class IdentityAdminWebService {

    private final IdentityProviderService providerService;
    private final IdentityMappingService mappingService;
    private final DirectorySyncService directorySyncService;
    private final LdapDirectoryService ldapDirectoryService;
    private final SyncJobLogMapper syncLogMapper;

    public ResultJson<List<IdentityProviderVo>> list() {
        return ResultJson.ok(providerService.list());
    }

    public ResultJson<IdentityProviderVo> create(IdentityProviderRequest body) {
        return ResultJson.ok(providerService.toView(providerService.create(
                str(body == null ? null : body.getType()),
                str(body == null ? null : body.getName()),
                intOrNull(body == null ? null : body.getEnabled()),
                str(body == null ? null : body.getDefaultRole()),
                str(body == null ? null : body.getDefaultDepartment()),
                intOrNull(body == null ? null : body.getAutoCreateUser()),
                intOrNull(body == null ? null : body.getSortOrder()),
                mapOf(body == null ? null : body.getConfig()),
                str(body == null ? null : body.getTenantId()))), "已创建");
    }

    public ResultJson<IdentityProviderVo> update(String id, IdentityProviderRequest body) {
        return ResultJson.ok(providerService.toView(providerService.update(
                id, str(body == null ? null : body.getName()),
                intOrNull(body == null ? null : body.getEnabled()),
                str(body == null ? null : body.getDefaultRole()),
                str(body == null ? null : body.getDefaultDepartment()),
                intOrNull(body == null ? null : body.getAutoCreateUser()),
                intOrNull(body == null ? null : body.getSortOrder()),
                mapOf(body == null ? null : body.getConfig()),
                str(body == null ? null : body.getTenantId()))), "已保存");
    }

    public ResultJson<String> delete(String id) {
        providerService.delete(id);
        return ResultJson.ok("已删除");
    }

    public ResultJson<IdentityTestVo> test(String id) {
        IdentityProvider p = providerService.getByIdForAdmin(id);
        if (p == null){ throw new BizException("认证源不存在"); }
        if (!"ldap".equals(p.getType())){ throw new BizException("连接测试当前仅支持 LDAP 认证源"); }
        try {
            ldapDirectoryService.testConnection(p);
            return ResultJson.ok(new IdentityTestVo(true, null), "连接成功");
        } catch (IllegalArgumentException e) {
            return ResultJson.ok(new IdentityTestVo(false, e.getMessage()), "连接失败");
        }
    }

    public ResultJson<List<IdentityMappingVo>> mappings(String providerId) {
        return ResultJson.ok(mappingService.listByProvider(providerId));
    }

    public ResultJson<IdentityMappingVo> createMapping(IdentityMappingRequest body) {
        return ResultJson.ok(mappingService.create(
                str(body == null ? null : body.getProviderId()),
                str(body == null ? null : body.getExternalGroup()),
                str(body == null ? null : body.getRoleCode()),
                str(body == null ? null : body.getDepartmentId()),
                intOrNull(body == null ? null : body.getPriority())), "已创建");
    }

    public ResultJson<IdentityMappingVo> updateMapping(String id, IdentityMappingRequest body) {
        return ResultJson.ok(mappingService.update(id,
                str(body == null ? null : body.getRoleCode()),
                str(body == null ? null : body.getDepartmentId()),
                intOrNull(body == null ? null : body.getPriority())), "已保存");
    }

    public ResultJson<String> deleteMapping(String id) {
        mappingService.delete(id);
        return ResultJson.ok("已删除");
    }

    public ResultJson<SyncLogVo> syncNow(String providerId) {
        IdentityProvider p = providerService.getByIdForAdmin(providerId);
        if (p == null){ throw new BizException("认证源不存在"); }
        if (!"ldap".equals(p.getType())){ throw new BizException("手动同步当前仅支持 LDAP 认证源（SCIM 由 IdP 推送）"); }
        return ResultJson.ok(syncLogVo(directorySyncService.syncNow(p)), "同步完成");
    }

    public ResultJson<List<SyncLogVo>> syncLogs(String providerId, int limit) {
        IdentityProvider p = providerService.getByIdForAdmin(providerId);
        String tenant = p == null || p.getTenantId() == null || p.getTenantId().isBlank()
                ? TenantContext.DEFAULT_TENANT : p.getTenantId();
        List<SyncJobLog> logs = TenantContext.as(tenant, () ->
                syncLogMapper.selectList(new LambdaQueryWrapper<SyncJobLog>()
                        .eq(SyncJobLog::getSourceId, providerId)
                        .orderByDesc(SyncJobLog::getCreateTime)
                        .last("LIMIT " + Math.min(Math.max(limit, 1), 100))));
        return ResultJson.ok(logs.stream().map(IdentityAdminWebService::syncLogVo).toList());
    }

    /** 同步日志实体 → 视图。 */
    private static SyncLogVo syncLogVo(SyncJobLog l) {
        return new SyncLogVo(l.getId(), l.getTenantId(), l.getSourceType(), l.getSourceId(),
                l.getUsersCreated(), l.getUsersUpdated(), l.getUsersDisabled(), l.getStatus(),
                l.getDetail(), l.getCreateTime());
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static Integer intOrNull(Object v) {
        if (v == null || String.valueOf(v).isBlank()){ return null; }
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(Object v) {
        return v instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }
}
