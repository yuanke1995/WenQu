package com.wenqu.ai.agentx;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.service.config.ConfigService;
import static com.wenqu.ai.agentx.AgentxToolCardCodec.boolOf;
import static com.wenqu.ai.agentx.AgentxToolCardCodec.str;
import lombok.RequiredArgsConstructor;

/**
 * 提问卡载荷构建（从 AgentscopeChatEngine 抽出）：前端认的 {askId, questions, timeoutMs}。
 *
 * <p>一卡多问逐题归一（发卡前唯一归一入口：发帧与落库共用同一份载荷）；题面交 fastjson 序列化
 * 而非手拼转义（引号/换行是常态，手拼必出错）。timeoutMs 走独立的 config key。
 *
 * <p>归一规则：{@code options} 去空、去重保序并截断到 {@value #MAX_ASK_OPTIONS} 项；
 * <b>没有候选时 {@code multi} 不成立</b>（不落库也不下发，避免出现「可多选却没有选项」的卡）。
 *
 * @author yuanke
 */
@RequiredArgsConstructor
public class AgentxAskCard {

    /** 单题候选上限：卡面固定「3 个候选 + 1 行自由输入」。 */
    static final int MAX_ASK_OPTIONS = 3;

    private final ConfigService configService;

    public String askCard(String askId, Object input) {
        List<Map<String, Object>> questions;
        if (input instanceof Map<?, ?> in) {
            Object askList = in.get("questions");
            if (askList instanceof List<?> list && !list.isEmpty()) {
                questions = list.stream().map(AgentxAskCard::questionOf).toList();
            } else {
                questions = List.of(questionOf(in));
            }
        } else {
            questions = List.of(normalized("", str(input), List.of(), false));
        }
        // 交给 fastjson 序列化而不是手拼转义：题面里出现引号或换行是常态，手拼必出错
        return JSON.toJSONString(Map.of(
                "askId", askId, "questions", questions,
                "timeoutMs", configService.getLong("chat.askTimeoutMs", 3600000L)));
    }

    private static Map<String, Object> questionOf(Object raw) {
        if (!(raw instanceof Map<?, ?> in)) {
            return normalized("", str(raw), List.of(), false);
        }
        String topic = str(in.get("topic"));
        String question = str(in.get("question"));
        List<String> options = normalizeOptions(in.get("options"));
        // 没有候选时多选没有可勾的项：multi 归零，卡面退回「自由输入」
        boolean multi = boolOf(in.get("multi")) && !options.isEmpty();
        return normalized(topic, question, options, multi);
    }

    private static List<String> normalizeOptions(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object o : list) {
            if (o == null) {
                continue;
            }
            String s = String.valueOf(o).strip();
            if (s.isEmpty() || out.contains(s)) {
                continue;
            }
            out.add(s);
            if (out.size() >= MAX_ASK_OPTIONS) {
                break;
            }
        }
        return List.copyOf(out);
    }

    private static Map<String, Object> normalized(String topic, String question,
                                                  List<String> options, boolean multi) {
        Map<String, Object> one = new LinkedHashMap<>();
        // topic 为空就不下发（前端回落「向用户提问」），拿工具名 askUser 当话题标签会把英文名露给用户
        if (!topic.isBlank()) {
            one.put("topic", topic);
        }
        one.put("question", question);
        one.put("options", options);
        // multi 只在为真时写：省略=单选，别让用户侧多认一种「显式 false」的写法
        if (multi) {
            one.put("multi", true);
        }
        return one;
    }
}
