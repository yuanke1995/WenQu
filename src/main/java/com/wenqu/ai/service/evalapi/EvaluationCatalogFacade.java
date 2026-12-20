package com.wenqu.ai.service.evalapi;

import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.EvalAddCaseRequest;
import com.wenqu.ai.dto.EvalAnswerRunRequest;
import com.wenqu.ai.dto.EvalFollowupRequest;
import com.wenqu.ai.dto.EvalGenerateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.RetrievalEvalSet;
import com.wenqu.ai.service.RetrievalEvalCatalogService;
import com.wenqu.ai.service.RetrievalEvalRegressionService;
import com.wenqu.ai.service.RetrievalEvaluationService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 评估集与用例管理编排：评估集列表/读取/生成、追问评估、追加用例、用例 CRUD/导入导出、
 * 失败样本回归、答案评测启动与状态、最近体检报告。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class EvaluationCatalogFacade {

    private final RetrievalEvaluationService evalService;
    private final RetrievalEvalCatalogService catalogService;
    private final RetrievalEvalRegressionService regressionService;

    public ResultJson sets() {
        return ResultJson.ok(catalogService.listSets());
    }

    public ResultJson getSet() {
        return ResultJson.ok(evalService.load());
    }

    public ResultJson generate(EvalGenerateRequest body) {
        int maxCases = body != null && body.getMaxCases() != null
                ? Integer.parseInt(String.valueOf(body.getMaxCases())) : 100;
        String scopeKbId = body == null ? null : body.getScopeKbId();
        return safe(() -> {
            Map<String, Object> out = catalogService.generate(maxCases, scopeKbId);
            Object set = out.get("set");
            if (set instanceof RetrievalEvalSet s) {
                out.put("version", s.getVersion());
                out.put("generatedAt", s.getGeneratedAt());
                out.put("source", s.getSource());
            }
            return out;
        });
    }

    public ResultJson followup(EvalFollowupRequest body) {
        String sessionId = body == null ? null : body.getSessionId();
        int maxCases = body == null || body.getMaxCases() == null ? 8
                : Integer.parseInt(String.valueOf(body.getMaxCases()));
        String modelRef = body == null ? null : body.getModelRef();
        return safe(() -> evalService.runFollowUpEval(sessionId, maxCases, modelRef, RequestUser.uid()));
    }

    public ResultJson addCase(EvalAddCaseRequest body) {
        String question = body == null || body.getQuestion() == null ? "" : body.getQuestion();
        List<String> knowledgeIds = body == null || body.getKnowledgeIds() == null ? List.of()
                : body.getKnowledgeIds().stream().map(String::valueOf).toList();
        return ResultJson.ok(evalService.addCase(question, knowledgeIds));
    }

    public ResultJson createCase(JSONObject body) {
        return safe(() -> catalogService.createCase(body));
    }

    public ResultJson updateCase(String id, JSONObject body) {
        return safe(() -> catalogService.updateCase(id, body));
    }

    public ResultJson deleteCase(String id) {
        return safe(() -> catalogService.deleteCase(id));
    }

    public ResultJson importCases(JSONObject body) {
        return safe(() -> catalogService.importCases(body));
    }

    public ResultJson exportCases(String setId) {
        return safe(() -> catalogService.exportCases(setId));
    }

    public ResultJson regressionPreview(JSONObject body) {
        return safe(() -> regressionService.preview(body));
    }

    public ResultJson regressionCases(JSONObject body) {
        return safe(() -> regressionService.create(body));
    }

    public ResultJson lastAutoReport() {
        return ResultJson.ok(evalService.lastAutoReport());
    }

    public ResultJson startAnswerEval(EvalAnswerRunRequest body) {
        int caseCount = body == null || body.getCaseCount() == null ? 10
                : Integer.parseInt(String.valueOf(body.getCaseCount()));
        List<String> caseIds = body == null || body.getCaseIds() == null ? null
                : body.getCaseIds().stream().map(String::valueOf).toList();
        boolean started = evalService.startAnswerEval(caseCount, caseIds);
        if (!started) {
            return ResultJson.error("已有答案评测在运行中，请等它跑完再启动");
        }
        return ResultJson.ok(Map.of("started", true));
    }

    public ResultJson answerEvalStatus() {
        return ResultJson.ok(evalService.answerEvalStatus());
    }

    private static ResultJson safe(Supplier<Object> action) {
        try {
            return ResultJson.ok(action.get());
        } catch (BizException e) {
            return ResultJson.error(e.getCode(), e.getMessage());
        }
    }
}
