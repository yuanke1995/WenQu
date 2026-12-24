package com.wenqu.ai.controller;

import java.io.IOException;
import java.util.List;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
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
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.workspace.WorkspaceCommandService;
import com.wenqu.ai.service.workspace.WorkspaceDownloadService;
import com.wenqu.ai.service.workspace.WorkspaceQueryService;
import com.wenqu.ai.vo.project.WorkspaceFileContentVo;
import com.wenqu.ai.vo.project.WorkspaceFileListVo;
import com.wenqu.ai.vo.project.WorkspaceItemVo;
import com.wenqu.ai.vo.project.WorkspaceMemoryVo;
import com.wenqu.ai.vo.project.WorkspaceRowVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 工作区容器接口：把「一个工作目录 + 若干次会话 + 若干份产物」收在一个可持续的根下。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；查询/命令/下载在 service.project 下三个服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/project")
@RequiredArgsConstructor
@Tag(name = "工作区容器", description = "个人工作容器：工作目录 / 会话 / 产物的归属根")
public class WorkspaceController {

    private final WorkspaceQueryService queryService;
    private final WorkspaceCommandService commandService;
    private final WorkspaceDownloadService downloadService;

    @Operation(summary = "我的工作区列表",
            description = "conversation 工作区（快速对话）在前（每人一个、后台懒创建），其余按创建时间倒序。"
                    + "首次调用若还没有兜底容器会自动创建——用户不建工作区也能正常问答，只是产物开始有归属")
    @Permission("project:read")
    @GetMapping("/list")
    public ResultJson<List<WorkspaceRowVo>> list() {
        return queryService.list();
    }

    @Operation(summary = "工作区详情", description = "名称 / 外观 / 记忆隔离状态；不存在或不属于你返回可读错误")
    @Permission("project:read")
    @GetMapping("/{id}")
    public ResultJson<WorkspaceRowVo> detail(@PathVariable("id") String id) {
        return queryService.detail(id);
    }

    @Operation(summary = "读取工作区记忆", description = "工作区根目录 .wenqu/MEMORY.md 的内容；不存在返回空串")
    @Permission("project:read")
    @GetMapping("/{id}/workspace-memory")
    public ResultJson<WorkspaceMemoryVo> workspaceMemory(@PathVariable("id") String id) {
        return queryService.workspaceMemory(id);
    }

    @Operation(summary = "保存工作区记忆", description = "写回工作区根目录 .wenqu/MEMORY.md（经执行器原子写）")
    @Permission("project:write")
    @PutMapping("/{id}/workspace-memory")
    public ResultJson<Boolean> saveWorkspaceMemory(@PathVariable("id") String id,
                                          @RequestBody WorkspaceMemoryRequest body) {
        return commandService.saveWorkspaceMemory(id, body);
    }

    @Operation(summary = "读取工作区智能体定义", description = "工作区主根 .wenqu/AGENTS.md 的内容；不存在返回空串")
    @Permission("project:read")
    @GetMapping("/{id}/agents-md")
    public ResultJson<WorkspaceMemoryVo> workspaceAgents(@PathVariable("id") String id) {
        return queryService.workspaceAgents(id);
    }

    @Operation(summary = "保存工作区智能体定义", description = "写回主根 .wenqu/AGENTS.md（经执行器原子写）")
    @Permission("project:write")
    @PutMapping("/{id}/agents-md")
    public ResultJson<Boolean> saveWorkspaceAgents(@PathVariable("id") String id,
                                          @RequestBody WorkspaceMemoryRequest body) {
        return commandService.saveWorkspaceAgents(id, body);
    }

    @Operation(summary = "更新工作区设置",
            description = "name / memoryIsolated（记忆隔离：本区会话不注入也不写入个人记忆）/ icon / color。传才改")
    @Permission("project:write")
    @PutMapping("/{id}")
    public ResultJson<WorkspaceRowVo> update(@PathVariable("id") String id, @RequestBody WorkspaceUpdateRequest req) {
        return commandService.update(id, req);
    }

    @Operation(summary = "归档 / 恢复工作区",
            description = "body: {status: active|archived}。归档不动会话与产物，conversation 工作区（快速对话）不可归档")
    @Permission("project:write")
    @PutMapping("/{id}/status")
    public ResultJson<WorkspaceRowVo> status(@PathVariable("id") String id, @RequestBody WorkspaceStatusRequest body) {
        return commandService.status(id, body);
    }

    @Operation(summary = "工作区文件列表",
            description = "列出工作区目录里的<b>一层</b>内容（文件夹在前、文件按修改时间倒序）；dir 为空=源文件夹清单。"
                    + "返回 {dir, entries, total, truncated}。可预览的条目带 viewUrl（签名地址，默认 1 小时有效）。"
                    + "目录不存在=正常空态；宿主目录读不到（如沙盒在另一台机器）如实返回不可用")
    @Permission("project:read")
    @GetMapping("/{id}/files")
    public ResultJson<WorkspaceFileListVo> files(@PathVariable("id") String id,
                            @RequestParam(value = "dir", required = false) String dir) {
        return queryService.files(id, dir);
    }

    @Operation(summary = "下载工作区文件",
            description = "按本机工作区内的虚拟路径（alias/相对路径）流式下载；越界路径一律 400，执行器离线 503")
    @Permission("project:read")
    @GetMapping("/{id}/file")
    public void download(@PathVariable("id") String id,
                         @RequestParam("path") String path,
                         HttpServletResponse resp) throws IOException {
        downloadService.download(id, path, resp);
    }

    @Operation(summary = "读工作区文件的文本原文",
            description = "预览台里「读字」那一档用（Markdown / 代码 / 分隔符表）：按 uid + 工作区 + 相对路径逐条校归属，"
                    + "非文本类型与越界路径回可读错误；超过上限只回前一段并带 truncated 标记，不假装是全文")
    @Permission("project:read")
    @GetMapping("/{id}/file/content")
    public ResultJson<WorkspaceFileContentVo> fileContent(@PathVariable("id") String id,
                                  @RequestParam("path") String path) {
        return queryService.fileContent(id, path);
    }

    @Operation(summary = "保存工作区文件的文本",
            description = "预览区「编辑」用：按 uid + 工作区 + 相对路径校归属后经执行器原子写回；"
                    + "只允许可读文本类型（Markdown / 代码 / 分隔符表），归档区不可写")
    @Permission("project:write")
    @PutMapping("/{id}/file/content")
    public ResultJson<Boolean> saveFileContent(@PathVariable("id") String id,
                                      @RequestBody WorkspaceFileContentRequest body) {
        return commandService.saveFileContent(id, body);
    }

    @Operation(summary = "工作区事项清单", description = "记下→去聊→勾掉的最短闭环；按 sort_no 与创建时间排序")
    @Permission("project:read")
    @GetMapping("/{id}/items")
    public ResultJson<List<WorkspaceItemVo>> items(@PathVariable("id") String id) {
        return queryService.items(id);
    }

    @Operation(summary = "新增工作区事项", description = "body: {title, note?, sessionId?}；标题必填，状态默认 open")
    @Permission("project:write")
    @PostMapping("/{id}/items")
    public ResultJson<WorkspaceItemVo> createItem(@PathVariable("id") String id,
        @RequestBody WorkspaceItemCreateRequest body) {
        return commandService.createItem(id, body);
    }

    @Operation(summary = "更新工作区事项", description = "传才改：title / note / status(open|doing|done) / sessionId")
    @Permission("project:write")
    @PutMapping("/{id}/items/{itemId}")
    public ResultJson<WorkspaceItemVo> updateItem(@PathVariable("id") String id, @PathVariable("itemId") String itemId,
                                 @RequestBody WorkspaceItemUpdateRequest body) {
        return commandService.updateItem(id, itemId, body);
    }

    @Operation(summary = "删除工作区事项", description = "只删这一条事项，不动会话/产物/文件")
    @Permission("project:write")
    @DeleteMapping("/{id}/items/{itemId}")
    public ResultJson<Boolean> deleteItem(@PathVariable("id") String id, @PathVariable("itemId") String itemId) {
        return commandService.deleteItem(id, itemId);
    }

    @Operation(summary = "新建工作区",
            description = "body: {name, executorId?, sshAlias?, roots:[{path, alias?}], fromWorkspaceId?}。"
                    + "后端二选一：executorId=本机执行器目录；sshAlias=本机 OpenSSH 别名。roots 至少一项，第一项为主目录。"
                    + "服务器只记「哪台机器/哪些绝对路径」，不保存文件副本。"
                    + "fromWorkspaceId 是模板复制：后端与 roots 缺省时沿用源工作区，事项清单复制为 open（不复制文件/会话）")
    @Permission("project:write")
    @PostMapping
    public ResultJson<WorkspaceRowVo> create(@RequestBody WorkspaceCreateRequest req) {
        return commandService.create(req);
    }

    @Operation(summary = "在电脑上打开工作区文件夹",
            description = "让那台电脑用系统文件管理器打开主源文件夹（Finder / Explorer / 文件管理器）。"
                    + "可选 query 参数 path（虚拟路径「别名/相对路径」，裸别名=源文件夹本身）指定打开哪个子目录，"
                    + "缺省＝主目录。执行器离线 503；没有绑定目录/路径越界 400")
    @Permission("project:read")
    @PostMapping("/{id}/open")
    public ResultJson<Void> openFolder(@PathVariable("id") String id,
                                 @RequestParam(value = "path", required = false) String path) {
        return commandService.openFolder(id, path);
    }

    @Operation(summary = "绑定本机目录（替换式）",
            description = "body: {executorId, roots:[{path, alias?}]}。"
                    + "这一批目录就是工作区的全部源文件夹，第一项为主目录；只改服务器记的路径映射，不动用户硬盘上的文件。"
                    + "executorId 必须属于当前用户。想解绑目录请直接删除工作区（文件会留在电脑上）。")
    @Permission("project:write")
    @PutMapping("/{id}/executor")
    public ResultJson<WorkspaceRowVo> bindExecutor(@PathVariable("id") String id,
                                   @RequestBody(required = false) WorkspaceBindExecutorRequest body) {
        return commandService.bindExecutor(id, body);
    }

    @Operation(summary = "绑定本机 OpenSSH 别名与远端目录（替换式）",
            description = "body: {executorId, sshAlias, roots:[{path, alias?}]}。"
                    + "连接从 executorId 这台本机执行器发起，使用它所在电脑的 ~/.ssh/config 里的 Host 别名；"
                    + "问渠只存别名，不保存私钥/密码。")
    @Permission("project:write")
    @PutMapping("/{id}/ssh-alias")
    public ResultJson<WorkspaceRowVo> bindSshAlias(@PathVariable("id") String id,
                                   @RequestBody(required = false) WorkspaceBindSshAliasRequest body) {
        return commandService.bindSshAlias(id, body);
    }

    @Operation(summary = "删除工作区",
            description = "删除后其下会话与产物仍然保留（只摘掉工作区归属）；本机目录里的文件一个都不动。"
                    + "conversation 工作区（快速对话）不可删。")
    @Permission("project:delete")
    @DeleteMapping("/{id}")
    public ResultJson<Void> delete(@PathVariable("id") String id) {
        return commandService.delete(id);
    }
}
