package com.wenqu.ai.agent.team;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 开轮前模式意图判定（纯规则、无模型调用）：识别「用团队模式」「先出计划/方案」等明确说法。
 * <p>以 {@code /} 开头的文本（斜杠命令链路）不参与；否定/疑问句排除；只看用户问句正文。
 *
 * @author yuanke
 */
public final class ModeIntentDetector {

    private static final int MAX_CHARS = 1000;

    private static final Pattern NEGATION = Pattern.compile(
            "(不要|不用|别用|别开|关闭|退出|取消|停掉).{0,10}(团队|多智能体|计划模式|计划|方案)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern QUESTION = Pattern.compile(
            "[?？]|吗\\s*$|什么是|怎么用|如何用|怎么开启|如何开启|怎么开|怎么关|是否|能不能|可不可以");

    private static final Pattern TEAM = Pattern.compile(
            "(用|使用|走|以|按|开启|打开|启用|启动|切换?到?|进入)\\s*(智能体)?团队(模式|协作)?"
                    + "|(智能体)?团队模式\\s*(来|帮我|一起|解决|处理|做|搞)"
                    + "|(组|拉|建|开)\\s*个?\\s*(智能体)?团队"
                    + "|让\\s*(几个|多个|几?位|一队)?\\s*(助手|智能体|agent)\\s*一起"
                    + "|(用|使用|走|开启|启动|让)?\\s*(多智能体|多个智能体|多\\s*agent|multi[- ]?agent)\\s*(模式|协作|一起)?"
                    + "|use\\s+team(\\s+mode)?|enable\\s+team",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern PLAN = Pattern.compile(
            "(用|以|按|走|开启|打开|启用|进入)?\\s*计划模式"
                    + "|先.{0,4}(出|给|做|列|制定|拿).{0,2}个?(计划|方案)"
                    + "|plan\\s+mode",
            Pattern.CASE_INSENSITIVE);

    private ModeIntentDetector() {
    }

    public static boolean teamIntent(String question) {
        String text = normalize(question);
        if (text == null || excluded(text)) {
            return false;
        }
        return TEAM.matcher(text).find();
    }

    public static boolean planIntent(String question) {
        String text = normalize(question);
        if (text == null || excluded(text)) {
            return false;
        }
        return PLAN.matcher(text).find();
    }

    private static String normalize(String question) {
        if (question == null) {
            return null;
        }
        String t = question.trim();
        if (t.isEmpty() || t.startsWith("/")) {
            return null;
        }
        if (t.length() > MAX_CHARS) {
            t = t.substring(0, MAX_CHARS);
        }
        return t.replace('\u3000', ' ').toLowerCase(Locale.ROOT);
    }

    private static boolean excluded(String text) {
        return NEGATION.matcher(text).find() || QUESTION.matcher(text).find();
    }
}
