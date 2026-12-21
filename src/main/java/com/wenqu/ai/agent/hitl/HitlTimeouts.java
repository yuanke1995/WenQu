package com.wenqu.ai.agent.hitl;

import com.wenqu.ai.service.config.ConfigService;
import lombok.RequiredArgsConstructor;

/** 人在回路三类卡的等待窗口（卡片倒计时与后端阻塞超时同源）。 */
@RequiredArgsConstructor
class HitlTimeouts {

    private final ConfigService configService;

    /** 审批等待上限（chat.approvalTimeoutMs，默认 120s；阻塞工具调用线程，必须有界） */
    long approvalTimeoutMs() {
        long t = configService.getLong("chat.approvalTimeoutMs");
        return t > 0 ? t : 120000L;
    }

    /** askUser 提问卡等待上限（一卡多问需人工逐题作答，比工具审批宽）：默认 10 分钟，
     *  平台可调（chat.askTimeoutMs）。提问已落库且等待期间断线不中止本轮，所以窗口可以给到分钟级；
     *  前端倒计时取 SSE 下发的 timeoutMs、跨设备恢复取 DB 的 created_at + 本值，两处口径必须同源。 */
    long askTimeoutMs() {
        long t = configService.getLong("chat.askTimeoutMs");
        return t > 0 ? t : 600000L;
    }

    /** 计划批准等待上限（chat.planTimeoutMs，默认 10 分钟，与 askUser 提问卡同级的人工等待） */
    long planTimeoutMs() {
        long t = configService.getLong("chat.planTimeoutMs");
        return t > 0 ? t : 600000L;
    }
}
