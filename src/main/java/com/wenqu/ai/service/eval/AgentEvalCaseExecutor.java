package com.wenqu.ai.service.eval;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.agent.chat.AgentTurnOverride;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.mapper.AgentEvalResultMapper;
import com.wenqu.ai.model.AgentEvalCase;
import com.wenqu.ai.model.AgentEvalResult;
import com.wenqu.ai.model.AgentEvalRun;
import com.wenqu.ai.util.UsageAttr;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.chat.TurnSource;

/**
 * 智能体评测单题执行：临时会话 → 完整问答一轮 → 评分 → 写 result。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class AgentEvalCaseExecutor {

    private final AgentEvalResultMapper resultMapper;
    private final SessionService sessionService;
    private final ChatService chatService;
    private final AgentEvalScorer scorer;

    record CaseTurn(AgentEvalResult result, long latencyMs, long tokens) {
    }

    /** 单题：临时会话 → 完整问答一轮 → 评分 → 写 result。会话清理在 finally，异常也不泄漏 */
    CaseTurn runCase(AgentEvalRun run, AgentEvalCase c, AgentEvalRunner.RunCtx ctx, long timeoutMs) {
        String uid = run.getCreatedBy();
        long t0 = System.currentTimeMillis();
        String sessionId = sessionService.createTempSession(uid);
        ctx.currentSession.set(sessionId);
        AgentEvalResult result = new AgentEvalResult();
        result.setRunId(run.getId());
        result.setCaseId(c.getId());
        result.setQuestion(trim(c.getQuestion(), 2000));
        long tokens = 0;
        try {
            ChatAttempt attempt = executeChat(run, c, ctx, sessionId, timeoutMs);
            if (ctx.cancelled.get()) {
                return new CaseTurn(result, 0, 0);
            }
            if (attempt.timeout()) {
                return failCase(result, "单题超时（" + (timeoutMs / 1000) + " 秒）未收到完整回答", t0, 0);
            }
            String lastError = attempt.sink().lastError();
            if (lastError != null && !lastError.isBlank()) {
                return failCase(result, "执行失败：" + trim(lastError, 300), t0, 0);
            }
            AnswerData data = extractAnswer(attempt.sink());
            tokens = data.tokens();
            CaseContext caseCtx = new CaseContext(run, c, result, sessionId, uid, t0);
            evaluateAndStore(caseCtx, attempt, data);
            return new CaseTurn(result, result.getLatencyMs(), tokens);
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] 用例执行失败 run={} case={}: {}", run.getId(), c.getId(), e.getMessage(), e);
            return failCase(result, "执行失败：" + trim(String.valueOf(e.getMessage()), 300), t0, tokens);
        } finally {
            ctx.currentSession.set(null);
            try {
                sessionService.deleteSession(uid, sessionId);
            } catch (Exception ignored) {
                // 临时会话删除失败不炸主流程（kind=temp 不进会话列表，残留由会话清理兜底）
            }
        }
    }

    private ChatAttempt executeChat(AgentEvalRun run, AgentEvalCase c, AgentEvalRunner.RunCtx ctx,
                                    String sessionId, long timeoutMs) {
        String replayPrefix = replayPrefixOf(c);
        CollectingSseEmitter sink = new CollectingSseEmitter();
        AgentTurnOverride override = run.getAgentRevision() == null ? null
                : AgentTurnOverride.revision(run.getAgentRevision());
        try {
            chatService.chat(ChatCommand.of(sessionId, c.getQuestion(), run.getCreatedBy())
                    .userImages(List.of()).attachments(List.of()).skills(List.of())
                    .agentId(run.getAgentId())
                    .agentConfigOverride(override)
                    .replayPrefix(replayPrefix)
                    .source(TurnSource.EVAL).sourceName("评测 · " + ctx.agentName)
                    .build(), sink);
            boolean timeout = !sink.awaitDone(timeoutMs);
            return new ChatAttempt(sink, replayPrefix, timeout);
        } finally {
            // 收集型通道不触发 onCompletion，必须主动清登记，否则 ChatRunRuntime 的 ACTIVE_SSE 残留
            ChatRunRuntime.forgetSseChannel(sink);
        }
    }

    private AnswerData extractAnswer(CollectingSseEmitter sink) {
        String answer = sink.answer();
        JSONObject done = parseDone(sink.donePayload());
        long tokens = 0;
        if (done != null) {
            String fc = done.getString("finalContent");
            if (fc != null && !fc.isBlank()) {
                answer = fc;
            }
            JSONObject tk = done.getJSONObject("tokens");
            if (tk != null && tk.getLong("total") != null) {
                tokens = tk.getLong("total");
            }
        }
        return new AnswerData(answer, tokens, done);
    }

    private void evaluateAndStore(CaseContext caseCtx, ChatAttempt attempt, AnswerData data) {
        AgentEvalRun run = caseCtx.run();
        AgentEvalCase c = caseCtx.c();
        AgentEvalResult result = caseCtx.result();
        List<Map<String, Object>> sources = mapList(data.done(), "sources");
        List<Map<String, Object>> toolCallList = mapList(data.done(), "toolCalls");
        JSONArray toolCalls = data.done() == null ? null : data.done().getJSONArray("toolCalls");
        // 引用召回 → 评判 → 综合分（评判在 UsageAttr kind=eval 下同步调用，费用单列「评测」）
        var rec = scorer.recall(c, sources);
        Object[] faithRel = judgeIfConfigured(caseCtx, sources, toolCallList, data, attempt);
        var so = scorer.score(c, rec, faithRel,
                run.getPassScore() == null ? 60 : run.getPassScore());
        result.setSources(trim(JSON.toJSONString(sources == null ? List.of() : sources), 32 * 1024));
        result.setToolCalls(toolCalls == null ? null : trim(toolCalls.toJSONString(), 8 * 1024));
        result.setAnswer(trim(data.answer(), 8000));
        result.setRecall(so.recall());
        result.setFaithfulness(so.faithfulness());
        result.setRelevance(so.relevance());
        result.setJudgeNote(so.judgeNote());
        result.setScore(so.score());
        result.setPassed(so.passed() ? 1 : 0);
        result.setFailureReason(so.failureReason());
        result.setTokens(data.tokens());
        result.setLatencyMs(System.currentTimeMillis() - caseCtx.t0());
        insertResult(result);
    }

    private Object[] judgeIfConfigured(CaseContext caseCtx, List<Map<String, Object>> sources,
                                       List<Map<String, Object>> toolCallList, AnswerData data,
                                       ChatAttempt attempt) {
        AgentEvalRun run = caseCtx.run();
        if (run.getJudgeModel() == null || run.getJudgeModel().isBlank()) {
            return null;
        }
        AgentEvalCase c = caseCtx.c();
        String judgeMode = scorer.judgeModeOf(c);
        UsageAttr.hold(new UsageAttr.Attr(caseCtx.uid(), caseCtx.sessionId(), null, "eval"));
        try {
            Object[] faithRel = scorer.judge(new AgentEvalScorer.JudgeRequest(c.getQuestion(), sources,
                    toolCallList, data.answer(), run.getJudgeModel(), judgeMode, attempt.replayPrefix()));
            caseCtx.result().setJudgeMode(judgeMode);
            return faithRel;
        } catch (Exception e) {
            log.warn("[AGENT-EVAL] 用例评判失败（按引用召回单独计分）run={} case={}: {}",
                    run.getId(), c.getId(), e.getMessage());
            return null;
        } finally {
            UsageAttr.clear();
        }
    }

    private CaseTurn failCase(AgentEvalResult result, String reason, long t0, long tokens) {
        fail(result, reason);
        result.setLatencyMs(System.currentTimeMillis() - t0);
        insertResult(result);
        return new CaseTurn(result, result.getLatencyMs(), tokens);
    }

    private void insertResult(AgentEvalResult r) {
        try {
            resultMapper.insert(r);
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] 评测结果落库失败 run={} case={}: {}", r.getRunId(), r.getCaseId(), e.getMessage());
        }
    }

    /** 失败行公共填充：问题快照调用方已设，这里补失败语义 */
    private void fail(AgentEvalResult r, String reason) {
        r.setPassed(0);
        r.setFailureReason(reason);
    }

    /**
     * 解析 done 载荷。坑账：{@code CollectingSseEmitter} 把 done 帧的 content（本身就是一份 JSON 串）
     * 再 {@code toJSONString} 了一次——落进来的是「字符串里套 JSON」的双层形态，直接 parseObject 会拿到
     * 一个字符串而不是对象，sources/toolCalls/tokens 会整体静默丢失。这里先 parse 成通用对象，
     * 是字符串就再剥一层。
     */
    private JSONObject parseDone(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            Object o = JSON.parse(payload);
            if (o instanceof JSONObject jo) {
                return jo;
            }
            if (o instanceof String s && !s.isBlank()) {
                Object inner = JSON.parse(s);
                if (inner instanceof JSONObject jo2) {
                    return jo2;
                }
            }
        } catch (Exception ignored) {
            // 坏载荷按无 sources/tokens 处理（回答正文仍取自 token 流累积，不受影响）
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> mapList(JSONObject done, String key) {
        if (done == null) {
            return List.of();
        }
        JSONArray arr = done.getJSONArray(key);
        return arr == null ? List.of() : (List<Map<String, Object>>) (List<?>) arr.toJavaList(Map.class);
    }

    /** 用例前文快照 → 转录文本（用户：…/助手：…）；无前缀返回 null。作答与评判共用同一份渲染 */
    private String replayPrefixOf(AgentEvalCase c) {
        if (c.getOrigin() == null || c.getOrigin().isBlank()) {
            return null;
        }
        try {
            JSONObject o = JSON.parseObject(c.getOrigin());
            JSONArray prefix = o == null ? null : o.getJSONArray("prefix");
            if (prefix == null || prefix.isEmpty()) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < prefix.size(); i++) {
                JSONObject t = prefix.getJSONObject(i);
                if (t == null) {
                    continue;
                }
                String content = t.getString("content");
                if (content == null || content.isBlank()) {
                    continue;
                }
                sb.append("user".equals(t.getString("role")) ? "用户" : "助手")
                        .append("：").append(content).append('\n');
            }
            return sb.isEmpty() ? null : sb.toString();
        } catch (Exception e) {
            // 坏快照按无前缀处理：前文是增强语境，不该让整条用例炸掉
            return null;
        }
    }

    private static String trim(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() > max ? s.substring(0, max) : s;
    }

    private record ChatAttempt(CollectingSseEmitter sink, String replayPrefix, boolean timeout) {
    }

    private record CaseContext(AgentEvalRun run, AgentEvalCase c, AgentEvalResult result, String sessionId,
                               String uid, long t0) {
    }

    private record AnswerData(String answer, long tokens, JSONObject done) {
    }
}
