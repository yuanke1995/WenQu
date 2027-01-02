package com.wenqu.ai.startup;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Set;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 在真 MySQL 空库上验证迁移脚本：V1 单一基线一次建出终态结构（已合并原 V1~V52，
 * 包含原 V3 菜单企业面标记、V4/V5 插话队列、V6 定时任务配置、V41 能力绑定表等；
 * 原 V15/V16/V42/V45 退役的表与列不得复活），第二次 migrate 不再执行；
 * 脚本数量按 classpath 实际解析结果自校验，不随版本号手工改。
 * Docker 不可用时自动跳过；有 Docker 的 CI/开发机直接跑。
 */
@Tag("container")
@Testcontainers(disabledWithoutDocker = true)
class FlywayFreshDatabaseTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("wenqu_it")
            .withUsername("it")
            .withPassword("it");

    @Test
    void baselineRunsOnceAndCreatesCoreTables() throws Exception {
        Flyway flyway = Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .load();

        MigrateResult first = flyway.migrate();
        // 迁移计数不再写死：空库必须把 classpath 里解析到的每个脚本都执行掉，
        // 库版本必须停在最高迁移号（被当成 future 跳过会在这里现形）。
        var resolved = flyway.info().all();
        assertThat(first.migrationsExecuted)
                .as("空库应执行全部迁移脚本（V7~V9、V17 编号空缺）")
                .isEqualTo(resolved.length);
        assertThat(flyway.info().pending()).as("迁移后不应有未执行脚本").isEmpty();
        assertThat(flyway.info().current().getVersion())
                .as("库版本应停在最高迁移号")
                .isEqualTo(Arrays.stream(resolved)
                        .map(MigrationInfo::getVersion)
                        .max(Comparator.naturalOrder())
                        .orElseThrow());

        Set<String> tables = tables();
        assertThat(tables).contains(
                "c_ai_session", "c_ai_message", "c_ai_session_event",
                "c_ai_goal", "c_ai_usage_log", "c_ai_steer_item", "c_ai_webhook_subscription", "flyway_schema_history");
        // V15：内容安全退役（V1 基线仍建表、本迁移删除）——新库终态不得再有这张表
        assertThat(tables).as("V15 已删除内容安全规则表").doesNotContain("c_ai_content_rule");
        assertThat(columns("c_ai_agent")).as("V2 已删除 chatflow 列").doesNotContain("workflow_id");
        // V41/V42：能力绑定迁至 c_ai_agent_binding；V27 加的 knowledge_filter 随之退役
        assertThat(tables).as("V41 已建能力绑定表").contains("c_ai_agent_binding");
        assertThat(columns("c_ai_agent"))
                .as("V42 已删除能力列（含 V27 的 knowledge_filter）")
                .doesNotContain("knowledge_filter", "knowledge_base_ids", "tool_mcp",
                        "skills", "mcps", "http_tools", "workflow_tools", "tool_deny");
        assertThat(columns("c_ai_agent"))
                .as("V42 后身份/人设/策略列必须保留")
                .contains("name", "system_prompt", "permission_preset", "tool_approval_mode");
        assertThat(columns("c_ai_agent_binding"))
                .as("V41 绑定表结构")
                .contains("agent_id", "capability", "flag", "selection", "config");
        // V16：深度执行预算退役（V1 基线仍建列、本迁移删除；SchemaMigrator 以 RETIRED_COLUMNS 防复活）
        assertThat(columns("c_ai_goal"))
                .as("V16 已删除目标预算四列")
                .doesNotContain("budget_tokens", "budget_ms", "budget_tool_calls", "budget_rounds");
        assertThat(columns("c_ai_session"))
                .as("V16 已删除输入框团队 chip 列")
                .doesNotContain("team_chip");
        assertThat(columns("c_ai_menu")).as("V3 已加企业面标记列").contains("enterprise_only");
        assertThat(columns("c_ai_webhook_delivery"))
                .as("V17 外部回调 outbox 列")
                .contains("subscription_id", "event_id", "duration_ms",
                        "response_body", "lease_until", "claimed_by", "last_attempt_at");
        assertThat(columns("c_ai_webhook_subscription"))
                .as("V17 回调订阅表")
                .contains("tenant_id", "agent_id", "url", "secret", "secret_prev", "events",
                        "filters", "status", "consecutive_failures");
        // V18：$ 点名技能随用户消息落库（刷新/历史回显与重新生成/编辑重发不丢）
        assertThat(columns("c_ai_message")).as("V18 已加点名技能列").contains("skills");
        // V4：插话待发队列。tenant_id 缺了会被多租户拦截器在运行期打成 Unknown column，必须一起钉住
        assertThat(columns("c_ai_steer_item"))
                .as("V4 已建插话待发队列（含多租户列与收据列）、V5 已加附件列")
                .contains("tenant_id", "session_id", "user_id", "status", "receipt_id", "images", "attachments");
        // V6：定时任务任务级运行配置 + 执行记录可观测字段
        assertThat(columns("c_ai_scheduled_job"))
                .as("V6 已加通知偏好/重试/超时/到期")
                .contains("notify_on", "max_retries", "retry_interval_sec", "timeout_sec", "end_at");
        assertThat(columns("c_ai_scheduled_run"))
                .as("V6 已加尝试次数与耗时")
                .contains("attempt", "duration_ms");
        // V45：采样参数治理——单模型备注是没有编辑入口的死配置，迁移删除；SchemaMigrator 已登记 RETIRED_COLUMNS
        assertThat(columns("c_ai_model")).as("V45 已删除模型备注列").doesNotContain("remark");

        MigrateResult second = flyway.migrate();
        assertThat(second.migrationsExecuted).as("二次启动不应重复执行基线").isZero();
    }

    private static Set<String> tables() throws Exception {
        Set<String> out = new LinkedHashSet<>();
        try (Connection c = DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery(
                     "select table_name from information_schema.tables where table_schema = database()")) {
            while (rs.next()) {
                out.add(rs.getString(1).toLowerCase());
            }
        }
        return out;
    }

    private static Set<String> columns(String table) throws Exception {
        Set<String> out = new LinkedHashSet<>();
        try (Connection c = DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery(
                     "select column_name from information_schema.columns "
                             + "where table_schema = database() and table_name = '" + table + "'")) {
            while (rs.next()) {
                out.add(rs.getString(1).toLowerCase());
            }
        }
        return out;
    }
}
