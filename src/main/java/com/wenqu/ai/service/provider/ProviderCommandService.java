package com.wenqu.ai.service.provider;

import com.wenqu.ai.vo.provider.ProviderSaveCmd;
import com.wenqu.ai.dto.ProviderBatchRequest;
import com.wenqu.ai.dto.ProviderEnabledRequest;
import com.wenqu.ai.dto.ProviderFetchRequest;
import com.wenqu.ai.dto.ProviderModelRequest;
import com.wenqu.ai.dto.ProviderReplaceRequest;
import com.wenqu.ai.dto.ProviderSaveRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ModelReferenceScanner;
import com.wenqu.ai.service.ModelRegistryService;
import com.wenqu.ai.service.ProviderReferenceReplaceService;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.util.BatchResults;
import com.wenqu.ai.vo.common.BatchFailureVo;
import com.wenqu.ai.vo.common.BatchResultVo;
import com.wenqu.ai.vo.provider.ProviderClearedSessionsVo;
import com.wenqu.ai.vo.provider.ProviderRemoteModelVo;
import com.wenqu.ai.vo.provider.ProviderReplaceResultVo;
import com.wenqu.ai.vo.provider.ProviderSavedVo;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 供应商写操作编排：新建/更新/启停/删除、引用替换、清会话模型、批量删/启停、批量保存模型、
 * 远程拉取模型列表。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class ProviderCommandService {

    private final ProviderAccessGuard guard;
    private final ModelRegistryService modelRegistryService;
    private final ModelReferenceScanner referenceScanner;
    private final ProviderReferenceReplaceService replaceService;
    private final SessionService sessionService;

    public ResultJson<ProviderReplaceResultVo> replaceReferences(String id, ProviderReplaceRequest body) {
        ResultJson denied = guard.denyUnlessManageable(id);
        if (denied != null) {
            return denied;
        }
        String target = body == null ? null : body.getTargetProviderId();
        if (target == null || target.isBlank()) {
            return ResultJson.error("请选择目标供应商");
        }
        return ResultJson.ok(replaceService.replace(id, target, RequestUser.uid()));
    }

    public ResultJson<ProviderSavedVo> create(ProviderSaveRequest body) {
        return ResultJson.ok(ProviderSavedVo.from(modelRegistryService.saveProvider(
                new ProviderSaveCmd(null, body == null ? null : body.getName(),
                        body == null ? null : body.getIcon(),
                        body == null ? null : body.getBaseUrl(),
                        body == null ? null : body.getApiKey(),
                        body == null ? null : body.getCompletionsPath(),
                        body == null ? null : body.getEmbeddingsPath(),
                        body == null ? null : body.getApiType(),
                        bool(body == null ? null : body.getEnabled()),
                        body == null ? null : body.getRemark(),
                        intOrNull(body == null ? null : body.getSortOrder()),
                        RequestUser.uid()))), "已创建");
    }

    public ResultJson<ProviderSavedVo> update(String id, ProviderSaveRequest body) {
        ResultJson denied = guard.denyUnlessManageable(id);
        if (denied != null) {
            return denied;
        }
        return ResultJson.ok(ProviderSavedVo.from(modelRegistryService.saveProvider(
                new ProviderSaveCmd(id, body == null ? null : body.getName(),
                        body == null ? null : body.getIcon(),
                        body == null ? null : body.getBaseUrl(),
                        body == null ? null : body.getApiKey(),
                        body == null ? null : body.getCompletionsPath(),
                        body == null ? null : body.getEmbeddingsPath(),
                        body == null ? null : body.getApiType(),
                        bool(body == null ? null : body.getEnabled()),
                        body == null ? null : body.getRemark(),
                        intOrNull(body == null ? null : body.getSortOrder()),
                        RequestUser.uid()))), "已保存");
    }

    public ResultJson<String> setEnabled(String id, ProviderEnabledRequest body) {
        ResultJson denied = guard.denyUnlessManageable(id);
        if (denied != null) {
            return denied;
        }
        modelRegistryService.setProviderEnabled(id, bool(body == null ? null : body.getEnabled()));
        return ResultJson.ok("已更新");
    }

    public ResultJson<String> delete(String id) {
        ResultJson denied = guard.denyUnlessManageable(id);
        if (denied != null) {
            return denied;
        }
        modelRegistryService.deleteProvider(id, referenceScanner);
        return ResultJson.ok("已删除");
    }

    public ResultJson<ProviderClearedSessionsVo> clearSessionModels(String id) {
        ResultJson denied = guard.denyUnlessManageable(id);
        if (denied != null) {
            return denied;
        }
        int cleared = sessionService.clearModelOverridesOf(RequestUser.uid(), id);
        return ResultJson.ok(new ProviderClearedSessionsVo(cleared),
                cleared == 0 ? "没有会话还在用这个供应商的模型" : "已清除 " + cleared + " 条会话的模型选择");
    }

    public ResultJson<BatchResultVo> batchDelete(ProviderBatchRequest body) {
        List<String> ids = idsOf(body);
        if (ids.isEmpty()) {
            return ResultJson.error("请先选择要删除的供应商");
        }
        List<String> succeeded = new ArrayList<>();
        List<BatchFailureVo> failed = new ArrayList<>();
        for (String id : ids) {
            var p = modelRegistryService.providerById(id);
            if (p == null) {
                failed.add(BatchResults.failItemVo(id, null, "供应商不存在（可能已被删除）"));
                continue;
            }
            if (!guard.canManage(p)) {
                failed.add(BatchResults.failItemVo(id, p.getName(), "仅可管理自己登记的供应商"));
                continue;
            }
            try {
                modelRegistryService.deleteProvider(id, referenceScanner);
                succeeded.add(id);
            } catch (Exception e) {
                failed.add(BatchResults.failItemVo(id, p.getName(), BatchResults.errMsg(e)));
            }
        }
        return ResultJson.ok(BatchResults.resultVo(ids, succeeded, failed));
    }

    public ResultJson<BatchResultVo> batchEnabled(ProviderBatchRequest body) {
        List<String> ids = idsOf(body);
        boolean enabled = body != null && Boolean.parseBoolean(String.valueOf(body.getEnabled()));
        if (ids.isEmpty()) {
            return ResultJson.error("请先选择要操作的供应商");
        }
        List<String> succeeded = new ArrayList<>();
        List<BatchFailureVo> failed = new ArrayList<>();
        for (String id : ids) {
            var p = modelRegistryService.providerById(id);
            if (p == null) {
                failed.add(BatchResults.failItemVo(id, null, "供应商不存在（可能已被删除）"));
                continue;
            }
            if (!guard.canManage(p)) {
                failed.add(BatchResults.failItemVo(id, p.getName(), "仅可管理自己登记的供应商"));
                continue;
            }
            try {
                modelRegistryService.setProviderEnabled(id, enabled);
                succeeded.add(id);
            } catch (Exception e) {
                failed.add(BatchResults.failItemVo(id, p.getName(), BatchResults.errMsg(e)));
            }
        }
        return ResultJson.ok(BatchResults.resultVo(ids, succeeded, failed));
    }

    public ResultJson<String> saveModels(String id, List<ProviderModelRequest> models) {
        ResultJson denied = guard.denyUnlessManageable(id);
        if (denied != null) {
            return denied;
        }
        List<Map<String, Object>> incoming = models == null ? List.<Map<String, Object>>of()
                : models.stream().map(m -> m == null ? Map.<String, Object>of() : m.toMap()).toList();
        modelRegistryService.saveModels(id, incoming);
        return ResultJson.ok("已保存");
    }

    public ResultJson<List<ProviderRemoteModelVo>> fetchModels(ProviderFetchRequest body) {
        String providerId = body == null ? null : body.getProviderId();
        if (providerId != null && !providerId.isBlank()) {
            ResultJson denied = guard.denyUnlessManageable(providerId);
            if (denied != null) {
                return denied;
            }
        }
        return ResultJson.ok(modelRegistryService.fetchRemoteModels(
                providerId, body == null ? null : body.getBaseUrl(), body == null ? null : body.getApiKey()));
    }

    private static List<String> idsOf(ProviderBatchRequest body) {
        if (body == null || body.getIds() == null) {
            return List.of();
        }
        return body.getIds().stream().map(String::valueOf).toList();
    }

    private static Boolean bool(Object o) {
        return o == null || Boolean.parseBoolean(String.valueOf(o));
    }

    private static Integer intOrNull(Object o) {
        try {
            return o == null ? null : Integer.parseInt(String.valueOf(o));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
