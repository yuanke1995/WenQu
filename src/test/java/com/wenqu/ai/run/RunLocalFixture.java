package com.wenqu.ai.run;

import java.time.LocalDateTime;
import org.mybatis.spring.SqlSessionTemplate;
import com.wenqu.ai.mapper.QuotaCounterMapper;
import com.wenqu.ai.mapper.QuotaPolicyMapper;
import com.wenqu.ai.mapper.RunCommandMapper;
import com.wenqu.ai.mapper.RunEventMapper;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.mapper.RunSnapshotMapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.Run;
import com.wenqu.ai.model.RunCommand;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.quota.QuotaCounterService;
import com.wenqu.ai.quota.QuotaPolicyResolver;
import com.wenqu.ai.service.config.ConfigService;

/** Run 内核测试装配包：mappers + services + 常用行构造。 */
final class RunLocalFixture {

    final RunMapper runMapper;
    final ToolApprovalMapper approvalMapper;
    final RunEventStore eventStore;
    final RunCommandStore commandStore;
    final RunStateService states;
    final RunInteractionService interactions;
    final QuotaCounterService quota;

    RunLocalFixture(SqlSessionTemplate template, int userQuota, int apiKeyQuota, int tenantQuota) {
        this.runMapper = template.getMapper(RunMapper.class);
        RunEventMapper eventMapper = template.getMapper(RunEventMapper.class);
        RunSnapshotMapper snapshotMapper = template.getMapper(RunSnapshotMapper.class);
        RunCommandMapper commandMapper = template.getMapper(RunCommandMapper.class);
        this.approvalMapper = template.getMapper(ToolApprovalMapper.class);
        this.eventStore = new RunEventStore(runMapper, eventMapper, snapshotMapper);
        this.commandStore = new RunCommandStore(commandMapper);
        QuotaPolicyResolver policyResolver = new QuotaPolicyResolver(
                template.getMapper(QuotaPolicyMapper.class), quotaConfig(userQuota, apiKeyQuota, tenantQuota));
        this.quota = new QuotaCounterService(template.getMapper(QuotaCounterMapper.class), policyResolver);
        this.states = new RunStateService(runMapper, eventStore, approvalMapper, quota,
                org.mockito.Mockito.mock(com.wenqu.ai.service.webhook.AgentWebhookService.class));
        this.interactions = new RunInteractionService(runMapper, eventStore, commandStore, approvalMapper, quota);
    }

    /** 配额上限走 ConfigService：本地集成测试用桩固定三层上限（system 层未覆盖，按默认）。 */
    private static ConfigService quotaConfig(int userQuota, int apiKeyQuota, int tenantQuota) {
        return new ConfigService(null, null, null, null, null, null, null, null, null) {
            @Override
            public int getInt(String key, int def) {
                if ("quota.run.maxActive.user".equals(key)) {
                    return userQuota;
                }
                if ("quota.run.maxActive.perApiKey".equals(key)) {
                    return apiKeyQuota;
                }
                if ("quota.run.maxActive.tenant".equals(key)) {
                    return tenantQuota;
                }
                return def;
            }
        };
    }

    static Run draft(String runId, String sessionId, String uid) {
        Run run = new Run();
        run.setRunId(runId);
        run.setSessionId(sessionId);
        run.setUserId(uid);
        run.setPrincipalType(RunPrincipal.USER);
        run.setPrincipalId(uid);
        run.setSource("chat");
        return run;
    }

    ToolApproval pendingCard(String id, String runId, String sessionId) {
        ToolApproval card = new ToolApproval();
        card.setId(id);
        card.setOwnerType(RunStateService.OWNER_RUN);
        card.setOwnerId(runId);
        card.setRunId(runId);
        card.setTurnId(runId);
        card.setSessionId(sessionId);
        card.setUserId("u1");
        card.setToolName("execute");
        card.setStatus("PENDING");
        card.setCreatedAt(LocalDateTime.now());
        return card;
    }

    RunCommand commandWithIdem(String id, String kind, String idem) {
        RunCommand cmd = new RunCommand();
        cmd.setId(id);
        cmd.setOwnerType(RunStateService.OWNER_RUN);
        cmd.setOwnerId("r1");
        cmd.setKind(kind);
        cmd.setIdempotencyKey(idem);
        cmd.setPayloadJson("{}");
        return cmd;
    }
}
