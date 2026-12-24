package com.wenqu.ai.service.sessionapi;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ChatSessionBatchDeleteRequest;
import com.wenqu.ai.dto.ChatSessionFlagRequest;
import com.wenqu.ai.dto.ChatSessionWorkspaceRequest;
import com.wenqu.ai.dto.ChatSessionRenameRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SessionPage;
import com.wenqu.ai.service.retrieval.ImageUrlSigner;
import com.wenqu.ai.service.knowledge.QaLogService;
import com.wenqu.ai.service.session.SessionDeltaQuery;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.session.SessionBatchDeleteVo;
import com.wenqu.ai.vo.session.SessionDeltaVo;
import com.wenqu.ai.vo.session.SessionNewVo;
import com.wenqu.ai.vo.session.SessionWorkspaceVo;
import lombok.RequiredArgsConstructor;

/** 会话组织：列表、置顶/收藏/重命名、工作区绑定、历史装配、批量删除与新建。 */
@Service
@RequiredArgsConstructor
public class ChatSessionWebService {
    private final SessionService sessionService;
    private final ImageUrlSigner imageUrlSigner;
    private final QaLogService qaLogService;
    private final SessionDeltaQuery sessionDeltaQuery;

    public ResultJson<SessionPage> listSessions(String keyword, String cursor, int size, String workspaceId) {
        return ResultJson.ok(sessionService.listSessions(RequestUser.uid(), keyword, cursor, size, workspaceId));
    }

    public ResultJson<SessionDeltaVo> deltaSessions(Long since) {
        return ResultJson.ok(sessionDeltaQuery.deltaSessions(RequestUser.uid(), since));
    }

    public ResultJson<String> updatePin(String sessionId, ChatSessionFlagRequest body) {
        sessionService.updatePin(RequestUser.uid(), sessionId, body != null && Boolean.TRUE.equals(body.getPinned()));
        return ResultJson.ok("操作成功");
    }

    public ResultJson<String> updateFavorite(String sessionId, ChatSessionFlagRequest body) {
        sessionService.updateFavorite(RequestUser.uid(), sessionId,
                body != null && Boolean.TRUE.equals(body.getFavorite()));
        return ResultJson.ok("操作成功");
    }

    public ResultJson<String> renameSession(String sessionId, ChatSessionRenameRequest body) {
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

    public ResultJson<SessionWorkspaceVo> sessionWorkspace(String sessionId) {
        return ResultJson.ok(sessionService.workspaceOfSession(sessionId));
    }

    public ResultJson<Void> moveSessionWorkspace(String sessionId, ChatSessionWorkspaceRequest body) {
        String pid = body == null ? null : body.getWorkspaceId();
        sessionService.moveSessionWorkspace(RequestUser.uid(), sessionId, pid);
        return ResultJson.ok(null, "已移动");
    }

    public ResultJson<List<Map<String, Object>>> getHistory(String sessionId) {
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

    public ResultJson<String> deleteSession(String sessionId) {
        sessionService.deleteSession(RequestUser.uid(), sessionId);
        return ResultJson.ok("会话已删除");
    }

    public ResultJson<String> clearAllSessions() {
        sessionService.clearAll(RequestUser.uid());
        return ResultJson.ok("会话已清空");
    }

    public ResultJson<SessionBatchDeleteVo> batchDeleteSessions(ChatSessionBatchDeleteRequest body) {
        List<String> ids = body == null || body.getIds() == null ? List.of()
                : body.getIds().stream().map(String::valueOf).toList();
        if (ids.isEmpty()) {
            throw new BizException("ids 不能为空");
        }
        int deleted = sessionService.batchDelete(RequestUser.uid(), ids);
        return ResultJson.ok(new SessionBatchDeleteVo(deleted));
    }

    public ResultJson<SessionNewVo> newSession(String workspaceId) {
        return ResultJson.ok(new SessionNewVo(
                sessionService.createOrReuseEmptySession(RequestUser.uid(), workspaceId)));
    }
}
