package com.wenqu.ai.startup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AgentShareMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.AgentShare;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.agents.AgentShareService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 孤儿轮扫描的会话归属解析：以谁的名义跑（uid）+ 原本是不是访客轮（guestUid，非访客为 null）。
 *
 * <p>访客会话的行归属是 {@code share-visitor:<id>}——那是<b>接流</b>归属用的（别人拿到同一个 token
 * 也接不走不属于自己的会话）；而那一轮的检索可见性与默认模型按<b>发布者</b>装载。接续必须按后者去解析
 * 模型，否则解不出来、引擎一声不响地不接。
 * <p>访客标记要一起带上：漏了它，接出来的那一轮挂的工具面会比原来那一轮宽（沙盒/联网/MCP 都给了访客）。
 */
@Component
@RequiredArgsConstructor
class OrphanOwnerResolver {

    private final SessionMapper sessionMapper;
    private final AgentShareMapper shareMapper;

    /** 会话的运行身份：以谁的名义跑（uid）+ 原本是不是访客轮（guestUid，非访客为 null）。 */
    record Owner(String uid, String guestUid) {
    }

    Owner resolve(String sessionId) {
        Session s = sessionMapper.selectOne(new LambdaQueryWrapper<Session>()
                .select(Session::getUserId, Session::getAgentId).eq(Session::getId, sessionId));
        if (s == null) {
            return null;
        }
        String uid = s.getUserId();
        if (uid == null || !uid.startsWith(AgentShareService.VISITOR_UID_PREFIX)) {
            return new Owner(uid, null);
        }
        if (s.getAgentId() == null || s.getAgentId().isBlank()) {
            return null;
        }
        AgentShare share = shareMapper.selectOne(new LambdaQueryWrapper<AgentShare>()
                .select(AgentShare::getCreatedBy)
                .eq(AgentShare::getAgentId, s.getAgentId())
                .last("LIMIT 1"));
        if (share == null || share.getCreatedBy() == null || share.getCreatedBy().isBlank()) {
            return null;
        }
        return new Owner(share.getCreatedBy(), uid);
    }
}
