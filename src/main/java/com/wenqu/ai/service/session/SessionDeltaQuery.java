package com.wenqu.ai.service.session;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.dto.SessionInfo;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.project.ProjectService;
import com.wenqu.ai.vo.session.SessionDeltaVo;
import lombok.RequiredArgsConstructor;

/**
 * 回前台增量对齐查询：只查 since 之后变更/移出的活动会话与各工作区计数。
 * <p>软删/归档走 update_time（表上有 ON UPDATE CURRENT_TIMESTAMP），永久删除只发生在已归档会话，
 * 不影响主列表展示。
 */
@Service
@RequiredArgsConstructor
public class SessionDeltaQuery {

    /** 增量同步每次最多回传的变更行数 / 移除行数（超过即让前端整表对齐） */
    private static final int DELTA_LIMIT = 200;
    private static final int DELTA_REMOVED_LIMIT = 500;
    /** 游标回退窗口：DB datetime 只有秒精度，回退 2s 重叠返回，前端按 id 幂等应用 */
    private static final long DELTA_OVERLAP_MS = 2000L;

    private final SessionMapper sessionMapper;
    private final ProjectService projectService;
    private final SessionListQuery listQuery;

    public SessionDeltaVo deltaSessions(String userId, Long sinceMillis) {
        String uid = SessionUsers.require(userId);
        long now = System.currentTimeMillis();
        LocalDateTime until = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault());
        if (sinceMillis == null || sinceMillis <= 0) {
            return new SessionDeltaVo(now, List.of(), List.of(), activeCounts(uid), true);
        }
        LocalDateTime since = LocalDateTime.ofInstant(
                Instant.ofEpochMilli(Math.max(0L, sinceMillis - DELTA_OVERLAP_MS)), ZoneId.systemDefault());
        LambdaQueryWrapper<Session> q = listQuery.baseWrapper(uid, null, null, null);
        q.ge(Session::getUpdateTime, since)
                .le(Session::getUpdateTime, until)
                .orderByDesc(Session::getUpdateTime)
                .orderByDesc(Session::getId)
                .last("LIMIT " + (DELTA_LIMIT + 1));
        List<Session> rows = sessionMapper.selectList(q);
        boolean truncated = rows.size() > DELTA_LIMIT;
        if (truncated) {
            rows = rows.subList(0, DELTA_LIMIT);
        }
        List<SessionInfo> changed = new ArrayList<>();
        rows.forEach(s -> changed.add(listQuery.toInfo(s)));
        listQuery.markShared(changed);
        listQuery.fillLastMessage(changed);
        List<String> removed = sessionMapper.selectDeltaRemoved(uid, since, until, DELTA_REMOVED_LIMIT);
        if (removed.size() >= DELTA_REMOVED_LIMIT) {
            truncated = true;
        }
        return new SessionDeltaVo(now, changed, removed, activeCounts(uid), truncated);
    }

    private Map<String, Long> activeCounts(String uid) {
        String implicitId = projectService.implicitIdOf(uid);
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Map<String, Object> row : sessionMapper.selectActiveCountsByProject(uid)) {
            Object pidObj = row.get("pid");
            String pid = pidObj == null ? "" : String.valueOf(pidObj);
            String key = pid.isEmpty() || (implicitId != null && implicitId.equals(pid))
                    ? SessionService.NO_SPACE_PROJECT : pid;
            Object cnt = row.get("cnt");
            long n = cnt instanceof Number num ? num.longValue() : 0L;
            counts.merge(key, n, Long::sum);
        }
        counts.putIfAbsent(SessionService.NO_SPACE_PROJECT, 0L);
        return counts;
    }
}
