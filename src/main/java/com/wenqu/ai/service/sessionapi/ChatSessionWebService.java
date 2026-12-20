package com.wenqu.ai.service.sessionapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ChatSessionBatchDeleteRequest;
import com.wenqu.ai.dto.ChatSessionFlagRequest;
import com.wenqu.ai.dto.ChatSessionProjectRequest;
import com.wenqu.ai.dto.ChatSessionRenameRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ImageUrlSigner;
import com.wenqu.ai.service.QaLogService;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/** 会话组织：列表、置顶/收藏/重命名、工作区绑定、历史装配、批量删除与新建。 */
@Service
@RequiredArgsConstructor
public class ChatSessionWebService {
    private final SessionService sessionService;
    private final ImageUrlSigner imageUrlSigner;
    private final QaLogService qaLogService;

    public ResultJson listSessions(String keyword, String cursor, int size, String projectId) {
        return ResultJson.ok(sessionService.listSessions(RequestUser.uid(), keyword, cursor, size, projectId));
    }

    public ResultJson updatePin(String sessionId, ChatSessionFlagRequest body) {
        sessionService.updatePin(RequestUser.uid(), sessionId, body != null && Boolean.TRUE.equals(body.getPinned()));
        return ResultJson.ok("操作成功");
    }

    public ResultJson updateFavorite(String sessionId, ChatSessionFlagRequest body) {
        sessionService.updateFavorite(RequestUser.uid(), sessionId,
                body != null && Boolean.TRUE.equals(body.getFavorite()));
        return ResultJson.ok("操作成功");
    }

    public ResultJson renameSession(String sessionId, ChatSessionRenameRequest body) {
        String title = body == null ? null : body.getTitle();
        if (title == null || title.isBlank()) {
            throw new BizException("标题不能为空");
        }
        if (title.trim().length() > 50) {
            throw new BizException("标题过长（最多 50 字）");
        }
        sessionService.renameSession(RequestUser.uid(), sessionId, title);
        return ResultJson.ok("操作成功");
    }

    public ResultJson sessionWorkspace(String sessionId) {
        return ResultJson.ok(sessionService.workspaceOfSession(sessionId));
    }

    public ResultJson moveSessionProject(String sessionId, ChatSessionProjectRequest body) {
        String pid = body == null ? null : body.getProjectId();
        sessionService.moveSessionProject(RequestUser.uid(), sessionId, pid);
        return ResultJson.ok(null, "已移动");
    }

    public ResultJson getHistory(String sessionId) {
        sessionService.assertOwned(sessionId, RequestUser.uid());
        List<Map<String, Object>> history = sessionService.getHistory(sessionId);
        sessionService.attachVariantInfo(sessionId, history);
        imageUrlSigner.signMessageMedia(history);
        List<String> msgIds = history.stream()
                .map(m -> m.get("messageId") == null ? null : String.valueOf(m.get("messageId")))
                .filter(id -> id != null && !id.isBlank())
                .distinct().toList();
        Map<String, Integer> ratings = qaLogService.loadFeedbackRatings(msgIds);
        for (Map<String, Object> msg : history) {
            Object mid = msg.get("messageId");
            if (mid != null) {
                Integer fb = ratings.get(String.valueOf(mid));
                if (fb != null) {
                    msg.put("fb", fb);
                }
            }
        }
        return ResultJson.ok(history);
    }

    public ResultJson deleteSession(String sessionId) {
        sessionService.deleteSession(RequestUser.uid(), sessionId);
        return ResultJson.ok("会话已删除");
    }

    public ResultJson clearAllSessions() {
        sessionService.clearAll(RequestUser.uid());
        return ResultJson.ok("会话已清空");
    }

    public ResultJson batchDeleteSessions(ChatSessionBatchDeleteRequest body) {
        List<String> ids = body == null || body.getIds() == null ? List.of()
                : body.getIds().stream().map(String::valueOf).toList();
        if (ids.isEmpty()) {
            throw new BizException("ids 不能为空");
        }
        int deleted = sessionService.batchDelete(RequestUser.uid(), ids);
        return ResultJson.ok(Map.of("deleted", deleted));
    }

    public ResultJson newSession(String projectId) {
        return ResultJson.ok(Map.of("sessionId",
                sessionService.createOrReuseEmptySession(RequestUser.uid(), projectId)));
    }
}
