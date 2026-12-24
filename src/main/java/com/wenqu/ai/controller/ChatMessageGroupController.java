package com.wenqu.ai.controller;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.vo.chat.KnowledgeDetailVo;
import com.wenqu.ai.vo.chat.MessageGroupMutationVo;
import com.wenqu.ai.dto.MessageGroupSwitchRequest;
import com.wenqu.ai.dto.MessageGroupUndoRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.chatmsgapi.ChatMessageGroupWebService;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 引用溯源要的知识块详情，以及编辑重发产生的消息分支（切换/撤销）。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；逻辑在 service.chatmsgapi.ChatMessageGroupWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "知识块与消息分组", description = "知识块详情，消息分支切换与撤销")
public class ChatMessageGroupController {

    private final ChatMessageGroupWebService webService;

    @Permission("knowledge:read")
    @GetMapping("/knowledge/{knowledgeId}")
    public ResultJson<KnowledgeDetailVo> knowledgeDetail(
            @Parameter(description = "知识块 ID")
            @PathVariable("knowledgeId") String knowledgeId) {
        return webService.knowledgeDetail(knowledgeId);
    }

    @Permission("session:write")
    @DeleteMapping("/message-group/{assistantMessageId}")
    public ResultJson<String> deleteMessageGroup(
            @Parameter(description = "该轮回答（assistant 消息）ID")
            @PathVariable("assistantMessageId") String assistantMessageId) {
        return webService.deleteMessageGroup(assistantMessageId);
    }

    @Permission("session:write")
    @PostMapping("/message-group/switch")
    public ResultJson<MessageGroupMutationVo> switchMessageVariant(
            @Parameter(description = "{\"messageId\": \"当前版本的消息 ID\", \"delta\": -1 或 1}")
            @RequestBody MessageGroupSwitchRequest body) {
        return webService.switchMessageVariant(body);
    }

    @Permission("session:write")
    @PostMapping("/message-group/undo")
    public ResultJson<MessageGroupMutationVo> undoDeleteMessageGroup(
            @Parameter(description = "{\"messageId\": \"该轮回答（assistant 消息）ID\"}")
            @RequestBody MessageGroupUndoRequest body) {
        return webService.undoDeleteMessageGroup(body);
    }
}
