package com.wenqu.ai.service.provider;

import org.springframework.stereotype.Component;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.Provider;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;

/**
 * 供应商写操作管理权门槛：归属人本人；管理员级可管全部（运维视角）。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class ProviderAccessGuard {

    private final ModelRegistryService modelRegistryService;

    public boolean canManage(Provider p) {
        return modelRegistryService.canManage(p, RequestUser.uid(), RequestUser.role());
    }

    /** @return null=放行；非 null=直接返回拒绝结果（fail-loud）。 */
    public ResultJson denyUnlessManageable(String providerId) {
        Provider p = modelRegistryService.providerById(providerId);
        if (p == null) {
            return ResultJson.error("供应商不存在（可能已被删除，请刷新后重试）");
        }
        if (modelRegistryService.canManage(p, RequestUser.uid(), RequestUser.role())) {
            return null;
        }
        return ResultJson.error("仅可管理自己登记的供应商；「" + p.getName() + "」不是你登记的");
    }
}
