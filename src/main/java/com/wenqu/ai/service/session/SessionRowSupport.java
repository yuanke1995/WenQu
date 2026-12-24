package com.wenqu.ai.service.session;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.agent.permission.PermissionPreset;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.util.RedisUtil;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.workspace.WorkspaceService;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话行读写支撑：创建、归属校验、空会话复用，以及模型覆盖/权限档位/停用标记等元数据写入
 * （从 {@link SessionService} 抽出）。
 *
 * <p>这一组操作都直接决定「会话行落在哪个用户、哪个工作区」，顺序与异常口径敏感：
 * 先校验归属再落库、工作区解析失败尽早暴露、并发新建用短锁避免双建。
 */
@Slf4j
final class SessionRowSupport {

    private static final String EMPTY_LOCK_PREFIX = "empty-lock:";
    private static final int EMPTY_LOCK_WAIT_ATTEMPTS = 40;
    private static final long EMPTY_LOCK_WAIT_MS = 25;

    /** 只有持有者能释放空会话锁（避免误删别人的锁） */
    private static final DefaultRedisScript<Long> RELEASE_OWNED = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final RedisUtil redisUtil;
    private final SessionMapper sessionMapper;
    private final MessageMapper messageMapper;
    private final ModelRegistryService modelRegistryService;
    private final WorkspaceService projectService;

    SessionRowSupport(RedisUtil redisUtil, SessionMapper sessionMapper, MessageMapper messageMapper,
                      ModelRegistryService modelRegistryService, WorkspaceService projectService) {
        this.redisUtil = redisUtil;
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
        this.modelRegistryService = modelRegistryService;
        this.projectService = projectService;
    }

    /**
     * 最近有会话的用户（沙盒热池预热用）：按最后会话时间倒序，去重。
     * 只读、失败返回空表；预热是优化，绝不拖累启动。
     */
    List<String> recentUserIds(int limit) {
        if (limit <= 0){ return List.of(); }
        try {
            List<Session> rows = sessionMapper.selectList(
                    new QueryWrapper<Session>()
                            .select("user_id")
                            .gt("create_time", LocalDateTime.now().minusDays(14))
                            .groupBy("user_id")
                            .last("ORDER BY MAX(create_time) DESC LIMIT " + limit));
            return rows.stream().map(Session::getUserId)
                    .filter(Objects::nonNull).filter(s -> !s.isBlank()).toList();
        } catch (Exception e) {
            log.warn("读取最近会话用户失败（跳过沙盒预热）: {}", e.toString());
            return List.of();
        }
    }

    String createSession(String userId, String kind) {
        return createSession(userId, kind, null, false);
    }

    String createSession(String userId, String kind, String workspaceId, boolean projectResolved) {
        String sessionId = UUID.randomUUID().toString().replace("-", "");
        try {
            Session session = new Session();
            session.setId(sessionId);
            session.setUserId(requireUser(userId));
            session.setKind(kind);
            session.setMessageCount(0);
            // 只有用户会话挂工作区：temp 是平台内部派出的一轮（子智能体分支、工作流子智能体节点），
            // 挂进工作区会让「工作区里的对话」混进用户看不见的系统轮次。
            // 工作区解析失败/无真实用户/显式不挂工作区 → workspaceId 留 null，问答链路照常（可空是一等状态）。
            if (!SessionService.KIND_TEMP.equals(kind)) {
                String resolved = projectResolved
                        ? workspaceId
                        : ((workspaceId != null && !workspaceId.isBlank())
                                ? workspaceId
                                : resolveTargetWorkspace(session.getUserId(), null));
                if (resolved != null && !resolved.isBlank()){ session.setWorkspaceId(resolved); }
            }
            sessionMapper.insert(session);
        } catch (Exception e) {
            log.warn("创建会话 MySQL 写入失败: {}", e.getMessage());
        }
        return sessionId;
    }

    /**
     * 解析本轮的目标工作区：显式传入 → 校验归属；未传 → 该用户的 conversation 工作区（快速对话）。
     *
     * @return 工作区 id；无真实用户身份/解析不出返回 null（问答照常，只是无归属）
     * @throws BizException 显式传了但工作区不存在或不属于本人
     */
    private String resolveTargetWorkspace(String uid, String workspaceId) {
        if (workspaceId != null && !workspaceId.isBlank()) {
            Workspace p = projectService.ownedOrNull(uid, workspaceId);
            if (p == null) {
                throw new BizException("工作区不存在或不属于你：" + workspaceId);
            }
            // 归档=收工：已归档的工作区不接新会话（老会话照常可看可聊，历史不冻结）
            if (Workspace.STATUS_ARCHIVED.equals(p.getStatus())) {
                throw new BizException("工作区已归档：恢复后才能在里面新建对话");
            }
            return p.getId();
        }
        Workspace conversation = projectService.ensureConversationWorkspace(uid);
        return conversation == null ? null : conversation.getId();
    }

    /**
     * 新建对话（可指定工作区）。
     * <p>内容与 {@link SessionService#createOrReuseEmptySession(String, String)} 相同：
     * 先复用当前用户已存在的空会话，没有才真正新建。
     */
    String createOrReuseEmptySession(String userId, String workspaceId) {
        final String uid = requireUser(userId);
        // 目标工作区在加锁之前解析：解析失败要尽早暴露，不要让用户等一个锁
        final String targetWorkspace = resolveTargetWorkspace(uid, workspaceId);
        final String lockKey = SessionCacheKeys.PREFIX + EMPTY_LOCK_PREFIX + uid;
        final String token = UUID.randomUUID().toString();
        final boolean locked = acquireEmptyLock(lockKey, token);
        try {
            Session empty = findEmptySession(uid);
            // 注意用 projectResolved=true：targetWorkspace 为 null 表示用户显式要一条「不挂工作区」的
            // 会话，不能再走 createSession 的旧口径把它兜底到 conversation 工作区（快速对话）。
            if (empty == null){ return createSession(uid, SessionService.KIND_CHAT, targetWorkspace, true); }
            // 空会话没有任何内容，改归属无副作用：用户在工作区 B 点「新建对话」就该拿到 B 的空会话；
            // 从顶部「新建对话」进来（targetWorkspace=null）时则要把它从旧工作区上摘下来——
            // 旧条件只处理非 null，会让空会话继续留在兜底容器。
            if (!Objects.equals(targetWorkspace, empty.getWorkspaceId())) {
                sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                        .eq(Session::getId, empty.getId())
                        .set(Session::getWorkspaceId, targetWorkspace));
            }
            // 领走之前洗一次：空行上存的模型是这条行上一辈子（或探针）留下的，这个新对话用户还没开始，
            // 留着就会让他第一问就收到一条「已清除你上次选的东西」。只洗不能用的——能用的那份是
            // 用户在开聊前主动选好的，必须原样带过去
            String stale = empty.getModel();
            if (stale != null && !stale.isBlank()
                    && !modelRegistryService.referenceUsability(stale, uid, null).usable()) {
                sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                        .eq(Session::getId, empty.getId())
                        .set(Session::getModel, null));
            }
            return empty.getId();
        } finally {
            if (locked) {
                releaseEmptyLock(lockKey, token);
            }
        }
    }

    /**
     * 抢占空会话复用锁：并发点击时有限等待持锁方写完再查，避免两边都扑空各建一个。
     * Redis 抖动不阻断建会话（退化为无锁查询）。
     */
    private boolean acquireEmptyLock(String lockKey, String token) {
        for (int i = 0; i < EMPTY_LOCK_WAIT_ATTEMPTS; i++) {
            try {
                if (redisUtil.setStringIfAbsent(lockKey, token, Duration.ofSeconds(5))){ return true; }
            } catch (Exception e) {
                log.warn("空会话复用加锁失败: {}", e.getMessage());
                return false;
            }
            try {
                Thread.sleep(EMPTY_LOCK_WAIT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        log.warn("空会话复用等待锁超时，按无锁继续: {}", lockKey);
        return false;
    }

    private void releaseEmptyLock(String lockKey, String token) {
        try {
            redisUtil.execute(RELEASE_OWNED, List.of(lockKey), token);
        } catch (Exception e) {
            log.warn("空会话复用锁释放失败: {}", e.getMessage());
        }
    }

    /** 取当前用户可复用的空会话（无消息、未置顶；取最近更新的那条）。 */
    private Session findEmptySession(String uid) {
        LambdaQueryWrapper<Session> q = new LambdaQueryWrapper<>();
        q.eq(Session::getUserId, uid)
                .eq(Session::getMessageCount, 0)
                .ne(Session::getKind, SessionService.KIND_TEMP)
                .ne(Session::getKind, SessionService.KIND_TEAM)
                .and(w -> w.isNull(Session::getIsPinned).or().ne(Session::getIsPinned, 1))
                .orderByDesc(Session::getUpdateTime)
                .last("LIMIT 1");
        List<Session> rows = sessionMapper.selectList(q);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 归属校验：会话不存在抛 404；存在但不属于该用户则抛 403。登录用户严格隔离，不存在共享会话池。
     *
     * @return 校验通过的会话实体
     */
    Session assertOwned(String sessionId, String userId) {
        Session session = sessionMapper.selectById(sessionId);
        if (session == null) {
            throw new BizException(404, "会话不存在或已被删除");
        }
        String owner = session.getUserId() == null || session.getUserId().isBlank()
                ? RequestUser.SYSTEM : session.getUserId();
        String uid = requireUser(userId);
        if (!owner.equals(uid)) {
            throw new BizException(403, "无权访问该会话");
        }
        return session;
    }

    Session sessionById(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        return sessionMapper.selectById(sessionId);
    }

    /**
     * 会话存在则必须归当前用户（他人会话 403），不存在则补建到当前用户名下。
     */
    String ensureOwnedOrCreate(String sessionId, String userId) {
        Session session = sessionMapper.selectById(sessionId);
        if (session != null) {
            String owner = session.getUserId() == null || session.getUserId().isBlank()
                    ? RequestUser.SYSTEM : session.getUserId();
            if (!owner.equals(requireUser(userId))) {
                throw new BizException(403, "无权访问该会话");
            }
            return sessionId;
        }
        return ensureSession(sessionId, userId);
    }

    /**
     * 确保指定 ID 的会话存在且归属当前用户（chat/分享/定时任务传入尚未落库的 sessionId 时补建）
     */
    String ensureSession(String sessionId, String userId) {
        Session session = new Session();
        session.setId(sessionId);
        session.setUserId(requireUser(userId));
        session.setMessageCount(0);
        // 补建的用户会话同样挂到 conversation 工作区（快速对话）——否则「老客户端直接带 sessionId 进来」
        // 这条路上的会话会永远没有归属，而它恰恰是最常见的入口（前端新建对话后立刻发问）
        Workspace project = projectService.ensureConversationWorkspace(session.getUserId());
        if (project != null){ session.setWorkspaceId(project.getId()); }
        try {
            sessionMapper.insert(session);
        } catch (Exception e) {
            // 并发下同 ID 重复插入等异常：仅记录，聊天流程继续（消息追加不依赖会话记录存在）
            log.warn("补建会话记录失败 (session={}): {}", sessionId, e.getMessage());
        }
        return sessionId;
    }

    /** 会话归属必须是真实登录用户；空值或 SYSTEM 一律按未登录拒绝（fail-loud）。 */
    private String requireUser(String userId) {
        return SessionUsers.require(userId);
    }

    /** 清除会话运行态缓存（保留 MySQL 数据）。 */
    void clearSession(String sessionId) {
        redisUtil.deleteObject(SessionCacheKeys.of(sessionId));
    }

    void updatePin(String sessionId, boolean pinned) {
        updateFlag(sessionId, pinned, Session::setIsPinned);
    }

    void updateFavorite(String sessionId, boolean favorite) {
        updateFlag(sessionId, favorite, Session::setIsFavorite);
    }

    /**
     * 重命名会话（标题去空白并限长 50 字）。
     */
    void renameSession(String sessionId, String title) {
        String t = title.trim();
        if (t.length() > 50){ t = t.substring(0, 50).trim(); }
        Session update = new Session();
        update.setId(sessionId);
        update.setTitle(t);
        sessionMapper.updateById(update);
    }

    /**
     * 通用布尔标志更新（置顶/收藏）
     */
    private void updateFlag(String sessionId, boolean flag, java.util.function.BiConsumer<Session, Integer> setter) {
        Session session = sessionMapper.selectById(sessionId);
        if (session == null) {
            throw new BizException("会话不存在");
        }
        Session update = new Session();
        update.setId(sessionId);
        setter.accept(update, flag ? 1 : 0);
        sessionMapper.updateById(update);
    }

    /**
     * 写入会话当前任务清单（整表覆盖，只留最新一份）。
     */
    void saveTodos(String sessionId, String todosJson) {
        try {
            Session s = new Session();
            s.setId(sessionId);
            s.setTodos(todosJson);
            sessionMapper.updateById(s);
        } catch (Exception e) {
            log.warn("[TODO] 任务清单落库失败: session={} {}", sessionId, e.getMessage());
        }
    }

    /** 读本会话当前任务清单（JSON 字符串；无清单返回 null）。 */
    String todosOf(String sessionId) {
        try {
            Session s = sessionMapper.selectById(sessionId);
            return s == null ? null : s.getTodos();
        } catch (Exception e) {
            log.warn("[TODO] 任务清单读取失败: session={} {}", sessionId, e.getMessage());
            return null;
        }
    }

    /**
     * 写回滚动历史摘要（历史压缩）：摘要文本 + 已覆盖的最大消息 sequence。
     * 用 UpdateWrapper 只改这两列，避免整行覆盖（并发轮次里其它列可能刚被更新）。
     */
    void updateHistorySummary(String sessionId, String summary, long untilSeq) {
        if (sessionId == null || sessionId.isBlank()){ return; }
        try {
            sessionMapper.update(null,
                    new LambdaUpdateWrapper<Session>()
                    .eq(Session::getId, sessionId)
                    .set(Session::getHistorySummary, summary)
                    .set(Session::getSummaryUntilSeq, untilSeq));
        } catch (Exception e) {
            log.warn("[CTX] 历史摘要写回失败 (session={}): {}", sessionId, e.getMessage());
        }
    }

    /**
     * 记下本轮实际作答的智能体（best-effort：写失败只影响列表回显，不影响这一轮回答）。
     */
    void recordTurnAgent(String sessionId, String agentId, String agentName) {
        if (sessionId == null || sessionId.isBlank() || agentId == null || agentId.isBlank()){ return; }
        try {
            sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                    .eq(Session::getId, sessionId)
                    .set(Session::getAgentId, agentId)
                    .set(Session::getAgentName, agentName == null ? "" : agentName));
        } catch (Exception e) {
            log.warn("记录本轮作答智能体失败 (session={}): {}", sessionId, e.getMessage());
        }
    }

    /**
     * 记下本轮实际生效的模型引用（best-effort：写失败只影响回显，不影响这一轮回答）。
     */
    void recordTurnModel(String sessionId, String modelRef) {
        if (sessionId == null || sessionId.isBlank() || modelRef == null || modelRef.isBlank()){ return; }
        try {
            sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                    .eq(Session::getId, sessionId)
                    .set(Session::getModel, modelRef));
        } catch (Exception e) {
            log.warn("记录本轮生效模型失败 (session={}): {}", sessionId, e.getMessage());
        }
    }

    /**
     * 会话级模型覆盖落库：model 空白 = 清除覆盖回到跟随个人默认；非空限长 190。
     * 归属校验由调用方（{@link SessionService}）先行完成。
     */
    void updateModel(String sessionId, String model) {
        String m = model == null ? "" : model.trim();
        if (m.length() > 190){ throw new BizException("模型引用过长"); }
        // 清除覆盖要显式 SET null：updateById 默认忽略 null 字段（置空清不掉，故显式 SET）
        sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                .eq(Session::getId, sessionId)
                .set(Session::getModel, m.isEmpty() ? null : m));
    }

    /**
     * 会话作答智能体落库（只在还没绑定时写）。
     */
    void pinAgentIfAbsent(String sessionId, String agentId) {
        if (sessionId == null || sessionId.isBlank() || agentId == null || agentId.isBlank()){ return; }
        sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                .eq(Session::getId, sessionId)
                .and(w -> w.isNull(Session::getAgentId).or().eq(Session::getAgentId, ""))
                .set(Session::getAgentId, agentId));
    }

    /**
     * 设置会话级权限档位。{@code code} 空或 {@code follow}/{@code default} = 清除覆盖，回到跟随智能体。
     * 归属校验由调用方先行完成。
     */
    /** 会话级知识库检索开关：null=清除（跟随智能体）；true/false=显式覆盖。 */
    Boolean setKnowledgeDisabled(String sessionId, Boolean disabled) {
        Integer v = disabled == null ? null : (disabled ? 1 : 0);
        sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                .eq(Session::getId, sessionId)
                .set(Session::getKnowledgeDisabled, v));
        return v == null ? null : v == 1;
    }

    String setPermissionPreset(String userId, String sessionId, String code) {
        String v = code == null ? "" : code.trim();
        if (v.isEmpty() || "follow".equalsIgnoreCase(v) || "default".equalsIgnoreCase(v)) {
            sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                    .eq(Session::getId, sessionId)
                    .set(Session::getPermissionPreset, null));
            return null;
        }
        PermissionPreset p = PermissionPreset.fromCode(v);
        if (p == null) {
            throw new BizException(400, "认不出的权限档位：" + v);
        }
        Session update = new Session();
        update.setId(sessionId);
        update.setPermissionPreset(p.code());
        sessionMapper.updateById(update);
        log.info("[SESSION] 权限档位已切换 uid={} sid={} preset={}", userId, sessionId, p.code());
        return p.code();
    }

    /**
     * 用户叫停且本轮什么都没产出时，把终止原因记在那一问上。
     */
    void markTurnStopped(String sessionId, String reason) {
        try {
            Message last = messageMapper.selectLastUserMessage(sessionId);
            if (last == null){ return; }
            if (messageMapper.countAssistantAfter(sessionId, last.getSequence()) > 0){ return; }
            messageMapper.updateEndReason(last.getId(), reason == null || reason.isBlank() ? "stopped" : reason);
        } catch (Exception e) {
            log.warn("[STOP] 标记本轮终止原因失败: session={} {}", sessionId, e.getMessage());
        }
    }

    /** 本人会话里仍钉着该供应商的模型覆盖条数（供应商管理界面「谁还在用」的那一项） */
    int countModelOverridesOf(String userId, String providerId) {
        if (providerId == null || providerId.isBlank()){ return 0; }
        return Math.toIntExact(sessionMapper.selectCount(new LambdaQueryWrapper<Session>()
                .eq(Session::getUserId, SessionUsers.require(userId))
                .likeRight(Session::getModel, providerId.trim() + "/")));
    }

    /**
     * 清除会话级模型覆盖中指向某个供应商的那些条（只动本人的会话）。
     *
     * @return 清掉的条数
     */
    int clearModelOverridesOf(String userId, String providerId) {
        int count = countModelOverridesOf(userId, providerId);
        if (count == 0){ return 0; }
        sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                .eq(Session::getUserId, SessionUsers.require(userId))
                .likeRight(Session::getModel, providerId.trim() + "/")
                .set(Session::getModel, null));
        return count;
    }

    /**
     * 会话覆盖 + 「这条会话还是不是空的」。
     */
    SessionService.SessionPin sessionPinOf(String sessionId) {
        try {
            Session s = sessionMapper.selectOne(new LambdaQueryWrapper<Session>()
                    .eq(Session::getId, sessionId)
                    .select(Session::getModel, Session::getMessageCount)
                    .last("LIMIT 1"));
            if (s == null){ return new SessionService.SessionPin("", true); }
            return new SessionService.SessionPin(s.getModel() == null ? "" : s.getModel(),
                    s.getMessageCount() == null || s.getMessageCount() <= 0);
        } catch (Exception e) {
            log.warn("读取会话模型覆盖失败 (session={}): {}", sessionId, e.getMessage());
            return new SessionService.SessionPin("", true);
        }
    }
}
