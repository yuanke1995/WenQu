package com.wenqu.ai.service.quota;

import org.springframework.stereotype.Service;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.AgentShareMapper;
import com.wenqu.ai.mapper.ApiKeyMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.AgentShare;
import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.model.User;
import lombok.RequiredArgsConstructor;

/**
 * 配额主体的展示名解析：把 subjectId（Key ID / uid / 分享 ID）换成用户看得懂的名称与前缀。
 * <p>解析不到时返回 null（前端回退显示 ID），不抛错——总览与策略列表不能因为一条孤儿主体打不开。
 */
@Service
@RequiredArgsConstructor
public class QuotaSubjectLabelService {

    private final ApiKeyMapper apiKeyMapper;
    private final UserMapper userMapper;
    private final AgentShareMapper shareMapper;
    private final AgentMapper agentMapper;

    /** 展示名与可辨认前缀（API Key 用 keyPrefix；其它类型为空）。 */
    public record SubjectLabel(String name, String prefix) {
    }

    public SubjectLabel resolve(String subjectType, String subjectId) {
        if (subjectType == null || subjectId == null || subjectId.isBlank()) {
            return null;
        }
        try {
            return switch (subjectType) {
                case "api_key" -> apiKeyLabel(subjectId);
                case "user" -> userLabel(subjectId);
                case "share" -> shareLabel(subjectId);
                default -> null;
            };
        } catch (Exception e) {
            return null;
        }
    }

    private SubjectLabel apiKeyLabel(String keyId) {
        ApiKey k = apiKeyMapper.selectById(keyId);
        return k == null ? null : new SubjectLabel(k.getName(), k.getKeyPrefix());
    }

    private SubjectLabel userLabel(String uid) {
        User u = userMapper.selectById(uid);
        if (u == null) {
            return null;
        }
        String name = u.getUsername();
        return name == null || name.isBlank() ? null : new SubjectLabel(name, null);
    }

    private SubjectLabel shareLabel(String shareId) {
        AgentShare share = shareMapper.selectById(shareId);
        if (share == null) {
            return null;
        }
        Agent agent = share.getAgentId() == null ? null : agentMapper.selectById(share.getAgentId());
        return agent == null || agent.getName() == null ? null : new SubjectLabel(agent.getName(), null);
    }
}
