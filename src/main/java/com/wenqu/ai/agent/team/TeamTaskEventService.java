package com.wenqu.ai.agent.team;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.team.TeamTaskEventVo;

/**
 * 团队任务事件账本：框架 {@code LocalTeamClient} 只存任务的当前状态（无逐条事件），
 * 本类由 {@code WenquTeamClient} 在每次任务变更时投影一行，供面板/DAG 画布展示
 * 「创建 → 登记依赖 → 认领 → 完成/失败」的时间线。
 *
 * <p>只是读模型：真正的任务板（CAS、依赖判定、解锁）仍在框架里；这里不做任何状态计算，
 * 也不参与认领/完成判定，写失败只影响时间线，不影响任务本身。
 *
 * @author yuanke
 */
@Service
public class TeamTaskEventService {

    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 跨任务事件行（时间轴 / 动态读模型用）。 */
    public record EventRow(String taskId, String kind, String detail, String at) {
    }

    private final JdbcTemplate jdbc;

    public TeamTaskEventService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static String tenant() {
        String t = TenantContext.current();
        return (t == null || t.isBlank()) ? "default" : t;
    }

    /** 记一条任务事件。best-effort：异常吞掉（时间线少一行不能拖垮任务板）。 */
    public void record(String rootSessionId, String taskId, String kind, String detail) {
        if (rootSessionId == null || rootSessionId.isBlank() || taskId == null || kind == null){ return; }
        try {
            String d = detail == null ? null : (detail.length() > 600 ? detail.substring(0, 600) : detail);
            jdbc.update("INSERT INTO c_ai_team_task_event (tenant_id, root_session_id, task_id, kind, detail) "
                            + "VALUES (?,?,?,?,?)",
                    tenant(), rootSessionId, taskId, kind, d);
        } catch (Exception ignored) {
            // 账本非权威，写失败不影响任务
        }
    }

    /** 根会话下全部任务的最近事件（新→旧），供团队动态时间轴合并。 */
    public List<EventRow> listByRoot(String rootSessionId, int limit) {
        List<EventRow> out = new ArrayList<>();
        if (rootSessionId == null || rootSessionId.isBlank()){ return out; }
        int cap = Math.min(Math.max(1, limit), 200);
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT task_id, kind, detail, created_at FROM c_ai_team_task_event "
                            + "WHERE tenant_id=? AND root_session_id=? ORDER BY id DESC LIMIT ?",
                    tenant(), rootSessionId, cap);
            for (Map<String, Object> r : rows) {
                Object at = r.get("created_at");
                out.add(new EventRow(
                        r.get("task_id") == null ? null : String.valueOf(r.get("task_id")),
                        r.get("kind") == null ? null : String.valueOf(r.get("kind")),
                        r.get("detail") == null ? null : String.valueOf(r.get("detail")),
                        at instanceof LocalDateTime ldt ? ldt.format(AT)
                                : (at == null ? "" : String.valueOf(at))));
            }
        } catch (Exception ignored) {
            // 读失败按空时间线处理
        }
        return out;
    }

    /** 某任务的事件序列（旧→新），形状对齐前端 {kind,detail,at}。 */
    public List<TeamTaskEventVo> list(String rootSessionId, String taskId) {
        List<TeamTaskEventVo> out = new ArrayList<>();
        if (rootSessionId == null || rootSessionId.isBlank() || taskId == null || taskId.isBlank()){ return out; }
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT kind, detail, created_at FROM c_ai_team_task_event "
                            + "WHERE tenant_id=? AND root_session_id=? AND task_id=? ORDER BY id ASC",
                    tenant(), rootSessionId, taskId);
            for (Map<String, Object> r : rows) {
                Object at = r.get("created_at");
                out.add(new TeamTaskEventVo(
                        r.get("kind") == null ? null : String.valueOf(r.get("kind")),
                        r.get("detail") == null ? null : String.valueOf(r.get("detail")),
                        at instanceof LocalDateTime ldt ? ldt.format(AT)
                                : (at == null ? "" : String.valueOf(at))));
            }
        } catch (Exception ignored) {
            // 读失败按空时间线处理
        }
        return out;
    }
}
