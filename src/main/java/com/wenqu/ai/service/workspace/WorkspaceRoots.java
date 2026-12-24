package com.wenqu.ai.service.workspace;

import java.util.ArrayList;
import java.util.List;
import com.wenqu.ai.dto.WorkspaceRootRequest;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.WorkspaceRoot;

/** 工作区目录请求与领域对象之间的映射。 */
final class WorkspaceRoots {

    private WorkspaceRoots() {
    }

    static List<WorkspaceService.RootSpec> of(List<WorkspaceRootRequest> list) {
        List<WorkspaceService.RootSpec> roots = new ArrayList<>();
        if (list != null) {
            for (WorkspaceRootRequest r : list) {
                if (r != null) {
                    roots.add(new WorkspaceService.RootSpec(r.getPath(), r.getAlias()));
                }
            }
        }
        return roots;
    }

    static void appendFrom(WorkspaceService projectService, Workspace source, List<WorkspaceService.RootSpec> roots) {
        for (WorkspaceRoot r : projectService.rootsOf(source)) {
            roots.add(new WorkspaceService.RootSpec(r.getPath(), r.getAlias()));
        }
    }
}
