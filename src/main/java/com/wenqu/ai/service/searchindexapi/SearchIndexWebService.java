package com.wenqu.ai.service.searchindexapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.KeywordIndexService;
import com.wenqu.ai.service.RoleService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/** 关键词索引运维：管理员守卫、状态聚合、重建与清空。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SearchIndexWebService {

    private final KeywordIndexService keywordIndexService;
    private final RoleService roleService;

    public ResultJson<Map<String, Object>> stats() {
        if (!admin()) throw new BizException("仅管理员可查看关键词索引状态");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("engine", keywordIndexService.engine());
        m.put("available", keywordIndexService.isAvailable());
        m.put("unavailableReason", keywordIndexService.debugUnavailableReason());
        m.put("indexedCount", keywordIndexService.indexedCount());
        m.put("writeFailCount", keywordIndexService.writeFailCount());
        long effectiveChunks;
        try {
            effectiveChunks = keywordIndexService.countEffectiveChunks();
        } catch (Exception e) {
            effectiveChunks = -1;
        }
        m.put("mysqlCount", effectiveChunks);
        return ResultJson.ok(m);
    }

    public ResultJson<String> reindex() {
        if (!admin()) throw new BizException("仅管理员可重建关键词索引");
        if (!keywordIndexService.enabled()) {
            return ResultJson.error("关键词引擎未启用 Meilisearch（keyword.engine=mysql），无需重建");
        }
        keywordIndexService.reindexAll();
        return ResultJson.ok("全量重建已启动（后台执行，可通过 /stats 观察 indexedCount 增长）");
    }

    public ResultJson<String> clear() {
        if (!admin()) throw new BizException("仅管理员可清空关键词索引");
        keywordIndexService.clearAll();
        return ResultJson.ok("索引已清空（下次解析/重解析会增量写回；也可执行 /reindex 全量重建）");
    }

    private boolean admin() {
        return roleService.isAdminAny(RequestUser.roles());
    }
}
