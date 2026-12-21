package com.wenqu.ai.service.auth;

import com.wenqu.ai.mapper.SyncJobLogMapper;
import com.wenqu.ai.model.IdentityProvider;
import com.wenqu.ai.model.SyncJobLog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * SCIM 同步日志落库。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ScimSyncLogger {

    private final SyncJobLogMapper syncLogMapper;

    void syncLog(IdentityProvider p, int created, int updated, int disabled, String detail) {
        try {
            SyncJobLog l = new SyncJobLog();
            l.setId(UUID.randomUUID().toString());
            l.setSourceType("scim");
            l.setSourceId(p.getId());
            l.setUsersCreated(created);
            l.setUsersUpdated(updated);
            l.setUsersDisabled(disabled);
            l.setStatus("success");
            l.setDetail(detail);
            syncLogMapper.insert(l);
        } catch (Exception e) {
            log.warn("[SCIM] 同步日志写入失败 provider={}: {}", p.getId(), e.getMessage());
        }
    }
}
