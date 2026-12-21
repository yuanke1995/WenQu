package com.wenqu.ai.service.evalapi;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.dto.EvalRunRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.eval.RetrievalEvaluationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 旧版同步运行评估（兼容接口）：组装 EvalParams 参数组与 kList、校验上限后同步执行。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class EvaluationSyncRunFacade {

    private final RetrievalEvaluationService evalService;

    public ResultJson run(EvalRunRequest body) {
        if (body == null) {
            return ResultJson.error("请求体不能为空：{caseIds?, groups:[{name,mode,params}], kList:[5,10,20]}");
        }
        List<String> caseIds = null;
        if (body.getCaseIds() != null && !body.getCaseIds().isEmpty()) {
            caseIds = body.getCaseIds().stream().map(String::valueOf).toList();
        }
        List<RetrievalEvaluationService.EvalCase> allCases = evalService.load().cases();
        final List<String> selectedIds = caseIds;
        List<RetrievalEvaluationService.EvalCase> cases = selectedIds == null
                ? allCases : allCases.stream().filter(c -> selectedIds.contains(c.id())).toList();
        if (cases.isEmpty()) {
            return ResultJson.error("评估集为空或所选 case 不存在，请先 POST /eval/generate 生成");
        }
        List<RetrievalEvaluationService.EvalParams> groups = parseGroups(body.getGroups());
        List<Integer> kList = parseKList(body.getKList());
        if (cases.size() > 500) {
            return ResultJson.error("评估 case 数超上限（≤500），请用 caseIds 缩小范围");
        }
        if (groups.size() > 8) {
            return ResultJson.error("参数组数超上限（≤8）");
        }
        return ResultJson.ok(evalService.run(cases, groups, kList));
    }

    private static List<RetrievalEvaluationService.EvalParams> parseGroups(List<java.util.Map<String, Object>> raw) {
        List<RetrievalEvaluationService.EvalParams> groups = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return groups;
        }
        JSONArray arr = JSON.parseArray(JSON.toJSONString(raw));
        for (int i = 0; i < arr.size(); i++) {
            JSONObject o = arr.getJSONObject(i);
            groups.add(new RetrievalEvaluationService.EvalParams(
                    o.getString("name") == null ? "组" + (i + 1) : o.getString("name"),
                    o.getString("mode") == null ? "normal" : o.getString("mode"),
                    o.getDouble("vectorWeight"),
                    o.getDouble("keywordWeight"),
                    o.getDouble("vecThreshold"),
                    o.getInteger("keywordLimit"),
                    o.getInteger("topK"),
                    o.getBoolean("rerankEnabled"),
                    o.getString("lowConfidencePolicy"),
                    o.getDouble("top1Floor")));
        }
        return groups;
    }

    private static List<Integer> parseKList(List<Object> raw) {
        List<Integer> kList = new ArrayList<>();
        if (raw != null) {
            for (Object k : raw) {
                kList.add(Integer.parseInt(String.valueOf(k)));
            }
        }
        return kList.isEmpty() ? List.of(5, 10, 20) : kList;
    }
}
