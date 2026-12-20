package com.wenqu.ai.service.sessionapi;

import com.wenqu.ai.agentx.SessionToolGrants;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ChatSessionModelRequest;
import com.wenqu.ai.dto.ChatSessionPermissionRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ModelRegistryService;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** 会话级覆盖项：模型选择与权限档。 */
@Service
@RequiredArgsConstructor
public class ChatSessionOverrideWebService {
    private final SessionToolGrants sessionToolGrants;
    private final SessionService sessionService;
    private final ModelRegistryService modelRegistryService;

    public ResultJson getSessionModel(String sessionId) {
        sessionService.assertOwned(sessionId, RequestUser.uid());
        String model = sessionService.sessionModelOf(sessionId);
        String issue = model.isBlank() ? ""
                : modelRegistryService.issueText(modelRegistryService
                        .referenceUsability(model, null, null, false).issue());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("model", model);
        data.put("modelIssue", issue);
        return ResultJson.ok(data);
    }

    public ResultJson setSessionModel(String sessionId, ChatSessionModelRequest body) {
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

    public ResultJson setSessionPermission(String sessionId, ChatSessionPermissionRequest body) {
        Object raw = body == null ? null : body.getPreset();
        String applied = sessionService.setPermissionPreset(RequestUser.uid(), sessionId,
                raw == null ? "" : String.valueOf(raw));
        sessionToolGrants.clearForSession(RequestUser.uid(), sessionId);
        Map<String, Object> out = new HashMap<>();
        out.put("permissionPreset", applied == null ? "" : applied);
        return ResultJson.ok(out);
    }
}
