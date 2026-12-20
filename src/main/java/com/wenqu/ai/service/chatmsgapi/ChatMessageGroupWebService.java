package com.wenqu.ai.service.chatmsgapi;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.MessageGroupSwitchRequest;
import com.wenqu.ai.dto.MessageGroupUndoRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.service.ImageUrlSigner;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.chat.KnowledgeDetailVo;
import com.wenqu.ai.vo.chat.MessageGroupMutationVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 知识块引用详情与消息分支切换/撤销。 */
@Service
@RequiredArgsConstructor
public class ChatMessageGroupWebService {

    private final SessionService sessionService;
    private final ImageUrlSigner imageUrlSigner;
    private final KnowledgeMapper knowledgeMapper;
    private final MessageMapper messageMapper;

    public ResultJson<KnowledgeDetailVo> knowledgeDetail(String knowledgeId) {
        Knowledge k = knowledgeMapper.selectById(knowledgeId);
        if (k == null) {
            return ResultJson.error(404, "知识块不存在");
        }
        List<String> kImgs = (k.getImages() == null || k.getImages().isBlank())
                ? List.of() : JSON.parseArray(k.getImages(), String.class);
        return ResultJson.ok(new KnowledgeDetailVo(
                k.getId(),
                k.getDocId(),
                k.getTitle(),
                k.getTitlePath(),
                k.getContent(),
                k.getChunkIndex(),
                imageUrlSigner.signUrls(kImgs)));
    }

    public ResultJson<String> deleteMessageGroup(String assistantMessageId) {
        Message assistant = messageMapper.selectById(assistantMessageId);
        if (assistant == null) throw new BizException(404, "消息不存在");
        sessionService.assertOwned(assistant.getSessionId(), RequestUser.uid());
        int deleted = sessionService.deleteRound(assistant.getSessionId(), assistantMessageId);
        if (deleted == 0) throw new BizException(404, "消息不存在或已删除");
        return ResultJson.ok("已删除该轮对话");
    }

    public ResultJson<MessageGroupMutationVo> switchMessageVariant(MessageGroupSwitchRequest body) {
        String messageId = body == null || body.getMessageId() == null
                ? "" : String.valueOf(body.getMessageId()).trim();
        if (messageId.isEmpty()) throw new BizException("缺少 messageId");
        int delta = parseDelta(body == null ? null : body.getDelta());
        if (delta != -1 && delta != 1) throw new BizException("delta 必须是 -1 或 1");
        Message m = messageMapper.selectByIdIgnoreDeleted(messageId);
        if (m == null) throw new BizException(404, "消息不存在");
        sessionService.assertOwned(m.getSessionId(), RequestUser.uid());
        int restored = sessionService.switchVariant(m.getSessionId(), messageId, delta);
        return ResultJson.ok(new MessageGroupMutationVo(restored), restored > 0 ? "已切换版本" : "已是该版本");
    }

    public ResultJson<MessageGroupMutationVo> undoDeleteMessageGroup(MessageGroupUndoRequest body) {
        String messageId = body == null || body.getMessageId() == null
                ? null : String.valueOf(body.getMessageId());
        if (messageId == null || messageId.isBlank()) throw new BizException("缺少 messageId");
        Message assistant = messageMapper.selectByIdIgnoreDeleted(messageId);
        if (assistant == null) throw new BizException(404, "消息不存在或已过撤销期");
        sessionService.assertOwned(assistant.getSessionId(), RequestUser.uid());
        int restored = sessionService.undoDeleteRound(assistant.getSessionId(), messageId);
        if (restored == 0) throw new BizException(410, "已过撤销期，无法恢复");
        return ResultJson.ok(new MessageGroupMutationVo(restored), "已恢复该轮对话");
    }

    private static int parseDelta(Object d) {
        if (d instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(d));
        } catch (Exception e) {
            throw new BizException("delta 必须是 -1 或 1");
        }
    }
}
