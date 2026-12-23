package com.wenqu.ai.agent.slash;

import java.util.Locale;
import java.util.Map;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 斜杠命令执行结果：kind 决定前端提示形态，effects 驱动前端刷新（如 team=true 强刷团队状态）。
 *
 * @author yuanke
 */
public record SlashCommandResult(Kind kind, String text, Map<String, Object> effects) {

    /** 前端按小写 wire 值分流（success 提示成功 / info 提示信息 / error 提示失败）。 */
    public enum Kind {
        SUCCESS, INFO, ERROR;

        @JsonValue
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public static SlashCommandResult success(String text, Map<String, Object> effects) {
        return new SlashCommandResult(Kind.SUCCESS, text, effects == null ? Map.of() : effects);
    }

    public static SlashCommandResult info(String text) {
        return new SlashCommandResult(Kind.INFO, text, Map.of());
    }

    public static SlashCommandResult error(String text) {
        return new SlashCommandResult(Kind.ERROR, text, Map.of());
    }
}
