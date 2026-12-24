package com.wenqu.ai.service.sandbox;

import java.util.List;
import java.util.function.Supplier;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import com.wenqu.ai.executor.ExecutorRegistry;
import com.wenqu.ai.sandbox.ProvisionerSandboxBackend;
import com.wenqu.ai.sandbox.ProvisionerSandboxProvider;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.workspace.EffectiveWorkspace;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.service.workspace.WorkspaceTurnChangesService;
import com.wenqu.ai.service.session.SessionWorkspaceService;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.sandbox.SandboxContext;

/**
 * 沙盒生命周期与 backend 装配（本工程特有的那一层薄壳）。
 *
 * <p><b>作用域：显式工作区走直连执行后端，服务器沙盒只服务无工作区会话。</b>
 * 沙盒 identity 由 {@code sha256(uid + ":" + scopeId)} 决定
 * （见 {@code ProvisionerSandboxProvider#sandboxIdForThread}）。显式工作区（本机目录 / SSH）
 * 的 cwd 与文件走绑定的执行器，<b>不经服务器沙盒</b>——给它再建一个容器只会把文件弄成两份。
 * 服务器沙盒的 scope 由 {@link #scopeOf} 决定：默认 = 会话 id；
 * {@code sandbox.userScope=true} 时 = uid（同一用户的无工作区会话复用一个容器，配合热池）。
 * {@code workdirPath} 恒为 null，文件都落在沙盒的 user-data 虚拟根下。
 *
 * <p>释放不靠「run 结束」（本工程没有 run 队列），而是<b>空闲回收</b>
 * （{@link #releaseIdle()}，由 {@code ScheduleCenter} 定期调用）——否则每个用过沙盒的会话都会永久留一个容器。
 *
 * <p><b>已知取舍（如实记录，不是待修 bug）</b>：同一工作区下<b>并发</b>的多个会话共用同一容器，
 * 彼此的 shell 进程与文件系统可见。会话级已有一轮互斥（{@code ChatRuntime#tryBeginTurn}），
 * 跨会话没有。当前不补工作区级互斥——真出现并发工作流需求时，补法是在 {@code c_ai_workspace} 上加一把
 * 轮级锁，而不是再拆沙盒。
 *
 * @author yuanke
 */
@Service
public class SandboxService {

    /** 空闲多久回收沙盒（分钟）；≤0 表示不自动回收。 */
    private static final String KEY_IDLE_RELEASE_MINUTES = "sandbox.idleReleaseMinutes";

    private final SandboxWorkspaceResolver workspaceResolver;
    private final SandboxBackendFactory backendFactory;
    private final SandboxWorkspaceFsFactory workspaceFsFactory;
    private final SandboxProvisionPool provisionPool;

    public SandboxService(ProvisionerSandboxProvider provider, WorkspaceService projectService,
                          ConfigService configService,
                          ExecutorRegistry executorRegistry,
                          WorkspaceTurnChangesService turnChanges,
                          SessionWorkspaceService sessionWorkspace) {
        SandboxWorkspaceResolver resolver = new SandboxWorkspaceResolver(projectService, configService,
                sessionWorkspace);
        this.workspaceResolver = resolver;
        this.backendFactory = new SandboxBackendFactory(provider, projectService, resolver);
        SandboxWorkspaceFsDeps fsDeps = new SandboxWorkspaceFsDeps(configService);
        this.workspaceFsFactory = new SandboxWorkspaceFsFactory(provider, projectService, executorRegistry,
                turnChanges, resolver, fsDeps.chatScratch, fsDeps.memoryRouting);
        SandboxContextFactory contextFactory = new SandboxContextFactory(provider, projectService,
                configService, resolver);
        this.provisionPool = new SandboxProvisionPool(configService, provider, contextFactory);
    }

    /**
     * 本会话这一轮是否走本机执行器目录（会按需解析并创建会话目录）。
     * 供引擎的「文件系统是否可用」判据用——本机后端没有 SandboxContext，不能拿 sandboxAttached 代判。
     */
    public boolean localSessionWorkspace(String sessionId, String uid) {
        return workspaceResolver.localSessionWorkspace(sessionId, uid);
    }

    /** 本轮因执行器离线退回云端时给用户的一句说明；null=无需提示。 */
    public String sessionWorkspaceNotice(String sessionId, String uid) {
        return workspaceResolver.sessionWorkspaceNotice(sessionId, uid);
    }

    /** 这条会话是否已经钉住本机后端（只读库、不探测、不建目录）：分档粘性用。 */
    public boolean pinnedLocalSessionWorkspace(String sessionId) {
        return workspaceResolver.pinnedLocalSessionWorkspace(sessionId);
    }

    /** 已钉住的本机工作区根（只读库、不探测、不建目录）：提示词装配期用，不能有建目录副作用。 */
    public String pinnedLocalWorkspaceRoot(String sessionId) {
        return workspaceResolver.pinnedLocalWorkspaceRoot(sessionId);
    }

    /**
     * 工作区后端的实例键：框架实例把文件系统烤在 build 期，工作根/后端任一变化都必须重建。
     * <p>实现即 {@link #resolveWorkspace(String, String, boolean)} 的 key 字段——单一真相源，
     * 不许在这里另算一份（两份实现漂移正是"key 变了但 FS 仍旧"的根因）。
     */
    public String sessionWorkspaceKey(String sessionId, String uid) {
        return workspaceResolver.sessionWorkspaceKey(sessionId, uid);
    }

    /**
     * 解析本轮工作目录的<b>完整描述</b>——所有 build 期消费者（实例键、文件系统、prompt、
     * guard roots、技能根）必须共用这一份，不许各自查库再算一遍。
     *
     * @param wantsSandbox 本轮是否工作区档；聊天档返回 scratch 形态（无 shell、无容器）
     */
    public EffectiveWorkspace resolveWorkspace(String sessionId, String uid, boolean wantsSandbox) {
        return workspaceResolver.resolveWorkspace(sessionId, uid, wantsSandbox);
    }

    /**
     * 本轮会话工作区的解析结果（含后端、执行器、根目录与离线回退说明）。
     * <p>与 {@link #pinnedLocalWorkspaceRoot} 的区别：后者只读库里的钉住值，这里返回本轮实际后端——
     * 执行器离线时会是 cloud，提示词必须据此渲染，不能拿库里的本机路径骗模型。
     * <p>显式工作区返回 null（它不走这条解析链）。
     */
    public SessionWorkspaceService.Workspace sessionWorkspaceOf(String sessionId, String uid) {
        return workspaceResolver.sessionWorkspaceOf(sessionId, uid);
    }

    /**
     * 取当前会话的沙盒 backend（懒创建：首次使用才向 provisioner 申请沙盒）。
     */
    public ProvisionerSandboxBackend backend(String sessionId, String uid) {
        return backendFactory.backend(sessionId, uid);
    }

    /**
     * 取当前会话的沙盒 backend，并带上本轮的写入边界。
     *
     * @param unrestrictedWrites {@code danger-full-access} 权限档位：true 时写类工具不再限定在
     *                           沙盒根目录内。默认 false——**沙盒的文件写入边界本来就在这个类这一层**，
     *                           档位要改变它必须经这里传进来，否则「全自主」只是个标签。
     */
    public ProvisionerSandboxBackend backend(String sessionId, String uid, boolean unrestrictedWrites) {
        return backendFactory.backend(sessionId, uid, unrestrictedWrites);
    }

    /** 不知道本轮装配结果时的取法（技能清单等旁路）：按「沙盒可用」处理，与既有行为一致。 */
    public AbstractFilesystem frameworkFilesystem(String sessionId, String uid, boolean unrestrictedWrites) {
        return workspaceFsFactory.frameworkFilesystem(sessionId, uid, unrestrictedWrites);
    }

    public AbstractFilesystem frameworkFilesystem(String sessionId, String uid, boolean unrestrictedWrites,
                                                 boolean sandboxReady) {
        return workspaceFsFactory.frameworkFilesystem(sessionId, uid, unrestrictedWrites, sandboxReady);
    }

    /**
     * 带本轮解析结果的取法（引擎 build 期专用）：ew 与实例键同源，FS 不会和 key/prompt 漂移。
     */
    public AbstractFilesystem frameworkFilesystem(EffectiveWorkspace ew, boolean unrestrictedWrites,
                                                  boolean sandboxReady, String memoryAgentId) {
        return workspaceFsFactory.frameworkFilesystem(ew, unrestrictedWrites, sandboxReady, memoryAgentId);
    }

    /** 同上，但「是否放开越界写」按调用现取（权限档位中途切换后下一次文件调用即生效）。 */
    public AbstractFilesystem frameworkFilesystem(EffectiveWorkspace ew, Supplier<Boolean> unrestrictedWrites,
                                                  boolean sandboxReady, String memoryAgentId) {
        return workspaceFsFactory.frameworkFilesystem(ew, unrestrictedWrites, sandboxReady, memoryAgentId);
    }

    /**
     * 带智能体记忆域的重载：{@code memoryAgentId} 非空 = 本轮记忆路由到
     * {@code {uid}/agents/{agentId}} 专属根（智能体 memory_mode=专属/叠加，引擎侧已过总闸与三态判定）；
     * 空 = 用户根。
     */
    public AbstractFilesystem frameworkFilesystem(String sessionId, String uid, boolean unrestrictedWrites,
                                                 boolean sandboxReady, String memoryAgentId) {
        return workspaceFsFactory.frameworkFilesystem(sessionId, uid, unrestrictedWrites, sandboxReady,
                memoryAgentId);
    }

    /** 同上，但「是否放开越界写」按调用现取（权限档位中途切换后下一次文件调用即生效）。 */
    public AbstractFilesystem frameworkFilesystem(String sessionId, String uid,
                                                 Supplier<Boolean> unrestrictedWrites,
                                                 boolean sandboxReady, String memoryAgentId) {
        return workspaceFsFactory.frameworkFilesystem(sessionId, uid, unrestrictedWrites, sandboxReady,
                memoryAgentId);
    }

    public AbstractFilesystem chatScratchFilesystem(String sessionId, String uid) {
        return workspaceFsFactory.chatScratchFilesystem(sessionId, uid);
    }

    /** 带智能体记忆域的重载（对外能力第二批）：memoryAgentId 非空 = 记忆路由到智能体专属根 */
    public AbstractFilesystem chatScratchFilesystem(String sessionId, String uid, String memoryAgentId) {
        return workspaceFsFactory.chatScratchFilesystem(sessionId, uid, memoryAgentId);
    }

    /**
     * 热池预热：把该用户的用户级沙盒提前建好。
     */
    public void prewarmUser(String uid) {
        provisionPool.prewarmUser(uid);
    }

    /**
     * 清理聊天档宿主临时目录：按会话目录的最后修改时间，删掉超过
     * {@code cleanup.tempFileRetentionDays}（临时件档）的整棵目录（含用户空壳）。返回删除的会话目录数。
     */
    public int cleanupChatScratch() {
        return workspaceFsFactory.cleanupChatScratch();
    }

    /**
     * 产框架侧的 {@link SandboxContext}。
     */
    public SandboxContext frameworkSandboxContext(String sessionId, String uid, boolean unrestrictedWrites) {
        return provisionPool.frameworkSandboxContext(sessionId, uid, unrestrictedWrites);
    }

    /**
     * {@link #frameworkSandboxContext} 的有界版：聊天开轮只等 10 秒。
     */
    public SandboxContext frameworkSandboxContextBounded(String sessionId, String uid, boolean unrestrictedWrites) {
        return provisionPool.frameworkSandboxContextBounded(sessionId, uid, unrestrictedWrites);
    }

    /** 停服务时把还在跑的装配线程放掉（daemon 不拦退出，这里只是让热重启/测试干净）。 */
    @PreDestroy
    public void shutdownAttachPool() {
        provisionPool.shutdownAttachPool();
    }

    /**
     * 探测当前会话的沙盒是否在运行（discover 不创建——浏览面板绝不能有「看一眼就把容器拉起来」的副作用）。
     * 探测失败（provisioner 不可达等）按不可用处理，返回 false 不抛错。
     */
    public boolean available(String sessionId, String uid) {
        return backendFactory.available(sessionId, uid);
    }

    /**
     * 取「不创建」的沙盒 backend：供浏览端点使用。沙盒未运行时首次连接即抛
     * RuntimeException（sandbox is unavailable）——调用方自行转成可读状态，不产生容器。
     * <p>刻意<b>不带进程归属标记</b>：这条口子只读不跑用户的命令，「后台进程」那一路走的也是
     * {@code executeUntracked}（扫描进程自己出现在扫描结果里，那张卡就永远关不掉）。
     */
    public ProvisionerSandboxBackend backendIfPresent(String sessionId, String uid) {
        return backendFactory.backendIfPresent(sessionId, uid);
    }

    /**
     * 本进程里该用户<b>还活着</b>的沙盒 backend（不创建、不探 provisioner，只读连接缓存）。
     */
    public List<ProvisionerSandboxBackend> liveBackends(String uid) {
        return backendFactory.liveBackends(uid);
    }

    /** 沙盒内用户数据虚拟根（可读写区，浏览面板的默认起点；默认 /home/gem/user-data）。 */
    public String userDataRoot() {
        return backendFactory.userDataRoot();
    }

    /**
     * 立即释放某会话的沙盒。
     * <p><b>注意作用域</b>：工作区会话的沙盒是按工作区 id 缓存的，必须用同一个作用域释放，
     * 否则「按会话 id 释放」会找不到容器而静默留下一个（这正是本类最容易写错的一处）。
     */
    public void release(String sessionId, String uid) {
        backendFactory.release(sessionId, uid);
    }

    /**
     * 回收空闲沙盒（由 {@code ScheduleCenter} 的「沙盒空闲回收」任务定期调用）。
     *
     * @return 实际回收的数量
     */
    public int releaseIdle() {
        return backendFactory.releaseIdle();
    }

    /** 空闲回收阈值（分钟），供调度侧读取间隔之外的一致性校验。 */
    public int idleReleaseMinutes() {
        return backendFactory.idleReleaseMinutes();
    }

    /** 空闲回收任务的执行间隔（毫秒，≤0 = 暂停）。 */
    public int cleanupIntervalMs() {
        return backendFactory.cleanupIntervalMs();
    }

    /** 配置键名（供设置页文案与排障引用）。 */
    public static String idleReleaseMinutesKey() {
        return KEY_IDLE_RELEASE_MINUTES;
    }
}
