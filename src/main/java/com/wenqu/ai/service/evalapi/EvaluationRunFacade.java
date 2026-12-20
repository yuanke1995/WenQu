package com.wenqu.ai.service.evalapi;

import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.EvalExemptGateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.RetrievalEvalGateService;
import com.wenqu.ai.service.RetrievalEvalRunService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.function.Supplier;

/**
 * 评估运行与历史查询编排：总览、用例列表、运行启动/历史/明细/结果/取消/基线/对比/导出、
 * 门禁豁免、立即体检。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class EvaluationRunFacade {

    private final RetrievalEvalRunService runService;
    private final RetrievalEvalGateService gateService;

    public ResultJson overview(String scopeKbId) {
        return safe(() -> runService.overview(scopeKbId));
    }

    public ResultJson cases(String setId, String scopeKbId, String filter, String keyword, int page, int size) {
        return safe(() -> runService.listCases(setId, scopeKbId, filter, keyword, page, size));
    }

    public ResultJson startRun(JSONObject body) {
        return safe(() -> runService.startRun(body));
    }

    public ResultJson runs(int page, int size, String setId) {
        return safe(() -> runService.listRuns(page, size, setId));
    }

    public ResultJson runDetail(String id) {
        return safe(() -> runService.runDetail(id));
    }

    public ResultJson runResults(String id, String group, int page, int size) {
        return safe(() -> runService.resultsOf(id, group, page, size));
    }

    public ResultJson cancelRun(String id) {
        return safe(() -> runService.cancelRun(id));
    }

    public ResultJson setBaseline(String id) {
        return safe(() -> runService.setBaseline(id));
    }

    public ResultJson compare(String id, String base, String group) {
        return safe(() -> runService.compare(base, id, group));
    }

    public ResultJson exemptGate(String id, EvalExemptGateRequest body) {
        return safe(() -> {
            String reason = body == null || body.getReason() == null ? "" : body.getReason();
            return gateService.exempt(id, reason);
        });
    }

    public ResultJson exportRun(String id, String format) {
        return safe(() -> runService.exportRun(id, format));
    }

    public ResultJson runAuto() {
        return ResultJson.ok(runService.runScheduledCheck());
    }

    private static ResultJson safe(Supplier<Object> action) {
        try {
            return ResultJson.ok(action.get());
        } catch (BizException e) {
            return ResultJson.error(e.getCode(), e.getMessage());
        }
    }
}
