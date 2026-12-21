package com.wenqu.ai.agent.subagent;

import com.wenqu.ai.service.session.SessionEventService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 子智能体分支的运行过程落账：关键帧流随收束写一条 {@code type=subagent} 账本事件。
 *
 * <p>从 {@link SubAgentBranchRuntime} 拆出，旁路纪律与账本保持一致。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubAgentBranchLedger {

    private final SessionEventService sessionEventService;

    /**
     * 运行视角的落库：这一支的关键帧流随收束写一条 {@code type=subagent} 账本事件，
     * 挂<b>父会话与父轮</b>——刷新/换设备后卡片上的「完整过程」从它懒取回放（与 subChat 快照互补：
     * 那份是≤20 步的摘要，这份是关键帧全量）。旁路纪律与账本一致：写失败只留一行 warn，不碰回报；
     * 成功且零帧（digest 支没有过程可看）不写，避免每轮多一条空行。
     */
    void writeRunLedger(BranchRequest req, BranchReport report, List<Map<String, Object>> frames) {
        try {
            if (BranchReport.DONE.equals(report.status()) && frames.isEmpty()){ return; }
            List<Map<String, Object>> kept = new ArrayList<>(frames);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("agentId", req.childAgentId());
            payload.put("agentName", req.childAgentName());
            payload.put("question", req.question() == null ? "" : req.question());
            payload.put("status", report.status());
            if (report.error() != null && !report.error().isBlank()){ payload.put("error", report.error()); }
            payload.put("elapsedMs", report.elapsedMs());
            String json;
            while (true) {
                payload.put("frames", kept);
                json = com.alibaba.fastjson2.JSON.toJSONString(payload);
                if (json.length() <= 190_000 || kept.size() <= 20){ break; }
                // 兜底截断：帧缓冲本就有 240 条的上限，走到这里说明 JSON 转义膨胀超了——
                // 砍较早的一半，最近的步骤对排障最有价值
                kept.subList(0, kept.size() / 2).clear();
            }
            sessionEventService.appendLarge(req.parentSessionId(), req.userId(), req.parentTurnId(), "subagent", json);
        } catch (Exception e) {
            log.warn("[SUBAGENT] 运行过程落账失败（不影响回报）: {} {}", req.describe(), e.getMessage());
        }
    }
}
