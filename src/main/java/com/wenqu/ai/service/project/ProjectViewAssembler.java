package com.wenqu.ai.service.project;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import com.wenqu.ai.executor.ExecutorRegistry;
import com.wenqu.ai.model.Project;
import com.wenqu.ai.model.ProjectItem;
import com.wenqu.ai.model.ProjectRoot;
import com.wenqu.ai.vo.project.ProjectItemVo;
import com.wenqu.ai.vo.project.ProjectRootVo;
import com.wenqu.ai.vo.project.ProjectRowVo;
import lombok.RequiredArgsConstructor;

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
                p.getPurpose(),
                p.getStatus(),
                // conversation 工作区没有名字；它不是用户建的工作区，界面上是侧栏的「快速对话」。
                Project.PURPOSE_CONVERSATION.equals(p.getPurpose()) || p.getName() == null || p.getName().isBlank()
                        ? "快速对话" : p.getName(),
                p.getMemoryIsolated() == null ? 0 : p.getMemoryIsolated(),
                Project.PURPOSE_CONVERSATION.equals(p.getPurpose()),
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
