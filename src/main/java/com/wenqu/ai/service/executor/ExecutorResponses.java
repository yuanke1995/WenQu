package com.wenqu.ai.service.executor;

import com.wenqu.ai.vo.protocol.ExecutorEnvelopeVo;

/** 执行器端点统一信封 {success, code, msg, data}。 */
public final class ExecutorResponses {
    private ExecutorResponses() {
    }

    public static ExecutorEnvelopeVo ok(Object data) {
        return new ExecutorEnvelopeVo(true, 200, "ok", data);
    }

    public static ExecutorEnvelopeVo fail(int code, String msg) {
        return new ExecutorEnvelopeVo(false, code, msg, null);
    }
}
