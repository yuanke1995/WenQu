package com.wenqu.ai.agent.team;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 开轮前模式意图规则：团队/计划正例、否定/疑问/斜杠命令排除。 */
class ModeIntentDetectorTest {

    @Test
    @DisplayName("团队：明确说法命中")
    void teamPositives() {
        for (String q : new String[]{
                "用团队模式解决这个问题", "开启智能体团队", "用团队一起看看这份方案",
                "组个团队一起改这个 bug", "让几个助手一起评估", "用多智能体分工完成",
                "use team mode to review", "enable team"}) {
            assertTrue(ModeIntentDetector.teamIntent(q), q);
        }
    }

    @Test
    @DisplayName("计划：明确说法命中")
    void planPositives() {
        for (String q : new String[]{
                "用计划模式回答这个问题", "先出计划再动手", "先给我个方案", "先出方案",
                "plan mode please", "进入计划模式"}) {
            assertTrue(ModeIntentDetector.planIntent(q), q);
        }
    }

    @Test
    @DisplayName("否定、疑问、斜杠命令与普通问题不命中")
    void negatives() {
        for (String q : new String[]{
                "什么是团队模式？", "怎么用计划模式？", "怎么开启团队模式？",
                "不要用团队模式", "关闭团队模式", "别开计划模式", "退出团队模式",
                "/team", "/plan 任务", "/goal 任务", "/deep 任务", "普通问题"}) {
            assertFalse(ModeIntentDetector.teamIntent(q), "team: " + q);
            assertFalse(ModeIntentDetector.planIntent(q), "plan: " + q);
        }
        assertFalse(ModeIntentDetector.teamIntent(""), "empty");
        assertFalse(ModeIntentDetector.planIntent(null), "null");
    }

    @Test
    @DisplayName("团队与计划互不串扰")
    void independent() {
        assertTrue(ModeIntentDetector.teamIntent("用团队模式解决这个问题"));
        assertFalse(ModeIntentDetector.planIntent("用团队模式解决这个问题"));
        assertTrue(ModeIntentDetector.planIntent("先出计划"));
        assertFalse(ModeIntentDetector.teamIntent("先出计划"));
    }
}
