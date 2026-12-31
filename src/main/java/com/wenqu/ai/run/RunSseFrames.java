package com.wenqu.ai.run;

import com.alibaba.fastjson2.JSON;

/** SSE 数据帧统一格式（统一帧格式，不改前端契约）。 */
public final class RunSseFrames {

    private RunSseFrames() {
    }

    public static String frame(String type, String content, String sessionId, long seq, Integer pos) {
        StringBuilder sb = new StringBuilder(96);
        sb.append("{\"type\":").append(JSON.toJSONString(type))
                .append(",\"content\":").append(JSON.toJSONString(content == null ? "" : content))
                .append(",\"sessionId\":").append(JSON.toJSONString(sessionId == null ? "" : sessionId))
                .append(",\"seq\":").append(seq);
        if (pos != null) {
            sb.append(",\"pos\":").append(pos);
        }
        sb.append('}');
        return sb.toString();
    }

    public static String rawFrame(String type, String rawJson, String sessionId, long seq) {
        return "{\"type\":" + JSON.toJSONString(type)
                + ",\"content\":" + (rawJson == null || rawJson.isBlank() ? "null" : rawJson)
                + ",\"sessionId\":" + JSON.toJSONString(sessionId == null ? "" : sessionId)
                + ",\"seq\":" + seq + "}";
    }

    public static String rawFrame(String type, String rawJson, String sessionId) {
        return "{\"type\":" + JSON.toJSONString(type)
                + ",\"content\":" + (rawJson == null || rawJson.isBlank() ? "null" : rawJson)
                + ",\"sessionId\":" + JSON.toJSONString(sessionId == null ? "" : sessionId) + "}";
    }
}
