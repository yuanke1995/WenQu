package com.wenqu.ai.controller;

import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.dto.ChatSessionBatchDeleteRequest;
import com.wenqu.ai.dto.ChatSessionFlagRequest;
import com.wenqu.ai.dto.ChatSessionWorkspaceRequest;
import com.wenqu.ai.dto.ChatSessionRenameRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SessionPage;
import com.wenqu.ai.service.sessionapi.ChatSessionWebService;
import com.wenqu.ai.vo.session.SessionBatchDeleteVo;
import com.wenqu.ai.vo.session.SessionDeltaVo;
import com.wenqu.ai.vo.session.SessionNewVo;
import com.wenqu.ai.vo.session.SessionWorkspaceVo;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/** 会话的组织：列表、增删改、置顶/收藏/重命名、项目与工作区绑定、批量删除。 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "会话管理", description = "会话列表、增删改、置顶收藏重命名、项目与工作区绑定")
public class ChatSessionController {
    private final ChatSessionWebService sessionWebService;

    @Permission("session:read")
    @GetMapping("/sessions")
    public ResultJson<SessionPage> listSessions(
            @Parameter(description = "搜索关键词（可选，按标题/消息内容模糊匹配）")
            @RequestParam(value = "keyword", required = false) String keyword,
            @Parameter(description = "分页游标（首页不传；后续页传上一页返回的 nextCursor）")
            @RequestParam(value = "cursor", required = false) String cursor,
            @Parameter(description = "每页条数（默认 10，上限 100）")
            @RequestParam(value = "size", required = false, defaultValue = "10") int size,
            @Parameter(description = "工作区过滤（可选）：工作区 id；传 __unassigned__ 只看没挂工作区的存量会话；不传=全部")
            @RequestParam(value = "workspaceId", required = false) String workspaceId,
            HttpServletRequest httpRequest) {
        return sessionWebService.listSessions(keyword, cursor, size, workspaceId);
    }

    @Permission("session:read")
    @GetMapping("/sessions/delta")
    public ResultJson<SessionDeltaVo> deltaSessions(
            @Parameter(description = "上次同步游标（毫秒）")
            @RequestParam(value = "since", required = false) Long since) {
        return sessionWebService.deltaSessions(since);
    }

    @Permission("session:write")
    @PutMapping("/session/{sessionId}/pin")
    public ResultJson<String> updatePin(@PathVariable("sessionId") String sessionId,
                                @RequestBody ChatSessionFlagRequest body, HttpServletRequest httpRequest) {
        return sessionWebService.updatePin(sessionId, body);
    }

    @Permission("session:write")
    @PutMapping("/session/{sessionId}/favorite")
    public ResultJson<String> updateFavorite(@PathVariable("sessionId") String sessionId,
                                     @RequestBody ChatSessionFlagRequest body, HttpServletRequest httpRequest) {
        return sessionWebService.updateFavorite(sessionId, body);
    }

    @Permission("session:write")
    @PutMapping("/session/{sessionId}/rename")
    public ResultJson<String> renameSession(@PathVariable("sessionId") String sessionId,
                                    @RequestBody ChatSessionRenameRequest body, HttpServletRequest httpRequest) {
        return sessionWebService.renameSession(sessionId, body);
    }

    @Permission("session:read")
    @GetMapping("/session/{sessionId}/workspace")
    public ResultJson<SessionWorkspaceVo> sessionWorkspace(@PathVariable("sessionId") String sessionId) {
        return sessionWebService.sessionWorkspace(sessionId);
    }

    @Permission("session:write")
    @PutMapping("/session/{sessionId}/project")
    public ResultJson<Void> moveSessionWorkspace(@PathVariable("sessionId") String sessionId,
                                         @RequestBody ChatSessionWorkspaceRequest body) {
        return sessionWebService.moveSessionWorkspace(sessionId, body);
    }

    @Permission("session:read")
    @GetMapping("/session/{sessionId}")
    public ResultJson<List<Map<String, Object>>> getHistory(@PathVariable("sessionId") String sessionId,
        HttpServletRequest httpRequest) {
        return sessionWebService.getHistory(sessionId);
    }

    @Permission("session:delete")
    @DeleteMapping("/session/{sessionId}")
    public ResultJson<String> deleteSession(@PathVariable("sessionId") String sessionId,
        HttpServletRequest httpRequest) {
        return sessionWebService.deleteSession(sessionId);
    }

    @Permission("session:delete")
    @DeleteMapping("/sessions")
    public ResultJson<String> clearAllSessions(HttpServletRequest httpRequest) {
        return sessionWebService.clearAllSessions();
    }

    @Permission("session:delete")
    @PostMapping("/sessions/batch-delete")
    public ResultJson<SessionBatchDeleteVo> batchDeleteSessions(@RequestBody ChatSessionBatchDeleteRequest body,
                                          HttpServletRequest httpRequest) {
        return sessionWebService.batchDeleteSessions(body);
    }

    @Permission("session:write")
    @PostMapping("/session/new")
    public ResultJson<SessionNewVo> newSession(
            @RequestParam(value = "workspaceId", required = false) String workspaceId,
            HttpServletRequest httpRequest) {
        return sessionWebService.newSession(workspaceId);
    }
}
