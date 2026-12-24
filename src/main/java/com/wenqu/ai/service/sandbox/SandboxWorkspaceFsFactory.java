package com.wenqu.ai.service.sandbox;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import com.wenqu.ai.executor.ExecutorRegistry;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.WorkspaceRoot;
import com.wenqu.ai.sandbox.ExecutorFilesystem;
import com.wenqu.ai.sandbox.ProvisionerSandboxBackend;
import com.wenqu.ai.sandbox.ProvisionerSandboxFilesystem;
import com.wenqu.ai.sandbox.ProvisionerSandboxProvider;
import com.wenqu.ai.service.workspace.EffectiveWorkspace;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.service.workspace.WorkspaceTurnChangesService;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import lombok.extern.slf4j.Slf4j;

/**
 * 框架侧文件系统装配：显式/隐式本机工作区、聊天档与云端沙盒。
 */
@Slf4j
class SandboxWorkspaceFsFactory {

    private final ProvisionerSandboxProvider provider;
    private final WorkspaceService projectService;
    private final ExecutorRegistry executorRegistry;
    private final WorkspaceTurnChangesService turnChanges;
    private final SandboxWorkspaceResolver resolver;
    private final SandboxChatScratch chatScratch;
    private final SandboxMemoryRouting memoryRouting;

    SandboxWorkspaceFsFactory(ProvisionerSandboxProvider provider, WorkspaceService projectService,
                              ExecutorRegistry executorRegistry, WorkspaceTurnChangesService turnChanges,
                              SandboxWorkspaceResolver resolver, SandboxChatScratch chatScratch,
                              SandboxMemoryRouting memoryRouting) {
        this.provider = provider;
        this.projectService = projectService;
        this.executorRegistry = executorRegistry;
        this.turnChanges = turnChanges;
        this.resolver = resolver;
        this.chatScratch = chatScratch;
        this.memoryRouting = memoryRouting;
    }

    AbstractFilesystem chatScratchFilesystem(String sessionId, String uid) {
        return chatScratch.chatScratchFilesystem(sessionId, uid);
    }

    AbstractFilesystem chatScratchFilesystem(String sessionId, String uid, String memoryAgentId) {
        return chatScratch.chatScratchFilesystem(sessionId, uid, memoryAgentId);
    }

    int cleanupChatScratch() {
        return chatScratch.cleanupChatScratch();
    }

    /** 不知道本轮装配结果时的取法（技能清单等旁路）：按「沙盒可用」处理，与既有行为一致。 */
    AbstractFilesystem frameworkFilesystem(String sessionId, String uid, boolean unrestrictedWrites) {
        return frameworkFilesystem(sessionId, uid, () -> unrestrictedWrites, true);
    }

    AbstractFilesystem frameworkFilesystem(String sessionId, String uid, boolean unrestrictedWrites,
                                           boolean sandboxReady) {
        return frameworkFilesystem(sessionId, uid, () -> unrestrictedWrites, sandboxReady);
    }

    AbstractFilesystem frameworkFilesystem(String sessionId, String uid, Supplier<Boolean> unrestrictedWrites,
                                           boolean sandboxReady) {
        return frameworkFilesystem(sessionId, uid, unrestrictedWrites, sandboxReady, null);
    }

    /**
     * 带本轮解析结果的取法（引擎 build 期专用）：ew 与实例键同源，FS 不会和 key/prompt 漂移。
     */
    AbstractFilesystem frameworkFilesystem(EffectiveWorkspace ew, boolean unrestrictedWrites,
                                           boolean sandboxReady, String memoryAgentId) {
        return frameworkFilesystem(ew, () -> unrestrictedWrites, sandboxReady, memoryAgentId);
    }

    AbstractFilesystem frameworkFilesystem(EffectiveWorkspace ew, Supplier<Boolean> unrestrictedWrites,
                                           boolean sandboxReady, String memoryAgentId) {
        if (ew == null) {
            return null;
        }
        String sid = ew.sessionId();
        String uidOfEw = ew.uid();
        try {
            if (ew.kind() == EffectiveWorkspace.Kind.CHAT_SCRATCH) {
                return chatScratch.chatScratchFilesystem(sid, uidOfEw, memoryAgentId);
            }
            if (ew.explicit()) {
                return explicitFilesystem(ew, sid, uidOfEw, unrestrictedWrites, memoryAgentId);
            }
            if (ew.kind() == EffectiveWorkspace.Kind.IMPLICIT_LOCAL) {
                List<ExecutorFilesystem.Root> roots = List.of(
                        new ExecutorFilesystem.Root("workspace", ew.primaryRoot(), true));
                ExecutorFilesystem executorFs = executorFilesystem(ew.executorId(), roots,
                        unrestrictedWrites, sid, uidOfEw);
                return memoryRouting.memoryRouted(executorFs, uidOfEw, memoryAgentId);
            }
            if (!sandboxReady) {
                log.warn("[SANDBOX] 本轮沙盒未装配成功，框架文件系统退回本地（不挂沙盒）: ew={}", ew.key());
                return null;
            }
            return cloudFilesystem(new CloudFsInput(ew.scopeId(), null, uidOfEw, unrestrictedWrites, sid,
                    memoryAgentId));
        } catch (Exception e) {
            log.warn("[SANDBOX] 框架文件系统装配失败 (ew={}): {}", ew.key(), e.getMessage());
            return null;
        }
    }

    private AbstractFilesystem explicitFilesystem(EffectiveWorkspace ew, String sid, String uidOfEw,
                                                  Supplier<Boolean> unrestrictedWrites, String memoryAgentId) {
        if (!projectService.isDirect(projectService.byId(ew.workspaceId()))) {
            log.warn("[SANDBOX] 工作区未绑定执行后端，文件工具不可用 project={}", ew.workspaceId());
            return null;
        }
        Workspace p = projectService.byId(ew.workspaceId());
        List<ExecutorFilesystem.Root> roots = executorRoots(p);
        if (roots.isEmpty()) {
            log.warn("[SANDBOX] 工作区没有源文件夹，文件工具不可用 project={}", ew.workspaceId());
            return null;
        }
        ExecutorFilesystem executorFs = executorFilesystem(ew.executorId(), roots, unrestrictedWrites, sid, uidOfEw);
        return memoryRouting.memoryRouted(executorFs, uidOfEw, memoryAgentId);
    }

    /**
     * 带智能体记忆域的重载：{@code memoryAgentId} 非空 = 本轮记忆路由到
     * {@code {uid}/agents/{agentId}} 专属根（智能体 memory_mode=专属/叠加，引擎侧已过总闸与三态判定）；
     * 空 = 用户根。
     */
    AbstractFilesystem frameworkFilesystem(String sessionId, String uid, boolean unrestrictedWrites,
                                           boolean sandboxReady, String memoryAgentId) {
        return frameworkFilesystem(sessionId, uid, () -> unrestrictedWrites, sandboxReady, memoryAgentId);
    }

    AbstractFilesystem frameworkFilesystem(String sessionId, String uid, Supplier<Boolean> unrestrictedWrites,
                                           boolean sandboxReady, String memoryAgentId) {
        if (sessionId == null || sessionId.isBlank() || uid == null || uid.isBlank()) {
            return null;
        }
        try {
            var scope = resolver.scopeOf(sessionId, uid);
            // 工作区 = 用户本机目录：文件/命令工具直接落到那台电脑上的执行器。
            // 用户建的工作区若还没绑目录，宁可不给文件工具，也不退回服务器沙盒——否则用户以为在改本机，
            // 实际写进了服务器的一份副本。
            Workspace boundWorkspace = projectService.projectOfSession(sessionId);
            boolean userWorkspace = boundWorkspace != null
                    && !Workspace.PURPOSE_CONVERSATION.equals(boundWorkspace.getPurpose());
            if (userWorkspace && !projectService.isDirect(boundWorkspace)) {
                log.warn("[SANDBOX] 工作区未绑定执行后端，文件工具不可用 project={}", boundWorkspace.getId());
                return null;
            }
            if (boundWorkspace != null && projectService.isDirect(boundWorkspace)) {
                List<ExecutorFilesystem.Root> roots = executorRoots(boundWorkspace);
                if (roots.isEmpty()) {
                    log.warn("[SANDBOX] 工作区没有源文件夹，文件工具不可用 project={}", boundWorkspace.getId());
                    return null;
                }
                ExecutorFilesystem executorFs = executorFilesystem(projectService.executorIdOf(boundWorkspace),
                        roots, unrestrictedWrites, sessionId, uid);
                return memoryRouting.memoryRouted(executorFs, uid, memoryAgentId);
            }
            return localOrSandboxFilesystem(new LocalFsInput(sessionId, uid, unrestrictedWrites, sandboxReady,
                    scope.scopeId(), scope.workdirPath(), memoryAgentId));
        } catch (Exception e) {
            log.warn("[SANDBOX] 框架文件系统装配失败 (session={}): {}", sessionId, e.getMessage());
            return null;
        }
    }

    private record LocalFsInput(String sessionId, String uid, Supplier<Boolean> unrestrictedWrites,
                                boolean sandboxReady, String scopeId, String workdirPath,
                                String memoryAgentId) {
    }

    private AbstractFilesystem localOrSandboxFilesystem(LocalFsInput in) {
        String sessionId = in.sessionId();
        String uid = in.uid();
        Supplier<Boolean> unrestrictedWrites = in.unrestrictedWrites();
        boolean sandboxReady = in.sandboxReady();
        String scopeId = in.scopeId();
        String workdirPath = in.workdirPath();
        String memoryAgentId = in.memoryAgentId();
        // 隐式会话的本机后端：工作区=用户电脑上的会话目录，不建容器。
        // 与显式本机工作区同形（ExecutorFilesystem + 轮身份），只是根目录由会话解析给出。
        var sessionWs = resolver.resolveSessionWorkspace(sessionId, uid);
        if (sessionWs != null && sessionWs.local()) {
            List<ExecutorFilesystem.Root> roots = List.of(
                    new ExecutorFilesystem.Root("workspace", sessionWs.rootPath(), true));
            ExecutorFilesystem executorFs = executorFilesystem(sessionWs.executorId(), roots,
                    unrestrictedWrites, sessionId, uid);
            return memoryRouting.memoryRouted(executorFs, uid, memoryAgentId);
        }
        if (!sandboxReady) {
            // 本轮装配超时/失败：别把沙盒文件系统交给框架。框架建实例时 WorkspaceManager.validate()
            // 会对它做一次 exists()，这一步恰好卡在仍在后台进行的 create 上。本轮退回本地文件系统，
            // 少几个文件工具。
            log.warn("[SANDBOX] 本轮沙盒未装配成功，框架文件系统退回本地（不挂沙盒）: session={}", sessionId);
            return null;
        }
        return cloudFilesystem(new CloudFsInput(scopeId, workdirPath, uid, unrestrictedWrites, sessionId,
                memoryAgentId));
    }

    private record CloudFsInput(String scopeId, String workdirPath, String uid,
                                Supplier<Boolean> unrestrictedWrites, String sessionId, String memoryAgentId) {
    }

    private AbstractFilesystem cloudFilesystem(CloudFsInput in) {
        String scopeId = in.scopeId();
        String workdirPath = in.workdirPath();
        String uid = in.uid();
        Supplier<Boolean> unrestrictedWrites = in.unrestrictedWrites();
        String sessionId = in.sessionId();
        String memoryAgentId = in.memoryAgentId();
        ProvisionerSandboxBackend backend = new ProvisionerSandboxBackend(
                provider, scopeId, uid, workdirPath,
                true, true, unrestrictedWrites, ProvisionerSandboxBackend.procTagFor(sessionId));
        String sandboxId = ProvisionerSandboxProvider.sandboxIdForThread(scopeId, uid);
        ProvisionerSandboxFilesystem sandboxFs = new ProvisionerSandboxFilesystem(backend, sandboxId);
        return memoryRouting.memoryRouted(sandboxFs, uid, memoryAgentId);
    }

    private List<ExecutorFilesystem.Root> executorRoots(Workspace p) {
        List<ExecutorFilesystem.Root> roots = new ArrayList<>();
        for (WorkspaceRoot r : projectService.rootsOf(p)) {
            roots.add(new ExecutorFilesystem.Root(r.getAlias(), r.getPath(),
                    r.getPrimaryRoot() != null
                            && r.getPrimaryRoot() == WorkspaceRoot.PRIMARY));
        }
        return roots;
    }

    private ExecutorFilesystem executorFilesystem(String executorId, List<ExecutorFilesystem.Root> roots,
                                                  Supplier<Boolean> unrestrictedWrites, String sessionId, String uid) {
        // 直连工作区：框架的写类调用带当前轮身份，执行器据此做「改动前捕获」（每轮文件改动）。
        // 供给方调用期读取——文件系统实例可能被框架缓存跨轮复用，不能把 turnId 烘焙进来。
        return new ExecutorFilesystem(
                executorRegistry, executorId, roots, unrestrictedWrites,
                () -> turnChanges.currentTurnId(sessionId), sessionId, uid);
    }
}
