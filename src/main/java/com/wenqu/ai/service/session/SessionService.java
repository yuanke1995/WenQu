package com.wenqu.ai.service.session;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.dto.SessionInfo;
import com.wenqu.ai.dto.SessionPage;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.Project;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.chat.MessageWrite;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.project.ProjectService;
import com.wenqu.ai.util.RedisUtil;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.session.SessionWorkspaceVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话管理。
 *
 * <p><b>MySQL 是消息的唯一事实源</b>：写入只走 MySQL，失败重试一次后 fail-loud；
 * 不再写 Redis 消息副本，也没有读侧合并/补写。Redis 只承载会话运行态、空会话锁等可丢缓存。
 * 删除：MySQL 软删除 + 清理遗留 Redis 键。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionService {


    public long messagePersistFailures() {
        return messageWriter.messagePersistFailures();
    }

    /** 会话种类：用户发起的对话（默认值，进会话列表） */
    public static final String KIND_CHAT = "chat";
    /**
     * 会话种类：平台内部临时会话——派遣出去的子轮（框架的 agent_spawn 驱使）与工作流的子智能体节点
     * 各要跑一整轮问答，需要一个独立 sessionId 来占轮次互斥锁、落消息、当沙盒目录名。
     * <p>它跑在<b>真实用户</b>名下（分支要按调用者的权限检索、产物随后收养进父会话），所以
     * 它现在会保留到父轮收尾（同一轮的续问要复用上下文与审批放行），不再是"跑完即删"；
     * 只靠删除时机挡不住用户看见它：任何一次列表刷新（切页回聊天页、搜索、置顶/删除别的会话）
     * 都可能把「用户想开发一个智能报表系统…」这种内部提问当成一个新会话抬进侧栏。
     * 故显式打标，用户侧的查询一律排除。
     */
    public static final String KIND_TEMP = "temp";

    /**
     * 会话种类：智能体团队的持久成员会话。与 {@link #KIND_TEMP} 不同，它<b>跑完不删</b>，
     * 可被后续 `team_send` 唤醒、可冷恢复；同样挂在真实用户名下，所以也要显式排除出用户会话列表。
     * 一棵团队树的成员通过 `root_session_id` / `parent_session_id` 归集，只在团队面板呈现。
     */
    public static final String KIND_TEAM = "team";

    /**
     * 会话列表的「不属于任何真实工作区」过滤占位符。
     *
     * <p>与 {@link ArtifactService#UNASSIGNED_PROJECT}（{@code __unassigned__}，仅
     * {@code project_id IS NULL}）不同：兜底容器（implicit 容器）是后端的兜底容器，
     * 前端侧栏不把它当成一个「工作区」展示，它的会话要和真正没挂工作区的存量会话一起收进
     * 顶部「会话」。故这里额外并入该用户 implicit 容器的 id，而不是改
     * {@code __unassigned__} 的语义——产物页仍需要「真没挂工作区」那一档。
     */
    public static final String NO_SPACE_PROJECT = "__nospace__";

    /**
     * 「显式不挂工作区」占位符（{@code /session/new?projectId=__none__}）。
     *
     * <p>与「不传 projectId」区分开：不传仍按默认口径落 implicit 兜底容器；
     * 显式传这个值才创建 {@code project_id=NULL} 的会话。侧栏顶部「新建对话」用它，
     * 这样「对话」才真正不属于任何工作区，而不是悄悄挂到兜底容器。
     */
    public static final String NO_PROJECT = "__none__";

    private final RedisUtil redisUtil;
    private final SessionMapper sessionMapper;
    private final MessageMapper messageMapper;
    /** 会话级模型覆盖的可用的判定（这一列存的是一个模型引用，存进去之后供应商可能被停用、模型可能被移除） */
    private final ModelRegistryService modelRegistryService;
    /** 工作区容器：新建会话时挂到该用户的 implicit 兜底容器（不建工作区也能问，只是产物无归属） */
    private final ProjectService projectService;
    /** 会话历史只读出口（消息实体 → 前端展示 Map、三种历史查询） */
    private final SessionHistoryReader historyReader;
    /** 会话列表查询与列表项组装（只读协作者） */
    private final SessionListQuery listQuery;
    /** 消息写入（事务内锁行串行化，fail-loud） */
    private final SessionMessageWriter messageWriter;
    /** 团队/委派分支的会话行维护（团队列与成员快照） */
    private final SessionTeamService teamService;
    /** 消息分支/版本与单条消息维护（快照—软删—恢复顺序敏感逻辑） */
    private final SessionBranchService branchService;
    /** 批量清理与游客回收（周期任务驱动的 best-effort 批处理） */
    private final SessionMaintenanceService maintenanceService;
    /** 会话的工作区归属视图与迁移 */
    private final SessionWorkspaceView workspaceView;

    /**
     * 最近有会话的用户（沙盒热池预热用）：按最后会话时间倒序，去重。
     * 只读、失败返回空表；预热是优化，绝不拖累启动。
     */
    public List<String> recentUserIds(int limit) {
        if (limit <= 0){ return List.of(); }
        try {
            List<Session> rows = sessionMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Session>()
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

    /**
     * 创建新会话（MySQL + Redis）
     *
     * @param userId 归属用户（必须是真实登录用户；空值或 SYSTEM 直接 401）
     */
    public String createSession(String userId) {
        return createSession(userId, KIND_CHAT);
    }

    /**
     * 建一条平台内部临时会话（子智能体分支 / 工作流子智能体节点）：跑完即删，且<b>从建出来那一刻
     * 就不进会话列表</b>——归属仍是真实用户（权限与产物收养要靠它），所以只能靠种类标记区分。
     * 见 {@link #KIND_TEMP}。
     */
    public String createTempSession(String userId) {
        return createSession(userId, KIND_TEMP);
    }

    // ==================== 团队 / 委派分支（委托 SessionTeamService） ====================

    public String createTeamSession(String userId, String rootSessionId, String parentSessionId,
                                    String memberName, String agentId) {
        return teamService.createTeamSession(rootSessionId, parentSessionId, memberName, agentId,
                () -> createSession(userId, KIND_TEAM));
    }

    public void setTeamEnabled(String userId, String sessionId, boolean enabled) {
        assertOwned(sessionId, userId);
        teamService.setTeamEnabled(sessionId, enabled);
    }

    public boolean isTeamEnabled(String sessionId) {
        return teamService.isTeamEnabled(sessionId);
    }

    public String parentBriefOf(String parentSessionId, int maxChars) {
        return teamService.parentBriefOf(parentSessionId, maxChars);
    }

    public List<Session> listTeamMembers(String rootSessionId) {
        return teamService.listTeamMembers(rootSessionId);
    }

    public Session findTeamMember(String rootSessionId, String nameOrId) {
        return teamService.findTeamMember(rootSessionId, nameOrId);
    }

    public void updateMemberState(String memberSessionId, String state) {
        teamService.updateMemberState(memberSessionId, state);
    }

    public void bindBranchLineage(String childSessionId, String parentSessionId, String rootSessionId) {
        teamService.bindBranchLineage(childSessionId, parentSessionId, rootSessionId);
    }

    public void updateMemberAgent(String memberSessionId, String agentId) {
        teamService.updateMemberAgent(memberSessionId, agentId);
    }

    public long lastReadEventId(String memberSessionId) {
        return teamService.lastReadEventId(memberSessionId);
    }

    public void advanceReadCursor(String memberSessionId, long eventId) {
        teamService.advanceReadCursor(memberSessionId, eventId);
    }

    private String createSession(String userId, String kind) {
        return createSession(userId, kind, null);
    }

    private String createSession(String userId, String kind, String projectId) {
        // 旧口径：projectId 为空 ⇒ 再去解析 implicit 兜底容器
        return createSession(userId, kind, projectId, false);
    }

    /**
     * @param projectResolved true = projectId 已经是「解析后的最终归属」（null 表示显式不挂工作区），
     *                        不再兜底到 implicit 兜底容器；{@code createOrReuseEmptySession} 走这条
     */
    private String createSession(String userId, String kind, String projectId, boolean projectResolved) {
        String sessionId = UUID.randomUUID().toString().replace("-", "");
        try {
            Session session = new Session();
            session.setId(sessionId);
            session.setUserId(requireUser(userId));
            session.setKind(kind);
            session.setMessageCount(0);
            // 只有用户会话挂工作区：temp 是平台内部派出的一轮（子智能体分支、工作流子智能体节点），
            // 挂进工作区会让「工作区里的对话」混进用户看不见的系统轮次。
            // 工作区解析失败/无真实用户/显式不挂工作区 → projectId 留 null，问答链路照常（可空是一等状态）。
            if (!KIND_TEMP.equals(kind)) {
                String resolved = projectResolved
                        ? projectId
                        : ((projectId != null && !projectId.isBlank())
                                ? projectId
                                : resolveTargetProject(session.getUserId(), null));
                if (resolved != null && !resolved.isBlank()){ session.setProjectId(resolved); }
            }
            sessionMapper.insert(session);
        } catch (Exception e) {
            log.warn("创建会话 MySQL 写入失败: {}", e.getMessage());
        }
        return sessionId;
    }

    /**
     * 解析本轮的目标工作区：显式传入 → 校验归属；未传 → 该用户的 implicit 兜底容器。
     *
     * @return 工作区 id；无真实用户身份/解析不出返回 null（问答照常，只是无归属）
     * @throws com.wenqu.ai.common.BizException 显式传了但工作区不存在或不属于本人
     */
    private String resolveTargetProject(String uid, String projectId) {
        // 显式「不挂工作区」：不再兜底到 implicit 兜底容器
        if (NO_PROJECT.equals(projectId)){ return null; }
        if (projectId != null && !projectId.isBlank()) {
            Project p = projectService.ownedOrNull(uid, projectId);
            if (p == null) {
                throw new com.wenqu.ai.common.BizException("工作区不存在或不属于你：" + projectId);
            }
            // 归档=收工：已归档的工作区不接新会话（老会话照常可看可聊，历史不冻结）
            if (Project.STATUS_ARCHIVED.equals(p.getStatus())) {
                throw new com.wenqu.ai.common.BizException("工作区已归档：恢复后才能在里面新建对话");
            }
            return p.getId();
        }
        Project implicit = projectService.ensureImplicit(uid);
        return implicit == null ? null : implicit.getId();
    }


    /**
     * 「新建对话」入口：先复用当前用户已存在的空会话（无消息、未绑定智能体、未置顶），没有才真正新建。
     * <p>
     * 空会话不再新增（前端侧栏本就隐藏空会话，堆积的空会话不出现在界面上，只会在游标分页里
     * 挤占真实会话的名额——首屏 20 条里大半是空会话时，侧栏首屏看起来就只剩几条）。
     * <b>注意「恒定为 1」只对新增这一侧成立</b>：表里已有的空会话仍在，
     * 会被新对话逐条领走，所以领走时要顺手洗掉其上已失效的模型（见下方复用处）。
     * 复用条件与前端 useChatEngine 的本地复用口径一致：未绑定智能体的空会话才复用（已绑定的带着
     * 自己的绑定，复用会让「切换智能体」看起来没生效）。定时任务 / 工作流 / MCP 建会话走
     * createSession，不参与复用——它们的会话有各自语义，不该占用用户待用的空会话。
     * <p>
     * 并发：两次「新建对话」同时进来会各自查不到空会话、各建一个，故按用户加短锁；
     * 抢不到锁时稍等再查一次（持锁方已落库即可命中复用）。
     */
    public String createOrReuseEmptySession(String userId) {
        return createOrReuseEmptySession(userId, null);
    }

    /**
     * 新建对话（可指定工作区）。
     *
     * @param projectId 目标工作区；空/null = 兜底容器；{@code "__none__"} = 显式不挂工作区。
     *                  传了具体工作区就必须是本人的工作区（否则 BizException，不做静默回落——
     *                  把用户明确选的工作区悄悄换掉，比拒绝更难排查）
     */
    public String createOrReuseEmptySession(String userId, String projectId) {
        final String uid = requireUser(userId);
        // 目标工作区在加锁之前解析：解析失败要尽早暴露，不要让用户等一个锁
        final String targetProject = resolveTargetProject(uid, projectId);
        final String lockKey = SessionCacheKeys.PREFIX + "empty-lock:" + uid;
        Boolean locked = null;
        try {
            locked = redisUtil.setCacheObjectIfAbsent(lockKey, "1", Duration.ofSeconds(5));
            if (!Boolean.TRUE.equals(locked)) {
                // 并发点击：等持锁方写完再查，避免两边都扑空各建一个
                Thread.sleep(150);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            // 加锁失败不阻断建会话（Redis 抖动不该让「新建对话」失败），退化为无锁查询
            log.warn("空会话复用加锁失败: {}", e.getMessage());
        }
        try {
            Session empty = findEmptySession(uid);
            // 注意用 projectResolved=true：targetProject 为 null 表示用户显式要一条「不挂工作区」的
            // 会话，不能再走 createSession 的旧口径把它兜底到 implicit 兜底容器。
            if (empty == null){ return createSession(uid, KIND_CHAT, targetProject, true); }
            // 空会话没有任何内容，改归属无副作用：用户在工作区 B 点「新建对话」就该拿到 B 的空会话；
            // 从顶部「新建对话」进来（targetProject=null）时则要把它从旧工作区上摘下来——
            // 旧条件只处理非 null，会让空会话继续留在兜底容器。
            if (!Objects.equals(targetProject, empty.getProjectId())) {
                sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                        .eq(Session::getId, empty.getId())
                        .set(Session::getProjectId, targetProject));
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
            if (Boolean.TRUE.equals(locked)) {
                try {
                    redisUtil.deleteObject(lockKey);
                } catch (Exception e) {
                    log.warn("空会话复用锁释放失败: {}", e.getMessage());
                }
            }
        }
    }

    /** 取当前用户可复用的空会话（无消息、未置顶；取最近更新的那条）。
     *  <p>不再看 agent_id：那一列已从"会话锁定的智能体"变成"最近一次作答的智能体"，
     *  一个还没发过消息的会话本来就没有作答方，用它当"不可复用"的判据并不成立。
     *  <p>内部临时会话要排除：它从建出来到首条消息落库之间正是"无消息"的空档，被复用成用户的
     *  新对话就等于把一条分支会话交到人手上——分支跑完随手一删，用户这一轮就写进了已删会话。 */
    private Session findEmptySession(String uid) {
        LambdaQueryWrapper<Session> q = new LambdaQueryWrapper<>();
        q.eq(Session::getUserId, uid)
                .eq(Session::getMessageCount, 0)
                .ne(Session::getKind, KIND_TEMP)
                .ne(Session::getKind, KIND_TEAM)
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
    public Session assertOwned(String sessionId, String userId) {
        Session session = sessionMapper.selectById(sessionId);
        if (session == null) {
            throw new com.wenqu.ai.common.BizException(404, "会话不存在或已被删除");
        }
        String owner = session.getUserId() == null || session.getUserId().isBlank()
                ? RequestUser.SYSTEM : session.getUserId();
        String uid = requireUser(userId);
        if (!owner.equals(uid)) {
            throw new com.wenqu.ai.common.BizException(403, "无权访问该会话");
        }
        return session;
    }

    /** 按 id 取会话（**不做归属校验**，调用方负责）：会话只读分享页按 token 取标题用 */
    public Session sessionById(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        return sessionMapper.selectById(sessionId);
    }

    /** 会话归属必须是真实登录用户；空值或 SYSTEM 一律按未登录拒绝（fail-loud）。 */
    private String requireUser(String userId) {
        return SessionUsers.require(userId);
    }

    /**
     * 会话存在则必须归当前用户（他人会话 403），不存在则补建到当前用户名下。
     * 用于「用户直接传一个 sessionId 进来」的入口（如 /chat/deep）：不能先补建再静默失败，
     * 否则别人的 sessionId 会被当成自己的目标会话继续写。
     */
    public String ensureOwnedOrCreate(String sessionId, String userId) {
        Session session = sessionMapper.selectById(sessionId);
        if (session != null) {
            String owner = session.getUserId() == null || session.getUserId().isBlank()
                    ? RequestUser.SYSTEM : session.getUserId();
            if (!owner.equals(requireUser(userId))) {
                throw new com.wenqu.ai.common.BizException(403, "无权访问该会话");
            }
            return sessionId;
        }
        return ensureSession(sessionId, userId);
    }

    /**
     * 确保指定 ID 的会话存在且归属当前用户（chat/分享/定时任务传入尚未落库的 sessionId 时补建）
     *
     * @return 校验/补建后的会话 ID
     */
    public String ensureSession(String sessionId, String userId) {
        Session session = new Session();
        session.setId(sessionId);
        session.setUserId(requireUser(userId));
        session.setMessageCount(0);
        // 补建的用户会话同样挂到 implicit 兜底容器——否则「老客户端直接带 sessionId 进来」
        // 这条路上的会话会永远没有归属，而它恰恰是最常见的入口（前端新建对话后立刻发问）
        Project project = projectService.ensureImplicit(session.getUserId());
        if (project != null){ session.setProjectId(project.getId()); }
        try {
            sessionMapper.insert(session);
        } catch (Exception e) {
            // 并发下同 ID 重复插入等异常：仅记录，聊天流程继续（消息追加不依赖会话记录存在）
            log.warn("补建会话记录失败 (session={}): {}", sessionId, e.getMessage());
        }
        return sessionId;
    }

    /**
     * 查询会话列表（游标分页版；仅当前用户；支持关键词搜索）。
     * <p>
     * 排序口径：置顶优先、其余按更新时间倒序（id 兜底同刻排序）。分页设计：
     * <ul>
     *   <li>置顶会话数量由用户行为天然有界（个人手动置顶），首页整表返回、不参与游标；</li>
     *   <li>非置顶会话按 (update_time, id) 复合值游标翻页：cursor = Base64url("epochMillis|会话ID")。
     *       值比较式（非偏移量），翻页间隙发生增删也不会漏页/重页；</li>
     *   <li>groupCounts 返回与前端分组口径完全一致的各桶总数（置顶/今天/7天内/更早，仅统计有消息的会话），
     *       侧栏组头展示全量数字，不随列表递增加载漂移；桶界按服务器本地时区计算（自部署场景服务器与用户同时区）。</li>
     * </ul>
     * 异常不做静默吞并：查询失败直接向上抛（前端展示错误），避免"DB 故障伪装成空列表"。
     *
     * @param keyword 可选，按标题或消息内容模糊匹配；空/空白返回全量
     * @param cursor  分页游标（首页传 null/空白；后续页传上一页返回的 nextCursor）
     * @param size    每页条数（1~100，服务端强制收敛）
     */
    public SessionPage listSessions(String userId, String keyword, String cursor, int size) {
        return listSessions(userId, keyword, cursor, size, null);
    }








    // ---------- 游标编解码：Base64url("epochMillis|会话ID")，解码失败一律 400（fail-loud，不给静默重启翻页） ----------





    /**
     * 置顶/取消置顶会话（校验归属）
     */
    public void updatePin(String userId, String sessionId, boolean pinned) {
        assertOwned(sessionId, userId);
        updateFlag(sessionId, pinned, "is_pinned", Session::setIsPinned);
    }

    /**
     * 收藏/取消收藏会话（校验归属）
     */
    public void updateFavorite(String userId, String sessionId, boolean favorite) {
        assertOwned(sessionId, userId);
        updateFlag(sessionId, favorite, "is_favorite", Session::setIsFavorite);
    }

    /**
     * 重命名会话（校验归属；标题去空白并限长 50 字）
     */
    public void renameSession(String userId, String sessionId, String title) {
        assertOwned(sessionId, userId);
        String t = title.trim();
        if (t.length() > 50){ t = t.substring(0, 50).trim(); }
        Session update = new Session();
        update.setId(sessionId);
        update.setTitle(t);
        sessionMapper.updateById(update);
    }

    /**
     * 设置会话级权限档位（校验归属）。{@code code} 空或 {@code follow} = 清除覆盖，回到跟随智能体。
     *
     * <p>档位码的合法性在这里校：写进库再发现认不出，问答侧只能回落到更低的档位，
     * 用户看到的「已切到完全权限」就成了一句假话。
     *
     * <p><b>会话级档位对显式工作区与隐式会话都生效</b>：隐式会话也有工作区后端（本机执行器目录；
     * 离线时是云端沙盒），不再存在「没有目录所以没法执行」的会话。目录尚未落库时也允许先存——
     * 下一轮解析出目录后按这个档位执行，不出现「选了却报错」。
     * 清除（follow）永远不拦：给库里残值留一条出路。
     */
    public String setPermissionPreset(String userId, String sessionId, String code) {
        assertOwned(sessionId, userId);
        String v = code == null ? "" : code.trim();
        if (v.isEmpty() || "follow".equalsIgnoreCase(v) || "default".equalsIgnoreCase(v)) {
            sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                    .eq(Session::getId, sessionId)
                    .set(Session::getPermissionPreset, null));
            return null;
        }
        com.wenqu.ai.agent.permission.PermissionPreset p =
                com.wenqu.ai.agent.permission.PermissionPreset.fromCode(v);
        if (p == null) {
            throw new com.wenqu.ai.common.BizException(400, "认不出的权限档位：" + v);
        }
        Session update = new Session();
        update.setId(sessionId);
        update.setPermissionPreset(p.code());
        sessionMapper.updateById(update);
        log.info("[SESSION] 权限档位已切换 uid={} sid={} preset={}", userId, sessionId, p.code());
        return p.code();
    }

    /** 这条会话是不是挂在一个<b>真</b>工作区下：没挂 / 工作区已删 / implicit 兜底容器（侧栏「会话」）都不算。 */
    private boolean inRealWorkspace(Session s) {
        if (s == null || s.getProjectId() == null || s.getProjectId().isBlank()){ return false; }
        Project p = projectService.byId(s.getProjectId());
        return p != null && !Project.SELECTION_IMPLICIT.equals(p.getSelectionStatus());
    }

    /**
     * 会话当前选的档位码（系统侧读取，不校验归属；null=没选过）。
     *
     * <p>显式工作区与隐式会话一律认库里的值：隐式会话也有工作区后端（本机执行器目录；
     * 离线时是云端沙盒），档位在这些会话上有真实的执行对象。
     */
    public String permissionPresetOf(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        try {
            Session s = sessionMapper.selectById(sessionId);
            return s == null ? null : s.getPermissionPreset();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 会话标题（系统侧读取，不校验归属）：工作区轮次守卫用它把「谁在跑」说成
     * 「会话『XX』的一轮对话」。查不到/没标题返回 {@code null}，由调用方退回泛称——
     * 不编名字（与 {@code workspaceOfSession} 同一口径）。
     */
    public String titleOf(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        try {
            Session s = sessionMapper.selectById(sessionId);
            String t = s == null ? null : s.getTitle();
            return t == null || t.isBlank() ? null : t;
        } catch (Exception e) {
            log.warn("[SESSION] 会话标题读取失败（按无标题处理）session={}: {}", sessionId, e.getMessage());
            return null;
        }
    }

    /**
     * 通用布尔标志更新（置顶/收藏）
     */
    private void updateFlag(String sessionId, boolean flag, String fieldName,
                            java.util.function.BiConsumer<Session, Integer> setter) {
        Session session = sessionMapper.selectById(sessionId);
        if (session == null) {
            throw new com.wenqu.ai.common.BizException("会话不存在");
        }
        Session update = new Session();
        update.setId(sessionId);
        setter.accept(update, flag ? 1 : 0);
        sessionMapper.updateById(update);
    }



    /** 清除某访客在某个智能体下的全部会话（分享页「清除我的对话记录」），含还没说过话的空会话。 */
    public int deleteSessionsOfVisitor(String userId, String agentId) {
        return maintenanceService.deleteSessionsOfVisitor(userId, agentId);
    }

    /** 软删除会话（校验归属；MySQL 逻辑删除会话+消息 + Redis 清理） */
    public void deleteSession(String userId, String sessionId) {
        assertOwned(sessionId, userId);
        maintenanceService.deleteSession(sessionId);
    }

    /** 批量软删除会话（逐个校验归属，单条失败不中断；返回成功数） */
    public int batchDelete(String userId, List<String> ids) {
        if (ids == null || ids.isEmpty()){ return 0; }
        int ok = 0;
        for (String id : ids) {
            try {
                deleteSession(userId, id);
                ok++;
            } catch (Exception e) {
                log.warn("[batchDelete] 会话删除失败 id={}: {}", id, e.getMessage());
            }
        }
        return ok;
    }

    /**
     * 获取会话完整历史。MySQL 是消息的唯一事实源；读取失败 fail-loud（503），
     * 不再用空的假历史掩盖 DB 故障。
     */
    public List<Map<String, Object>> getHistory(String sessionId) {
        return historyReader.readAll(sessionId);
    }

    /**
     * 获取最近 N 轮对话（MySQL 直读）。
     * 返回 null 表示"读取失败"（fail-loud：调用方需区分"无历史"与"历史读取失败"，不得静默当无历史）
     */
    public List<Map<String, Object>> getRecentHistory(String sessionId, int rounds) {
        return historyReader.readRecent(sessionId, rounds);
    }


    /** 消息判重键：role + content，content 为空（纯图消息）时附加图片序列，防止同文本合法重复被误判 */

    /**
     * 按 sequence 升序取摘要覆盖点之后的会话消息（历史压缩用）：
     * 只取 sequence &gt; afterSeq 的消息（更早的已被摘要吸收），最多 limit 条。
     * 返回 null 表示读取失败（调用方 fail-loud），空列表表示无新消息。
     */
    public List<Map<String, Object>> getHistoryAfter(String sessionId, long afterSeq, int limit) {
        return historyReader.readAfter(sessionId, afterSeq, limit);
    }

    /**
     * 写回滚动历史摘要（历史压缩）：摘要文本 + 已覆盖的最大消息 sequence。
     * 用 UpdateWrapper 只改这两列，避免整行覆盖（并发轮次里其它列可能刚被更新）。
     */
    public void updateHistorySummary(String sessionId, String summary, long untilSeq) {
        if (sessionId == null || sessionId.isBlank()){ return; }
        try {
            sessionMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Session>()
                    .eq(Session::getId, sessionId)
                    .set(Session::getHistorySummary, summary)
                    .set(Session::getSummaryUntilSeq, untilSeq));
        } catch (Exception e) {
            log.warn("[CTX] 历史摘要写回失败 (session={}): {}", sessionId, e.getMessage());
        }
    }





    /**
     * TEXT 列的字符数护栏（64KB 字节容量；utf8mb4 中文最多 3 字节/字，取 2 万字留足余量）。
     * 超长截尾并带省略标注——只丢回放性内容，不让整条消息因 MysqlDataTruncation 落库失败。
     */

    /**
     * content 列的字符数护栏。content 已升 MEDIUMTEXT（16MB 字节），TEXT 时代的 2 万字护栏
     * 会让长回答（表单设计助手一轮 2 万字以上的整份 schema）落库即残缺；这里只留一道
     * 兜底（100 万字 ≈ 最坏 4MB 字节，远在列容量内，也是现实回答上限的数倍），挡失控输出。
     */



    /**
     * 写入会话当前任务清单（整表覆盖，只留最新一份）。
     * <p>清单表达"现在还剩几步"，不是历史；历次写入由会话事件账本留痕。
     */
    public void saveTodos(String sessionId, String todosJson) {
        try {
            Session s = new Session();
            s.setId(sessionId);
            s.setTodos(todosJson);
            sessionMapper.updateById(s);
        } catch (Exception e) {
            log.warn("[TODO] 任务清单落库失败: session={} {}", sessionId, e.getMessage());
        }
    }

    /** 读本会话当前任务清单（JSON 字符串；无清单返回 null）。归属校验由调用方按 uid 做 */
    public String todosOf(String sessionId) {
        try {
            Session s = sessionMapper.selectById(sessionId);
            return s == null ? null : s.getTodos();
        } catch (Exception e) {
            log.warn("[TODO] 任务清单读取失败: session={} {}", sessionId, e.getMessage());
            return null;
        }
    }

    /**
     * 用户叫停且本轮什么都没产出时，把终止原因记在**那一问**上，前端在问题下方渲染一行安静的说明。
     * <p>为什么不落一条「已停止」的空回答气泡：仓库既有口径是空的回答留在对话里比不留更碍眼
     * （分享页的停止处理同款理由）；而「这一问没有回答」本就是那一问的事实，记在它身上最贴合。
     * <p>本轮已产出过内容（半程正文、只有工具卡、只有思考）时不标——那些已有 assistant 消息带
     * 「⏹ 已停止本轮」可看，再在问上标一次是重复信息。
     *
     * @param reason {@code stopped}=用户主动叫停；{@code interrupted}=断线超过宽限、这一轮被系统按中断收束。
     *               两者文案必须不同：后者不是用户做的事，写成「已按你的要求停止」是把系统的决定算在人头上
     */
    public void markTurnStopped(String sessionId, String reason) {
        try {
            Message last = messageMapper.selectLastUserMessage(sessionId);
            if (last == null){ return; }
            if (messageMapper.countAssistantAfter(sessionId, last.getSequence()) > 0){ return; }
            messageMapper.updateEndReason(last.getId(), reason == null || reason.isBlank() ? "stopped" : reason);
        } catch (Exception e) {
            log.warn("[STOP] 标记本轮终止原因失败: session={} {}", sessionId, e.getMessage());
        }
    }


    /**
     * 记下本轮实际作答的智能体。
     * <p>为什么还留着写它：分享页要按智能体列访客会话（{@link #listSessionsForAgent}）、
     * 访客闲置会话要按智能体回收（{@link #deleteSessionsOfVisitor}）——对免登录链路来说
     * 作答方恒等于被发布的那个智能体，登录对话页不读取这一列做会话锁定。
     * <p>best-effort：写失败只影响列表回显，不影响这一轮回答。
     */
    public void recordTurnAgent(String sessionId, String agentId, String agentName) {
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
     * 记下本轮实际生效的模型引用（轮首解析出可用模型后顺手落一份，与 {@link #recordTurnAgent} 同风格）。
     * <p>为什么要写：会话行上的 model 若只在聊天页<b>手动切换</b>时写入，靠个人默认作答的会话就
     * 没有这份记录——隔天打开旧会话，右下角模型选择器回显的是"现在的"个人默认，而不是这个会话
     * 上一轮真正用的那个。每轮把生效值落一份后，回显与下一轮解析（会话固定优先于个人默认）都钉在
     * 会话实际用的模型上，个人默认的改动只影响新会话。
     * <p>best-effort：写失败只影响回显，不影响这一轮回答。手动切换仍走 {@link #updateModel}
     * （带归属校验与 fail-loud）；这里记录的是本轮解析链的结论，不再重复校验。
     */
    public void recordTurnModel(String sessionId, String modelRef) {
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
     * 会话级模型覆盖（聊天页切换模型即存，刷新/换端后选择不丢）。
     * model 空白 = 清除覆盖回到跟随个人默认；非空去空白、限长 190（与 c_ai_message.model 列同宽）。
     * 引用值的有效性（可解析/可用）由控制器先行 fail-loud 校验，这里只管归属与落库。
     */
    public void updateModel(String userId, String sessionId, String model) {
        assertOwned(sessionId, userId);
        String m = model == null ? "" : model.trim();
        if (m.length() > 190){ throw new com.wenqu.ai.common.BizException("模型引用过长"); }
        // 清除覆盖要显式 SET null：updateById 默认忽略 null 字段（置空清不掉，故显式 SET）
        sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                .eq(Session::getId, sessionId)
                .set(Session::getModel, m.isEmpty() ? null : m));
    }

    /**
     * 会话作答智能体落库（只在还没绑定时写）。
     * <p>为什么续跑要它：目标轮与通知续跑轮按「目标行 → 会话列 → 平台默认」解析作答方，
     * 会话列一直为空就会掉回平台默认档——同一个会话里，用户轮按智能体设的「自动执行」跑，
     * 目标轮却按平台默认档逐次弹确认卡。这里补的是会话级身份这一格，权限判定本身不改。
     */
    public void pinAgentIfAbsent(String sessionId, String agentId) {
        if (sessionId == null || sessionId.isBlank() || agentId == null || agentId.isBlank()){ return; }
        sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                .eq(Session::getId, sessionId)
                .and(w -> w.isNull(Session::getAgentId).or().eq(Session::getAgentId, ""))
                .set(Session::getAgentId, agentId));
    }


    /** 本人会话里仍钉着该供应商的模型覆盖条数（供应商管理界面「谁还在用」的那一项） */
    public int countModelOverridesOf(String userId, String providerId) {
        if (providerId == null || providerId.isBlank()){ return 0; }
        return Math.toIntExact(sessionMapper.selectCount(new LambdaQueryWrapper<Session>()
                .eq(Session::getUserId, requireUser(userId))
                .likeRight(Session::getModel, providerId.trim() + "/")));
    }

    /**
     * 清除会话级模型覆盖中指向某个供应商的那些条（只动本人的会话——这一列只归本人改）。
     * <p>为什么需要：停用供应商或把模型从模型列表里移除，都不会让历史会话里钉着的那串引用自己消失，
     * 于是每一轮都要拿坏引用去打上游。问答侧会在撞上时清掉当前这一条，
     * 这里给的是「一次清干净」的入口，配合供应商管理界面的引用清单用。
     *
     * @return 清掉的条数
     */
    public int clearModelOverridesOf(String userId, String providerId) {
        int count = countModelOverridesOf(userId, providerId);
        if (count == 0){ return 0; }
        sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                .eq(Session::getUserId, requireUser(userId))
                .likeRight(Session::getModel, providerId.trim() + "/")
                .set(Session::getModel, null));
        return count;
    }

    /**
     * 读取会话已存的模型覆盖（聊天轮请求未显式携带时的回落依据）。无覆盖/会话不存在/查询失败返回空串。
     */
    public String sessionModelOf(String sessionId) {
        return sessionPinOf(sessionId).model();
    }

    /**
     * @param model  已存的模型覆盖（空串=没有）
     * @param empty  这条会话还没有任何消息
     */
    public record SessionPin(String model, boolean empty) {
    }

    /**
     * 会话覆盖 + 「这条会话还是不是空的」。
     * <p>空会话这一维是给失效判定用的：「新建对话」会复用一条还没消息的行（前端 createNewSession 的
     * emptySid 分支），这种行上可能带着它上一辈子留下的、如今已经停用的模型。用户在这个新对话里
     * 什么都没选过，所以既不该在胶囊上报红，也不该在回答前被告知「清除了你上次选的东西」。
     * 可选的模型不会走到这一步——能选的一定可用，空会话上存着不可用的值只可能是历史脏值。
     */
    public SessionPin sessionPinOf(String sessionId) {
        try {
            Session s = sessionMapper.selectOne(new LambdaQueryWrapper<Session>()
                    .eq(Session::getId, sessionId)
                    .select(Session::getModel, Session::getMessageCount)
                    .last("LIMIT 1"));
            if (s == null){ return new SessionPin("", true); }
            return new SessionPin(s.getModel() == null ? "" : s.getModel(),
                    s.getMessageCount() == null || s.getMessageCount() <= 0);
        } catch (Exception e) {
            log.warn("读取会话模型覆盖失败 (session={}): {}", sessionId, e.getMessage());
            return new SessionPin("", true);
        }
    }

    /** 清除会话运行态缓存（保留 MySQL 数据）。 */
    public void clearSession(String sessionId) {
        redisUtil.deleteObject(SessionCacheKeys.of(sessionId));
    }

    // ==================== 分支 / 版本 / 单条消息（委托 SessionBranchService） ====================

    public void deleteMessage(String messageId) {
        branchService.deleteMessage(messageId);
    }

    public Message findMessageInSession(String sessionId, String messageId) {
        return branchService.findMessageInSession(sessionId, messageId);
    }

    public void setMessageVariant(String messageId, String group) {
        branchService.setMessageVariant(messageId, group);
    }

    public void persistDegradations(String messageId, List<Map<String, String>> degradations) {
        branchService.persistDegradations(messageId, degradations);
    }

    public void saveMessageDegradations(String messageId, String degradationsJson) {
        branchService.saveMessageDegradations(messageId, degradationsJson);
    }

    public void saveTurnFailure(String sessionId, String turnId, String message) {
        branchService.saveTurnFailure(sessionId, turnId, message);
    }

    public void markGoalCommand(String messageId, String goalId) {
        branchService.markGoalCommand(messageId, goalId);
    }

    public String prepareEditBranch(String sessionId, String editMessageId) {
        return branchService.prepareEditBranch(sessionId, editMessageId);
    }

    public String beginAnswerReplace(String oldMessageId) {
        return branchService.beginAnswerReplace(oldMessageId);
    }

    public int switchVariant(String sessionId, String messageId, int delta) {
        return branchService.switchVariant(sessionId, messageId, delta);
    }

    public void attachVariantInfo(String sessionId, List<Map<String, Object>> history) {
        branchService.attachVariantInfo(sessionId, history);
    }

    public int deleteRound(String sessionId, String assistantMessageId) {
        return branchService.deleteRound(sessionId, assistantMessageId);
    }

    public int undoDeleteRound(String sessionId, String assistantMessageId) {
        return branchService.undoDeleteRound(sessionId, assistantMessageId);
    }

    // ==================== 清理 / 回收（委托 SessionMaintenanceService） ====================

    public void clearAll(String userId) {
        maintenanceService.clearAll(userId);
    }

    public Map<String, Object> purgeExpired(int retentionDays) {
        return maintenanceService.purgeExpired(retentionDays);
    }

    public int purgeStaleVisitorSessions(int idleDays) {
        return maintenanceService.purgeStaleVisitorSessions(idleDays);
    }

    // ==================== 工作区视图（委托 SessionWorkspaceView） ====================

    public SessionWorkspaceVo workspaceOfSession(String sessionId) {
        return workspaceView.workspaceOfSession(sessionId);
    }

    public void moveSessionProject(String uid, String sessionId, String projectId) {
        workspaceView.moveSessionProject(uid, sessionId, projectId);
    }

    // ==================== 会话列表（委托 SessionListQuery） ====================

    public SessionPage listSessions(String userId, String keyword, String cursor, int size, String projectId) {
        return listQuery.listSessions(userId, keyword, cursor, size, projectId);
    }

    public List<SessionInfo> listSessionsForAgent(String userId, String agentId, int limit) {
        return listQuery.listSessionsForAgent(userId, agentId, limit);
    }

    // ==================== 消息写入（委托 SessionMessageWriter） ====================

    public String appendMessage(MessageWrite write) {
        return messageWriter.appendMessage(write);
    }
}
