package com.wenqu.ai.service.project;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.Project;
import com.wenqu.ai.service.ProjectFileService;
import com.wenqu.ai.service.ProjectItemService;
import com.wenqu.ai.service.ProjectService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作区只读查询：列表（懒创建 implicit 兜底）、详情、工作区记忆、目录/文本/事项列表。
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

    public ResultJson list() {
        String uid = RequestUser.uid();
        // 懒创建仍保留：老客户端 / ensureSession / 内部派发还会用到 implicit 兜底容器；
        // 但它不再是工作区列表里的一个「兜底容器」，前端按 isImplicit 过滤掉
        projectService.ensureImplicit(uid);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Project p : projectService.listOf(uid)) {
            out.add(view.toDto(p));
        }
        return ResultJson.ok(out);
    }

    public ResultJson detail(String id) {
        try {
            return ResultJson.ok(view.toDto(projectService.detail(RequestUser.uid(), id)));
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson workspaceMemory(String id) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("content", projectFileService.readWorkspaceMemory(RequestUser.uid(), id));
        return ResultJson.ok(m);
    }

    public ResultJson files(String id, String dir) {
        try {
            return ResultJson.ok(projectFileService.listWithMeta(RequestUser.uid(), id, dir));
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return ResultJson.error(503, e.getMessage());
        }
    }

    public ResultJson fileContent(String id, String path) {
        try {
            return ResultJson.ok(projectFileService.readText(RequestUser.uid(), id, path));
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson items(String id) {
        try {
            List<Map<String, Object>> out = new ArrayList<>();
            for (var it : projectItemService.list(RequestUser.uid(), id)) {
                out.add(view.toItemDto(it));
            }
            return ResultJson.ok(out);
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }
}
