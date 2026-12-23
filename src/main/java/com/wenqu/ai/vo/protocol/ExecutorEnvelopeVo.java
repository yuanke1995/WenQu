package com.wenqu.ai.vo.protocol;

/** 执行器自助接口统一信封 {success, code, msg, data}。 */
public record ExecutorEnvelopeVo(boolean success, int code, String msg, Object data) {
}
