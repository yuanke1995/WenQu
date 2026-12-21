package com.wenqu.ai.service.project;

import com.wenqu.ai.dto.ProjectRootRequest;
import com.wenqu.ai.model.Project;
import com.wenqu.ai.model.ProjectRoot;
import com.wenqu.ai.service.ProjectService;

import java.util.ArrayList;
import java.util.List;

/** 工作区目录请求与领域对象之间的映射。 */
final class ProjectRoots {

    private ProjectRoots() {
    }

    static List<ProjectService.RootSpec> of(List<ProjectRootRequest> list) {
        List<ProjectService.RootSpec> roots = new ArrayList<>();
        if (list != null) {
            for (ProjectRootRequest r : list) {
                if (r != null) {
                    roots.add(new ProjectService.RootSpec(r.getPath(), r.getAlias()));
                }
            }
        }
        return roots;
    }

    static void appendFrom(ProjectService projectService, Project source, List<ProjectService.RootSpec> roots) {
        for (ProjectRoot r : projectService.rootsOf(source)) {
            roots.add(new ProjectService.RootSpec(r.getPath(), r.getAlias()));
        }
    }
}
