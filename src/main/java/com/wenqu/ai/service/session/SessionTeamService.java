package com.wenqu.ai.service.session;

import java.util.List;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.Session;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 智能体团队/委派分支的会话行维护（从 {@link SessionService} 抽出）。
 *
 * <p>团队会话与临时分支会话都挂在真实用户名下（权限与产物收养靠它），靠 {@code kind} 与
 * {@code root_session_id}/{@code parent_session_id} 归集，只在团队面板呈现。
 * 这一族操作只改会话行的团队列与成员快照，不碰消息、不碰问答主链路。
 *
 * <p>拆出来的理由：{@link SessionService} 的主职责是「用户会话的增删查改」，团队列是另一套
 * 生命周期（跑完不删、可被唤醒、可冷恢复）；两者混在一起时，改团队列容易误伤用户会话的判据。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionTeamService {

    private final SessionMapper sessionMapper;
    private final MessageMapper messageMapper;

    /**
     * 建一条智能体团队成员会话：持久（不随一轮结束删）、不进普通会话列表，归属仍是真实用户
     * （权限与检索按调用者身份），但显式标成 {@link SessionService#KIND_TEAM}，只在团队面板里呈现。
     *
     * @param rootSessionId   团队根会话 id
     * @param parentSessionId 直接创建者会话 id（根派出的成员即根会话 id）
     * @param memberName      模型可见名（短名或 slash 全路径）
     * @param createSession   建行回调（复用 SessionService 的会话创建口径：归属校验 + 工作区挂载）
     */
    public String createTeamSession(String rootSessionId, String parentSessionId,
                                    String memberName, String agentId,
                                    Supplier<String> createSession) {
        String id = createSession.get();
        Session row = new Session();
        row.setId(id);
        row.setRootSessionId(rootSessionId);
        row.setParentSessionId(parentSessionId);
        row.setMemberName(memberName);
        row.setMemberState("RUNNING");
        if (agentId != null && !agentId.isBlank()){ row.setAgentId(agentId); }
        sessionMapper.updateById(row);
        return id;
    }

    /** 会话级团队开关：写进会话行（不是系统配置）；仅根会话有意义。 */
    public void setTeamEnabled(String sessionId, boolean enabled) {
        setTeamEnabled(sessionId, enabled, true);
    }

    /** 会话级团队开关：showChip=false 表示聊天意图门静默开启，输入框不展示团队 chip。 */
    public void setTeamEnabled(String sessionId, boolean enabled, boolean showChip) {
        Session patch = new Session();
        patch.setId(sessionId);
        patch.setTeamEnabled(enabled ? 1 : 0);
        patch.setTeamChip(enabled && showChip ? 1 : 0);
        sessionMapper.updateById(patch);
    }

    /** 会话是否开启团队模式（读会话行，无缓存——开关改动立即生效）。 */
    public boolean isTeamEnabled(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return false; }
        Session s = sessionMapper.selectById(sessionId);
        return s != null && Integer.valueOf(1).equals(s.getTeamEnabled());
    }

    /** 团队已开启时输入框是否展示团队 chip（聊天意图门静默开启为 false）。 */
    public boolean isTeamChipVisible(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return false; }
        Session s = sessionMapper.selectById(sessionId);
        return s != null && Integer.valueOf(1).equals(s.getTeamEnabled())
                && !Integer.valueOf(0).equals(s.getTeamChip());
    }

    /**
     * 团队/委派分支的父轮上下文摘要（fork 语义，仅直接子代注入）：
     * 父会话最近若干条已完成消息，按预算裁剪。只取 user/assistant 文本，不把工具过程带下去。
     * 返回空串表示不带（无历史）。
     */
    public String parentBriefOf(String parentSessionId, int maxChars) {
        if (parentSessionId == null || parentSessionId.isBlank()){ return ""; }
        List<Message> rows = messageMapper.selectList(
                new LambdaQueryWrapper<Message>()
                        .eq(Message::getSessionId, parentSessionId)
                        .eq(Message::getDeleted, 0)
                        .in(Message::getRole, List.of("user", "assistant"))
                        .orderByDesc(Message::getSequence));
        StringBuilder sb = new StringBuilder();
        int budget = Math.max(200, maxChars);
        for (Message m : rows) {
            String text = m.getContent();
            if (text == null || text.isBlank()){ continue; }
            if (text.length() > 600){ text = text.substring(0, 600) + "…"; }
            String line = ("user".equals(m.getRole()) ? "用户：" : "助手：") + text + "\n";
            if (sb.length() + line.length() > budget){ break; }
            sb.append(line);
        }
        return sb.toString().stripTrailing();
    }

    /** 一棵团队树的所有成员会话（按创建顺序），不含根会话本身；归属校验由调用方做。 */
    public List<Session> listTeamMembers(String rootSessionId) {
        if (rootSessionId == null || rootSessionId.isBlank()){ return List.of(); }
        return sessionMapper.selectList(new LambdaQueryWrapper<Session>()
                .eq(Session::getRootSessionId, rootSessionId)
                .eq(Session::getKind, SessionService.KIND_TEAM)
                .eq(Session::getDeleted, 0)
                .orderByAsc(Session::getCreateTime));
    }

    /** 按名字或 id 找团队成员（限定同一棵树）；找不到返回 null。 */
    public Session findTeamMember(String rootSessionId, String nameOrId) {
        if (nameOrId == null || nameOrId.isBlank()){ return null; }
        for (Session s : listTeamMembers(rootSessionId)) {
            if (nameOrId.equals(s.getId()) || nameOrId.equals(s.getMemberName())){ return s; }
        }
        return null;
    }

    /** 更新成员在线状态快照；写 0 行是错（会话不存在或租户不符），必须响亮失败。 */
    public void updateMemberState(String memberSessionId, String state) {
        if (memberSessionId == null || memberSessionId.isBlank()){ return; }
        int rows = sessionMapper.update(null, new LambdaUpdateWrapper<Session>()
                .eq(Session::getId, memberSessionId)
                .set(Session::getMemberState, state));
        if (rows == 0) {
            throw new BizException(500, "成员状态写入失败（会话不存在或租户不符）：" + memberSessionId);
        }
    }

    /** 记下临时子会话的父链（审批放行按根会话归集、嵌套派遣按链回溯都读它）。 */
    public void bindBranchLineage(String childSessionId, String parentSessionId, String rootSessionId) {
        if (childSessionId == null || childSessionId.isBlank()){ return; }
        Session patch = new Session();
        patch.setId(childSessionId);
        if (parentSessionId != null && !parentSessionId.isBlank()){ patch.setParentSessionId(parentSessionId); }
        if (rootSessionId != null && !rootSessionId.isBlank()){ patch.setRootSessionId(rootSessionId); }
        sessionMapper.updateById(patch);
    }

    /** 修正成员绑定的智能体（历史上有成员因身份缺失落成 agent=null，重派时按显式 agent_ref 补上）。 */
    public void updateMemberAgent(String memberSessionId, String agentId) {
        if (memberSessionId == null || agentId == null || agentId.isBlank()){ return; }
        Session patch = new Session();
        patch.setId(memberSessionId);
        patch.setAgentId(agentId);
        sessionMapper.updateById(patch);
    }

    /** 团队成员已读消息的事件游标：只读 &gt;= 该 id 之后的事件（游标本身不重复注入）。 */
    public long lastReadEventId(String memberSessionId) {
        Session s = memberSessionId == null || memberSessionId.isBlank()
                ? null : sessionMapper.selectById(memberSessionId);
        return s == null || s.getLastReadEventId() == null ? 0L : s.getLastReadEventId();
    }

    /** 推进已读游标（只在成功把消息注入成员上下文后调用）。 */
    public void advanceReadCursor(String memberSessionId, long eventId) {
        Session patch = new Session();
        patch.setId(memberSessionId);
        patch.setLastReadEventId(eventId);
        sessionMapper.updateById(patch);
    }
}
