package com.wenqu.ai.service.session;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.chat.MessageWrite;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话消息写入（从 {@link SessionService} 抽出的写协作者）。
 *
 * <p>只写 MySQL：失败重试一次后 fail-loud（抛 503），不写 Redis 降级副本——同一事实两个来源
 * 迟早表现为「消息丢了或重复」。事务内锁会话行串行化并发写、序号取物理 max+1、
 * 同一轮助手消息只落一条；列宽护栏防止 MysqlDataTruncation 让整条消息落库失败。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionMessageWriter {

    private final SessionMapper sessionMapper;
    private final MessageMapper messageMapper;
    private final TransactionTemplate transactionTemplate;

    /** 消息最终落库失败计数：只用于告警/排查。 */
    private final AtomicLong messagePersistFailures = new AtomicLong();

    private static final int TEXT_COLUMN_MAX_CHARS = 20_000;
    private static final int CONTENT_COLUMN_MAX_CHARS = 1_000_000;

    public long messagePersistFailures() {
        return messagePersistFailures.get();
    }

    /**
     * 追加消息：只写 MySQL，失败重试一次后 fail-loud。
     * <p>不再有 Redis 降级副本：降级写会让同一事实出现两个来源，补写/合并/过期任何一处
     * 出问题都表现为「消息丢了或重复」。消息保不住就让请求明确失败，由调用方提示重试。
     */
    public String appendMessage(MessageWrite write) {
        if (write == null){ return null; }
        String sessionId = write.getSessionId();
        try {
            return appendToMysql(write);
        } catch (Exception first) {
            // 有界抖动退避（100~300ms）：避免固定节拍重试在故障下形成同步风暴
            long backoffMs = 100L + Math.floorMod(System.nanoTime(), 200L);
            log.warn("[MSG] MySQL 追加消息失败，{}ms 后重试 session={}: {}", backoffMs, sessionId, first.getMessage());
            try {
                Thread.sleep(backoffMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
        try {
            return appendToMysql(write);
        } catch (Exception e) {
            long failures = messagePersistFailures.incrementAndGet();
            log.error("[ALERT][MSG] 消息最终落库失败（累计 {} 次）session={} turn={}",
                    failures, sessionId, write.getTurnId(), e);
            throw new BizException(503, "消息保存失败，请稍后重试");
        }
    }


    /**
     * 直读最近 N 轮对话：ORDER BY sequence DESC LIMIT rounds*2 后反转，
     * 避免全量读取该会话所有消息（每次问答该路径被调 2~3 次，会话越长差异越大）
     */


    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }


    private static void putJson(Map<String, Object> target, String key, String json) {
        if (!notBlank(json)){ return; }
        try {
            target.put(key, JSON.parse(json));
        } catch (Exception ignored) {
        }
    }


    private static void putJsonArray(Map<String, Object> target, String key, String json, Class<?> itemType) {
        if (!notBlank(json)){ return; }
        try {
            target.put(key, JSON.parseArray(json, itemType));
        } catch (Exception ignored) {
        }
    }


    /**
     * 事务内写 MySQL 一条消息：锁会话行（不存在则补建占位后重取锁）串行化同会话并发写 →
     * 序号取物理 max+1（含软删行，删除轮次后不复用，撤销按 seq-1 配对可靠）→ 插入 → 同步会话计数/首问标题。
     * 任一失败抛异常回滚，由调用方决定降级。
     */
    public String appendToMysql(MessageWrite w) {
        final String sessionId = w.getSessionId();
        // 列宽护栏：c_ai_message 的 TEXT 列容量 64KB（utf8mb4 按字节算，中文约 2.1 万字）。
        // 超长的直接后果不是「存一半」——是 MysqlDataTruncation 让**整条消息**（正文/工具卡/时间线/用量）
        // 一起落库失败。落库侧截断兜底而不是只靠源头自律：思考与过程独白是回放性内容，截掉尾部只少看
        // 一点过程；消息本体丢了才是不可逆的。content 已升 MEDIUMTEXT，走自己的护栏
        // （CONTENT_COLUMN_MAX_CHARS）——TEXT 列的 2 万字护栏会把长回答拦腰截断。
        final String contentCapped = capForColumn(w.getContent(), CONTENT_COLUMN_MAX_CHARS);
        final String thinkingCapped = capForTextColumn(w.getThinking());
        final String processTextCapped = capForTextColumn(w.getProcessText());
        final String blocks = cappedBlocks(w.getBlocks(), sessionId);
        return transactionTemplate.execute(status -> {
            Session locked = lockSession(sessionId);
            // 同一轮的助手消息只落一条：目标轮与用户轮曾并行跟随同一个会话，两个跟随者各收尾一次，
            // 历史里就会出现同一个 turnId 的两条 assistant（用户看到「同一句话答了两遍」）。
            // 在会话行锁内查重，并发写在这里被串行化，判据才可靠。
            String dup = existingAssistantOfTurn(w);
            if (dup != null){ return dup; }
            int seq = messageMapper.maxSequencePhysical(sessionId) + 1;
            Message msg = buildMessage(w, new MessageParts(contentCapped, thinkingCapped, processTextCapped,
                    blocks, seq));
            messageMapper.insert(msg);
            touchSession(sessionId, locked, w, seq);
            return msg.getId();
        });
    }

    /**
     * blocks 自带全文，超长回答可能比 content 还大；超过两倍正文上限就放弃这一列，
     * 让消息本体与旧列照常落库（前端退回 timeline），而不是整行插入失败。
     */
    private static String cappedBlocks(String blocks, String sessionId) {
        if (blocks != null && blocks.length() > CONTENT_COLUMN_MAX_CHARS * 2L) {
            log.warn("[BLOCKS] 显示块过大，跳过落库（正文与旧列照常）: session={} chars={}",
                    sessionId, blocks.length());
            return null;
        }
        return blocks;
    }

    /** 锁会话行；不存在则补建占位后重取锁（并发补建冲突忽略）。 */
    private Session lockSession(String sessionId) {
        Session locked = sessionMapper.selectForUpdate(sessionId);
        if (locked == null) {
            Session placeholder = new Session();
            placeholder.setId(sessionId);
            placeholder.setMessageCount(0);
            try {
                sessionMapper.insert(placeholder);
            } catch (Exception ignored) {
                // 并发补建冲突：忽略，重取锁即可
            }
            locked = sessionMapper.selectForUpdate(sessionId);
        }
        if (locked == null) {
            throw new IllegalStateException("会话行不可用: " + sessionId);
        }
        return locked;
    }

    /** 同一轮已有助手消息时返回它的 id（调用方直接复用它，不再插第二条）。 */
    private String existingAssistantOfTurn(MessageWrite w) {
        if (!"assistant".equals(w.getRole()) || !notBlank(w.getTurnId())){ return null; }
        Message existing = messageMapper.selectOne(new LambdaQueryWrapper<Message>()
                .eq(Message::getSessionId, w.getSessionId())
                .eq(Message::getTurnId, w.getTurnId())
                .eq(Message::getRole, "assistant")
                .last("LIMIT 1"));
        if (existing == null){ return null; }
        log.info("[MSG] 同一轮已有助手消息，跳过重复落库: session={} turn={} msg={}",
                w.getSessionId(), w.getTurnId(), existing.getId());
        return existing.getId();
    }

    private record MessageParts(String content, String thinking, String processText, String blocks, int seq) {
    }

    /** 消息实体装配：警示条/降级条/文件改动/版本组随正文同一次 INSERT 落库。 */
    private static Message buildMessage(MessageWrite w, MessageParts parts) {
        String content = parts.content();
        String thinking = parts.thinking();
        String processText = parts.processText();
        String blocks = parts.blocks();
        int seq = parts.seq();
        Message msg = new Message();
        msg.setSessionId(w.getSessionId());
        msg.setRole(w.getRole());
        msg.setContent(content);
        msg.setThinking(thinking);
        msg.setImages(w.getImages() != null && !w.getImages().isEmpty() ? JSON.toJSONString(w.getImages()) : null);
        msg.setSources(w.getSources());
        msg.setRetrieved(w.getRetrieved());
        msg.setRelated(w.getRelated());
        msg.setArtifacts(w.getArtifacts());
        msg.setToolCalls(w.getToolCalls());
        msg.setAttachments(w.getAttachments());
        msg.setTokens(w.getTokens());
        msg.setModel(w.getModel());
        msg.setTimeline(w.getTimeline());
        msg.setProcessText(processText);
        msg.setBlocks(blocks);
        msg.setAgentId(w.getAgentId());
        msg.setAgentName(w.getAgentName());
        msg.setMentions(w.getMentions());         // @ 引用（轮级注入 → 消息级常驻标注，刷新/历史回显保留）
        msg.setHistoryRefs(w.getHistoryRefs());   // # 历史引用（同上）
        msg.setSkills(w.getSkills());             // $ 点名技能（同上，刷新/重新生成/编辑重发不丢）
        msg.setPlan(w.getPlan());                 // 计划批准卡（刷新/历史按轮重建执行计划卡）
        // 此前它们是 append 之后的四条独立 UPDATE，「落库行=done 帧」靠调用顺序兜着——
        // 补写漏一条或读在写前，刷新读到的就是与当场不同的另一份账
        msg.setWarnMsg(notBlank(w.getWarn()) ? w.getWarn() : null);
        msg.setDegradations(notBlank(w.getDegradationsJson())
                && !"[]".equals(w.getDegradationsJson()) ? w.getDegradationsJson() : null);
        msg.setChanges(notBlank(w.getChangesJson()) ? w.getChangesJson() : null);
        msg.setVariantGroup(notBlank(w.getVariantGroup()) ? w.getVariantGroup() : null);
        // 本轮身份：与 c_ai_session_event.turn_id 同源，逐气泡「过程」按它取本行那一轮的账本。
        // 空串归一成 NULL——列语义是「没有关联键」，不留一个既查不到东西又占位的空串
        msg.setTurnId(notBlank(w.getTurnId()) ? w.getTurnId() : null);
        msg.setSequence(seq);
        return msg;
    }

    /** 更新会话：message_count=seq、title（首条用户消息前 50 字）；软删行由 updateById 自动过滤不更新。 */
    private void touchSession(String sessionId, Session locked, MessageWrite w, int seq) {
        Session update = new Session();
        update.setId(sessionId);
        update.setMessageCount(seq);
        String content = w.getContent();
        if ("user".equals(w.getRole()) && content != null && !content.isBlank()
                && (locked.getTitle() == null || locked.getTitle().isBlank())) {
            String title = content.length() > 50 ? content.substring(0, 50) : content;
            update.setTitle(title.trim());
        }
        sessionMapper.updateById(update);
    }

    private static String capForTextColumn(String s) {
        return capForColumn(s, TEXT_COLUMN_MAX_CHARS);
    }


    private static String capForColumn(String s, int limit) {
        if (s == null || s.length() <= limit){ return s; }
        return s.substring(0, limit) + "\n…（超过单列容量，已截断）";
    }

}
