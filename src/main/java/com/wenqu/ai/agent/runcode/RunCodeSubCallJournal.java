package com.wenqu.ai.agent.runcode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 记录脚本子调用进 run_code 卡片的扇出清单与在途计数。
 */
final class RunCodeSubCallJournal {

    private RunCodeSubCallJournal() {
    }

    /**
     * 记一条脚本子调用进 run_code 卡片的扇出清单（过程下钻）。
     * <p>摘要取结果首行/失败原因前 80 字：够看出这一支在查什么、有没有被挡下，又不至于把卡片变成第二个输出区。
     */
    static void recordSubCall(RunCodeTurn turn, String tool, String status,
                              String resultOrError, long elapsedMs) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", tool);
        row.put("status", status);
        row.put("elapsedMs", elapsedMs);
        String text = resultOrError == null ? "" : resultOrError.replaceAll("\\s+", " ").trim();
        row.put("brief", text.length() > 80 ? text.substring(0, 80) + "…" : text);
        synchronized (turn.board().subCallLog) {
            turn.board().subCallLog.add(row);
        }
        turn.board().subCallDirty.set(true);
    }

    /**
     * 在途计数：start 加、终态减，并置脏位让 ticker 下一秒发一帧。
     * <p>这里<b>不做任何 IO</b>：子调用线程忙着把 HTTP 响应送回去，面板由 ticker 代劳。
     */
    static void markSubCallInFlight(RunCodeTurn turn, String tool, boolean started) {
        synchronized (turn.board().subCallRunning) {
            turn.board().subCallDirty.set(true);
            if (started) {
                turn.board().subCallInFlight.incrementAndGet();
                turn.board().subCallRunning.merge(tool == null ? "?" : tool, 1, Integer::sum);
                return;
            }
            turn.board().subCallInFlight.decrementAndGet();
            String name = tool == null ? "?" : tool;
            Integer left = turn.board().subCallRunning.merge(name, -1, Integer::sum);
            if (left == null || left <= 0) {
                turn.board().subCallRunning.remove(name);
            }
        }
    }
}
