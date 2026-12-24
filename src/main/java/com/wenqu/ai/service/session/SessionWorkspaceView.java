package com.wenqu.ai.service.session;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.executor.ExecutorRegistry;
import com.wenqu.ai.mapper.ArtifactMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Artifact;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.WorkspaceRoot;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.session.SessionWorkspaceRootVo;
import com.wenqu.ai.vo.session.SessionWorkspaceVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话与工作区的归属视图与迁移（从 {@link SessionService} 抽出）。
 *
 * <p>两件事共享同一个前提：会话行上的工作区字段是「看不见的后台状态」，用户能在聊天页当场
 * 看见它（{@link #workspaceOfSession}）、也能改它（{@link #moveSessionWorkspace}）。
 * 两者口径必须一致——界面上显示的那个工作区，就是移动时会搬走的那个。
 *
 * <p>拆出来的理由：这段逻辑全是「读会话 + 读工作区 + 拼展示/改归属」，与会话的创建、列表、
 * 消息写入无关；留在 SessionService 里会让那个类同时承担问答主链路与工作区视图两种职责。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionWorkspaceView {

    private final SessionMapper sessionMapper;
    private final WorkspaceService projectService;
    private final ArtifactMapper artifactMapper;
    private final ExecutorRegistry executorRegistry;

    /**
     * 当前会话所属工作区的摘要（聊天页头部标识用）：名字 + 是否已归档。
     *
     * <p>用户有权在聊天的当场看见「我现在处于哪个工作区」，否则工作区归属就是一串看不见的后台字段。
     * <p><b>没挂工作区的会话也返回</b>（{@code workspaceId} 留空）：它仍有会话级工作区后端
     * （本机执行器目录，离线时云端沙盒）与权限档位，聊天页的档位选择器要读这两个字段。
     * 头部标识按 {@code workspaceId} 是否为空决定显示，不编工作区名。
     * <p>工作区已不存在 / 非本人会话仍返回 {@code null}（标识不显示）：
     * 不编名字——界面上不存在的名词会被复述出来（与 {@code WorkspaceService} 同一口径）。
     * 解析失败按无工作区处理，不抛：一个标识不该让聊天页开不了场。
     */
    public SessionWorkspaceVo workspaceOfSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        try {
            Session s = sessionMapper.selectById(sessionId);
            if (s == null || !Objects.equals(s.getUserId(), RequestUser.uid())){ return null; }
            String pid = s.getWorkspaceId();
            // 没挂工作区的会话不再整条返回 null：workspaceId 留空表示「没有工作区标识」，
            // 其余会话级字段（后端 / 档位）照常带出，聊天页的档位选择器据此可用。
            Workspace p = (pid == null || pid.isBlank()) ? null : projectService.byId(pid);
            if (p == null && pid != null && !pid.isBlank()){ return null; }// 工作区已不存在：标识不显示// 工作区已不存在：标识不显示
            return toVo(s, p);
        } catch (Exception e) {
            log.warn("[WORKSPACE] 会话工作区标识解析失败（按无工作区处理）session={}: {}", sessionId, e.getMessage());
            return null;
        }
    }

    /** 会话行 + 工作区 → 视图（字段兜底口径集中在这里，避免主流程被三元表达式撑爆复杂度）。 */
    private SessionWorkspaceVo toVo(Session s, Workspace p) {
        String execId = p == null ? null : projectService.executorIdOf(p);
        boolean execOnline = online(execId);
        boolean wsOnline = online(s.getWsExecutorId());
        boolean pinnedLocal = SessionWorkspaceService.BACKEND_LOCAL.equals(s.getWsBackend());
        return new SessionWorkspaceVo(
                text(p == null ? null : p.getId()),
                workspaceName(p),
                p == null || Workspace.PURPOSE_CONVERSATION.equals(p.getPurpose()),
                p != null && Workspace.STATUS_ARCHIVED.equals(p.getStatus()),
                p != null && projectService.isLocal(p),
                p != null && projectService.isSshAlias(p),
                text(p == null ? null : p.getSshAlias()),
                text(execId),
                execOnline,
                rootsOf(p),
                text(s.getWsBackend()),
                text(s.getWsRoot()),
                text(s.getWsExecutorId()),
                wsOnline,
                pinnedLocal,
                // 本轮实际后端：钉住本机但执行器离线时文件在云端沙盒，文件栏文案要跟着变
                effectiveBackend(s.getWsBackend(), pinnedLocal, wsOnline),
                text(s.getPermissionPreset()),
                s.getKnowledgeDisabled() == null ? null : s.getKnowledgeDisabled() == 1);
    }

    /** 工作区显示名：conversation 工作区没有名字，显示「快速对话」（与侧栏那一栏同名）。 */
    private static String workspaceName(Workspace p) {
        if (p == null || p.getName() == null || p.getName().isBlank()){ return "快速对话"; }
        return p.getName();
    }

    private static String effectiveBackend(String backend, boolean pinnedLocal, boolean wsOnline) {
        if (pinnedLocal){ return wsOnline ? "local" : "cloud"; }
        return SessionWorkspaceService.BACKEND_CLOUD.equals(backend) ? "cloud" : "";
    }

    private boolean online(String executorId) {
        return executorId != null && !executorId.isBlank() && executorRegistry.online(executorId);
    }

    private static String text(String v) {
        return v == null ? "" : v;
    }

    /** 目录清单：聊天页标题的悬浮提示与「本机文件」入口要用；不把绝对路径塞进页面正文 */
    private List<SessionWorkspaceRootVo> rootsOf(Workspace p) {
        List<SessionWorkspaceRootVo> roots = new ArrayList<>();
        if (p == null){ return roots; }
        for (WorkspaceRoot r : projectService.rootsOf(p)) {
            roots.add(new SessionWorkspaceRootVo(r.getAlias(), r.getPath(),
                    r.getPrimaryRoot() != null && r.getPrimaryRoot() == WorkspaceRoot.PRIMARY));
        }
        return roots;
    }

    /**
     * 把会话移动到另一个工作区，或摘掉归属（{@code workspaceId} 空/{@code __none__}）。
     *
     * <p><b>为什么必须有</b>：会话的工作区此前只在创建时定一次。用户在「会话」里聊开了才想起
     * 该归到某个工作区时，只能重开对话——历史带不走，工作区退化成"建会话前的选择题"。
     * <p><b>产物跟着一起走</b>：产物归属由会话反推而来，不跟着走会出现「上下文在新家、
     * 成果在旧家」的撕裂。
     * <p><b>如实边界（前端必须说）</b>：此前在旧工作区目录里产生的文件仍留在原处
     * （沙盒 workdir 按工作区分片，已落盘的文件不搬家），移动后新写的文件才进新工作区。
     * <p>归档区可以作为目标（整理动作不产生新执行）；来源是不是归档区无所谓。
     */
    public void moveSessionWorkspace(String uid, String sessionId, String workspaceId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new BizException("缺少会话标识");
        }
        Session s = sessionMapper.selectById(sessionId);
        if (s == null || !Objects.equals(s.getUserId(), uid)) {
            throw new BizException("会话不存在或不属于你");
        }
        String target = projectService.resolveMoveTarget(uid, workspaceId);
        if (target == null) {
            // 新模型里会话始终属于一个工作区：请求不指定目标 = 移回该用户的 conversation 工作区（快速对话）
            Workspace conversation = projectService.ensureConversationWorkspace(uid);
            target = conversation == null ? null : conversation.getId();
        }
        if (Objects.equals(target, s.getWorkspaceId())){ return; }// 幂等：原地移动直接成功
        // 会话级权限档位属于会话，移动工作区不改变它（不再随“摘归属”清空）
        var sessionUpdate = new LambdaUpdateWrapper<Session>()
                .eq(Session::getId, sessionId)
                .set(Session::getWorkspaceId, target);
        sessionMapper.update(null, sessionUpdate);
        artifactMapper.update(null, new LambdaUpdateWrapper<Artifact>()
                .eq(Artifact::getSessionId, sessionId)
                .set(Artifact::getWorkspaceId, target));
        log.info("[WORKSPACE] 会话移动工作区 uid={} sid={} {} → {}（产物随行）", uid, sessionId, s.getWorkspaceId(), target);
    }
}
