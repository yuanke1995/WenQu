package com.wenqu.ai.controller;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.searchindexapi.SearchIndexWebService;
import com.wenqu.ai.service.task.TaskChannels;
import com.wenqu.ai.service.task.TaskEventHub;
import com.wenqu.ai.vo.ops.SearchIndexStatsVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;


/** 关键词索引运维：本类只做 HTTP 路由；状态聚合与管理员守卫在 service.searchindexapi。 */
@Tag(name = "关键词索引")
@RestController
@RequestMapping("/api/ai/search-index")
@RequiredArgsConstructor
public class SearchIndexController {

    private final SearchIndexWebService webService;
    private final TaskEventHub taskEventHub;

    @Operation(summary = "引擎状态与索引统计（indexedCount 与 mysqlCount 对比可发现索引漂移）")
    @Permission("search-index:manage")
    @GetMapping("/stats")
    public ResultJson<SearchIndexStatsVo> stats() {
        return webService.stats();
    }

    @Operation(summary = "全量重建状态流", description = "重建批次进度与完成推送")
    @Permission("search-index:manage")
    @GetMapping(value = "/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter stream() {
        return taskEventHub.subscribe(TaskChannels.SEARCH_INDEX);
    }

    @Operation(summary = "全量重建索引（切换引擎保存配置时已自动触发；漂移修复或手动重建用）")
    @Permission("search-index:manage")
    @PostMapping("/reindex")
    public ResultJson<String> reindex() {
        return webService.reindex();
    }

    @Operation(summary = "清空索引全部文档")
    @Permission("search-index:manage")
    @DeleteMapping
    public ResultJson<String> clear() {
        return webService.clear();
    }
}
