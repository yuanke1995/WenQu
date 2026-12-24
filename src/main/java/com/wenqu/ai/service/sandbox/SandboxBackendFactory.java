package com.wenqu.ai.service.sandbox;

import java.util.ArrayList;
import java.util.List;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.sandbox.ProvisionerSandboxBackend;
import com.wenqu.ai.sandbox.ProvisionerSandboxProvider;
import com.wenqu.ai.service.workspace.WorkspaceService;
import lombok.extern.slf4j.Slf4j;

/**
 * 沙盒 backend 取用与生命周期操作。
 */
@Slf4j
class SandboxBackendFactory {

    private final ProvisionerSandboxProvider provider;
    private final WorkspaceService projectService;
    private final SandboxWorkspaceResolver resolver;

    SandboxBackendFactory(ProvisionerSandboxProvider provider, WorkspaceService projectService,
                          SandboxWorkspaceResolver resolver) {
        this.provider = provider;
        this.projectService = projectService;
        this.resolver = resolver;
    }

    ProvisionerSandboxBackend backend(String sessionId, String uid) {
        return backend(sessionId, uid, false);
    }

    /**
     * 取当前会话的沙盒 backend，并带上本轮的写入边界。
     *
     * @param unrestrictedWrites {@code danger-full-access} 权限档位：true 时写类工具不再限定在
     *                           沙盒根目录内。默认 false——**沙盒的文件写入边界本来就在这个类这一层**，
     *                           档位要改变它必须经这里传进来，否则「全自主」只是个标签。
     */
    ProvisionerSandboxBackend backend(String sessionId, String uid, boolean unrestrictedWrites) {
        validateContext(sessionId, uid);
        rejectExplicitWorkspace(sessionId);
        var scope = resolver.scopeOf(sessionId, uid);
        return new ProvisionerSandboxBackend(provider, scope.scopeId(), uid, scope.workdirPath(),
                true, true, unrestrictedWrites, ProvisionerSandboxBackend.procTagFor(sessionId));
    }

    private void validateContext(String sessionId, String uid) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("沙盒需要会话上下文（sessionId）");
        }
        if (uid == null || uid.isBlank()) {
            throw new IllegalArgumentException("沙盒需要用户上下文（uid）");
        }
    }

    private void rejectExplicitWorkspace(String sessionId) {
        Workspace local = projectService.projectOfSession(sessionId);
        if (local != null && !Workspace.PURPOSE_CONVERSATION.equals(local.getPurpose())) {
            // 用户建的工作区只走直连执行后端（本机执行器 / SSH 远端主机）：这里再建服务器沙盒会把文件弄成两份
            if (!projectService.isDirect(local)) {
                throw new IllegalStateException("这个工作区还没有绑定执行后端：先在设置里添加源文件夹或绑定 SSH 主机");
            }
            throw new IllegalStateException("直连工作区没有服务器沙盒：文件与命令都走绑定的执行后端");
        }
    }

    /**
     * 取「不创建」的沙盒 backend：供浏览端点使用。沙盒未运行时首次连接即抛
     * RuntimeException（sandbox is unavailable）——调用方自行转成可读状态，不产生容器。
     * <p>刻意<b>不带进程归属标记</b>：这条口子只读不跑用户的命令，「后台进程」那一路走的也是
     * {@code executeUntracked}（扫描进程自己出现在扫描结果里，那张卡就永远关不掉）。
     */
    ProvisionerSandboxBackend backendIfPresent(String sessionId, String uid) {
        validateContext(sessionId, uid);
        rejectExplicitWorkspace(sessionId);
        var scope = resolver.scopeOf(sessionId, uid);
        return new ProvisionerSandboxBackend(provider, scope.scopeId(), uid, scope.workdirPath(), false, true);
    }

    /**
     * 探测当前会话的沙盒是否在运行（discover 不创建——浏览面板绝不能有「看一眼就把容器拉起来」的副作用）。
     * 探测失败（provisioner 不可达等）按不可用处理，返回 false 不抛错。
     */
    boolean available(String sessionId, String uid) {
        if (sessionId == null || sessionId.isBlank() || uid == null || uid.isBlank()) {
            return false;
        }
        try {
            var scope = resolver.scopeOf(sessionId, uid);
            return provider.get(scope.scopeId(), uid, false, true, scope.workdirPath()) != null;
        } catch (Exception e) {
            log.debug("[SANDBOX] 探测沙盒失败 (session={}): {}", sessionId, e.getMessage());
            return false;
        }
    }

    /**
     * 本进程里该用户<b>还活着</b>的沙盒 backend（不创建、不探 provisioner，只读连接缓存）。
     *
     * <p>给「侧栏后台进程标记」这类要廉价轮询的批量取数用：没有活容器时返回空表，一个请求都不发。
     * 每个 backend 的工作目录按<b>缓存里那份连接</b>回填——作用域一旦定了工作区，工作目录就是它的一部分，
     * 传错会让 provider 认成「同一个作用域两个身份」直接抛错。
     *
     * <p><b>边界</b>：连接缓存在进程内 ⇒ 多副本部署下只看得到本副本建过/发现过的容器。
     */
    List<ProvisionerSandboxBackend> liveBackends(String uid) {
        List<ProvisionerSandboxBackend> out = new ArrayList<>();
        for (var conn : provider.liveConnections(uid)) {
            out.add(new ProvisionerSandboxBackend(provider, conn.getThreadId(), uid,
                    conn.getWorkdirPath(), false, true));
        }
        return out;
    }

    /** 沙盒内用户数据虚拟根（可读写区，浏览面板的默认起点；默认 /home/gem/user-data）。 */
    String userDataRoot() {
        return provider.virtualPathPrefix();
    }

    /**
     * 立即释放某会话的沙盒。
     * <p><b>注意作用域</b>：工作区会话的沙盒是按工作区 id 缓存的，必须用同一个作用域释放，
     * 否则「按会话 id 释放」会找不到容器而静默留下一个（这正是本类最容易写错的一处）。
     */
    void release(String sessionId, String uid) {
        var scope = resolver.scopeOf(sessionId, uid);
        provider.release(scope.scopeId(), uid, true, scope.workdirPath());
    }

    /**
     * 回收空闲沙盒（由 {@code ScheduleCenter} 的「沙盒空闲回收」任务定期调用）。
     *
     * @return 实际回收的数量
     */
    int releaseIdle() {
        int minutes = provider.idleReleaseMinutes();
        if (minutes <= 0) {
            return 0;
        }
        int released = provider.releaseIdle(minutes * 60L);
        if (released > 0) {
            log.info("[SANDBOX] 空闲回收 {} 个沙盒（空闲阈值 {} 分钟）", released, minutes);
        }
        return released;
    }

    int idleReleaseMinutes() {
        return provider.idleReleaseMinutes();
    }

    int cleanupIntervalMs() {
        return provider.cleanupIntervalMs();
    }
}
