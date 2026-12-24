package com.wenqu.ai.service.project;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.Project;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.project.ProjectFileContentVo;
import com.wenqu.ai.vo.project.ProjectFileListVo;
import com.wenqu.ai.vo.project.ProjectItemVo;
import com.wenqu.ai.vo.project.ProjectMemoryVo;
import com.wenqu.ai.vo.project.ProjectRowVo;
import lombok.RequiredArgsConstructor;

/**
 * 工作区只读查询：列表（懒创建 conversation 工作区）、详情、工作区记忆、目录/文本/事项列表。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class ProjectQueryService {

    private final ProjectService projectService;
    private final ProjectFileService projectFileService;
    private final ProjectItemService projectItemService;
    private final ProjectViewAssembler view;

    public ResultJson<List<ProjectRowVo>> list() {
        String uid = RequestUser.uid();
        // 懒创建仍保留：老客户端 / ensureSession / 内部派发还会用到 conversation 工作区（快速对话）；
        // 但它不再是工作区列表里的一个「兜底容器」，前端按 isConversation 过滤掉
        projectService.ensureConversationWorkspace(uid);
        List<ProjectRowVo> out = new ArrayList<>();
        for (Project p : projectService.listOf(uid)) {
            out.add(view.toDto(p));
        }
        return ResultJson.ok(out);
    }

    public ResultJson<ProjectRowVo> detail(String id) {
        try {
            return ResultJson.ok(view.toDto(projectService.detail(RequestUser.uid(), id)));
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<ProjectMemoryVo> workspaceMemory(String id) {
        return ResultJson.ok(new ProjectMemoryVo(
                projectFileService.readWorkspaceMemory(RequestUser.uid(), id)));
    }

    /** 工作区智能体定义：主根 .wenqu/AGENTS.md 的内容（不存在→空串）。 */
    public ResultJson<ProjectMemoryVo> workspaceAgents(String id) {
        return ResultJson.ok(new ProjectMemoryVo(
                projectFileService.readWorkspaceAgents(RequestUser.uid(), id)));
    }

    public ResultJson<ProjectFileListVo> files(String id, String dir) {
        try {
            return ResultJson.ok(projectFileService.listWithMeta(RequestUser.uid(), id, dir));
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return ResultJson.error(503, e.getMessage());
        }
    }

    public ResultJson<ProjectFileContentVo> fileContent(String id, String path) {
        try {
            return ResultJson.ok(projectFileService.readText(RequestUser.uid(), id, path));
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<List<ProjectItemVo>> items(String id) {
        try {
            List<ProjectItemVo> out = new ArrayList<>();
            for (var it : projectItemService.list(RequestUser.uid(), id)) {
                out.add(view.toItemDto(it));
            }
            return ResultJson.ok(out);
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }
}
