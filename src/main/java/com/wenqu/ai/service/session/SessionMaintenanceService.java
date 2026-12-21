package com.wenqu.ai.service.session;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.mapper.SessionShareMapper;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.model.SessionShare;
import com.wenqu.ai.service.agents.AgentShareService;
import com.wenqu.ai.service.mcp.McpServerService;
import com.wenqu.ai.util.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话的批量清理与回收（从 {@link SessionService} 抽出）。
 *
 * <p>三档口径必须分清，混了就会删错数据：
 * <ul>
 *   <li>{@link #purgeExpired} 硬删的是<b>已软删</b>的行（撤销窗口到期）；</li>
 *   <li>{@link #purgeStaleVisitorSessions} 软删的是<b>仍活跃</b>的访客行，判据是最后活跃时间；</li>
 *   <li>{@link #clearAll} 是用户主动「清空我的会话」，软删本人全部会话。</li>
 * </ul>
 *
 * <p>拆出来的理由：这一族全是周期任务驱动的批处理，和问答主链路没有交集；留在服务类里会让人
 * 以为清理逻辑与正常读写共享同一套失败处理口径（实际不是：清理一律 best-effort）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionMaintenanceService {

    private final SessionMapper sessionMapper;
    private final MessageMapper messageMapper;
    private final SessionShareMapper sessionShareMapper;
    private final RedisUtil redisUtil;
    private final TransactionTemplate transactionTemplate;

    /** 游客会话回收的单批量与轮次上限（一轮最多 2000 条，跑不完下次接着跑） */
    private static final int VISITOR_SWEEP_BATCH = 200;
    private static final int VISITOR_SWEEP_ROUNDS = 10;

    /**
     * 清除某访客在某个智能体下的全部会话（分享页「清除我的对话记录」），含还没说过话的空会话。
     * <p>
     * 待删范围只在 SQL 里按 (user_id, agent_id) 圈定，<b>不接受调用方传入会话 ID 列表</b>：
     * 游客身份是客户端自报的（visitorId 存 localStorage），能圈定的范围必须严格等于
     * "这个访客在这个智能体名下的"，否则一次请求就能捎带上别人的会话。
     * 逐条走 {@link #deleteSession} 是为了复用它已经做的两件事：停用该会话对外的分享、清 Redis 里的消息缓存。
     *
     * @return 删除的会话数
     */
    public int deleteSessionsOfVisitor(String userId, String agentId) {
        if (agentId == null || agentId.isBlank()){ return 0; }
        final String uid = SessionUsers.require(userId);
        LambdaQueryWrapper<Session> q = new LambdaQueryWrapper<>();
        q.select(Session::getId)
                .eq(Session::getUserId, uid)
                .eq(Session::getAgentId, agentId);
        List<String> ids = sessionMapper.selectList(q).stream().map(Session::getId).toList();
        int ok = 0;
        for (String id : ids) {
            try {
                deleteSession(id);
                ok++;
            } catch (Exception e) {
                log.warn("[SHARE] 游客清除会话失败 session={}: {}", id, e.getMessage());
            }
        }
        return ok;
    }

    /**
     * 软删除会话（MySQL 逻辑删除会话+消息 + Redis 清理）。归属校验由调用方做。
     */
    public void deleteSession(String sessionId) {
        // 停用对外分享：分享表与会话表之间没有外键级联，不主动停就会留下一条 enabled=1 的
        // 悬空记录——token 仍有效、列表标"生效中"，访客打开却是空页（消息已随会话软删）。
        // best-effort：清理失败只记日志，不能让"删除会话"这个用户主意图失败。
        try {
            sessionShareMapper.update(null, new LambdaUpdateWrapper<SessionShare>()
                    .eq(SessionShare::getSessionId, sessionId)
                    .eq(SessionShare::getEnabled, 1)
                    .set(SessionShare::getEnabled, 0));
        } catch (Exception e) {
            log.warn("删除会话时停用分享失败 session={}: {}", sessionId, e.getMessage());
        }
        try {
            transactionTemplate.executeWithoutResult(status -> {
                sessionMapper.deleteById(sessionId);
                // 同步软删除该会话下的所有消息
                LambdaUpdateWrapper<Message> wrapper = new LambdaUpdateWrapper<>();
                wrapper.set(Message::getDeleted, 1)
                        .eq(Message::getSessionId, sessionId);
                messageMapper.update(null, wrapper);
            });
        } catch (Exception e) {
            log.error("[ALERT][SESSION] 删除会话 MySQL 操作失败 session={}", sessionId, e);
            throw new BizException(503, "删除会话失败，请稍后重试");
        }
        try {
            redisUtil.deleteObject(SessionCacheKeys.of(sessionId));
        } catch (Exception e) {
            log.warn("删除会话 Redis 清理失败: {}", e.getMessage());
        }
    }

    /**
     * 清空当前用户的会话（MySQL 软删 + Redis 清理）
     */
    public void clearAll(String userId) {
        String uid = SessionUsers.require(userId);
        try {
            // 先取该用户名下的会话 ID（Redis 按 sessionId 清理需要）
            List<Session> own = sessionMapper.selectList(new LambdaQueryWrapper<Session>()
                    .eq(Session::getUserId, uid));
            List<String> ownIds = own.stream().map(Session::getId).toList();
            // 逻辑删除该用户的会话与其下所有消息
            if (!ownIds.isEmpty()) {
                messageMapper.delete(new LambdaQueryWrapper<Message>()
                        .in(Message::getSessionId, ownIds));
            }
            sessionMapper.delete(new LambdaQueryWrapper<Session>()
                    .eq(Session::getUserId, uid));
            // 清理该用户的 Redis 会话 key
            if (!ownIds.isEmpty()) {
                Set<String> keys = ownIds.stream().map(SessionCacheKeys::of).collect(Collectors.toSet());
                redisUtil.deleteObject(keys);
            }
        } catch (Exception e) {
            log.warn("清空会话 MySQL 操作失败: {}", e.getMessage());
        }
    }

    /**
     * 过期数据清理（ScheduleCenter 周期触发）：物理清除逻辑删除标记且超过保留期的会话与消息，
     * 以及**已停用**且超期的分享记录。保留期即"撤销删除"窗口——物理清除后撤销必然返回 0
     * （前端提示已过撤销期）。幂等可并发（多副本各自触发互不冲突）；单类失败仅告警，另一类继续。
     *
     * @param retentionDays 保留天数（&lt;=0 表示停用）
     * @return 清理统计 {sessions, messages, shares}，供日志与观测
     */
    public Map<String, Object> purgeExpired(int retentionDays) {
        Map<String, Object> stat = new HashMap<>();
        if (retentionDays <= 0){ return stat; }
        LocalDateTime cutoff = LocalDateTime.now().minusDays(retentionDays);
        try {
            stat.put("sessions", sessionMapper.purgeDeletedOlderThan(cutoff));
        } catch (Exception e) {
            log.warn("[CLEANUP] 过期会话物理清理失败: {}", e.getMessage());
        }
        try {
            stat.put("messages", messageMapper.purgeDeletedOlderThan(cutoff));
        } catch (Exception e) {
            log.warn("[CLEANUP] 过期消息物理清理失败: {}", e.getMessage());
        }
        // 已停用的分享记录：与消息同保留期清掉。停用 = 用户关闭了这件事，
        // 不清就会永久留存（链接凭据虽然失效了，但"谁在何时分享过什么"的档案会一直留着），
        // 分享管理面板也会被早已失效的记录越撑越长。生效中的（enabled=1）绝不在此列。
        try {
            stat.put("shares", sessionShareMapper.purgeDisabledOlderThan(cutoff));
        } catch (Exception e) {
            log.warn("[CLEANUP] 过期分享记录清理失败: {}", e.getMessage());
        }
        report(stat, retentionDays, cutoff);
        return stat;
    }

    /** 有清理量才记一条 info：周期任务每轮都跑，零清理时不该刷日志。 */
    private void report(Map<String, Object> stat, int retentionDays, LocalDateTime cutoff) {
        int sessions = ((Number) stat.getOrDefault("sessions", 0)).intValue();
        int messages = ((Number) stat.getOrDefault("messages", 0)).intValue();
        int shares = ((Number) stat.getOrDefault("shares", 0)).intValue();
        if (sessions > 0 || messages > 0 || shares > 0) {
            log.info("[CLEANUP] 过期数据清理完成：会话 {} 条、消息 {} 条、已停用分享 {} 条"
                    + "（保留 {} 天，截止 {}）", sessions, messages, shares, retentionDays, cutoff);
        }
    }

    /**
     * 游客会话闲置回收（与 {@link #purgeExpired} 挂在同一个周期任务上）：
     * 把闲置超过 idleDays 的分享页/MCP 访客会话连同消息一起软删。
     * <p>
     * 为什么单独一条口径：这类会话<b>没有人能去删它</b>——访客侧刚有"清除我的对话记录"，
     * 但访客不会每次都去点（尤其公用电脑上的临时一问），发布者侧也不看这些会话。
     * 不回收就是只增不减；而它们存的是"以发布者身份检索到的内容"，留得越久，
     * 一条被转发出去的链接能被翻出的历史信息越多。
     * <p>
     * 与 {@link #purgeExpired} 的区别必须分清：那边硬删的是**已软删**的行（撤销窗口到期），
     * 这里软删的是**仍活跃**的行，判据是会话的最后活跃时间（update_time）。
     * uid 前缀严格限定访客池，真实用户的会话一条都不碰；软删后仍走 purgeExpired 的保留期，
     * 也就是说访客会话被回收后还有 {@code cleanup.recordRetentionDays} 天可以被捞回来。
     *
     * @param idleDays 闲置天数（&lt;=0 表示停用该回收）
     * @return 回收的会话数
     */
    public int purgeStaleVisitorSessions(int idleDays) {
        if (idleDays <= 0){ return 0; }
        LocalDateTime cutoff = LocalDateTime.now().minusDays(idleDays);
        int total = 0;
        for (int round = 0; round < VISITOR_SWEEP_ROUNDS; round++) {
            List<String> ids = nextVisitorBatch(cutoff);
            if (ids.isEmpty()){ break; }
            if (!softDeleteBatch(ids)){ break; }
            clearCache(ids);
            total += ids.size();
            if (ids.size() < VISITOR_SWEEP_BATCH){ break; }
        }
        if (total > 0) {
            log.info("[CLEANUP] 游客会话闲置回收 {} 段（闲置超过 {} 天，截止 {}）", total, idleDays, cutoff);
        }
        return total;
    }

    /** 一批待回收的访客会话 id（最久未活跃优先）。 */
    private List<String> nextVisitorBatch(LocalDateTime cutoff) {
        LambdaQueryWrapper<Session> q = new LambdaQueryWrapper<>();
        q.select(Session::getId)
                .lt(Session::getUpdateTime, cutoff)
                .and(w -> w.likeRight(Session::getUserId, AgentShareService.VISITOR_UID_PREFIX)
                        .or().likeRight(Session::getUserId, McpServerService.MCP_VISITOR_UID_PREFIX))
                .orderByAsc(Session::getUpdateTime)
                // batch 是本类的常量，无注入面
                .last("LIMIT " + VISITOR_SWEEP_BATCH);
        return sessionMapper.selectList(q).stream().map(Session::getId).toList();
    }

    /** 软删一批会话及其消息；失败返回 false（本轮收工，下次周期再接着跑）。 */
    private boolean softDeleteBatch(List<String> ids) {
        try {
            // @TableLogic 下 delete(wrapper) 即软删；先消息后会话，中途失败最多留下"列表看不到的孤儿消息"
            messageMapper.delete(new LambdaQueryWrapper<Message>().in(Message::getSessionId, ids));
            sessionMapper.delete(new LambdaQueryWrapper<Session>().in(Session::getId, ids));
            return true;
        } catch (Exception e) {
            log.warn("[CLEANUP] 游客会话回收失败（本批 {} 条）: {}", ids.size(), e.getMessage());
            return false;
        }
    }

    private void clearCache(List<String> ids) {
        try {
            redisUtil.deleteObject(ids.stream().map(SessionCacheKeys::of).toList());
        } catch (Exception e) {
            log.warn("[CLEANUP] 游客会话 Redis 缓存清理失败: {}", e.getMessage());
        }
    }
}
