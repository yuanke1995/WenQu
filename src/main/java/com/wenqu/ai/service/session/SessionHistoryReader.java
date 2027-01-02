package com.wenqu.ai.service.session;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.util.PreviewTypes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话历史的只读出口（从 {@link SessionService} 抽出）。
 *
 * <p>MySQL 是消息的唯一事实源；这里只做读取与「消息实体 → 前端展示 Map」的映射，
 * 不写库、不改会话状态。读写失败一律 fail-loud（全量读抛 503，读最近 N 轮返回 null
 * 让调用方区分「无历史」与「读取失败」）——口径与搬迁前逐字一致。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SessionHistoryReader {

    private final MessageMapper messageMapper;

    /** 从 MySQL 读取全部会话历史（按 sequence 升序）。 */
    public List<Map<String, Object>> readAll(String sessionId) {
        try {
            LambdaQueryWrapper<Message> wrapper = new LambdaQueryWrapper<>();
            wrapper.eq(Message::getSessionId, sessionId)
                    .orderByAsc(Message::getSequence);
            List<Message> messages = messageMapper.selectList(wrapper);
            if (messages.isEmpty()){ return Collections.emptyList(); }
            return messages.stream().map(this::toMessageMap).collect(Collectors.toList());
        } catch (Exception e) {
            log.error("[ALERT][MSG] MySQL 读取会话历史失败 session={}", sessionId, e);
            throw new BizException(503, "会话历史读取失败，请稍后重试");
        }
    }

    /**
     * 直读最近 N 轮对话：ORDER BY sequence DESC LIMIT rounds*2 后反转。
     * 返回 null 表示读取失败（fail-loud），空列表表示无历史。
     */
    public List<Map<String, Object>> readRecent(String sessionId, int rounds) {
        int limit = Math.max(1, rounds * 2);
        try {
            LambdaQueryWrapper<Message> wrapper = new LambdaQueryWrapper<>();
            wrapper.eq(Message::getSessionId, sessionId)
                    .orderByDesc(Message::getSequence)
                    .last("LIMIT " + limit);
            List<Message> messages = messageMapper.selectList(wrapper);
            if (messages.isEmpty()){ return Collections.emptyList(); }
            Collections.reverse(messages); // 恢复时间正序（最新在后）
            return messages.stream().map(this::toMessageMap).collect(Collectors.toList());
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] MySQL 读取最近会话历史失败 (session={}): {}", sessionId, e.getMessage());
            return null;
        }
    }

    /** 按 sequence 升序取摘要覆盖点之后的历史（最多 limit 条）；null=读取失败。 */
    public List<Map<String, Object>> readAfter(String sessionId, long afterSeq, int limit) {
        try {
            LambdaQueryWrapper<Message> wrapper = new LambdaQueryWrapper<>();
            wrapper.eq(Message::getSessionId, sessionId)
                    .gt(Message::getSequence, afterSeq)
                    .orderByAsc(Message::getSequence)
                    .last("LIMIT " + Math.max(1, limit));
            List<Message> messages = messageMapper.selectList(wrapper);
            return messages.stream().map(this::toMessageMap).collect(Collectors.toList());
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] MySQL 按序号读取会话历史失败 (session={}): {}", sessionId, e.getMessage());
            return null;
        }
    }

    /** 消息判重键：role + content，content 为空（纯图消息）时附加图片序列。 */
    static String messageKey(Object role, Object content, Object images) {
        String img = images instanceof List<?> list ? JSON.toJSONString(list)
                : (images == null ? "" : String.valueOf(images));
        return String.valueOf(role == null ? "" : role) + '\u0001'
                + String.valueOf(content == null ? "" : content) + '\u0001' + img;
    }

    /** 消息实体 → 前端展示 Map（字段名与 SSE done 事件一致）。 */
    public Map<String, Object> toMessageMap(Message m) {
        Map<String, Object> map = new HashMap<>();
        fillCore(map, m);
        fillJsonFields(map, m);
        fillArtifacts(map, m.getArtifacts());
        return map;
    }

    /** 非空文本才写入；空白视为无值（与搬迁前逐字一致）。 */
    private static void putText(Map<String, Object> map, String key, String value) {
        if (value != null && !value.isBlank()){ map.put(key, value); }
    }

    /** JSON 对象字段：解析失败忽略（历史行可能是旧格式）。 */
    private static void putJson(Map<String, Object> map, String key, String json) {
        if (json == null || json.isBlank()){ return; }
        try {
            map.put(key, JSON.parse(json));
        } catch (Exception ignored) {
            // 解析失败忽略，与搬迁前一致
        }
    }

    /** JSON 数组字段：解析失败忽略。 */
    private static void putJsonArray(Map<String, Object> map, String key, String json, Class<?> itemType) {
        if (json == null || json.isBlank()){ return; }
        try {
            map.put(key, JSON.parseArray(json, itemType));
        } catch (Exception ignored) {
            // 解析失败忽略，与搬迁前一致
        }
    }

    /** 基础字段与纯文本字段（无 JSON 解析）。 */
    private static void fillCore(Map<String, Object> map, Message m) {
        map.put("role", m.getRole());
        map.put("content", m.getContent());
        map.put("messageId", m.getId()); // 与 SSE done 事件字段名一致，供前端反馈/导出等操作
        map.put("sequence", m.getSequence()); // 消息序号（历史压缩的摘要覆盖点推进用）
        map.put("createTime", m.getCreateTime()); // 气泡下方时间展示
        // 本轮身份：前端据此挂逐气泡「过程」入口（按轮取事件账本）；存量为 NULL=这一轮没有过程记录
        putText(map, "turnId", m.getTurnId());
        // 本轮终止原因（记在用户提问上）：前端据此在问题下方显示「本轮已停止 · 未产生回答」
        putText(map, "endReason", m.getEndReason());
        // 本轮失败原因（挂在回答上）：前端据此重建错误卡，刷新后仍看得见为什么断
        putText(map, "failMsg", m.getFailMsg());
        // 智能体归属（随消息落库的当轮快照）：无值表示本轮未使用智能体
        if (m.getAgentId() != null && !m.getAgentId().isBlank()) {
            map.put("agentId", m.getAgentId());
            map.put("agentName", m.getAgentName() == null ? "" : m.getAgentName());
        }
        putText(map, "thinking", m.getThinking());
        putText(map, "retrieved", m.getRetrieved()); // 检索状态行（前端 JSON.parse）
        putText(map, "warnMsg", m.getWarnMsg()); // 本轮警示条（沙盒基建异常/权限拒绝）
        putText(map, "goalCommand", m.getGoalCommand()); // 目标指令回声；NULL=普通提问
        putText(map, "model", m.getModel()); // 本轮生效模型（前端「模型已切换」分隔记录用）
        putText(map, "processText", m.getProcessText()); // 过程独白全文（历史回显灰字过程段）
    }

    /** 需要 JSON 反序列化的字段（每个字段独立容错，坏一个不影响其它）。 */
    private static void fillJsonFields(Map<String, Object> map, Message m) {
        putJsonArray(map, "images", m.getImages(), String.class);
        putJsonArray(map, "sources", m.getSources(), Map.class);
        putJsonArray(map, "related", m.getRelated(), String.class); // 「接下来可以」推荐
        putJsonArray(map, "degradations", m.getDegradations(), Map.class); // 降级事件（刷新后仍在）
        putJsonArray(map, "toolCalls", m.getToolCalls(), Map.class); // 工具调用过程
        putJson(map, "changes", m.getChanges()); // 每轮文件改动
        putJson(map, "plan", m.getPlan()); // 计划批准卡（每轮各留一张）
        putJson(map, "tokens", m.getTokens()); // Token 用量
        putJsonArray(map, "timeline", m.getTimeline(), Map.class); // 回答时间线（交错顺序）
        putJson(map, "blocks", m.getBlocks()); // 显示块投影（新前端优先于 timeline）
        putJsonArray(map, "attachments", m.getAttachments(), Map.class); // 附件标签
        putJsonArray(map, "mentions", m.getMentions(), Map.class); // @ 引用
        putJsonArray(map, "historyRefs", m.getHistoryRefs(), Map.class); // # 历史引用
        putJsonArray(map, "skills", m.getSkills(), String.class); // $ 点名技能
    }

    /** 产物卡片：老清单缺 preview 字段，按 ext/文件名补齐预览判据（服务端统一口径）。 */
    private static void fillArtifacts(Map<String, Object> map, String json) {
        if (json == null || json.isBlank()){ return; }
        try {
            List<com.alibaba.fastjson2.JSONObject> arts =
                    JSON.parseArray(json, com.alibaba.fastjson2.JSONObject.class);
            for (com.alibaba.fastjson2.JSONObject a : arts) {
                if (a == null || a.containsKey("preview")){ continue; }
                String ext = a.get("ext") == null ? "" : String.valueOf(a.get("ext"));
                if (ext.isBlank()){ ext = PreviewTypes.extOf(String.valueOf(a.get("filename"))); }
                a.put("preview", PreviewTypes.kindOf(ext));
            }
            map.put("artifacts", arts);
        } catch (Exception ignored) {
            // 解析失败忽略，与搬迁前一致
        }
    }

}
