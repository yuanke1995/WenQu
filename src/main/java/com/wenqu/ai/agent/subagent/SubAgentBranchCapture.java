package com.wenqu.ai.agent.subagent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import lombok.extern.slf4j.Slf4j;

/**
 * 单支子智能体运行的帧采集：过程帧上翻给父轮、运行视角关键帧缓冲、工具步时间线摘要。
 *
 * <p>从 {@link SubAgentBranchRuntime#branchRunner} 的转发闭包拆出，保持帧序与去重口径不变。</p>
 */
@Slf4j
class SubAgentBranchCapture {

    /** 运行视角：随账本落库的关键帧类型。tool_output 只直播不落库——终态工具卡已带 result。 */
    private static final Set<String> RUN_FRAME_TYPES = Set.of(
            RunEventType.TOOL_STATUS.sseName(), RunEventType.RETRIEVED.sseName(),
            RunEventType.ARTIFACT.sseName(), RunEventType.WARN.sseName(),
            RunEventType.APPROVAL_REQUIRED.sseName(), RunEventType.ASK_USER.sseName());
    /**
     * 帧缓冲上限（条数）：回放要的是「哪一步干了什么」，不是流水账全文。帧内容<b>不设上限</b>——
     * 帧与直播同源（toolCard 那份，result 在源头已按平台口径截到 2000 字符），这里若再按字符砍一刀，
     * 会把转义串拦腰砍断，落进账本的帧就成了非法 JSON。整包超限由 {@code writeRunLedger} 的闸兜住——
     * 只整帧丢弃、不砍半截。
     */
    private static final int RUN_FRAME_MAX = 240;

    private final ChatRunRuntime runtime;
    private final BranchRequest req;
    private final CollectingSseEmitter sink;
    private final SseEmitter parentEmitter;
    private final String parentSessionId;
    private final int branchIndex;
    private final List<Map<String, Object>> workSteps =
            Collections.synchronizedList(new ArrayList<>());
    private final Set<String> seenStepKeys = Collections.synchronizedSet(new HashSet<>());
    private final List<Map<String, Object>> runFrames =
            Collections.synchronizedList(new ArrayList<>());
    private final Set<String> seenRunKeys = Collections.synchronizedSet(new HashSet<>());
    private boolean firstFrame;

    SubAgentBranchCapture(ChatRunRuntime runtime, BranchRequest req, CollectingSseEmitter sink,
                          SseEmitter parentEmitter, String parentSessionId, int branchIndex) {
        this.runtime = runtime;
        this.req = req;
        this.sink = sink;
        this.parentEmitter = parentEmitter;
        this.parentSessionId = parentSessionId;
        this.branchIndex = branchIndex;
    }

    List<Map<String, Object>> workSteps() {
        return workSteps;
    }

    List<Map<String, Object>> runFrames() {
        return runFrames;
    }

    void attach() {
        sink.forwardProcess(this::onProcessFrame);
    }

    private void onProcessFrame(String type, String content) {
        recordRunFrame(type, content);
        // 审批卡上翻：子轮没有观众，这张卡只有转给父轮才有人批。
        // 载荷原样保留（approvalId/tool/args/timeoutMs），只补来源与提示；前端卡片读这些字段。
        if (RunEventType.APPROVAL_REQUIRED.sseName().equals(type)) {
            String enriched = enrichApprovalCard(content, req.childAgentName());
            boolean sentToParent = runtime.sendSseEvent(parentEmitter,
                    RunEventType.APPROVAL_REQUIRED.sseName(), enriched, parentSessionId);
            log.info("[SUBAGENT] 分支审批卡已上翻：branch={} agent={} 父轮接收={} session={}",
                    branchIndex, req.childAgentName(), sentToParent, parentSessionId);
            return;
        }
        sendStep(type, content);
        captureWorkStep(type, content);
    }

    private void recordRunFrame(String type, String content) {
        if (RUN_FRAME_TYPES.contains(type) && runFrames.size() < RUN_FRAME_MAX) {
            String c = content == null ? "" : content;
            String runKey = type + "|" + c.substring(0, Math.min(200, c.length()));
            if (seenRunKeys.add(runKey)) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("t", type);
                f.put("c", c);
                runFrames.add(f);
            }
        }
    }

    private void sendStep(String type, String content) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("i", branchIndex);
        step.put("agent", req.childAgentName());
        step.put("type", type);
        step.put("content", content == null ? "" : content);
        boolean sent = runtime.sendSseEvent(parentEmitter, RunEventType.SUBAGENT_STEP.sseName(),
                com.alibaba.fastjson2.JSON.toJSONString(step), parentSessionId);
        if (!firstFrame) {
            // 只在首帧留一行：接通与否是"这一支有没有实时过程"的分水岭，而静默失败最难查
            firstFrame = true;
            log.info("[SUBAGENT] 分支实时过程首帧：branch={} type={} 父轮接收={} session={}",
                    branchIndex, type, sent, parentSessionId);
        }
    }

    private void captureWorkStep(String type, String content) {
        // 干活视角采步：只认终态帧（start 那张卡在前端直播里自己会转圈）；
        // toolCard 现在带 denied 第三态，时间线据此区分「被挡下」与「跑完了」。
        // 同一次调用的帧可能经两条路各到一遍（SSE 直发 + 总线扇出）——
        // 按 name+startedAtMs 去重，同一把工具只进时间线一次
        if (!RunEventType.TOOL_STATUS.sseName().equals(type) || workSteps.size() >= BranchReport.MAX_STEPS) {
            return;
        }
        try {
            var tc = com.alibaba.fastjson2.JSON.parseObject(String.valueOf(content == null ? "" : content));
            String st = tc == null ? null : tc.getString("status");
            if (tc == null || tc.getString("name") == null || !isTerminalStatus(st)) {
                return;
            }
            String stepKey = tc.getString("name") + "#" + tc.getLongValue("startedAtMs");
            if (!seenStepKeys.add(stepKey)) {
                return;
            }
            workSteps.add(buildWorkStep(tc, st));
        } catch (Exception ignore) {
            // 采不上一步不影响正路：时间线少一行比分支报失败强
        }
    }

    private static boolean isTerminalStatus(String st) {
        return "done".equals(st) || "error".equals(st) || "denied".equals(st);
    }

    private static Map<String, Object> buildWorkStep(com.alibaba.fastjson2.JSONObject tc, String st) {
        Map<String, Object> one = new LinkedHashMap<>();
        one.put("n", tc.getString("name"));
        if (tc.getString("label") != null){ one.put("l", tc.getString("label")); }
        long ms = tc.getLongValue("elapsedMs");
        if (ms > 0){ one.put("ms", ms); }
        // 被挡下是独立一格：时间线上显示「被挡下」，不与「跑成了」混在一起
        if (tc.getBooleanValue("denied") || "denied".equals(st)){ one.put("d", true); }
        one.put("s", "error".equals(st) ? "error" : "done");
        return one;
    }

    /**
     * 子轮审批卡上翻前的加工：补来源（前端据此显示「主助手 / 子助手·名字」），其余字段原样保留。
     * <p>approvalId/tool/args/timeoutMs 不能改——父轮那张卡的裁决端点按 approvalId 找回子会话。
     */
    private static String enrichApprovalCard(String content, String agentName) {
        try {
            var card = com.alibaba.fastjson2.JSON.parseObject(content == null ? "" : content);
            if (card == null){ return content; }
            String name = agentName == null || agentName.isBlank() ? "子助手" : agentName;
            Map<String, Object> src = new LinkedHashMap<>();
            src.put("kind", "subagent");
            src.put("agent", name);
            card.put("subagent", src);
            String hint = card.getString("hint");
            String suffix = "来自「" + name + "」";
            card.put("hint", hint == null || hint.isBlank() ? suffix : hint + " · " + suffix);
            return com.alibaba.fastjson2.JSON.toJSONString(card);
        } catch (Exception e) {
            // 加不上来源不改变这张卡的语义：宁可少一个标签，也不能把审批号弄丢
            return content;
        }
    }
}
