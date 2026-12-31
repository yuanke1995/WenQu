package com.wenqu.ai.run;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Run 业务配额：按 tenant + principal（用户 / API Key）限制活跃 Run（QUEUED/RUNNING/WAITING_HUMAN）。 */
@Service
public class RunQuotaService {

    private final RunStateService runStateService;
    private final int userMaxActive;
    private final int apiKeyMaxActive;
    private final int tenantMaxActive;

    public RunQuotaService(RunStateService runStateService,
                           @Value("${wenqu.run.quota.user-max-active:8}") int userMaxActive,
                           @Value("${wenqu.run.quota.api-key-max-active:64}") int apiKeyMaxActive,
                           @Value("${wenqu.run.quota.tenant-max-active:512}") int tenantMaxActive) {
        this.runStateService = runStateService;
        this.userMaxActive = userMaxActive;
        this.apiKeyMaxActive = apiKeyMaxActive;
        this.tenantMaxActive = tenantMaxActive;
    }

    /** 超限返回 false（调用方转 429）；tenant 总配额优先于主体配额。 */
    public boolean allow(String tenantId, RunPrincipal principal) {
        if (runStateService.countActiveByTenant(tenantId) >= tenantMaxActive) {
            return false;
        }
        long max = RunPrincipal.API_KEY.equals(principal.type()) ? apiKeyMaxActive : userMaxActive;
        return runStateService.countActiveByPrincipal(tenantId, principal.type(), principal.id()) < max;
    }
}
