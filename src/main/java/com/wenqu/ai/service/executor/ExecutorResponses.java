package com.wenqu.ai.service.executor;

import java.util.LinkedHashMap;
import java.util.Map;

/** 执行器端点统一信封 {success, code, msg, data}。 */
public final class ExecutorResponses {
    private ExecutorResponses() {
    }

    public static Map<String, Object> ok(Object data) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("success", true);
        m.put("code", 200);
        m.put("msg", "ok");
        m.put("data", data);
        return m;
    }

    public static Map<String, Object> fail(int code, String msg) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("success", false);
        m.put("code", code);
        m.put("msg", msg);
        m.put("data", null);
        return m;
    }
}
