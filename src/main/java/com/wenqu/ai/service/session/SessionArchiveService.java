package com.wenqu.ai.service.session;

import java.time.LocalDateTime;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.SessionInfo;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.SessionShareMapper;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.model.User;
import com.wenqu.ai.model.SessionShare;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.vo.session.SessionArchivePageVo;
import com.wenqu.ai.util.RedisUtil;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话归档：手动归档/恢复、归档列表、永久删除、自动归档调度。
 *
 * <p>从 {@link SessionMaintenanceService} 分出来的理由同它——这是「归档」这一独立用户能力的
 * 完整闭环（状态迁移 + 列表 + 破坏性清理 + 调度），与软删/回收不是一回事。三档口径必须分清：
 * <ul>
 *   <li>归档是<b>非破坏态</b>：deleted 保持 0，会话移出主列表、进归档管理页，随时可恢复；</li>
 *   <li>永久删除是<b>破坏态</b>：物理删会话行 + 全部消息行，不可恢复，仅归档页提供；</li>
 *   <li>自动归档只搬状态不删数据：按用户个人设置（session.autoArchiveEnabled/Days）每日跑。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionArchiveService {

    /** 自动归档天数可选值（与 config-schema.json 的 options 对齐；0/负=不归档） */
    private static final List<Integer> AUTO_ARCHIVE_DAYS_CHOICES = List.of(3, 7, 15, 30);
    /** 归档列表分页上限 */
    private static final int LIST_MAX_SIZE = 100;

    private final SessionMapper sessionMapper;
    private final MessageMapper messageMapper;
    private final SessionShareMapper sessionShareMapper;
    private final RedisUtil redisUtil;
    private final TransactionTemplate transactionTemplate;
    private final SessionListQuery listQuery;
    private final UserMapper userMapper;
    private final WorkspaceService projectService;

    /** 归属校验：归档/恢复/永久删除都只对本人会话生效（与 SessionRowSupport.assertOwned 同口径）。 */
    private Session assertOwned(String sessionId, String userId) {
        Session session = sessionMapper.selectById(sessionId);
        if (session == null) {
            throw new BizException(404, "会话不存在或已被删除");
        }
        String owner = session.getUserId() == null || session.getUserId().isBlank()
                ? RequestUser.SYSTEM : session.getUserId();
        String uid = SessionUsers.require(userId);
        if (!owner.equals(uid)) {
            throw new BizException(403, "无权访问该会话");
        }
        return session;
    }

    /**
     * 归档会话（校验归属）。归档即取消置顶：置顶排序属于主列表语义，留着会让恢复后
     * 的会话顶在主列表最上面，不是用户对「归档再回来」的预期。收藏保留。
     */
    public void archive(String userId, String sessionId) {
        assertOwned(sessionId, userId);
        sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                .eq(Session::getId, sessionId)
                .set(Session::getArchived, 1)
                .set(Session::getArchivedTime, LocalDateTime.now())
                .set(Session::getIsPinned, 0));
    }

    /** 恢复归档会话（校验归属）：回到主列表原排序位置（按 update_time），归档时间清空。 */
    public void unarchive(String userId, String sessionId) {
        assertOwned(sessionId, userId);
        sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                .eq(Session::getId, sessionId)
                .set(Session::getArchived, 0)
                .set(Session::getArchivedTime, null));
    }

    /**
     * 归档列表（本人名下）：按标题模糊搜 + 更新时间倒序 + 分页。
     *
     * @param keyword 标题模糊搜（可选）
     * @param cursor  分页游标（offset，首页不传）
     * @param size    每页条数（默认 20，上限 {@value #LIST_MAX_SIZE}）
     * @return items + hasMore + nextCursor（offset 游标；归档列表是低频管理页，无需复合键）
     */
    public SessionArchivePageVo listArchived(String userId, String keyword, Integer cursor, int size) {
        final String uid = SessionUsers.require(userId);
        final int pageSize = Math.max(1, Math.min(size, LIST_MAX_SIZE));
        final int offset = cursor == null || cursor < 0 ? 0 : cursor;
        LambdaQueryWrapper<Session> q = new LambdaQueryWrapper<>();
        q.eq(Session::getUserId, uid)
                .eq(Session::getArchived, 1)
                .ne(Session::getKind, SessionService.KIND_TEMP)
                .ne(Session::getKind, SessionService.KIND_TEAM);
        if (keyword != null && !keyword.isBlank()) {
            q.like(Session::getTitle, keyword.trim());
        }
        q.orderByDesc(Session::getArchivedTime)
                .last("LIMIT " + pageSize + " OFFSET " + offset);
        List<Session> rows = sessionMapper.selectList(q);
        List<SessionInfo> items = rows.stream()
                .map(s -> {
                    SessionInfo info = listQuery.toInfo(s);
                    info.setArchivedTime(s.getArchivedTime());
                    return info;
                }).toList();
        fillWorkspaceNames(items);
        boolean hasMore = items.size() == pageSize;
        return new SessionArchivePageVo(items, hasMore, hasMore ? offset + pageSize : null);
    }

    /** 归档会话总数（归档页头部展示与「全部永久删除」确认文案用）。 */
    public long countArchived(String userId) {
        final String uid = SessionUsers.require(userId);
        return sessionMapper.selectCount(new LambdaQueryWrapper<Session>()
                .eq(Session::getUserId, uid)
                .eq(Session::getArchived, 1));
    }

    /** 批量补工作区名（一次 IN 查询；查询失败按无名字降级，分组落「未归类」）。 */
    private void fillWorkspaceNames(List<SessionInfo> items) {
        Set<String> ids = new LinkedHashSet<>();
        for (SessionInfo info : items) {
            String pid = info.getWorkspaceId();
            if (pid != null && !pid.isBlank()){ ids.add(pid); }
        }
        if (ids.isEmpty()){ return; }
        Map<String, String> names;
        try {
            names = projectService.namesByIds(ids);
        } catch (Exception e) {
            log.warn("[ARCHIVE] 批量取工作区名失败（按无名字降级）: {}", e.getMessage());
            return;
        }
        for (SessionInfo info : items) {
            String pid = info.getWorkspaceId();
            if (pid != null && !pid.isBlank()){ info.setWorkspaceName(names.get(pid)); }
        }
    }

    /**
     * 永久删除归档会话（单条/批量；逐条校验归属，单条失败不中断）。
     * 物理删除 = 全部消息行 + 会话行 + 停用对外分享 + 清 Redis 缓存，事务包裹两条 DELETE。
     *
     * @return 实际删除的会话数
     */
    public int purge(String userId, List<String> ids) {
        if (ids == null || ids.isEmpty()){ return 0; }
        int ok = 0;
        for (String id : ids) {
            try {
                purgeOne(userId, id);
                ok++;
            } catch (BizException e) {
                throw e;
            } catch (Exception e) {
                log.warn("[ARCHIVE] 永久删除会话失败 id={}: {}", id, e.getMessage());
            }
        }
        return ok;
    }

    /** 删除本人名下全部归档会话（归档页「全部永久删除」），返回删除数。 */
    public int purgeAll(String userId) {
        final String uid = SessionUsers.require(userId);
        List<String> ids = sessionMapper.selectList(new LambdaQueryWrapper<Session>()
                        .select(Session::getId)
                        .eq(Session::getUserId, uid)
                        .eq(Session::getArchived, 1))
                .stream().map(Session::getId).toList();
        return purge(uid, ids);
    }

    private void purgeOne(String userId, String sessionId) {
        assertOwned(sessionId, userId);
        try {
            sessionShareMapper.update(null, new LambdaUpdateWrapper<SessionShare>()
                    .eq(SessionShare::getSessionId, sessionId)
                    .eq(SessionShare::getEnabled, 1)
                    .set(SessionShare::getEnabled, 0));
        } catch (Exception e) {
            log.warn("[ARCHIVE] 永久删除前停用分享失败 session={}: {}", sessionId, e.getMessage());
        }
        try {
            transactionTemplate.executeWithoutResult(status -> {
                messageMapper.purgeBySessionIds(List.of(sessionId));
                sessionMapper.purgeByIds(List.of(sessionId));
            });
        } catch (Exception e) {
            log.error("[ALERT][SESSION] 永久删除会话 MySQL 操作失败 session={}", sessionId, e);
            throw new BizException(503, "永久删除失败，请稍后重试");
        }
        try {
            redisUtil.deleteObject(SessionCacheKeys.of(sessionId));
        } catch (Exception e) {
            log.warn("[ARCHIVE] 永久删除会话 Redis 清理失败: {}", e.getMessage());
        }
    }

    /**
     * 自动归档调度（每日）：按用户个人设置把「N 天未活跃」的普通会话移入归档。
     * 逐用户读设置执行；单用户失败只记 warn 不影响其他人。
     * 条件：未归档、未软删、未置顶、未收藏、普通会话（chat）、有消息、最后活跃超 N 天。
     *
     * @return 本轮归档的会话数
     */
    public int autoArchiveInactive() {
        List<String> uids = sessionMapper.selectList(new LambdaQueryWrapper<Session>()
                        .select(Session::getUserId)
                        .eq(Session::getArchived, 0)
                        .ne(Session::getKind, SessionService.KIND_TEMP)
                        .ne(Session::getKind, SessionService.KIND_TEAM)
                        .groupBy(Session::getUserId))
                .stream().map(Session::getUserId).distinct().toList();
        int total = 0;
        for (String uid : uids) {
            int days = autoArchiveDaysOf(uid);
            if (days <= 0){ continue; }
            try {
                total += autoArchiveUser(uid, days);
            } catch (Exception e) {
                log.warn("[ARCHIVE] 自动归档单用户失败 uid={}: {}", uid, e.getMessage());
            }
        }
        return total;
    }

    /** 单用户的自动归档：返回归档数。 */
    private int autoArchiveUser(String uid, int days) {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(days);
        List<String> ids = sessionMapper.selectList(new LambdaQueryWrapper<Session>()
                        .select(Session::getId)
                        .eq(Session::getUserId, uid)
                        .eq(Session::getArchived, 0)
                        .eq(Session::getIsPinned, 0)
                        .eq(Session::getIsFavorite, 0)
                        .eq(Session::getKind, SessionService.KIND_CHAT)
                        .gt(Session::getMessageCount, 0)
                        .lt(Session::getUpdateTime, cutoff))
                .stream().map(Session::getId).toList();
        if (ids.isEmpty()){ return 0; }
        sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                .in(Session::getId, ids)
                .set(Session::getArchived, 1)
                .set(Session::getArchivedTime, LocalDateTime.now())
                .set(Session::getIsPinned, 0));
        log.info("[ARCHIVE] 自动归档 uid={} 会话 {} 条（{} 天未活跃）", uid, ids.size(), days);
        return ids.size();
    }

    /** 用户自动归档天数（个人偏好 c_ai_user 两列）：未开或天数不在白名单返回 0。 */
    private int autoArchiveDaysOf(String uid) {
        User u = userMapper.selectById(uid);
        return SessionArchivePreference.daysForSchedule(u);
    }
}
