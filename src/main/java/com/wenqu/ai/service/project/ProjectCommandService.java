package com.wenqu.ai.service.project;

import com.wenqu.ai.dto.ProjectBindExecutorRequest;
import com.wenqu.ai.dto.ProjectBindSshAliasRequest;
import com.wenqu.ai.dto.ProjectCreateRequest;
import com.wenqu.ai.dto.ProjectFileContentRequest;
import com.wenqu.ai.dto.ProjectItemCreateRequest;
import com.wenqu.ai.dto.ProjectItemUpdateRequest;
import com.wenqu.ai.dto.ProjectRootRequest;
import com.wenqu.ai.dto.ProjectStatusRequest;
import com.wenqu.ai.dto.ProjectUpdateRequest;
import com.wenqu.ai.dto.ProjectWorkspaceMemoryRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.executor.ExecutorService;
import com.wenqu.ai.model.Project;
import com.wenqu.ai.model.ProjectRoot;
import com.wenqu.ai.service.ProjectFileService;
import com.wenqu.ai.service.ProjectItemService;
import com.wenqu.ai.service.ProjectService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.project.ProjectItemVo;
import com.wenqu.ai.vo.project.ProjectRowVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 工作区写操作编排：设置/归档、记忆与文件保存、事项增删改、新建（本机/SSH 别名/模板复制）、
 * 绑定目录/SSH 别名、打开目录、删除。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class ProjectCommandService {

    private final ProjectService projectService;
    private final ProjectFileService projectFileService;
    private final ProjectItemService projectItemService;
    private final ExecutorService executorService;
    private final ProjectViewAssembler view;

    public ResultJson<Boolean> saveWorkspaceMemory(String id, ProjectWorkspaceMemoryRequest body) {
        String content = body == null ? "" : (body.getContent() == null ? "" : body.getContent());
        try {
            projectFileService.saveWorkspaceMemory(RequestUser.uid(), id, content);
            return ResultJson.ok(true);
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<ProjectRowVo> update(String id, ProjectUpdateRequest req) {
        try {
            ProjectService.ProjectUpdate update = new ProjectService.ProjectUpdate(
                    req == null ? null : req.getName(),
                    req == null ? null : req.getMemoryIsolated(),
                    req == null ? null : req.getIcon(),
                    req == null ? null : req.getColor());
            Project updated = projectService.update(RequestUser.uid(), id, update);
            return ResultJson.ok(view.toDto(updated), "已保存");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<ProjectRowVo> status(String id, ProjectStatusRequest body) {
        try {
            String st = body == null || body.getStatus() == null ? "" : body.getStatus();
            return ResultJson.ok(view.toDto(projectService.setStatus(RequestUser.uid(), id, st)));
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<Boolean> saveFileContent(String id, ProjectFileContentRequest body) {
        String path = body == null ? "" : body.getPath();
        String content = body == null ? "" : body.getContent();
        try {
            projectFileService.saveText(RequestUser.uid(), id, path, content);
            return ResultJson.ok(true);
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<ProjectItemVo> createItem(String id, ProjectItemCreateRequest body) {
        try {
            String title = body == null ? null : body.getTitle();
            String note = body == null ? null : body.getNote();
            String sessionId = body == null ? null : body.getSessionId();
            return ResultJson.ok(view.toItemDto(projectItemService.create(
                    RequestUser.uid(), id, title, note, sessionId)), "已添加");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<ProjectItemVo> updateItem(String id, String itemId, ProjectItemUpdateRequest body) {
        try {
            var updated = projectItemService.update(RequestUser.uid(), id, itemId,
                    body == null ? null : body.getTitle(),
                    body == null ? null : body.getNote(),
                    body == null ? null : body.getStatus(),
                    body == null ? null : body.getSessionId());
            return ResultJson.ok(view.toItemDto(updated), "已保存");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<Boolean> deleteItem(String id, String itemId) {
        try {
            projectItemService.delete(RequestUser.uid(), id, itemId);
            return ResultJson.ok(true, "已删除");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<ProjectRowVo> create(ProjectCreateRequest req) {
        try {
            String uid = RequestUser.uid();
            String fromProjectId = trimOrEmpty(req == null ? null : req.getFromProjectId());
            Project source = fromProjectId.isEmpty() ? null : projectService.ownedOrNull(uid, fromProjectId);
            if (!fromProjectId.isEmpty() && source == null) {
                return ResultJson.error(400, "模板工作区不存在或不属于你");
            }
            List<ProjectService.RootSpec> roots = rootsOf(req == null ? null : req.getRoots());
            String sshAlias = trimOrEmpty(req == null ? null : req.getSshAlias());
            if (sshAlias.isEmpty()) {
                sshAlias = sshAliasOfSource(source);
            }
            if (!sshAlias.isEmpty()) {
                return createSshAlias(uid, req, source, sshAlias, roots);
            }
            return createLocal(uid, req, source, roots);
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    private ResultJson<ProjectRowVo> createSshAlias(String uid, ProjectCreateRequest req, Project source,
                                      String sshAlias, List<ProjectService.RootSpec> roots) {
        String aliasExecutor = req == null || req.getExecutorId() == null ? "" : req.getExecutorId().trim();
        if (aliasExecutor.isEmpty() && source != null && projectService.isSshAlias(source)) {
            aliasExecutor = source.getExecutorId();
        }
        if (aliasExecutor.isEmpty()) {
            return ResultJson.error(400, "本机 OpenSSH 别名工作区必须指定一台本机执行器");
        }
        if (!executorService.belongsTo(uid, aliasExecutor)) {
            return ResultJson.error(403, "这台执行器不属于你，请先在这台电脑上授权");
        }
        if (roots.isEmpty() && source != null && projectService.isSshAlias(source)) {
            for (ProjectRoot r : projectService.rootsOf(source)) {
                roots.add(new ProjectService.RootSpec(r.getPath(), r.getAlias()));
            }
        }
        Project p = projectService.createSshAlias(uid, req.getName(), aliasExecutor, sshAlias, roots);
        if (source != null) {
            projectItemService.copyItems(uid, source.getId(), p.getId());
        }
        return ResultJson.ok(view.toDto(p), "已创建");
    }

    private ResultJson<ProjectRowVo> createLocal(String uid, ProjectCreateRequest req, Project source,
                                   List<ProjectService.RootSpec> roots) {
        String executorId = req == null || req.getExecutorId() == null ? "" : req.getExecutorId().trim();
        if (executorId.isEmpty() && source != null && projectService.isLocal(source)
                && source.getExecutorId() != null) {
            executorId = source.getExecutorId().trim();
        }
        if (roots.isEmpty() && source != null && projectService.isLocal(source)) {
            for (ProjectRoot r : projectService.rootsOf(source)) {
                roots.add(new ProjectService.RootSpec(r.getPath(), r.getAlias()));
            }
        }
        if (executorId.isEmpty()) {
            return ResultJson.error(400, "请选择本机执行器或 SSH 远程主机，再选文件夹");
        }
        if (!executorService.belongsTo(uid, executorId)) {
            return ResultJson.error(403, "这台执行器不属于你，请先在这台电脑上授权");
        }
        Project p = projectService.create(uid, req.getName(), executorId, roots);
        if (source != null) {
            projectItemService.copyItems(uid, source.getId(), p.getId());
        }
        return ResultJson.ok(view.toDto(p), "已创建");
    }

    public ResultJson<Void> openFolder(String id, String path) {
        try {
            projectFileService.openInOS(RequestUser.uid(), id, path);
            return ResultJson.ok(null, "已在电脑上打开文件夹");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return ResultJson.error(503, e.getMessage());
        }
    }

    public ResultJson<ProjectRowVo> bindExecutor(String id, ProjectBindExecutorRequest body) {
        try {
            String uid = RequestUser.uid();
            String executorId = body == null || body.getExecutorId() == null ? "" : body.getExecutorId().trim();
            if (executorId.isEmpty()) {
                return ResultJson.error(400, "工作区必须绑定一台本机执行器");
            }
            if (!executorService.belongsTo(uid, executorId)) {
                return ResultJson.error(403, "这台执行器不属于你，请先在这台电脑上授权");
            }
            List<ProjectService.RootSpec> roots = rootsOf(body.getRoots());
            return ResultJson.ok(view.toDto(projectService.bindRoots(uid, id, executorId, roots)), "已保存");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<ProjectRowVo> bindSshAlias(String id, ProjectBindSshAliasRequest body) {
        try {
            String uid = RequestUser.uid();
            String executorId = body == null || body.getExecutorId() == null ? "" : body.getExecutorId().trim();
            if (executorId.isEmpty()) {
                return ResultJson.error(400, "请选择一台本机执行器");
            }
            if (!executorService.belongsTo(uid, executorId)) {
                return ResultJson.error(403, "这台执行器不属于你，请先在这台电脑上授权");
            }
            String sshAlias = body.getSshAlias() == null ? "" : body.getSshAlias().trim();
            List<ProjectService.RootSpec> roots = rootsOf(body.getRoots());
            return ResultJson.ok(view.toDto(
                    projectService.bindSshAliasRoots(uid, id, executorId, sshAlias, roots)), "已保存");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<Void> delete(String id) {
        try {
            projectService.delete(RequestUser.uid(), id);
            return ResultJson.ok(null, "已删除（其下会话与产物已保留；本机文件留在你的电脑上）");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return ResultJson.error(503, e.getMessage());
        }
    }

    private static String trimOrEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private String sshAliasOfSource(Project source) {
        if (source == null || !projectService.isSshAlias(source)) {
            return "";
        }
        return source.getSshAlias();
    }

    private static List<ProjectService.RootSpec> rootsOf(List<ProjectRootRequest> list) {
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
}
