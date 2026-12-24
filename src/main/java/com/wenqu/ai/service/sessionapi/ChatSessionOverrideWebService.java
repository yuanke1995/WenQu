package com.wenqu.ai.service.sessionapi;

import org.springframework.stereotype.Service;
import com.wenqu.ai.agentx.SessionToolGrants;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ChatSessionModelRequest;
import com.wenqu.ai.dto.ChatSessionPermissionRequest;
import com.wenqu.ai.dto.ChatSessionKnowledgeRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.session.SessionModelVo;
import com.wenqu.ai.vo.session.SessionPermissionVo;
import com.wenqu.ai.vo.session.SessionKnowledgeVo;
import lombok.RequiredArgsConstructor;

/** 会话级覆盖项：模型选择与权限档。 */
@Service
@RequiredArgsConstructor
public class ChatSessionOverrideWebService {
    private final SessionToolGrants sessionToolGrants;
    private final SessionService sessionService;
    private final ModelRegistryService modelRegistryService;

    public ResultJson<SessionModelVo> getSessionModel(String sessionId) {
        sessionService.assertOwned(sessionId, RequestUser.uid());
        String model = sessionService.sessionModelOf(sessionId);
        String issue = model.isBlank() ? ""
                : modelRegistryService.issueText(modelRegistryService
                        .referenceUsability(model, null, null, false).issue());
        return ResultJson.ok(new SessionModelVo(model, issue));
    }

    public ResultJson<String> setSessionModel(String sessionId, ChatSessionModelRequest body) {
        String userId = RequestUser.uid();
        if (body != null && body.isModelPresent()) {
            String model = body.getModel() == null ? "" : String.valueOf(body.getModel()).trim();
            if (!model.isBlank()) {
                String issue = modelRegistryService.issueMessage(model, userId, RequestUser.role());
                if (!issue.isEmpty()) {
                    throw new BizException("模型" + issue + "，请重新选择");
                }
            }
            sessionService.updateModel(userId, sessionId, model);
        }
        return ResultJson.ok("操作成功");
    }

    /** 会话级知识库检索开关：true=关；false/null=清除（跟随智能体）。 */
    public ResultJson<SessionKnowledgeVo> setSessionKnowledge(String sessionId, ChatSessionKnowledgeRequest body) {
        Boolean disabled = body == null ? null : body.getKnowledgeDisabled();
        Boolean applied = sessionService.setKnowledgeDisabled(RequestUser.uid(), sessionId, disabled);
        return ResultJson.ok(new SessionKnowledgeVo(applied));
    }

    public ResultJson<SessionPermissionVo> setSessionPermission(String sessionId, ChatSessionPermissionRequest body) {
        Object raw = body == null ? null : body.getPreset();
        String applied = sessionService.setPermissionPreset(RequestUser.uid(), sessionId,
                raw == null ? "" : String.valueOf(raw));
        sessionToolGrants.clearForSession(RequestUser.uid(), sessionId);
        return ResultJson.ok(new SessionPermissionVo(applied == null ? "" : applied));
    }
}
