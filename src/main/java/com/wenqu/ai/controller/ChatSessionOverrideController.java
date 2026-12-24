package com.wenqu.ai.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.vo.session.SessionModelVo;
import com.wenqu.ai.vo.session.SessionPermissionVo;
import com.wenqu.ai.vo.session.SessionKnowledgeVo;
import com.wenqu.ai.dto.ChatSessionModelRequest;
import com.wenqu.ai.dto.ChatSessionPermissionRequest;
import com.wenqu.ai.dto.ChatSessionKnowledgeRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.sessionapi.ChatSessionOverrideWebService;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/** 会话级覆盖项：模型选择与权限档。 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "会话覆盖", description = "会话级模型选择与权限档")
public class ChatSessionOverrideController {
    private final ChatSessionOverrideWebService overrideWebService;

    @Permission("session:read")
    @GetMapping("/session/{sessionId}/model")
    public ResultJson<SessionModelVo> getSessionModel(@PathVariable("sessionId") String sessionId,
        HttpServletRequest httpRequest) {
        return overrideWebService.getSessionModel(sessionId);
    }

    @Permission("session:write")
    @PutMapping("/session/{sessionId}/model")
    public ResultJson<String> setSessionModel(@PathVariable("sessionId") String sessionId,
                                      @RequestBody ChatSessionModelRequest body, HttpServletRequest httpRequest) {
        return overrideWebService.setSessionModel(sessionId, body);
    }

    @Permission("session:write")
    @PutMapping("/session/{sessionId}/permission")
    public ResultJson<SessionPermissionVo> setSessionPermission(@PathVariable("sessionId") String sessionId,
                                           @RequestBody(required = false) ChatSessionPermissionRequest body) {
        return overrideWebService.setSessionPermission(sessionId, body);
    }

    @Permission("session:write")
    @PutMapping("/session/{sessionId}/knowledge")
    public ResultJson<SessionKnowledgeVo> setSessionKnowledge(@PathVariable("sessionId") String sessionId,
                                           @RequestBody(required = false) ChatSessionKnowledgeRequest body) {
        return overrideWebService.setSessionKnowledge(sessionId, body);
    }
}
