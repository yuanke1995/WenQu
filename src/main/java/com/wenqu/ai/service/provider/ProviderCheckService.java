package com.wenqu.ai.service.provider;

import com.wenqu.ai.dto.ProviderBatchRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ProviderVerifyService;
import com.wenqu.ai.service.ModelRegistryService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.provider.ProviderVerifyVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 供应商主动核验：单家核验、批量核验（逐条判权）、陈旧项核验。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class ProviderCheckService {

    private final ProviderAccessGuard guard;
    private final ModelRegistryService modelRegistryService;
    private final ProviderVerifyService verifyService;

    public ResultJson<ProviderVerifyVo> verify(String id) {
        ResultJson denied = guard.denyUnlessManageable(id);
        if (denied != null) {
            return denied;
        }
        var r = verifyService.verify(id);
        return r == null ? ResultJson.error("供应商不存在（可能已被删除）") : ResultJson.ok(r);
    }

    public ResultJson<List<ProviderVerifyVo>> verifyBatch(ProviderBatchRequest body) {
        List<String> ids = body == null || body.getIds() == null ? List.of()
                : body.getIds().stream().map(String::valueOf).toList();
        if (ids.isEmpty()) {
            return ResultJson.error("请先选择要核验的供应商");
        }
        List<String> allowed = new ArrayList<>();
        for (String id : ids) {
            var p = modelRegistryService.providerById(id);
            if (p != null && guard.canManage(p)) {
                allowed.add(id);
            }
        }
        return ResultJson.ok(verifyService.verifyBatch(allowed));
    }

    public ResultJson<List<ProviderVerifyVo>> verifyStale() {
        return ResultJson.ok(verifyService.verifyStaleFor(RequestUser.uid(), RequestUser.role()));
    }
}
