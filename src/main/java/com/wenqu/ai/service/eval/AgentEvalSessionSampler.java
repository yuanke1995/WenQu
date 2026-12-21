package com.wenqu.ai.service.eval;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.QaFeedbackMapper;
import com.wenqu.ai.model.AgentEvalCase;
import com.wenqu.ai.model.AgentEvalSuite;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.QaFeedback;
import com.wenqu.ai.vo.agenteval.AgentEvalGenerateVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 会话采样生成评测用例：挑含知识块/文档引用的问答轮次，差评优先、同问题去重，落 pending 待复核。
 * 从 {@link AgentEvalService} 拆出，上下文回放（origin.prefix）与来源解析集中在本类。
 */
@Component
@RequiredArgsConstructor
class AgentEvalSessionSampler {

    private final MessageMapper messageMapper;
    private final QaFeedbackMapper feedbackMapper;
    private final AgentEvalCaseService caseService;

    /**
     * 从会话采样生成用例（plan §3.6 会话采样 + P2-a 复核闸）：智能体最近的真实问答里挑
     * 「有知识块/文档引用」的轮次，问题 + 该轮实际引用作为期望引用；差评（rating=0）优先，同问题去重。
     * 采样落 pending 待复核（不自动参与运行/门禁），并存原轮回答快照供复核对照——
     * 依赖上文的半截话题与长任务题由人工在复核时丢弃，不做词表启发式。
     */
    AgentEvalGenerateVo generateFromSessions(String agentId, JSONObject body) {
        AgentEvalSuite suite = caseService.mustSuite(agentId);
        int maxCases = Math.max(1, ConfigDefaults.AGENT_EVAL_MAX_CASES);
        int count = Math.min(Math.max(1, body == null ? 10 : body.getIntValue("count", 10)), maxCases);
        boolean onlyBad = body != null && Boolean.TRUE.equals(body.getBoolean("onlyBad"));

        List<Message> answers = loadAnswers(agentId);
        // 差评置顶：rating=0 的反馈挂在 assistant 消息上
        Set<String> badMessageIds = loadBadMessageIds(answers);
        List<Message> ordered = orderAnswers(answers, badMessageIds, onlyBad);

        Set<String> existingQuestions = new HashSet<>();
        for (AgentEvalCase c : caseService.casesOf(suite.getId(), null)) {
            existingQuestions.add(caseService.normalizeQuestion(c.getQuestion()));
        }
        int added = 0;
        for (Message m : ordered) {
            if (added >= count){ break; }
            if (sampleOne(m, suite.getId(), agentId, badMessageIds, existingQuestions)){ added++; }
        }
        return new AgentEvalGenerateVo(added, count, caseService.casesOf(suite.getId(), null).size());
    }

    private List<Message> loadAnswers(String agentId) {
        return messageMapper.selectList(new LambdaQueryWrapper<Message>()
                .eq(Message::getAgentId, agentId)
                .eq(Message::getRole, "assistant")
                .eq(Message::getDeleted, 0)
                .isNotNull(Message::getSources)
                .orderByDesc(Message::getCreateTime)
                .last("LIMIT 300"));
    }

    private Set<String> loadBadMessageIds(List<Message> answers) {
        Set<String> badMessageIds = new HashSet<>();
        if (!answers.isEmpty()) {
            List<String> ids = answers.stream().map(Message::getId).toList();
            for (QaFeedback f : feedbackMapper.selectList(new LambdaQueryWrapper<QaFeedback>()
                    .in(QaFeedback::getMessageId, ids).eq(QaFeedback::getRating, 0))) {
                badMessageIds.add(f.getMessageId());
            }
        }
        return badMessageIds;
    }

    private static List<Message> orderAnswers(List<Message> answers, Set<String> badMessageIds, boolean onlyBad) {
        List<Message> ordered = new ArrayList<>();
        for (Message m : answers) {
            if (badMessageIds.contains(m.getId())){
                ordered.add(m);
            }
        }
        if (!onlyBad) {
            for (Message m : answers) {
                if (!badMessageIds.contains(m.getId())){
                    ordered.add(m);
                }
            }
        }
        return ordered;
    }

    /** 尝试把一条回答消息采成用例；成功入库并登记问题去重返回 true */
    private boolean sampleOne(Message m, String suiteId, String agentId, Set<String> badMessageIds,
                              Set<String> existingQuestions) {
        // 只采真正含知识块/文档引用的轮次：sources 非空不等于有期望引用（空数组、纯网页/工具
        // 来源都过得了 isNotNull），无锚点用例只剩评判模型主观定忠实度，会系统性误杀正确回答
        Set<String> kb = new LinkedHashSet<>();
        Set<String> doc = new LinkedHashSet<>();
        collectExpected(m.getSources(), kb, doc, 5);
        if (kb.isEmpty() && doc.isEmpty()){ return false; }
        Message q = precedingQuestion(m);
        if (q == null || q.getContent() == null || q.getContent().isBlank()){ return false; }
        String question = AgentEvalCaseService.trimStr(q.getContent(), 2000);
        String norm = caseService.normalizeQuestion(question);
        if (norm.isEmpty() || existingQuestions.contains(norm)){ return false; }
        AgentEvalCase entity = new AgentEvalCase();
        entity.setSuiteId(suiteId);
        entity.setAgentId(agentId);
        entity.setQuestion(question);
        entity.setExpectedKnowledgeIds(kb.isEmpty() ? null : JSON.toJSONString(new ArrayList<>(kb)));
        entity.setExpectedDocIds(doc.isEmpty() ? null : JSON.toJSONString(new ArrayList<>(doc)));
        entity.setNote(badMessageIds.contains(m.getId()) ? "差评回流" : "会话采样");
        entity.setSource("session");
        entity.setReviewStatus("pending");
        JSONObject origin = new JSONObject();
        origin.put("sessionId", m.getSessionId());
        origin.put("messageId", m.getId());
        origin.put("answer", AgentEvalCaseService.trimStr(m.getContent(), 2000));
        JSONArray prefix = prefixOf(q);
        if (!prefix.isEmpty()){ origin.put("prefix", prefix); }
        entity.setOrigin(origin.toJSONString());
        entity.setEnabled(1);
        caseService.insertCase(entity);
        existingQuestions.add(norm);
        return true;
    }

    /** 前一条用户消息（turn 邻接：同会话内 sequence 更小的最近一条 user） */
    private Message precedingQuestion(Message answer) {
        List<Message> qs = messageMapper.selectList(new LambdaQueryWrapper<Message>()
                .eq(Message::getSessionId, answer.getSessionId())
                .eq(Message::getRole, "user")
                .eq(Message::getDeleted, 0)
                .lt(answer.getSequence() != null, Message::getSequence,
                        answer.getSequence() == null ? 0 : answer.getSequence())
                .orderByDesc(Message::getSequence)
                .last("LIMIT 1"));
        return qs.isEmpty() ? null : qs.get(0);
    }

    /**
     * 目标问之前的会话前缀（P2-b 上下文回放）：最近 10 条 user/assistant、总预算 4000 字、
     * 就近优先（离问题越近的轮次越相关）。落 origin.prefix，评测时前置进模型输入与评判语境。
     */
    private JSONArray prefixOf(Message question) {
        JSONArray out = new JSONArray();
        if (question.getSequence() == null){ return out; }
        List<Message> prior = messageMapper.selectList(new LambdaQueryWrapper<Message>()
                .eq(Message::getSessionId, question.getSessionId())
                .in(Message::getRole, List.of("user", "assistant"))
                .eq(Message::getDeleted, 0)
                .lt(Message::getSequence, question.getSequence())
                .orderByDesc(Message::getSequence)
                .last("LIMIT 10"));
        int budget = 4000;
        List<JSONObject> picked = new ArrayList<>();
        for (Message p : prior) {
            String content = AgentEvalCaseService.trimStr(p.getContent(), "user".equals(p.getRole()) ? 400 : 600);
            if (content == null || content.length() > budget){ continue; }
            budget -= content.length();
            JSONObject t = new JSONObject();
            t.put("role", p.getRole());
            t.put("content", content);
            picked.add(t);
        }
        // 查询按新→旧取（就近优先），落快照还原时间序
        for (int i = picked.size() - 1; i >= 0; i--){ out.add(picked.get(i)); }
        return out;
    }

    private void collectExpected(String sourcesJson, Set<String> kb, Set<String> doc, int capEach) {
        try {
            JSONArray arr = JSON.parseArray(sourcesJson);
            if (arr == null){ return; }
            for (int i = 0; i < arr.size(); i++) {
                JSONObject s = arr.getJSONObject(i);
                if (s == null){ continue; }
                String k = s.getString("knowledgeId");
                String d = s.getString("docId");
                if (k != null && !k.isBlank() && kb.size() < capEach){ kb.add(k.trim()); }
                if (d != null && !d.isBlank() && doc.size() < capEach){ doc.add(d.trim()); }
            }
        } catch (Exception ignored) {
            // 坏 sources JSON 按无期望处理
        }
    }
}
