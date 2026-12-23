package com.wenqu.ai.service.session;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.dto.SessionInfo;
import com.wenqu.ai.dto.SessionPage;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.mapper.SessionShareMapper;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.model.SessionShare;
import com.wenqu.ai.service.agents.ArtifactService;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.project.ProjectService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话列表查询与列表项组装（从 {@link SessionService} 抽出的只读协作者）。
 *
 * <p>分组计数、游标分页、分享标记、最后一句预览、实体→列表项 DTO。全部只读，不改会话状态。
 * 空会话在 SQL 层过滤（否则占游标页容量、把真实对话挤到第二页）；分享标记/预览失败按「无」降级，
 * 不让辅助信息打不开整个列表。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionListQuery {

    private static final java.util.Base64.Encoder CURSOR_ENC = java.util.Base64.getUrlEncoder().withoutPadding();
    private static final java.util.Base64.Decoder CURSOR_DEC = java.util.Base64.getUrlDecoder();

    /** 归属校验：会话列表只认本人（空白 uid 直接拒）。 */
    private static String requireUser(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new com.wenqu.ai.common.BizException(401, "未登录");
        }
        return userId;
    }

    private final SessionMapper sessionMapper;
    private final MessageMapper messageMapper;
    private final SessionShareMapper sessionShareMapper;
    private final ProjectService projectService;
    private final ModelRegistryService modelRegistryService;

    /**
     * 会话列表（带工作区过滤）。
     *
     * @param projectId 可选：只看某个工作区的会话；{@code "__unassigned__"} 只看真正没挂工作区的存量会话；
     *                  {@code "__nospace__"} 看「不属于任何真实工作区」（没挂工作区 + implicit 兜底容器，
     *                  侧栏顶部「会话」用）；{@code null}=不限（现状行为）。工作区不是权限边界，只是归属与过滤维度。
     */
    public SessionPage listSessions(String userId, String keyword, String cursor, int size, String projectId) {
        final String uid = requireUser(userId);
        final int pageSize = Math.max(1, Math.min(size, 100));
        final String kw = (keyword == null || keyword.isBlank()) ? null : keyword.trim();
        // 「不属于任何真实工作区」：在真没挂工作区之外，并入该用户的 implicit 兜底容器。
        // 只查一次 id，三路查询共用；不懒创建（implicit 行不存在时本工作区下也不可能有会话）。
        final String noSpaceImplicitId = SessionService.NO_SPACE_PROJECT.equals(projectId)
                ? projectService.implicitIdOf(uid) : null;
        Map<String, Long> groupCounts = countGroups(uid, kw, projectId, noSpaceImplicitId);
        List<SessionInfo> items = new ArrayList<>();
        List<Session> rows = pageRows(new PageInput(uid, kw, cursor, pageSize, projectId, noSpaceImplicitId,
                items));
        boolean hasMore = rows.size() > pageSize;
        if (hasMore){ rows = rows.subList(0, pageSize); }
        rows.forEach(s -> items.add(toInfo(s)));
        markShared(items);
        fillLastMessage(items);
        return assemble(items, rows, hasMore, groupCounts);
    }

    /** 分组计数：窄列查询（is_pinned/update_time/message_count）+ Java 分桶，一次查询覆盖全部桶。 */
    private Map<String, Long> countGroups(String uid, String kw, String projectId, String noSpaceImplicitId) {
        LambdaQueryWrapper<Session> countQ = baseWrapper(uid, kw, projectId, noSpaceImplicitId);
        countQ.select(Session::getIsPinned, Session::getUpdateTime, Session::getMessageCount);
        LocalDateTime startOfToday = LocalDateTime.now().toLocalDate().atStartOfDay();
        LocalDateTime weekStart = startOfToday.minusDays(6);
        long pinned = 0, today = 0, week = 0, earlier = 0;
        for (Session s : sessionMapper.selectList(countQ)) {
            if (s.getMessageCount() == null || s.getMessageCount() <= 0){ continue; }
            if (s.getIsPinned() != null && s.getIsPinned() == 1) { pinned++;
            continue;
            }
            LocalDateTime t = s.getUpdateTime();
            if (t != null && !t.isBefore(startOfToday)){ today++; }
            else if (t != null && !t.isBefore(weekStart)){ week++; }
            else { earlier++; }
        }
        Map<String, Long> groupCounts = new LinkedHashMap<>();
        groupCounts.put("pinned", pinned);
        groupCounts.put("today", today);
        groupCounts.put("week", week);
        groupCounts.put("earlier", earlier);
        return groupCounts;
    }

    private record PageInput(String uid, String kw, String cursor, int pageSize, String projectId,
                             String noSpaceImplicitId, List<SessionInfo> items) {
    }

    /** 本页条目：置顶（仅首页）先塞进 items，返回非置顶游标页的原始行（多取一条探测 hasMore）。 */
    private List<Session> pageRows(PageInput in) {
        String uid = in.uid();
        String kw = in.kw();
        String cursor = in.cursor();
        int pageSize = in.pageSize();
        String projectId = in.projectId();
        String noSpaceImplicitId = in.noSpaceImplicitId();
        List<SessionInfo> items = in.items();
        if (cursor == null || cursor.isBlank()) {
            LambdaQueryWrapper<Session> pinnedQ = baseWrapper(uid, kw, projectId, noSpaceImplicitId);
            pinnedQ.eq(Session::getIsPinned, 1)
                    .orderByDesc(Session::getUpdateTime);
            sessionMapper.selectList(pinnedQ).forEach(s -> items.add(toInfo(s)));
        }
        LambdaQueryWrapper<Session> pageQ = baseWrapper(uid, kw, projectId, noSpaceImplicitId);
        pageQ.eq(Session::getIsPinned, 0);
        if (cursor != null && !cursor.isBlank()) {
            PageCursor c = decodeCursor(cursor);
            // (update_time, id) 复合键续页：严格小于上一页末条，保证同刻会话不重不漏
            pageQ.and(w -> w.lt(Session::getUpdateTime, c.time())
                    .or(w2 -> w2.eq(Session::getUpdateTime, c.time()).lt(Session::getId, c.id())));
        }
        pageQ.orderByDesc(Session::getUpdateTime)
                .orderByDesc(Session::getId)
                .last("LIMIT " + (pageSize + 1)); // 多取一条探测 hasMore；pageSize 已收敛 1~100，无注入面
        return sessionMapper.selectList(pageQ);
    }

    /** 拼装分页结果：末条能编码出游标才算还有下一页。 */
    private SessionPage assemble(List<SessionInfo> items, List<Session> rows, boolean hasMore,
                                 Map<String, Long> groupCounts) {
        SessionPage page = new SessionPage();
        page.setItems(items);
        if (hasMore && !rows.isEmpty()) {
            page.setNextCursor(encodeCursor(rows.get(rows.size() - 1)));
            // 极端防御：末条 update_time 为 null 时无法生成游标，按无更多收尾（DATETIME 非空默认，理论不可达）
            hasMore = page.getNextCursor() != null;
        }
        page.setHasMore(hasMore);
        page.setGroupCounts(groupCounts);
        long pinned = groupCounts.getOrDefault("pinned", 0L);
        page.setTotal(pinned + groupCounts.getOrDefault("today", 0L)
                + groupCounts.getOrDefault("week", 0L) + groupCounts.getOrDefault("earlier", 0L));
        return page;
    }


    /** 会话列表公共过滤条件：归属（严格本人）、种类（排除内部临时会话）、仅含消息的会话，
     *  供计数/置顶/分页三路查询复用（避免 OR 分组被重复拼装）。
     *  <p>「仅含消息」必须下推到 SQL：侧栏展示层隐藏空会话，若只靠前端过滤，空会话仍占游标分页的
     *  页容量——一旦积攒了 20+ 条空会话（如验证脚本直插、异常流程残留），最新的真实对话会被挤到
     *  第二页之后，侧栏整页"暂无会话"而组头计数正常。空会话的复用由
     *  {@code createOrReuseEmptySession} 在服务端管理，不依赖列表返回空会话。 */
    public LambdaQueryWrapper<Session> baseWrapper(String uid, String kw,
                                                    String projectId, String noSpaceImplicitId) {
        LambdaQueryWrapper<Session> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Session::getUserId, uid);
        // 主列表只看未归档的会话：归档会话收敛到个人设置「归档管理」，不占侧栏
        wrapper.eq(Session::getArchived, 0);
        wrapper.ne(Session::getKind, SessionService.KIND_TEMP);
        wrapper.ne(Session::getKind, SessionService.KIND_TEAM);
        wrapper.gt(Session::getMessageCount, 0);
        // 工作区过滤（可选）：
        //   __nospace__      = 不属于任何真实工作区（没挂工作区 + implicit 兜底容器）
        //   __unassigned__   = 真正没挂工作区的存量会话（产物页共用这个口径）
        //   其余非空值        = 按工作区 id 精确匹配
        if (SessionService.NO_SPACE_PROJECT.equals(projectId)) {
            final String implicitId = noSpaceImplicitId;
            wrapper.and(w -> {
                w.isNull(Session::getProjectId);
                if (implicitId != null && !implicitId.isBlank()) {
                    w.or().eq(Session::getProjectId, implicitId);
                }
            });
        } else if (ArtifactService.UNASSIGNED_PROJECT.equals(projectId)) {
            wrapper.isNull(Session::getProjectId);
        } else if (projectId != null && !projectId.isBlank()) {
            wrapper.eq(Session::getProjectId, projectId);
        }
        if (kw != null) {
            String esc = escapeLike(kw);
            wrapper.and(w -> w.like(Session::getTitle, escapeLikeWildcard(kw))
                    .or().inSql(Session::getId,
                            "SELECT DISTINCT session_id FROM c_ai_message WHERE deleted=0 AND content LIKE '%"
                                    + esc + "%'"));
        }
        return wrapper;
    }


    /**
     * 给列表项打「正在对外分享」标记（侧栏行内小图标用）。
     *
     * <p>一次 {@code in} 查询覆盖整页，不逐行查——列表是首屏必走的路径，逐行打会变成 N+1。
     * 直连 {@link SessionShareMapper} 而非注入 {@code SessionShareService}：后者依赖本类，
     * 反向注入会构成循环依赖。查询失败按"无标记"处理：标记是辅助信息，不该让整个列表打不开。
     */
    private void markShared(List<SessionInfo> items) {
        if (items == null || items.isEmpty()){ return; }
        try {
            Set<String> active = sessionShareMapper.selectList(
                            new LambdaQueryWrapper<SessionShare>()
                                    .in(SessionShare::getSessionId,
                                            items.stream().map(SessionInfo::getId).toList())
                                    .eq(SessionShare::getEnabled, 1))
                    .stream().map(SessionShare::getSessionId).collect(Collectors.toSet());
            for (SessionInfo info : items) {
                info.setShared(active.contains(info.getId()));
            }
        } catch (Exception e) {
            log.warn("会话列表分享标记查询失败（降级为无标记）: {}", e.getMessage());
        }
    }


    /**
     * 给本页会话补「最后一句」预览（工作区页的会话行与动态时间线用它说清「这条聊到了哪」）。
     *
     * <p>两步批量：先按 session_id 分组取每会话最大 sequence，再按 (session_id, sequence) 精确取
     * 那几条正文——整页固定两条 SQL，不逐行查（列表是首屏必走的路径，逐行就是 N+1）。
     * 只认**用户**最后一句：回答可能又长又是排版过的，一句提问才是「这条在做什么」的最短概括。
     * 失败按无预览处理：辅助信息，不该让整个列表打不开。
     */
    private void fillLastMessage(List<SessionInfo> items) {
        if (items == null || items.isEmpty()){ return; }
        try {
            List<String> ids = items.stream().map(SessionInfo::getId).filter(Objects::nonNull).toList();
            if (ids.isEmpty()){ return; }
            Map<String, Object> lastSeq = lastSequenceOf(ids);
            if (lastSeq.isEmpty()){ return; }
            Map<String, String> preview = previewOf(lastSeq);
            for (SessionInfo info : items){ info.setLastMessage(preview.get(info.getId())); }
        } catch (Exception e) {
            log.warn("会话列表「最后一句」预览填充失败（按无预览处理）: {}", e.getMessage());
        }
    }

    /** 第一步：每会话用户侧最大 sequence。 */
    private Map<String, Object> lastSequenceOf(List<String> ids) {
        QueryWrapper<Message> seqQ = new QueryWrapper<>();
        seqQ.select("session_id", "MAX(sequence) AS seq")
                .eq("deleted", 0).eq("role", "user")
                .in("session_id", ids).groupBy("session_id");
        Map<String, Object> lastSeq = new LinkedHashMap<>();
        for (Map<String, Object> row : messageMapper.selectMaps(seqQ)) {
            Object sid = row.get("session_id");
            Object seq = row.get("seq");
            if (sid != null && seq != null){ lastSeq.put(String.valueOf(sid), seq); }
        }
        return lastSeq;
    }

    /** 第二步：按 (session_id, sequence) 精确取那几条正文，摘成预览。 */
    private Map<String, String> previewOf(Map<String, Object> lastSeq) {
        QueryWrapper<Message> contentQ = new QueryWrapper<>();
        contentQ.select("session_id", "content").eq("deleted", 0).eq("role", "user");
        contentQ.and(w -> {
            for (Map.Entry<String, Object> e : lastSeq.entrySet()) {
                w.or(w2 -> w2.eq("session_id", e.getKey()).eq("sequence", e.getValue()));
            }
        });
        Map<String, String> preview = new HashMap<>();
        for (Message m : messageMapper.selectList(contentQ)) {
            if (m.getContent() == null || m.getContent().isBlank()){ continue; }
            preview.put(m.getSessionId(), excerptOf(m.getContent()));
        }
        return preview;
    }

    /** 预览摘句：压成一行（换行与连续空白折成单空格）、上限 80 字 */    /** 预览摘句：压成一行（换行与连续空白折成单空格）、上限 80 字 */
    public static String excerptOf(String raw) {
        String one = raw.replaceAll("\\s+", " ").trim();
        return one.length() <= 80 ? one : one.substring(0, 80) + "…";
    }


    /** 实体 → 列表项 DTO（含会话级智能体绑定：NULL=未绑定不发字段） */
    public SessionInfo toInfo(Session s) {
        SessionInfo info = new SessionInfo();
        info.setId(s.getId());
        info.setTitle(s.getTitle());
        info.setMessageCount(s.getMessageCount());
        info.setUpdateTime(s.getUpdateTime());
        info.setIsPinned(s.getIsPinned());
        info.setIsFavorite(s.getIsFavorite());
        if (s.getAgentId() != null) {
            info.setAgentId(s.getAgentId());
            info.setAgentName(s.getAgentName() == null ? "" : s.getAgentName());
        }
        info.setProjectId(s.getProjectId());
        info.setModel(s.getModel() == null ? "" : s.getModel());
        info.setPermissionPreset(s.getPermissionPreset());
        // 这一列存的是某次点选留下的引用，而它随时可能变成不能用（供应商停用、模型被移除）：
        // 判不出来就只能等回答时撞上游报错，用户读到的是「网关坏了」而不是「你选的这个模型没了」。
        // 反过来，还没有消息的行（「新建对话」会复用空行）上的失效值是历史脏值，不是这个对话的选择——
        // 报出来会让用户以为自己对一个新对话做过什么决定
        if (s.getModel() != null && !s.getModel().isBlank()) {
            var u = modelRegistryService.referenceUsability(s.getModel(), null, null, false);
            if (u.usable()) {
                info.setModelIssue("");
            } else if (s.getMessageCount() == null || s.getMessageCount() <= 0) {
                info.setModel("");
                info.setModelIssue("");
            } else {
                info.setModelIssue(modelRegistryService.issueText(u.issue()));
            }
        }
        return info;
    }


    /**
     * 游客分享页的历史会话：按访客 uid + 智能体取最近若干条（只含有消息的）。
     * <p>
     * 不按 uid 一把列出：访客 uid 是浏览器级的（同一浏览器打开多个分享链接共用一个 uid），
     * 不带 agentId 过滤会把别个智能体的会话标题也暴露出来。
     * 单页取满即止、不做游标——一个访客在某个智能体下的会话数量由手动点击天然有界。
     * 内部临时会话同样排除：访客那一侧也会咨询其他助手，那条分支的提问不该出现在他的历史里。
     */
    public List<SessionInfo> listSessionsForAgent(String userId, String agentId, int limit) {
        if (agentId == null || agentId.isBlank()){ return List.of(); }
        LambdaQueryWrapper<Session> q = new LambdaQueryWrapper<>();
        q.eq(Session::getUserId, requireUser(userId))
                .eq(Session::getAgentId, agentId)
                .ne(Session::getKind, SessionService.KIND_TEMP)
                .ne(Session::getKind, SessionService.KIND_TEAM)
                .gt(Session::getMessageCount, 0)
                .orderByDesc(Session::getUpdateTime)
                .orderByDesc(Session::getId)
                // limit 已收敛进 1~100 的整数，无注入面
                .last("LIMIT " + Math.max(1, Math.min(limit, 100)));
        return sessionMapper.selectList(q).stream().map(this::toInfo).toList();
    }


    public record PageCursor(LocalDateTime time, String id) {}


    public PageCursor decodeCursor(String cursor) {
        try {
            String raw = new String(CURSOR_DEC.decode(cursor), StandardCharsets.UTF_8);
            int sep = raw.indexOf('|');
            if (sep <= 0){ throw new IllegalArgumentException("cursor 缺少分隔符"); }
            long millis = Long.parseLong(raw.substring(0, sep));
            LocalDateTime time = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault());
            return new PageCursor(time, raw.substring(sep + 1));
        } catch (Exception e) {
            throw new com.wenqu.ai.common.BizException(400, "会话列表游标无效，请刷新后重新加载");
        }
    }


    public String encodeCursor(Session s) {
        if (s == null || s.getUpdateTime() == null){ return null; }
        long millis = s.getUpdateTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        return CURSOR_ENC.encodeToString((millis + "|" + s.getId()).getBytes(StandardCharsets.UTF_8));
    }


    /**
     * 转义 LIKE 特殊字符（% _ \）+ SQL 单引号（''），防止搜索词干扰匹配或注入 inSql 拼接
     */
    private String escapeLike(String keyword) {
        return keyword.replace("\\", "\\\\")
                .replace("'", "''")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }


    /**
     * MP 参数化 {@code like()} 的通配符转义：只转 LIKE 元字符（% _ \），单引号由参数化处理——
     * 复用 {@link #escapeLike} 的引号加大会改变语义（搜「'」变成搜「''」）。与 inSql 内容搜索
     * 路径保持同一通配符口径。
     */
    private String escapeLikeWildcard(String keyword) {
        return keyword.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

}
