package com.wenqu.ai.service.project;

import com.wenqu.ai.executor.ExecutorRegistry;
import com.wenqu.ai.model.Project;
import com.wenqu.ai.model.ProjectItem;
import com.wenqu.ai.model.ProjectRoot;
import com.wenqu.ai.service.ProjectService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import com.wenqu.ai.vo.project.ProjectItemVo;
import com.wenqu.ai.vo.project.ProjectRootVo;
import com.wenqu.ai.vo.project.ProjectRowVo;

import java.util.ArrayList;
import java.util.List;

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

    public ProjectRowVo toDto(Project p) {
        String execId = projectService.executorIdOf(p);
        return new ProjectRowVo(
                p.getId(),
                p.getName(),
                p.getSelectionStatus(),
                p.getStatus(),
                // implicit 容器没有名字；它不是用户建的工作区，界面上就是侧栏那一栏「会话」，
                // 不另造「会话」栏「兜底容器」这种界面上不存在的名词，也不把这个词写进库里。
                p.getName() == null || p.getName().isBlank() ? "会话" : p.getName(),
                p.getMemoryIsolated() == null ? 0 : p.getMemoryIsolated(),
                Project.SELECTION_IMPLICIT.equals(p.getSelectionStatus()),
                projectService.isLocal(p),
                projectService.isSshAlias(p),
                p.getSshAlias() == null ? "" : p.getSshAlias(),
                p.getBackendType() == null ? Project.BACKEND_LOCAL : p.getBackendType(),
                // executorId 一律指「本机执行器设备」（前端绑定目录/显示在线用）；
                // 服务端 SSH 主机为空，本机别名是那台设备的 id。真正的后端路由 id 另给 executorVirtualId。
                p.getExecutorId() == null ? "" : p.getExecutorId(),
                execId == null ? "" : execId,
                execId != null && !execId.isBlank() && executorRegistry.online(execId),
                rootDtos(projectService.rootsOf(p)),
                p.getIcon() == null ? "" : p.getIcon(),
                p.getColor() == null ? "" : p.getColor(),
                p.getCreateTime() == null ? null : p.getCreateTime().toString());
    }

    private List<ProjectRootVo> rootDtos(List<ProjectRoot> projectRoots) {
        List<ProjectRootVo> roots = new ArrayList<>();
        for (ProjectRoot r : projectRoots) {
            roots.add(new ProjectRootVo(r.getId(), r.getAlias(), r.getPath(),
                    r.getPrimaryRoot() != null && r.getPrimaryRoot() == ProjectRoot.PRIMARY));
        }
        return roots;
    }

    public ProjectItemVo toItemDto(ProjectItem it) {
        return new ProjectItemVo(it.getId(), it.getProjectId(), it.getTitle(), it.getNote(), it.getStatus(),
                it.getSessionId(), it.getSortNo(),
                it.getCreateTime() == null ? null : it.getCreateTime().toString(),
                it.getUpdateTime() == null ? null : it.getUpdateTime().toString());
    }
}
