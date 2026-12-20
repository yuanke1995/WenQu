package com.wenqu.ai.service.project;

import com.wenqu.ai.executor.ExecutorRegistry;
import com.wenqu.ai.model.Project;
import com.wenqu.ai.model.ProjectItem;
import com.wenqu.ai.model.ProjectRoot;
import com.wenqu.ai.service.ProjectService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作区响应装配：Project 行 → 前端 DTO Map（含执行器在线、根目录列表），事项行 → 事项 Map。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class ProjectViewAssembler {

    private final ProjectService projectService;
    private final ExecutorRegistry executorRegistry;

    public Map<String, Object> toDto(Project p) {
        Map<String, Object> m = new LinkedHashMap<>();
        putBasic(m, p);
        putExecutor(m, p);
        m.put("roots", rootDtos(projectService.rootsOf(p)));
        putAppearance(m, p);
        return m;
    }

    private void putBasic(Map<String, Object> m, Project p) {
        m.put("id", p.getId());
        m.put("name", p.getName());
        m.put("selectionStatus", p.getSelectionStatus());
        m.put("status", p.getStatus());
        // implicit 容器没有名字；它不是用户建的工作区，界面上就是侧栏那一栏「会话」，
        // 不另造「会话」栏「兜底容器」这种界面上不存在的名词，也不把这个词写进库里。
        m.put("displayName", p.getName() == null || p.getName().isBlank() ? "会话" : p.getName());
        m.put("memoryIsolated", p.getMemoryIsolated() == null ? 0 : p.getMemoryIsolated());
        m.put("isImplicit", Project.SELECTION_IMPLICIT.equals(p.getSelectionStatus()));
        m.put("isLocal", projectService.isLocal(p));
        m.put("isSshAlias", projectService.isSshAlias(p));
        m.put("sshAlias", p.getSshAlias() == null ? "" : p.getSshAlias());
    }

    private void putExecutor(Map<String, Object> m, Project p) {
        m.put("backendType", p.getBackendType() == null ? Project.BACKEND_LOCAL : p.getBackendType());
        String execId = projectService.executorIdOf(p);
        // executorId 一律指「本机执行器设备」（前端绑定目录/显示在线用）；
        // 服务端 SSH 主机为空，本机别名是那台设备的 id。真正的后端路由 id 另给 executorVirtualId。
        m.put("executorId", p.getExecutorId() == null ? "" : p.getExecutorId());
        m.put("executorVirtualId", execId == null ? "" : execId);
        m.put("executorOnline", execId != null && !execId.isBlank() && executorRegistry.online(execId));
    }

    private List<Map<String, Object>> rootDtos(List<ProjectRoot> projectRoots) {
        List<Map<String, Object>> roots = new ArrayList<>();
        for (ProjectRoot r : projectRoots) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("id", r.getId());
            one.put("alias", r.getAlias());
            one.put("path", r.getPath());
            one.put("primary", r.getPrimaryRoot() != null && r.getPrimaryRoot() == ProjectRoot.PRIMARY);
            roots.add(one);
        }
        return roots;
    }

    private void putAppearance(Map<String, Object> m, Project p) {
        m.put("icon", p.getIcon() == null ? "" : p.getIcon());
        m.put("color", p.getColor() == null ? "" : p.getColor());
        m.put("createTime", p.getCreateTime() == null ? null : p.getCreateTime().toString());
    }

    public Map<String, Object> toItemDto(ProjectItem it) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", it.getId());
        m.put("projectId", it.getProjectId());
        m.put("title", it.getTitle());
        m.put("note", it.getNote());
        m.put("status", it.getStatus());
        m.put("sessionId", it.getSessionId());
        m.put("sortNo", it.getSortNo());
        m.put("createTime", it.getCreateTime() == null ? null : it.getCreateTime().toString());
        m.put("updateTime", it.getUpdateTime() == null ? null : it.getUpdateTime().toString());
        return m;
    }
}
