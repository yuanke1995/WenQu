package com.wenqu.ai.service.evalapi;

import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.EvalCaseQuery;
import com.wenqu.ai.dto.EvalExemptGateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.eval.RetrievalEvalGateService;
import com.wenqu.ai.service.eval.RetrievalEvalRunService;
import com.wenqu.ai.vo.eval.EvalBaselineVo;
import com.wenqu.ai.vo.eval.EvalCancelVo;
import com.wenqu.ai.vo.eval.CaseListQuery;
import com.wenqu.ai.vo.eval.EvalCasePageVo;
import com.wenqu.ai.vo.eval.EvalCompareVo;
import com.wenqu.ai.vo.eval.EvalExportRunVo;
import com.wenqu.ai.vo.eval.EvalOverviewVo;
import com.wenqu.ai.vo.eval.EvalResultsPageVo;
import com.wenqu.ai.vo.eval.EvalRunDetailVo;
import com.wenqu.ai.vo.eval.EvalRunPageVo;
import com.wenqu.ai.vo.eval.EvalRunStartVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;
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

    public ResultJson<EvalOverviewVo> overview(String scopeKbId) {
        return safe(() -> runService.overview(scopeKbId));
    }

    public ResultJson<EvalCasePageVo> cases(EvalCaseQuery query) {
        return safe(() -> runService.listCases(new CaseListQuery(
                query.getSetId(), query.getScopeKbId(), query.getFilter(),
                query.getKeyword(), query.getPage(), query.getSize())));
    }

    public ResultJson<EvalRunStartVo> startRun(JSONObject body) {
        return safe(() -> runService.startRun(body));
    }

    public ResultJson<EvalRunPageVo> runs(int page, int size, String setId) {
        return safe(() -> runService.listRuns(page, size, setId));
    }

    public ResultJson<EvalRunDetailVo> runDetail(String id) {
        return safe(() -> runService.runDetail(id));
    }

    public ResultJson<EvalResultsPageVo> runResults(String id, String group, int page, int size) {
        return safe(() -> runService.resultsOf(id, group, page, size));
    }

    public ResultJson<EvalCancelVo> cancelRun(String id) {
        return safe(() -> runService.cancelRun(id));
    }

    public ResultJson<EvalBaselineVo> setBaseline(String id) {
        return safe(() -> runService.setBaseline(id));
    }

    public ResultJson<EvalCompareVo> compare(String id, String base, String group) {
        return safe(() -> runService.compare(base, id, group));
    }

    public ResultJson<Map<String, Object>> exemptGate(String id, EvalExemptGateRequest body) {
        return safe(() -> {
            String reason = body == null || body.getReason() == null ? "" : body.getReason();
            return gateService.exempt(id, reason);
        });
    }

    public ResultJson<EvalExportRunVo> exportRun(String id, String format) {
        return safe(() -> runService.exportRun(id, format));
    }

    public ResultJson<Map<String, Object>> runAuto() {
        return ResultJson.ok(runService.runScheduledCheck());
    }

    private static <T> ResultJson<T> safe(Supplier<T> action) {
        try {
            return ResultJson.ok(action.get());
        } catch (BizException e) {
            return ResultJson.error(e.getCode(), e.getMessage());
        }
    }
}
