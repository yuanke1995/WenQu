package com.wenqu.ai.agentx;

import io.agentscope.core.message.Msg;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactor;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;

/**
 * 框架滚动摘要的提示词拼装与解析（从 {@link FrameworkSessions} 抽出的纯函数）。
 *
 * <p>无运行时状态：把用户压缩要求并入框架摘要提示词、从压缩产物里认出摘要消息、
 * 「没得压」的统一返回。活实例的摘要读取（依赖进程内会话）仍留在 FrameworkSessions。
 */
@Slf4j
public final class CompactionViews {

    private CompactionViews() {}

    /** 框架摘要提示词里那句占位符——压缩时由 {@code ConversationCompactor} 换成对话原文。 */
    private static final String SUMMARY_MESSAGES_SLOT = "{messages}";

    /** 框架摘要消息正文里包住真摘要的那对标记。 */
    private static final String SUMMARY_OPEN = "<summary>";
    private static final String SUMMARY_CLOSE = "</summary>";

    /**
     * 把用户给这一次压缩的要求并进框架的摘要提示词。
     * <p>不另写一份提示词：框架那份（SESSION INTENT / SUMMARY / ARTIFACTS / NEXT STEPS）就是摘要的
     * 结构，这里只在 {@code {messages}} 前插一段要求，让模型带着它读那段对话。占位符必须原样留着，
     * 否则框架替换不到对话、摘要会空转，所以认不出占位符时如实告警并交回框架原文——
     * 宁可少一条要求，也不能把压缩弄坏。
     */
    public static String summaryPromptWith(String instruction) {
        String base = CompactionConfig.DEFAULT_SUMMARY_PROMPT;
        String req = instruction == null ? "" : instruction.trim();
        if (req.isEmpty()){ return base; }
        if (!base.contains(SUMMARY_MESSAGES_SLOT)) {
            log.warn("[agentx] 框架摘要提示词里没有 {} 占位符，本次摘要要求无法带入（框架改过模板？）",
                    SUMMARY_MESSAGES_SLOT);
            return base;
        }
        return base.replace(SUMMARY_MESSAGES_SLOT, "<user_requirements>\n"
                + "The user asked for these specific requirements for this extraction. "
                + "Weight what you keep accordingly; keep the output structure above unchanged.\n\n"
                + req + "\n</user_requirements>\n\n" + SUMMARY_MESSAGES_SLOT);
    }

    /** 「没得压」的统一返回（对话还短 / 压不动）：字段与压缩成功时同形，前端按同一套键渲染。 */
    static Map<String, Object> noneCompacted() {
        return Map.of("scheduled", false,
                "compressedTurns", 0, "freedTokens", 0, "summary", "", "summaryTokens", 0);
    }

    /** 框架那份滚动摘要：给用户看的正文（已剥掉框架的提示词脚手架）+ 被它折进去的消息条数。 */
    public record CompactionSummary(String text, int coveredMessages) {
    }

    /**
     * 从一份压缩产物里认出摘要消息——压缩器恒把摘要放在 {@code [summaryMsg + tail]} 的第 0 位。
     * <p>摘要消息的正文外面还包着一段框架写给模型的取数指引（大意是「这段对话已被摘要，更早的原文
     * 用 session_history(...) 去取，下面是一份精简摘要」），那是提示词不是内容，所以只取
     * {@code <summary>} 里的那段；认不出标记就整条交回——框架改文案不该把摘要弄没。
     *
     * @return null=首位不是摘要消息（这条会话没压过 / 上下文头被别的路径改写了）
     */
    public static CompactionSummary summaryOf(List<Msg> messages) {
        if (messages == null || messages.isEmpty()){ return null; }
        Msg head = messages.get(0);
        if (head == null || !ConversationCompactor.SUMMARY_MSG_NAME.equals(head.getName())){ return null; }
        String raw = head.getTextContent();
        if (raw == null || raw.isBlank()){ return null; }
        int from = raw.indexOf(SUMMARY_OPEN);
        int to = raw.lastIndexOf(SUMMARY_CLOSE);
        String text = from >= 0 && to > from
                ? raw.substring(from + SUMMARY_OPEN.length(), to).trim()
                : raw.trim();
        int covered = 0;
        if (head.getMetadata() != null
                && head.getMetadata().get("context.covered_messages") instanceof List<?> ids) {
            covered = ids.size();
        }
        return new CompactionSummary(text, covered);
    }
}
