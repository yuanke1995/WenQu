package com.wenqu.ai.service.eval;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.RetrievalEvalCase;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 检索评估 P1：answerability / expectedAction / qrels 的互斥校验与 JSON 归一化。 */
public final class RetrievalEvalGoldenValidator {

    private static final Set<String> ANSWERABILITY = Set.of(
            "answerable_in_scope", "unanswerable_in_scope", "out_of_scope",
            "permission_denied", "false_premise");
    private static final Set<String> ACTIONS = Set.of(
            "answer", "abstain", "route", "deny", "correct_premise");
    private static final Set<String> ROLES = Set.of("gold", "supporting", "distractor", "forbidden");
    private static final Map<String, String> DEFAULT_ACTION = Map.of(
            "answerable_in_scope", "answer",
            "unanswerable_in_scope", "abstain",
            "out_of_scope", "route",
            "permission_denied", "deny",
            "false_premise", "correct_premise");
    private static final Map<String, Integer> RELEVANCE = Map.of(
            "gold", 2, "supporting", 1, "distractor", 0, "forbidden", -1);

    private RetrievalEvalGoldenValidator() {
    }

    public static String normalizeAnswerability(String value) {
        String type = value == null || value.isBlank() ? "answerable_in_scope" : value.trim();
        if (!ANSWERABILITY.contains(type)){ throw new BizException("未知的题目类型：" + type); }
        return type;
    }

    public static String normalizeAction(String answerability, String value) {
        String type = normalizeAnswerability(answerability);
        String action = value == null || value.isBlank() ? DEFAULT_ACTION.get(type) : value.trim();
        if (!ACTIONS.contains(action)){ throw new BizException("未知的期望行为：" + action); }
        if (!action.equals(DEFAULT_ACTION.get(type))) {
            throw new BizException("期望行为与题目类型不匹配：" + type + " 应为 " + DEFAULT_ACTION.get(type));
        }
        return action;
    }

    public static String normalizeQrels(Object raw, List<String> expected) {
        JSONArray arr = raw instanceof JSONArray jsonArray ? jsonArray
                : raw instanceof String text ? JSON.parseArray(text)
                : raw instanceof List<?> list ? JSON.parseArray(JSON.toJSONString(list)) : null;
        List<Map<String, Object>> normalized = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.size(); i++) {
                Object item = arr.get(i);
                if (!(item instanceof JSONObject obj)){ continue; }
                String knowledgeId = obj.getString("knowledgeId");
                if (knowledgeId == null || knowledgeId.isBlank()){ continue; }
                String role = obj.getString("role") == null ? "distractor" : obj.getString("role").trim();
                if (!ROLES.contains(role)){ throw new BizException("未知的 qrels role：" + role); }
                Map<String, Object> qrel = new LinkedHashMap<>();
                qrel.put("knowledgeId", knowledgeId);
                qrel.put("role", role);
                qrel.put("relevance", obj.getIntValue("relevance", RELEVANCE.get(role)));
                normalized.add(qrel);
            }
        }
        if (normalized.isEmpty() && expected != null && !expected.isEmpty()) {
            for (String id : expected) {
                Map<String, Object> qrel = new LinkedHashMap<>();
                qrel.put("knowledgeId", id);
                qrel.put("role", "gold");
                qrel.put("relevance", 2);
                normalized.add(qrel);
            }
        }
        return JSON.toJSONString(normalized);
    }

    public static void validate(RetrievalEvalCase c) {
        String type = normalizeAnswerability(c.getAnswerability());
        String action = normalizeAction(type, c.getExpectedAction());
        validateQrels(type, c.getQrelsJson());
        validateAction(type, action);
    }

    private static void validateQrels(String type, String qrelsJson) {
        boolean hasGold = hasRole(qrelsJson, "gold");
        if ("answerable_in_scope".equals(type) && !hasGold) {
            throw new BizException("有答案用例至少要有 1 个 gold qrel");
        }
        if (("unanswerable_in_scope".equals(type) || "out_of_scope".equals(type)) && hasGold) {
            throw new BizException("无答案 / 越界用例不能有 gold qrel");
        }
    }

    private static void validateAction(String type, String action) {
        if ("answerable_in_scope".equals(type) && !"answer".equals(action)) {
            throw new BizException("有答案用例的期望行为应为 answer");
        }
    }

    public static boolean hasRole(String qrelsJson, String role) {
        JSONArray arr = JSON.parseArray(qrelsJson);
        if (arr == null){ return false; }
        for (int i = 0; i < arr.size(); i++) {
            JSONObject obj = arr.getJSONObject(i);
            if (obj != null && role.equals(obj.getString("role"))){ return true; }
        }
        return false;
    }

    /**
     * qrels → 知识块相关度（gold=2 / supporting=1 / distractor=0 / forbidden=-1）。
     * <p>无 qrels 时按期望块兜底为 gold，保证旧评估集也能算 nDCG。</p>
     */
    public static Map<String, Integer> relevanceOf(String qrelsJson, List<String> expected) {
        Map<String, Integer> out = new LinkedHashMap<>();
        JSONArray arr = JSON.parseArray(qrelsJson);
        if (arr != null) {
            for (int i = 0; i < arr.size(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                if (obj == null || obj.getString("knowledgeId") == null){ continue; }
                String role = obj.getString("role") == null ? "distractor" : obj.getString("role");
                out.putIfAbsent(obj.getString("knowledgeId"),
                        obj.getIntValue("relevance", RELEVANCE.getOrDefault(role, 0)));
            }
        }
        if (out.isEmpty() && expected != null) {
            for (String id : expected) {
                if (id != null && !id.isBlank()){ out.put(id, 2); }
            }
        }
        return out;
    }

    public static void apply(RetrievalEvalCase target, JSONObject body, List<String> validExpected) {
        if (body == null){ return; }
        applyType(target, body);
        applyQrels(target, body, validExpected);
        applyFacts(target, body);
        if (body.containsKey("viewerPolicy")) {
            target.setViewerPolicy(defaultString(body.getString("viewerPolicy"), "normal_user_non_admin"));
        }
        if (body.containsKey("needsReview")){ target.setNeedsReview(body.getIntValue("needsReview", 1)); }
    }

    private static void applyType(RetrievalEvalCase target, JSONObject body) {
        if (body.containsKey("answerability") || target.getAnswerability() == null) {
            target.setAnswerability(normalizeAnswerability(body.getString("answerability")));
        }
        if (body.containsKey("expectedAction") || target.getExpectedAction() == null) {
            target.setExpectedAction(normalizeAction(target.getAnswerability(), body.getString("expectedAction")));
        }
    }

    private static void applyQrels(RetrievalEvalCase target, JSONObject body, List<String> validExpected) {
        if (body.containsKey("qrels") || body.containsKey("qrelsJson")) {
            Object raw = body.containsKey("qrels") ? body.get("qrels") : body.get("qrelsJson");
            target.setQrelsJson(normalizeQrels(raw, validExpected));
        } else if (target.getQrelsJson() == null || target.getQrelsJson().isBlank()) {
            target.setQrelsJson(normalizeQrels(null, validExpected));
        }
    }

    private static void applyFacts(RetrievalEvalCase target, JSONObject body) {
        if (!body.containsKey("goldFacts")){ return; }
        List<String> facts = body.getJSONArray("goldFacts") == null
                ? List.of() : body.getJSONArray("goldFacts").toJavaList(String.class);
        target.setGoldFacts(JSON.toJSONString(facts));
    }

    private static String defaultString(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
