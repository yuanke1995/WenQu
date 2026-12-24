package com.wenqu.ai.service.workspace;

import java.util.List;
import org.springframework.stereotype.Service;
import com.wenqu.ai.dto.WorkspaceBindExecutorRequest;
import com.wenqu.ai.dto.WorkspaceBindSshAliasRequest;
import com.wenqu.ai.dto.WorkspaceCreateRequest;
import com.wenqu.ai.dto.WorkspaceFileContentRequest;
import com.wenqu.ai.dto.WorkspaceItemCreateRequest;
import com.wenqu.ai.dto.WorkspaceItemUpdateRequest;
import com.wenqu.ai.dto.WorkspaceStatusRequest;
import com.wenqu.ai.dto.WorkspaceUpdateRequest;
import com.wenqu.ai.dto.WorkspaceMemoryRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.executor.ExecutorService;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.project.WorkspaceItemVo;
import com.wenqu.ai.vo.project.WorkspaceRowVo;
import lombok.RequiredArgsConstructor;

/**
 * 工作区写操作编排：设置/归档、记忆与文件保存、事项增删改、新建（本机/SSH 别名/模板复制）、
 * 绑定目录/SSH 别名、打开目录、删除。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class WorkspaceCommandService {

    private final WorkspaceService projectService;
    private final WorkspaceFileService projectFileService;
    private final WorkspaceItemService projectItemService;
    private final ExecutorService executorService;
    private final WorkspaceViewAssembler view;

    public ResultJson<Boolean> saveWorkspaceMemory(String id, WorkspaceMemoryRequest body) {
        String content = body == null ? "" : (body.getContent() == null ? "" : body.getContent());
        try {
            projectFileService.saveWorkspaceMemory(RequestUser.uid(), id, content);
            return ResultJson.ok(true);
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    /** 保存工作区智能体定义（主根 .wenqu/AGENTS.md）。 */
    public ResultJson<Boolean> saveWorkspaceAgents(String id, WorkspaceMemoryRequest body) {
        String content = body == null ? "" : (body.getContent() == null ? "" : body.getContent());
        try {
            projectFileService.saveWorkspaceAgents(RequestUser.uid(), id, content);
            return ResultJson.ok(true);
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<WorkspaceRowVo> update(String id, WorkspaceUpdateRequest req) {
        try {
            WorkspaceService.WorkspaceUpdate update = new WorkspaceService.WorkspaceUpdate(
                    req == null ? null : req.getName(),
                    req == null ? null : req.getMemoryIsolated(),
                    req == null ? null : req.getIcon(),
                    req == null ? null : req.getColor());
            Workspace updated = projectService.update(RequestUser.uid(), id, update);
            return ResultJson.ok(view.toDto(updated), "已保存");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<WorkspaceRowVo> status(String id, WorkspaceStatusRequest body) {
        try {
            String st = body == null || body.getStatus() == null ? "" : body.getStatus();
            return ResultJson.ok(view.toDto(projectService.setStatus(RequestUser.uid(), id, st)));
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<Boolean> saveFileContent(String id, WorkspaceFileContentRequest body) {
        String path = body == null ? "" : body.getPath();
        String content = body == null ? "" : body.getContent();
        try {
            projectFileService.saveText(RequestUser.uid(), id, path, content);
            return ResultJson.ok(true);
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<WorkspaceItemVo> createItem(String id, WorkspaceItemCreateRequest body) {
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

    public ResultJson<WorkspaceItemVo> updateItem(String id, String itemId, WorkspaceItemUpdateRequest body) {
        try {
            var updated = projectItemService.update(RequestUser.uid(), id, itemId,
                    new WorkspaceItemService.UpdateCmd(
                            body == null ? null : body.getTitle(),
                            body == null ? null : body.getNote(),
                            body == null ? null : body.getStatus(),
                            body == null ? null : body.getSessionId()));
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

    public ResultJson<WorkspaceRowVo> create(WorkspaceCreateRequest req) {
        try {
            String uid = RequestUser.uid();
            String fromWorkspaceId = trimOrEmpty(req == null ? null : req.getFromWorkspaceId());
            Workspace source = fromWorkspaceId.isEmpty() ? null : projectService.ownedOrNull(uid, fromWorkspaceId);
            if (!fromWorkspaceId.isEmpty() && source == null) {
                return ResultJson.error(400, "模板工作区不存在或不属于你");
            }
            List<WorkspaceService.RootSpec> roots = WorkspaceRoots.of(req == null ? null : req.getRoots());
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

    private ResultJson<WorkspaceRowVo> createSshAlias(String uid, WorkspaceCreateRequest req, Workspace source,
                                      String sshAlias, List<WorkspaceService.RootSpec> roots) {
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
            WorkspaceRoots.appendFrom(projectService, source, roots);
        }
        Workspace p = projectService.createSshAlias(uid, req.getName(), aliasExecutor, sshAlias, roots);
        if (source != null) {
            projectItemService.copyItems(uid, source.getId(), p.getId());
        }
        projectFileService.ensureWorkspaceAgentSkeleton(uid, p.getId());
        return ResultJson.ok(view.toDto(p), "已创建");
    }

    private ResultJson<WorkspaceRowVo> createLocal(String uid, WorkspaceCreateRequest req, Workspace source,
                                   List<WorkspaceService.RootSpec> roots) {
        String executorId = req == null || req.getExecutorId() == null ? "" : req.getExecutorId().trim();
        if (executorId.isEmpty() && source != null && projectService.isLocal(source)
                && source.getExecutorId() != null) {
            executorId = source.getExecutorId().trim();
        }
        if (roots.isEmpty() && source != null && projectService.isLocal(source)) {
            WorkspaceRoots.appendFrom(projectService, source, roots);
        }
        if (executorId.isEmpty()) {
            return ResultJson.error(400, "请选择本机执行器或 SSH 远程主机，再选文件夹");
        }
        if (!executorService.belongsTo(uid, executorId)) {
            return ResultJson.error(403, "这台执行器不属于你，请先在这台电脑上授权");
        }
        Workspace p = projectService.create(uid, req.getName(), executorId, roots);
        if (source != null) {
            projectItemService.copyItems(uid, source.getId(), p.getId());
        }
        projectFileService.ensureWorkspaceAgentSkeleton(uid, p.getId());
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

    public ResultJson<WorkspaceRowVo> bindExecutor(String id, WorkspaceBindExecutorRequest body) {
        try {
            String uid = RequestUser.uid();
            String executorId = body == null || body.getExecutorId() == null ? "" : body.getExecutorId().trim();
            if (executorId.isEmpty()) {
                return ResultJson.error(400, "工作区必须绑定一台本机执行器");
            }
            if (!executorService.belongsTo(uid, executorId)) {
                return ResultJson.error(403, "这台执行器不属于你，请先在这台电脑上授权");
            }
            List<WorkspaceService.RootSpec> roots = WorkspaceRoots.of(body.getRoots());
            return ResultJson.ok(view.toDto(projectService.bindRoots(uid, id, executorId, roots)), "已保存");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson<WorkspaceRowVo> bindSshAlias(String id, WorkspaceBindSshAliasRequest body) {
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
            List<WorkspaceService.RootSpec> roots = WorkspaceRoots.of(body.getRoots());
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

    private String sshAliasOfSource(Workspace source) {
        if (source == null || !projectService.isSshAlias(source)) {
            return "";
        }
        return source.getSshAlias();
    }

}
