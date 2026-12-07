package com.wenqu.ai.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.executor.ExecutorRegistry;
import com.wenqu.ai.mapper.ArtifactMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Artifact;
import com.wenqu.ai.model.Project;
import com.wenqu.ai.model.ProjectRoot;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 会话与工作区的归属视图与迁移（从 {@link SessionService} 抽出）。
 *
 * <p>两件事共享同一个前提：会话行上的工作区字段是「看不见的后台状态」，用户能在聊天页当场
 * 看见它（{@link #workspaceOfSession}）、也能改它（{@link #moveSessionProject}）。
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
    private final ProjectService projectService;
    private final ArtifactMapper artifactMapper;
    private final ExecutorRegistry executorRegistry;

    /**
     * 当前会话所属工作区的摘要（聊天页头部标识用）：名字 + 是否已归档。
     *
     * <p>用户有权在聊天的当场看见「我现在处于哪个工作区」，否则工作区归属就是一串看不见的后台字段。
     * <p><b>没挂工作区的会话也返回</b>（{@code projectId} 留空）：它仍有会话级工作区后端
     * （本机执行器目录，离线时云端沙盒）与权限档位，聊天页的档位选择器要读这两个字段。
     * 头部标识按 {@code projectId} 是否为空决定显示，不编工作区名。
     * <p>工作区已不存在 / 非本人会话仍返回 {@code null}（标识不显示）：
     * 不编名字——界面上不存在的名词会被复述出来（与 {@code ProjectService} 同一口径）。
     * 解析失败按无工作区处理，不抛：一个标识不该让聊天页开不了场。
     */
    public Map<String, Object> workspaceOfSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return null;
        try {
            Session s = sessionMapper.selectById(sessionId);
            if (s == null || !Objects.equals(s.getUserId(), RequestUser.uid())) return null;
            String pid = s.getProjectId();
            // 没挂工作区的会话不再整条返回 null：projectId 留空表示「没有工作区标识」，
            // 其余会话级字段（后端 / 档位）照常带出，聊天页的档位选择器据此可用。
            Project p = (pid == null || pid.isBlank()) ? null : projectService.byId(pid);
            if (p == null && pid != null && !pid.isBlank()) return null;   // 工作区已不存在：标识不显示
            Map<String, Object> m = new LinkedHashMap<>();
            putProject(m, p);
            putRoots(m, p);
            putSessionBackend(m, s);
            // 权限档位：显式工作区与隐式会话都认（隐式会话现在也有本机目录/云端沙盒）
            m.put("permissionPreset", s.getPermissionPreset() == null ? "" : s.getPermissionPreset());
            return m;
        } catch (Exception e) {
            log.warn("[PROJECT] 会话工作区标识解析失败（按无工作区处理）session={}: {}", sessionId, e.getMessage());
            return null;
        }
    }

    /** 工作区身份与后端能力（名字/归档/本机或 SSH/执行器在线）。 */
    private void putProject(Map<String, Object> m, Project p) {
        m.put("projectId", p == null ? "" : p.getId());
        // implicit 兜底容器没有名字：显示「会话」（与侧栏那一栏同名，不另造名词）
        m.put("name", p == null || p.getName() == null || p.getName().isBlank() ? "会话" : p.getName());
        m.put("implicit", p == null || Project.SELECTION_IMPLICIT.equals(p.getSelectionStatus()));
        m.put("archived", p != null && Project.STATUS_ARCHIVED.equals(p.getStatus()));
        m.put("isLocal", p != null && projectService.isLocal(p));
        m.put("isSshAlias", p != null && projectService.isSshAlias(p));
        m.put("sshAlias", p == null || p.getSshAlias() == null ? "" : p.getSshAlias());
        String execId = p == null ? null : projectService.executorIdOf(p);
        m.put("executorId", execId == null ? "" : execId);
        m.put("executorOnline", execId != null && !execId.isBlank() && executorRegistry.online(execId));
    }

    /** 目录清单：聊天页标题的悬浮提示与「本机文件」入口要用；不把绝对路径塞进页面正文 */
    private void putRoots(Map<String, Object> m, Project p) {
        List<Map<String, Object>> roots = new ArrayList<>();
        if (p != null) {
            for (ProjectRoot r : projectService.rootsOf(p)) {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("alias", r.getAlias());
                one.put("path", r.getPath());
                one.put("primary", r.getPrimaryRoot() != null && r.getPrimaryRoot() == ProjectRoot.PRIMARY);
                roots.add(one);
            }
        }
        m.put("roots", roots);
    }

    /** 会话级工作区后端（本机执行器目录 / 离线时云端沙盒）：界面按它决定档位选择器与文件栏文案。 */
    private void putSessionBackend(Map<String, Object> m, Session s) {
        m.put("wsBackend", s.getWsBackend() == null ? "" : s.getWsBackend());
        m.put("wsRoot", s.getWsRoot() == null ? "" : s.getWsRoot());
        m.put("wsExecutorId", s.getWsExecutorId() == null ? "" : s.getWsExecutorId());
        boolean executorOnline = s.getWsExecutorId() != null && !s.getWsExecutorId().isBlank()
                && executorRegistry.online(s.getWsExecutorId());
        m.put("wsExecutorOnline", executorOnline);
        boolean pinnedLocal = SessionWorkspaceService.BACKEND_LOCAL.equals(s.getWsBackend());
        m.put("sessionLocal", pinnedLocal);
        // 本轮实际后端：钉住本机但执行器离线时文件在云端沙盒，文件栏文案要跟着变
        boolean pinnedOnline = pinnedLocal && executorOnline;
        m.put("wsEffective", pinnedLocal ? (pinnedOnline ? "local" : "cloud")
                : (SessionWorkspaceService.BACKEND_CLOUD.equals(s.getWsBackend()) ? "cloud" : ""));
    }

    /**
     * 把会话移动到另一个工作区，或摘掉归属（{@code projectId} 空/{@code __none__}）。
     *
     * <p><b>为什么必须有</b>：会话的工作区此前只在创建时定一次。用户在「会话」里聊开了才想起
     * 该归到某个工作区时，只能重开对话——历史带不走，工作区退化成"建会话前的选择题"。
     * <p><b>产物跟着一起走</b>：产物归属由会话反推而来，不跟着走会出现「上下文在新家、
     * 成果在旧家」的撕裂。
     * <p><b>如实边界（前端必须说）</b>：此前在旧工作区目录里产生的文件仍留在原处
     * （沙盒 workdir 按工作区分片，已落盘的文件不搬家），移动后新写的文件才进新工作区。
     * <p>归档区可以作为目标（整理动作不产生新执行）；来源是不是归档区无所谓。
     */
    public void moveSessionProject(String uid, String sessionId, String projectId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new BizException("缺少会话标识");
        }
        Session s = sessionMapper.selectById(sessionId);
        if (s == null || !Objects.equals(s.getUserId(), uid)) {
            throw new BizException("会话不存在或不属于你");
        }
        String target = projectService.resolveMoveTarget(uid, projectId);
        if (Objects.equals(target, s.getProjectId())) return;   // 幂等：原地移动直接成功
        // 目标不是真工作区（摘归属 / implicit 兜底容器）时，权限档位一起清掉：
        // 档位只对工作区有意义，留着会在一个没有工作区目录的会话上悄悄生效，而界面上已经没有改它的入口
        Project targetProject = target == null ? null : projectService.byId(target);
        boolean dropPreset = targetProject == null
                || Project.SELECTION_IMPLICIT.equals(targetProject.getSelectionStatus());
        var sessionUpdate = new LambdaUpdateWrapper<Session>()
                .eq(Session::getId, sessionId)
                .set(Session::getProjectId, target);
        if (dropPreset) sessionUpdate.set(Session::getPermissionPreset, null);
        // 置空必须走 wrapper 显式 set：updateById 的 NOT_NULL 策略会跳过 null 列（摘归属会静默失效）
        sessionMapper.update(null, sessionUpdate);
        artifactMapper.update(null, new LambdaUpdateWrapper<Artifact>()
                .eq(Artifact::getSessionId, sessionId)
                .set(Artifact::getProjectId, target));
        log.info("[PROJECT] 会话移动工作区 uid={} sid={} {} → {}（产物随行）", uid, sessionId, s.getProjectId(), target);
    }
}
