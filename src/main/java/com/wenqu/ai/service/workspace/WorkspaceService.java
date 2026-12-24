package com.wenqu.ai.service.workspace;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.ArtifactMapper;
import com.wenqu.ai.mapper.WorkspaceItemMapper;
import com.wenqu.ai.mapper.WorkspaceMapper;
import com.wenqu.ai.mapper.WorkspaceRootMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Artifact;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.WorkspaceRoot;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.ops.ScheduledJobService;
import com.wenqu.ai.service.session.SessionService;
import lombok.extern.slf4j.Slf4j;

/**
 * 工作区容器（{@code c_ai_workspace}）的服务层。
 *
 * <p>本类只做三件事，刻意保持薄——工作区不是权限模型，也不是编排单元：
 * <ol>
 *   <li>{@link #ensureConversationWorkspace(String)}：给用户拿到（必要时懒创建）那个唯一的 conversation 工作区（快速对话）；</li>
 *   <li>{@link #workspaceIdOfSession(String)}：由会话反推工作区——沙盒作用域与产物归属共用这一个入口，
 *       避免两处各写一套推导而漂移；</li>
 *   <li>{@link #listOf(String)}：列出该用户的工作区（conversation 工作区在前）。</li>
 * </ol>
 *
 * <p><b>为什么用侧效"懒创建"而不是建用户时种一行</b>：种在 {@code UserService} 里会漏掉
 * 存量用户（几十个 historical 账号）与外部 IdP 首次登录（{@code oidc.*} 独立建号路径）；
 * 懒创建只要求「用得到的时候建」，两条路都覆盖，且不给从不用一问一答的用户建空行。
 * 并发安全靠 {@code uk_uid_idem(uid, idempotency_key)} 唯一索引：抢插失败的线程重查即可。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class WorkspaceService {

    private final WorkspaceMapper projectMapper;
    private final SessionMapper sessionMapper;
    private final ArtifactMapper artifactMapper;
    /** 工作区源文件夹（本机目录）：工作区 = 一台本机上的一个或多个真实目录。 */
    private final WorkspaceRootMapper projectRootMapper;
    /** 工作区事项清单：删工作区时随工作区清理（没有独立入口，留孤儿行只会占库） */
    private final WorkspaceItemMapper projectItemMapper;
    /**
     * 归档联动停用/恢复定时任务。
     * <p>必须惰性取：{@code ScheduledJobService} 的构造器依赖本类（校验任务的工作区归属），
     * 直接注入会构成构造器环（Spring Boot 3 默认禁止，启动直接失败）。归档是低频动作，用到时再取即可。
     */
    private final org.springframework.beans.factory.ObjectProvider<ScheduledJobService> scheduledJobProvider;

    public WorkspaceService(WorkspaceMapper projectMapper, SessionMapper sessionMapper,
                          ArtifactMapper artifactMapper,
                          WorkspaceRootMapper projectRootMapper,
                          com.wenqu.ai.mapper.WorkspaceItemMapper projectItemMapper,
                          org.springframework.beans.factory.ObjectProvider<ScheduledJobService> scheduledJobProvider) {
        this.projectMapper = projectMapper;
        this.sessionMapper = sessionMapper;
        this.artifactMapper = artifactMapper;
        this.projectRootMapper = projectRootMapper;
        this.projectItemMapper = projectItemMapper;
        this.scheduledJobProvider = scheduledJobProvider;
    }

    /**
     * 该用户的 conversation 工作区（快速对话）；不存在则创建。
     *
     * @param uid 用户 uid；空/SYSTEM 返回 null（不建工作区，调用方按「无工作区」继续）
     * @return 兜底容器；uid 不可用时返回 null
     */
    public Workspace ensureConversationWorkspace(String uid) {
        if (uid == null || uid.isBlank() || com.wenqu.ai.util.RequestUser.SYSTEM.equals(uid)) {
            // SYSTEM/游客不建工作区：他们没有一个可持续的身份，建了也无从归属（分享页访客会话同理）
            return null;
        }
        Workspace existing = findConversationWorkspace(uid);
        if (existing != null){ return existing; }

        Workspace p = new Workspace();
        // 必须先自己生成 id 再拼 workdir：@TableId(ASSIGN_UUID) 是**insert 时**才回填 id 的，
        // 依赖"insert 后就有 id"会把路径写成 projects/null，于是**所有用户的兜底容器落到同一个目录**。
        // 自己先赋值后，MyBatis-Plus 见 id 非空就不再生成。
        p.setId(java.util.UUID.randomUUID().toString().replace("-", ""));
        p.setUid(uid);
        p.setName(null); // conversation 工作区不给名字：它不是用户建的工作区，界面上只体现为侧栏「会话」栏
        p.setPurpose(Workspace.PURPOSE_CONVERSATION);
        p.setStatus(Workspace.STATUS_ACTIVE);
        p.setDeleted(0);
        // 显式给时间：insert 不会回读 DB 默认值，不设的话创建响应里 createTime 是 null（列表里又有值，前后不一致）
        p.setCreateTime(java.time.LocalDateTime.now());
        p.setIdempotencyKey(Workspace.CONVERSATION_IDEMPOTENCY_KEY);
        try {
            projectMapper.insert(p);
            log.info("[WORKSPACE] 懒创建 conversation 工作区（快速对话） uid={} id={}", uid, p.getId());
            return p;
        } catch (DuplicateKeyException e) {
            // 并发抢插：另一个线程已经建好了，回到"查得到"那条路
            log.debug("[WORKSPACE] conversation 工作区并发创建，改用已存在那一行 uid={}", uid);
        } catch (Exception e) {
            // fail-loud：建不出来就让上层看到，不要假装有工作区（宁可无工作区继续问答）
            log.warn("[FAIL-LOUD] conversation 工作区（快速对话）创建失败 uid={}: {}", uid, e.getMessage());
            return null;
        }
        return findConversationWorkspace(uid);
    }

    /**
     * 只读：该用户已有的 conversation 工作区（快速对话） id；没有则返回 {@code null}。
     *
     * <p>与 {@link #ensureConversationWorkspace(String)} 的区别是<b>不懒创建</b>：会话列表的
     * 「不属于任何真实工作区」过滤会反复调用它，为了一个过滤条件去插一行工作区是副作用。
     * 没有 conversation 行时，用户也不可能有挂在该工作区下的会话（会话落工作区晚于工作区创建），
     * 返回 null 让调用方只按 {@code workspace_id IS NULL} 过滤即可。
     */
    public String conversationWorkspaceIdOf(String uid) {
        if (uid == null || uid.isBlank()){ return null; }
        Workspace p = findConversationWorkspace(uid);
        return p == null ? null : p.getId();
    }

    private Workspace findConversationWorkspace(String uid) {
        return projectMapper.selectOne(new LambdaQueryWrapper<Workspace>()
                .eq(Workspace::getUid, uid)
                .eq(Workspace::getPurpose, Workspace.PURPOSE_CONVERSATION)
                .last("LIMIT 1"));
    }

    /**
     * 由会话反推所属工作区。
     * <p>沙盒作用域（{@code SandboxService}）与产物归属（{@code ArtifactService}）共用此入口，
     * 保证「同一工作区的东西落在同一处」这条口径只有一份实现。
     *
     * @return 工作区 id；会话不存在/没挂工作区/查询失败一律 null（调用方按无工作区处理，不抛）
     */
    public String workspaceIdOfSession(String sessionId) {
        Workspace p = projectOfSession(sessionId);
        return p == null ? null : p.getId();
    }

    /**
     * 由会话反推归属用户 uid。
     * <p>会话沙盒目录的预览地址（{@code WorkspaceFileService#openView}）要用：那条路是浏览器顶层导航，
     * 带不上登录头，凭据只有地址自己的签名——与工作区那一份同一做法（token 里只放 id，uid 由库里那一行给）。
     *
     * @return 归属 uid；会话不存在或查询失败一律 null
     */
    public String uidOfSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        try {
            Session s = sessionMapper.selectById(sessionId);
            return s == null ? null : s.getUserId();
        } catch (Exception e) {
            log.warn("[WORKSPACE] 会话归属用户解析失败 session={}: {}", sessionId, e.getMessage());
            return null;
        }
    }

    /**
     * 由会话反推所属工作区行（本机执行器的源文件夹、权限与钩子都要这一行，故除 {@link #workspaceIdOfSession} 外再给一条）。
     *
     * @return 工作区；会话不存在/没挂工作区/工作区已删/查询失败一律 null
     */
    public Workspace projectOfSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        try {
            Session s = sessionMapper.selectById(sessionId);
            String workspaceId = s == null ? null : s.getWorkspaceId();
            if (workspaceId == null || workspaceId.isBlank()){ return null; }
            return projectMapper.selectById(workspaceId);
        } catch (Exception e) {
            log.warn("[WORKSPACE] 会话归属解析失败（按无工作区处理）session={}: {}", sessionId, e.getMessage());
            return null;
        }
    }

    /** 批量取工作区名（id → name）：一次 IN 查询，避免列表逐条查库。 */
    public Map<String, String> namesByIds(Collection<String> ids) {
        if (ids == null || ids.isEmpty()){ return Map.of(); }
        List<Workspace> rows = projectMapper.selectBatchIds(ids);
        Map<String, String> out = new HashMap<>();
        if (rows != null) {
            for (Workspace p : rows) {
                if (p != null && p.getId() != null){ out.put(p.getId(), p.getName()); }
            }
        }
        return out;
    }

    /**
     * 服务端内部查询（无用户上下文，如调度线程/启动维护）：按 id 取工作区行；不存在返回 {@code null}。
     * <p>与 {@link #ownedOrNull} 的区别是不校验归属——调用方都是系统侧（如定时任务扫描判断
     * 工作区是否已归档），没有登录身份可校验。
     */
    public Workspace byId(String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()){ return null; }
        return projectMapper.selectById(workspaceId);
    }

    /**
     * 解析「移动归属」的目标工作区：{@code null}/空/{@code __none__} = 摘掉归属（退回「会话」那一档），
     * 否则必须是本人的工作区（fail-loud）。
     *
     * <p>与 {@link SessionService#resolveTargetWorkspace} 的关键区别：那个拒绝**归档区**（那是"新建"的
     * 规矩，归档=不接新活）；移动是整理动作，允许把东西挪进归档区——归拢历史不该被"收工"挡住。
     */
    public String resolveMoveTarget(String uid, String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()){ return null; }
        Workspace p = ownedOrNull(uid, workspaceId);
        if (p == null) {
            throw new IllegalArgumentException("工作区不存在或不属于你：" + workspaceId);
        }
        return p.getId();
    }

    /**
     * 该用户可见的工作区列表：conversation 工作区（快速对话）在前，其余按创建时间倒序。
     * <p>不返回已逻辑删除的行（MyBatis-Plus {@code @TableLogic} 自动过滤）。
     */
    public List<Workspace> listOf(String uid) {
        if (uid == null || uid.isBlank()){ return List.of(); }
        List<Workspace> all = projectMapper.selectList(new LambdaQueryWrapper<Workspace>()
                .eq(Workspace::getUid, uid)
                .orderByAsc(Workspace::getPurpose)   // conversation 工作区在前（字典序 i < s，恰好是想要的顺序）
                .orderByDesc(Workspace::getCreateTime));
        return all == null ? List.of() : all;
    }

    /**
     * 用户显式新建一个本机工作区。
     *
     * <p><b>工作区 = 用户电脑上的一个或多个真实目录</b>：{@code roots} 至少一项，第一项为主目录
     * （框架 cwd、相对路径与命令执行的基准），其余为附加根；它们必须都在同一台执行器上。
     * 服务器只记「哪台机器、哪些绝对路径、显示成什么名」，不保存用户文件的副本。
     *
     * @param executorId    本机执行器 id（c_ai_executor.id）；必须属于该用户
     * @param roots         源文件夹（绝对路径 + 可选别名）；第一项为主目录
     */
    @Transactional
    public Workspace create(String uid, String name, String executorId, List<RootSpec> roots) {
        if (uid == null || uid.isBlank() || com.wenqu.ai.util.RequestUser.SYSTEM.equals(uid)) {
            throw new IllegalArgumentException("请先登录后再新建工作区");
        }
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("工作区名不能为空");
        }
        if (trimmed.length() > MAX_NAME_LEN) {
            throw new IllegalArgumentException("工作区名过长（最多 " + MAX_NAME_LEN + " 字）");
        }
        if (executorId == null || executorId.isBlank()) {
            throw new IllegalArgumentException("工作区必须绑定一台本机执行器：先在你这台电脑上启动并授权 wenqu-agent");
        }
        List<RootSpec> normalized = normalizeRoots(roots);
        Workspace p = new Workspace();
        p.setId(java.util.UUID.randomUUID().toString().replace("-", ""));
        p.setUid(uid);
        p.setName(trimmed);
        p.setPurpose(Workspace.PURPOSE_WORKSPACE);
        p.setExecutorId(executorId.trim());
        p.setBackendType(Workspace.BACKEND_LOCAL);
        p.setSshAlias(null);
        p.setStatus(Workspace.STATUS_ACTIVE);
        p.setDeleted(0);
        p.setCreateTime(java.time.LocalDateTime.now());
        projectMapper.insert(p);
        insertRoots(uid, p.getId(), normalized);
        log.info("[WORKSPACE] 新建本机工作区 uid={} id={} name={} executor={} roots={}",
                uid, p.getId(), trimmed, executorId, normalized.size());
        return p;
    }

    /**
     * 用户显式新建一个「本机 OpenSSH 别名」工作区（DSH dsh-ssh 同形态）。
     *
     * <p>连接从 {@code executorId} 这台本机执行器发起，使用它所在电脑的 {@code ~/.ssh/config} 里的
     * {@code sshAlias}；问渠只存别名与远端绝对路径，不保存私钥/密码。
     */
    @Transactional
    public Workspace createSshAlias(String uid, String name, String executorId, String sshAlias,
                                  List<RootSpec> roots) {
        if (uid == null || uid.isBlank() || com.wenqu.ai.util.RequestUser.SYSTEM.equals(uid)) {
            throw new IllegalArgumentException("请先登录后再新建工作区");
        }
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()){ throw new IllegalArgumentException("工作区名不能为空"); }
        if (trimmed.length() > MAX_NAME_LEN) {
            throw new IllegalArgumentException("工作区名过长（最多 " + MAX_NAME_LEN + " 字）");
        }
        if (executorId == null || executorId.isBlank()) {
            throw new IllegalArgumentException("本机 OpenSSH 别名工作区必须绑定一台本机执行器");
        }
        String alias = normalizeAlias(sshAlias);
        List<RootSpec> normalized = normalizeRoots(roots);
        Workspace p = new Workspace();
        p.setId(java.util.UUID.randomUUID().toString().replace("-", ""));
        p.setUid(uid);
        p.setName(trimmed);
        p.setPurpose(Workspace.PURPOSE_WORKSPACE);
        p.setBackendType(Workspace.BACKEND_SSH_ALIAS);
        p.setExecutorId(executorId.trim());
        p.setSshAlias(alias);
        p.setStatus(Workspace.STATUS_ACTIVE);
        p.setDeleted(0);
        p.setCreateTime(java.time.LocalDateTime.now());
        projectMapper.insert(p);
        insertRoots(uid, p.getId(), normalized);
        log.info("[WORKSPACE] 新建 SSH 别名工作区 uid={} id={} executor={} alias={} roots={}",
                uid, p.getId(), executorId, alias, normalized.size());
        return p;
    }

    /** 把 SSH 别名工作区重绑到另一批远端目录（替换式）。 */
    @Transactional
    public Workspace bindSshAliasRoots(String uid, String workspaceId, String executorId, String sshAlias,
                                     List<RootSpec> roots) {
        Workspace p = ownedWorkspace(uid, workspaceId);
        if (Workspace.PURPOSE_CONVERSATION.equals(p.getPurpose())) {
            throw new IllegalArgumentException("「会话」栏不是一个工作区，不能绑定目录");
        }
        if (executorId == null || executorId.isBlank()) {
            throw new IllegalArgumentException("请先选择一台本机执行器");
        }
        String alias = normalizeAlias(sshAlias);
        List<RootSpec> normalized = normalizeRoots(roots);
        projectRootMapper.delete(new LambdaQueryWrapper<WorkspaceRoot>()
                .eq(WorkspaceRoot::getWorkspaceId, p.getId()));
        insertRoots(uid, p.getId(), normalized);
        p.setBackendType(Workspace.BACKEND_SSH_ALIAS);
        p.setExecutorId(executorId.trim());
        p.setSshAlias(alias);
        p.setUpdateTime(java.time.LocalDateTime.now());
        projectMapper.updateById(p);
        log.info("[WORKSPACE] SSH 别名工作区已重绑 uid={} project={} executor={} alias={} roots={}",
                uid, p.getId(), executorId, alias, normalized.size());
        return p;
    }

    private static String normalizeAlias(String sshAlias) {
        String alias = sshAlias == null ? "" : sshAlias.trim();
        if (alias.isEmpty()){ throw new IllegalArgumentException("请填写本机 OpenSSH 别名（~/.ssh/config 里的 Host）"); }
        if (!alias.matches("[A-Za-z0-9._@-]+")) {
            throw new IllegalArgumentException("SSH 别名只允许字母数字和 . _ @ -：" + alias);
        }
        return alias;
    }

    /**
     * 删除一个工作区。
     *
     * <p><b>只摘归属，不删东西</b>——这是本卡最重要的一条语义：
     * <ul>
     *   <li>其下<b>会话</b>：{@code workspace_id} 置 NULL（对话史不销毁），工作区外仍然能看到；</li>
     *   <li>其下<b>产物</b>：{@code workspace_id} 置 NULL（"会话可以删，但产出的成果仍归人生"
     *       ——{@code Artifact} 类注释的原话，级联删除会直接违反它）；</li>
     *   <li>工作区行本身：逻辑删除（{@code deleted=1}）。</li>
     * </ul>
     *
     * <p><b>本机文件不删</b>：目录在用户电脑上，问渠只摘服务器上的归属；删除工作区绝不等于删硬盘。
     *
     * <p><b>conversation 工作区（快速对话）不可删</b>：它是每个人的兜底归属，删了会让新会话无处可挂。
     *
     * @throws IllegalArgumentException 工作区不存在/不属于该用户/conversation 工作区
     */
    public void delete(String uid, String workspaceId) {
        Workspace p = ownedWorkspace(uid, workspaceId);
        if (Workspace.PURPOSE_CONVERSATION.equals(p.getPurpose())) {
            throw new IllegalArgumentException("「快速对话」不是一个工作区，不能删除");
        }
        // 先改归属（集合操作，幂等；即便随后工作区行删除失败也不会留下悬空引用）：
        // 会话改挂该用户的 conversation 工作区（快速对话），不再是 NULL；
        // 会话级权限档位保留——它是会话自己的状态，不随工作区消失。
        Workspace conversation = ensureConversationWorkspace(uid);
        if (conversation != null) {
            var move = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Session>();
            sessionMapper.update(null, move.eq(Session::getWorkspaceId, p.getId())
                    .set(Session::getWorkspaceId, conversation.getId()));
        }
        artifactMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Artifact>()
                .eq(Artifact::getWorkspaceId, p.getId())
                .set(Artifact::getWorkspaceId, null));
        // 目录绑定与事项清单随工作区一起清理（逻辑删工作区行；绝对路径本身不动）
        projectRootMapper.delete(new LambdaQueryWrapper<WorkspaceRoot>()
                .eq(WorkspaceRoot::getWorkspaceId, p.getId()));
        projectItemMapper.delete(new LambdaQueryWrapper<com.wenqu.ai.model.WorkspaceItem>()
                .eq(com.wenqu.ai.model.WorkspaceItem::getWorkspaceId, p.getId())
                .eq(com.wenqu.ai.model.WorkspaceItem::getUid, uid));
        // 逻辑删除工作区行（@TableLogic 自动写 deleted=1，select 自动过滤）
        projectMapper.deleteById(p.getId());
        log.info("[WORKSPACE] 删除工作区（会话改挂快速对话、产物已摘归属，本机文件未动）uid={} id={} name={}",
                uid, p.getId(), p.getName());
    }

    /**
     * 取"我的"工作区行；不存在/他人/已删返回 {@code null}（调用方自己决定是拒绝还是回落）。
     * <p>与 {@link #ownedWorkspace} 的区别只在错误姿态：这里是查询式调用，抛异常会让
     * 「新建对话时带了个过期工作区 id」变成整轮失败。
     */
    public Workspace ownedOrNull(String uid, String workspaceId) {
        if (uid == null || uid.isBlank() || workspaceId == null || workspaceId.isBlank()){ return null; }
        Workspace p = projectMapper.selectById(workspaceId);
        return (p != null && uid.equals(p.getUid())) ? p : null;
    }

    /** 取"我的"工作区行；不存在/他人/已删一律抛可读错误（fail-loud，不静默当无事） */
    private Workspace ownedWorkspace(String uid, String workspaceId) {
        if (uid == null || uid.isBlank()) {
            throw new IllegalArgumentException("请先登录");
        }
        if (workspaceId == null || workspaceId.isBlank()) {
            throw new IllegalArgumentException("缺少工作区标识");
        }
        Workspace p = projectMapper.selectById(workspaceId);
        if (p == null) {
            throw new IllegalArgumentException("工作区不存在或已删除");
        }
        if (!uid.equals(p.getUid())) {
            throw new IllegalArgumentException("无权操作该工作区");
        }
        return p;
    }

    /** 取工作区详情（校验归属；不存在/他人/已删一律抛可读错误） */
    public Workspace detail(String uid, String workspaceId) {
        return ownedWorkspace(uid, workspaceId);
    }

    /**
     * 把工作区绑到一台本机执行器上的一个或多个目录（替换式：传进来的这一批就是全部）。
     *
     * <p>工作区由 {@code roots} 描述：至少一项，第一项为主目录。
     * 替换只动「服务器记的路径映射」，用户硬盘上的文件一个都不动。
     */
    @Transactional
    public Workspace bindRoots(String uid, String workspaceId, String executorId, List<RootSpec> roots) {
        Workspace p = ownedWorkspace(uid, workspaceId);
        if (Workspace.PURPOSE_CONVERSATION.equals(p.getPurpose())) {
            throw new IllegalArgumentException("「会话」栏不是一个工作区，不能绑定目录");
        }
        if (executorId == null || executorId.isBlank()) {
            throw new IllegalArgumentException("工作区必须绑定一台本机执行器：先在你这台电脑上启动并授权 wenqu-agent");
        }
        List<RootSpec> normalized = normalizeRoots(roots);
        projectRootMapper.delete(new LambdaQueryWrapper<WorkspaceRoot>()
                .eq(WorkspaceRoot::getWorkspaceId, p.getId()));
        insertRoots(uid, p.getId(), normalized);
        p.setExecutorId(executorId.trim());
        p.setBackendType(Workspace.BACKEND_LOCAL);
        p.setSshAlias(null);
        projectMapper.updateById(p);
        log.info("[WORKSPACE] 工作区目录已绑定 uid={} project={} executor={} roots={}",
                uid, p.getId(), executorId, normalized.size());
        return p;
    }


    /**
     * 工作区的源文件夹（按展示顺序，第一项即主目录）。没有绑定目录返回空表——
     * 界面据此显示「未绑定目录」，不做任何猜路径的兜底。
     */
    public List<WorkspaceRoot> rootsOf(Workspace p) {
        if (p == null || p.getId() == null){ return List.of(); }
        List<WorkspaceRoot> rows = projectRootMapper.selectList(new LambdaQueryWrapper<WorkspaceRoot>()
                .eq(WorkspaceRoot::getWorkspaceId, p.getId())
                .orderByAsc(WorkspaceRoot::getSortNo));
        return rows == null ? List.of() : rows;
    }

    public List<WorkspaceRoot> rootsOf(String workspaceId) {
        return rootsOf(byId(workspaceId));
    }

    /** 主目录（相对路径与命令执行的根）。没有目录绑定时返回 null。 */
    public WorkspaceRoot primaryRootOf(Workspace p) {
        List<WorkspaceRoot> roots = rootsOf(p);
        for (WorkspaceRoot r : roots) {
            if (r.getPrimaryRoot() != null && r.getPrimaryRoot() == WorkspaceRoot.PRIMARY){ return r; }
        }
        return roots.isEmpty() ? null : roots.get(0);
    }

    /** 这个工作区是不是「本机目录」形态：绑了执行器且有主目录。 */
    public boolean isLocal(Workspace p) {
        return p != null && p.getExecutorId() != null && !p.getExecutorId().isBlank()
                && !Workspace.BACKEND_SSH_ALIAS.equals(p.getBackendType());
    }

    /** 这个工作区是不是「本机 OpenSSH 别名」形态：绑了本机执行器 + 别名。 */
    public boolean isSshAlias(Workspace p) {
        return p != null && Workspace.BACKEND_SSH_ALIAS.equals(p.getBackendType())
                && p.getExecutorId() != null && !p.getExecutorId().isBlank()
                && p.getSshAlias() != null && !p.getSshAlias().isBlank();
    }

    /**
     * 这个工作区是否有「直连执行后端」（本机执行器 / SSH 远端主机 / 本机 OpenSSH 别名）。
     * <p>文件工具/文件页/权限路由都应看这一条，而不是只看 {@link #isLocal}——
     * 否则 SSH 工作区会被当成“没绑目录”，静默退回服务器沙盒或聊天档。
     */
    public boolean isDirect(Workspace p) {
        return isLocal(p) || isSshAlias(p);
    }

    /**
     * 真正的执行器 id：本机=设备 id；SSH={@code ssh:<hostId>}（{@code ExecutorRegistry} 的虚拟执行器）。
     * <p>这是“工作区 → 执行器”的唯一折算口径，路由层不要各写一份。
     */
    public String executorIdOf(Workspace p) {
        if (isLocal(p)){ return p.getExecutorId(); }
        if (isSshAlias(p)){ return com.wenqu.ai.ssh.SshAliasIds.virtualId(p.getExecutorId(), p.getSshAlias()); }
        return null;
    }

    /** 新建/重绑时的入参：绝对路径 + 可选别名（空=取目录名）。 */
    public record RootSpec(String path, String alias) {
    }

    /**
     * 规范化目录清单：至少一项、最多 8 项；路径必须绝对；别名缺失取目录名并自动去重；
     * 同一路径不能绑两次（用户的同一个文件夹在一个工作区里出现两遍只会让移动/删除指代不清）。
     */
    private static List<RootSpec> normalizeRoots(List<RootSpec> roots) {
        if (roots == null || roots.isEmpty()) {
            throw new IllegalArgumentException("请先选择至少一个源文件夹");
        }
        if (roots.size() > 8) {
            throw new IllegalArgumentException("一个工作区最多绑定 8 个文件夹");
        }
        List<RootSpec> out = new ArrayList<>();
        LinkedHashSet<String> seenPaths = new LinkedHashSet<>();
        LinkedHashSet<String> seenAliases = new LinkedHashSet<>();
        for (RootSpec raw : roots) {
            String path = requireUniquePath(raw, seenPaths);
            String alias = resolveAlias(raw, path);
            String unique = uniqueAlias(alias, seenAliases);
            out.add(new RootSpec(path.replaceAll("[/\\\\]+$", ""), unique));
        }
        return out;
    }

    private static String requireUniquePath(RootSpec raw, LinkedHashSet<String> seenPaths) {
        String path = raw == null || raw.path() == null ? "" : raw.path().trim();
        if (path.isEmpty()) {
            throw new IllegalArgumentException("文件夹路径不能为空");
        }
        if (!isAbsolutePath(path)) {
            throw new IllegalArgumentException("文件夹必须是那台电脑上的绝对路径：" + path);
        }
        if (!seenPaths.add(path)) {
            throw new IllegalArgumentException("同一个文件夹不能重复添加：" + path);
        }
        return path;
    }

    private static String resolveAlias(RootSpec raw, String path) {
        String alias = raw.alias() == null ? "" : raw.alias().trim();
        if (alias.isEmpty()){ alias = baseName(path); }
        if (alias.length() > 60){ alias = alias.substring(0, 60); }
        if (alias.isEmpty() || ".".equals(alias) || "..".equals(alias)
                || alias.indexOf('/') >= 0 || alias.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("文件夹名称不合法：" + alias);
        }
        return alias;
    }

    private static String uniqueAlias(String alias, LinkedHashSet<String> seenAliases) {
        String unique = alias;
        int n = 2;
        while (!seenAliases.add(unique.toLowerCase(Locale.ROOT))) {
            unique = alias + "-" + n++;
        }
        return unique;
    }

    private static boolean isAbsolutePath(String path) {
        if (path.startsWith("/")){ return true; }
        return path.length() >= 3 && Character.isLetter(path.charAt(0))
                && path.charAt(1) == ':' && (path.charAt(2) == '/' || path.charAt(2) == '\\');
    }

    private static String baseName(String path) {
        String p = path == null ? "" : path.replaceAll("[/\\\\]+$", "");
        int slash = Math.max(p.lastIndexOf('/'), p.lastIndexOf('\\'));
        String name = slash >= 0 ? p.substring(slash + 1) : p;
        return name.isBlank() ? "文件夹" : name;
    }

    private void insertRoots(String uid, String workspaceId, List<RootSpec> roots) {
        for (int i = 0; i < roots.size(); i++) {
            RootSpec r = roots.get(i);
            WorkspaceRoot row = new WorkspaceRoot();
            row.setUid(uid);
            row.setWorkspaceId(workspaceId);
            row.setAlias(r.alias());
            row.setPath(r.path());
            row.setPrimaryRoot(i == 0 ? WorkspaceRoot.PRIMARY : WorkspaceRoot.ADDITIONAL);
            row.setSortNo(i);
            row.setCreateTime(java.time.LocalDateTime.now());
            projectRootMapper.insert(row);
        }
    }

    /** 更新工作区设置的入参包：各字段都是「传才改」（null = 不动）。 */
    public record WorkspaceUpdate(String name, Boolean memoryIsolated, String icon, String color) {
    }

    /**
     * 更新工作区设置：名称 / 记忆隔离 / 外观。各参数都是「传才改」（null = 不动）。
     */
    public Workspace update(String uid, String workspaceId, WorkspaceUpdate update) {
        Workspace p = ownedWorkspace(uid, workspaceId);
        boolean changed = false;
        if (update != null) {
            changed |= applyIcon(p, update.icon());
            changed |= applyColor(p, update.color());
            changed |= applyName(p, update.name());
            changed |= applyMemoryIsolated(p, update.memoryIsolated());
        }
        if (changed) {
            p.setUpdateTime(java.time.LocalDateTime.now());
            projectMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Workspace>()
                    .eq(Workspace::getId, p.getId())
                    .set(Workspace::getName, p.getName())
                    .set(Workspace::getMemoryIsolated, p.getMemoryIsolated())
                    // 外观两列也必须进列集：漏了它们，接口照样返回「已保存」和带 icon/color 的 DTO，
                    // 库里却一个字没动，刷新/重进后图标颜色又回到默认——比直接报错更难查
                    .set(Workspace::getIcon, p.getIcon())
                    .set(Workspace::getColor, p.getColor())
                    .set(Workspace::getUpdateTime, p.getUpdateTime()));
            log.info("[WORKSPACE] 更新工作区设置 uid={} id={} name={} memoryIsolated={} icon={} color={}",
                    uid, p.getId(), p.getName(), p.getMemoryIsolated(), p.getIcon(), p.getColor());
        }
        return p;
    }

    private static boolean applyIcon(Workspace p, String icon) {
        if (icon == null){ return false; }
        p.setIcon(icon.isBlank() ? null : icon.trim());
        return true;
    }

    private static boolean applyColor(Workspace p, String color) {
        if (color == null){ return false; }
        p.setColor(color.isBlank() ? null : color.trim());
        return true;
    }

    private static boolean applyName(Workspace p, String name) {
        if (name == null){ return false; }
        String n = name.trim();
        if (!Workspace.PURPOSE_CONVERSATION.equals(p.getPurpose()) && n.isEmpty()) {
            throw new IllegalArgumentException("工作区名不能为空");
        }
        if (n.length() > MAX_NAME_LEN) {
            throw new IllegalArgumentException("工作区名过长（最多 " + MAX_NAME_LEN + " 字）");
        }
        p.setName(n.isEmpty() ? null : n);
        return true;
    }

    private static boolean applyMemoryIsolated(Workspace p, Boolean memoryIsolated) {
        if (memoryIsolated == null){ return false; }
        if (Workspace.PURPOSE_CONVERSATION.equals(p.getPurpose())) {
            throw new IllegalArgumentException("「会话」栏不是一个工作区，没有记忆隔离可开");
        }
        p.setMemoryIsolated(Boolean.TRUE.equals(memoryIsolated) ? 1 : 0);
        return true;
    }

    /**
     * 归档 / 恢复工作区。
     * <p>归档不是删除：会话与产物一条不动，只把这个容器从"正在推进"降级为"已收工"。
     * conversation 工作区（快速对话）不允许归档（它是侧栏「会话」栏那批无工作区会话的归属根）。
     * <p><b>归档即停活</b>：归属该工作区的已启用定时任务会被自动停用（打快照标记），
     * 恢复时只还原被归档停掉的那一批——用户自己停用的任务不会被擅自放跑。
     * 没有这条，「归档」只是折起侧栏，任务周一早上照跑照烧额度，与"收工"的字面意思相反。
     */
    public Workspace setStatus(String uid, String workspaceId, String status) {
        Workspace p = ownedWorkspace(uid, workspaceId);
        if (!Workspace.STATUS_ACTIVE.equals(status) && !Workspace.STATUS_ARCHIVED.equals(status)) {
            throw new IllegalArgumentException("状态只能是 active 或 archived");
        }
        if (Workspace.STATUS_ARCHIVED.equals(status) && Workspace.PURPOSE_CONVERSATION.equals(p.getPurpose())) {
            throw new IllegalArgumentException("「会话」栏不是一个工作区，不能归档");
        }
        if (Workspace.STATUS_ARCHIVED.equals(status)) {
            ScheduledJobService jobs = scheduledJobProvider.getIfAvailable();
            if (jobs == null) {
                // fail-loud：停不掉任务却把工作区归档了，等于悄悄违背"收工"语义
                throw new IllegalStateException("定时任务组件暂不可用，暂时无法归档工作区，请稍后重试");
            }
            jobs.pauseByArchive(p.getId());
        } else if (Workspace.STATUS_ARCHIVED.equals(p.getStatus())) {
            // 仅「已归档 → 恢复」时还原；本来就是 active 的重复置位不动作
            ScheduledJobService jobs = scheduledJobProvider.getIfAvailable();
            if (jobs != null){ jobs.resumeByArchive(p.getId()); }
        }
        p.setStatus(status);
        p.setUpdateTime(java.time.LocalDateTime.now());
        projectMapper.updateById(p);
        log.info("[WORKSPACE] 工作区 {} 状态改为 {}", p.getId(), status);
        return p;
    }

    /**
     * 该会话所属工作区是否开了「记忆隔离」（干净房间：不注入本人个人记忆、也不写入）。
     * <p>消费方只有引擎的记忆闸（{@code AgentscopeChatEngine} 装配期）——按游客档全关
     * （hooks 与 memory_* 工具同关）：只关 hooks 仍会注入 MEMORY.md，那就不是隔离。
     * 会话不挂工作区一律 false（「会话」栏照常共用个人记忆）。
     */
    public boolean memoryIsolatedOfSession(String sessionId) {
        Workspace p = projectOfSession(sessionId);
        return p != null && p.getMemoryIsolated() != null && p.getMemoryIsolated() == 1;
    }

    private static final int MAX_NAME_LEN = 60;
}
