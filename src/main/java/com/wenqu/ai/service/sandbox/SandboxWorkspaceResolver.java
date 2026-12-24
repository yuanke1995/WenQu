package com.wenqu.ai.service.sandbox;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.WorkspaceRoot;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.workspace.EffectiveWorkspace;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.service.session.SessionWorkspaceService;

/**
 * 本轮工作目录解析：显式工作区 / 隐式本机工作区 / 聊天档 / 云端沙盒。
 */
class SandboxWorkspaceResolver {

    private final WorkspaceService projectService;
    private final ConfigService configService;
    private final SessionWorkspaceService sessionWorkspace;

    SandboxWorkspaceResolver(WorkspaceService projectService, ConfigService configService,
                             SessionWorkspaceService sessionWorkspace) {
        this.projectService = projectService;
        this.configService = configService;
        this.sessionWorkspace = sessionWorkspace;
    }

    /**
     * 本会话这一轮是否走本机执行器目录（会按需解析并创建会话目录）。
     * 供引擎的「文件系统是否可用」判据用——本机后端没有 SandboxContext，不能拿 sandboxAttached 代判。
     */
    boolean localSessionWorkspace(String sessionId, String uid) {
        SessionWorkspaceService.Workspace ws = sessionWorkspace == null
                ? null : sessionWorkspace.resolve(sessionId, uid);
        return ws != null && ws.local();
    }

    /** 本轮因执行器离线退回云端时给用户的一句说明；null=无需提示。 */
    String sessionWorkspaceNotice(String sessionId, String uid) {
        SessionWorkspaceService.Workspace ws = sessionWorkspace == null
                ? null : sessionWorkspace.resolve(sessionId, uid);
        return ws == null ? null : ws.fallbackNotice();
    }

    /** 这条会话是否已经钉住本机后端（只读库、不探测、不建目录）：分档粘性用。 */
    boolean pinnedLocalSessionWorkspace(String sessionId) {
        return sessionWorkspace != null && sessionWorkspace.pinnedLocal(sessionId);
    }

    /** 已钉住的本机工作区根（只读库、不探测、不建目录）：提示词装配期用，不能有建目录副作用。 */
    String pinnedLocalWorkspaceRoot(String sessionId) {
        return sessionWorkspace == null ? null : sessionWorkspace.pinnedLocalRoot(sessionId);
    }

    /**
     * 工作区后端的实例键：框架实例把文件系统烤在 build 期，工作根/后端任一变化都必须重建。
     * <p>实现即 {@link #resolveWorkspace(String, String, boolean)} 的 key 字段——单一真相源，
     * 不许在这里另算一份（两份实现漂移正是"key 变了但 FS 仍旧"的根因）。
     */
    String sessionWorkspaceKey(String sessionId, String uid) {
        EffectiveWorkspace ew = resolveWorkspace(sessionId, uid, true);
        return ew == null ? "" : ew.key();
    }

    /**
     * 解析本轮工作目录的<b>完整描述</b>——所有 build 期消费者（实例键、文件系统、prompt、
     * guard roots、技能根）必须共用这一份，不许各自查库再算一遍。
     *
     * @param wantsSandbox 本轮是否工作区档；聊天档返回 scratch 形态（无 shell、无容器）
     */
    EffectiveWorkspace resolveWorkspace(String sessionId, String uid, boolean wantsSandbox) {
        if (sessionId == null || sessionId.isBlank() || uid == null || uid.isBlank()) {
            return null;
        }
        Workspace bound = projectService.projectOfSession(sessionId);
        if (bound != null && !Workspace.PURPOSE_CONVERSATION.equals(bound.getPurpose())) {
            return explicitWorkspace(sessionId, uid, bound);
        }
        return conversationWorkspace(sessionId, uid, wantsSandbox);
    }

    private EffectiveWorkspace explicitWorkspace(String sessionId, String uid, Workspace bound) {
        List<WorkspaceRoot> roots = new ArrayList<>(projectService.rootsOf(bound));
        roots.sort(Comparator.comparing(r -> r.getPath() == null ? "" : r.getPath()));
        String primary = primaryOf(roots);
        List<String> paths = pathsOf(roots);
        String key = explicitKeyOf(bound, roots);
        EffectiveWorkspace.Kind kind = projectService.isSshAlias(bound)
                ? EffectiveWorkspace.Kind.EXPLICIT_SSH : EffectiveWorkspace.Kind.EXPLICIT_LOCAL;
        return new EffectiveWorkspace(sessionId, uid, key, kind, bound.getId(), paths, primary,
                projectService.executorIdOf(bound), null, false, null, bound.getName());
    }

    private static String primaryOf(List<WorkspaceRoot> roots) {
        String primary = null;
        for (WorkspaceRoot r : roots) {
            if (r.getPath() == null || r.getPath().isBlank()) {
                continue;
            }
            if (primary == null && r.getPrimaryRoot() != null
                    && r.getPrimaryRoot() == WorkspaceRoot.PRIMARY) {
                primary = r.getPath();
            }
        }
        if (primary == null) {
            primary = pathsOf(roots).stream().findFirst().orElse(null);
        }
        return primary;
    }

    private static List<String> pathsOf(List<WorkspaceRoot> roots) {
        List<String> paths = new ArrayList<>();
        for (WorkspaceRoot r : roots) {
            if (r.getPath() == null || r.getPath().isBlank()) {
                continue;
            }
            paths.add(r.getPath());
        }
        return paths;
    }

    private String explicitKeyOf(Workspace bound, List<WorkspaceRoot> roots) {
        String exec = String.valueOf(projectService.executorIdOf(bound));
        StringBuilder k = new StringBuilder("project:").append(bound.getId())
                .append("|exec=").append(exec);
        for (WorkspaceRoot r : roots) {
            k.append('|').append(r.getPath() == null ? "" : r.getPath())
                    .append(r.getPrimaryRoot() != null && r.getPrimaryRoot() == WorkspaceRoot.PRIMARY ? "*" : "");
        }
        return k.toString();
    }

    private EffectiveWorkspace conversationWorkspace(String sessionId, String uid, boolean wantsSandbox) {
        SessionWorkspaceService.Workspace ws = sessionWorkspace == null
                ? null : sessionWorkspace.resolve(sessionId, uid);
        if (wantsSandbox && ws != null && ws.local()) {
            String key = "local:" + ws.executorId() + ":" + ws.rootPath();
            return new EffectiveWorkspace(sessionId, uid, key, EffectiveWorkspace.Kind.IMPLICIT_LOCAL, null,
                    List.of(ws.rootPath()), ws.rootPath(), ws.executorId(), null, false,
                    ws.fallbackNotice(), null);
        }
        if (!wantsSandbox) {
            return new EffectiveWorkspace(sessionId, uid, "scratch:" + uid + ":" + sessionId,
                    EffectiveWorkspace.Kind.CHAT_SCRATCH, null, List.of(), null, null, null,
                    false, null, null);
        }
        SandboxScope scope = scopeOf(sessionId, uid);
        return new EffectiveWorkspace(sessionId, uid, "cloud:" + scope.scopeId(),
                EffectiveWorkspace.Kind.IMPLICIT_CLOUD, null, List.of(), null, null,
                scope.scopeId(), true, ws == null ? null : ws.fallbackNotice(), null);
    }

    /**
     * 本轮会话工作区的解析结果（含后端、执行器、根目录与离线回退说明）。
     * <p>与 {@link #pinnedLocalWorkspaceRoot} 的区别：后者只读库里的钉住值，这里返回本轮实际后端——
     * 执行器离线时会是 cloud，提示词必须据此渲染，不能拿库里的本机路径骗模型。
     * <p>显式工作区返回 null（它不走这条解析链）。
     */
    SessionWorkspaceService.Workspace sessionWorkspaceOf(String sessionId, String uid) {
        return sessionWorkspace == null ? null : sessionWorkspace.effectivePinned(sessionId);
    }

    SessionWorkspaceService.Workspace resolveSessionWorkspace(String sessionId, String uid) {
        return sessionWorkspace == null ? null : sessionWorkspace.resolve(sessionId, uid);
    }

    /**
     * 沙盒的作用域与工作目录。
     *
     * @param scopeId     交给 provider 的作用域标识（工作区 id / 会话 id），决定容器与缓存键
     * @param workdirPath 工作区目录（相对 user-data 根）；null = 沿用用户级共享工作区（旧行为）
     */
    record SandboxScope(String scopeId, String workdirPath) {
    }

    /**
     * 解析本轮沙盒落在哪个作用域。
     * <p>解析失败一律退回会话级——沙盒是"能干活"的能力，不该因为工作区归属读不到而整轮不可用。
     */
    SandboxScope scopeOf(String sessionId, String uid) {
        // 显式工作区走本机执行器，服务器沙盒只剩无工作区会话；
        // sandbox.userScope=true 时把无工作区会话收成用户级作用域——同一用户的多个会话复用同一个容器
        // （热池/热复用），文件落在用户级 user-data 里共享。默认关，保持旧会话级作用域。
        if (configService.getBoolean("sandbox.userScope", false)) {
            return new SandboxScope(uid, null);
        }
        return new SandboxScope(sessionId, null);
    }
}
