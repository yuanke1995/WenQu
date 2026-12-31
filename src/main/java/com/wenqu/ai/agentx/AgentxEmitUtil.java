package com.wenqu.ai.agentx;

import java.util.Map;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.engine.RunEventType;

/**
 * SSE 帧发射的小工具（从 AgentscopeChatEngine 抽出）。
 *
 * <p>这些方法不碰引擎字段：只写 channel 与 recording，都是「一进一出」的包装。
 *
 * @author yuanke
 */
public final class AgentxEmitUtil {

    private AgentxEmitUtil() {
    }

    /** 过程独白增量：空串不发帧也不入块。 */
    public static void emitProcess(RunChannel channel, AgentxTurnRecording recording, String delta) {
        if (delta == null || delta.isEmpty()){ return; }
        channel.emit(RunEventType.PROCESS, delta);
        recording.process(delta);
    }

    /** 非空才发帧。 */
    public static void emit(RunChannel channel, RunEventType type, String content) {
        if (content != null && !content.isEmpty()){ channel.emit(type, content); }
    }

    /** 收场当前思考段：记时间线 + 补 thinking_done（带本轮累计全文）；没在思考中就是空操作。 */
    public static void closeThinkingFrame(RunChannel channel, AgentxTurnRecording recording) {
        String closed = recording.closeThinking();
        if (closed == null){ return; }
        channel.emit(RunEventType.THINKING_DONE,
                com.alibaba.fastjson2.JSON.toJSONString(Map.of("thinking", closed)));
    }
}
