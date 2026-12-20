package com.wenqu.ai.service.traceapi;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.TraceLabelRequest;
import com.wenqu.ai.service.DashboardService;
import com.wenqu.ai.service.TraceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 执行 Trace 与运营闭环接口编排。 */
@Service
@RequiredArgsConstructor
public class TraceWebService {

    private final TraceService traceService;
    private final DashboardService dashboardService;

    public ResultJson list(String kind, int page, int size, String keyword,
                           Integer hasCitation, Integer rating, Integer days, String agentId) {
        return ResultJson.ok(traceService.list(kind, page, size, keyword, hasCitation, rating, days, agentId));
    }

    public ResultJson chatDetail(String id) {
        return ResultJson.ok(traceService.chatDetail(id));
    }

    public ResultJson workflowDetail(String runId) {
        return ResultJson.ok(traceService.workflowDetail(runId));
    }

    public ResultJson pool(String status, int page, int size) {
        return ResultJson.ok(traceService.pool(status, page, size));
    }

    public ResultJson label(String id, TraceLabelRequest body) {
        Object raw = body == null ? null : body.getKnowledgeIds();
        @SuppressWarnings("unchecked")
        List<String> knowledgeIds = raw instanceof List ? (List<String>) raw : List.of();
        Object note = body == null ? null : body.getNote();
        return ResultJson.ok(traceService.label(id, knowledgeIds, note == null ? null : String.valueOf(note)));
    }

    public ResultJson dismiss(String id) {
        return ResultJson.ok(traceService.dismiss(id));
    }

    public ResultJson sampleNow() {
        return ResultJson.ok(traceService.sampleDaily());
    }

    public ResultJson stats() {
        return ResultJson.ok(traceService.stats());
    }

    public ResultJson overview(Integer days) {
        return ResultJson.ok(dashboardService.traceOverview(days));
    }
}
