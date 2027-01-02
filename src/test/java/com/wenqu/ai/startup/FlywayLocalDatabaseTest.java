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
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 本地 MySQL 集成测试：空库执行 Flyway 迁移（2026-12-21 起仅 V1 单一基线，已合并原 V1~V52），
 * 验证终态结构生效、二次 migrate 为 0；脚本数量按 classpath 实际解析结果自校验，不随版本号手工改。
 *
 * <p>不依赖 Docker；本机 3306 不可达时自动跳过。CI 里仍由 {@link FlywayFreshDatabaseTest}
 * （Testcontainers）覆盖。
 */
class FlywayLocalDatabaseTest {

    private static final String BASE_URL = System.getProperty("it.mysql.baseUrl",
            "jdbc:mysql://127.0.0.1:3306/?useUnicode=true&useSSL=false&allowPublicKeyRetrieval=true"
                    + "&serverTimezone=Asia/Shanghai&characterEncoding=utf8");
    private static final String USER = System.getProperty("it.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("it.mysql.password", "");

    @Test
    void freshDatabaseRunsV1ToV10ThenStops() throws Exception {
        assumeTrue(canConnect(), "本机 MySQL 不可达，跳过本地集成测试");
        String db = "wenqu_it_" + System.currentTimeMillis();

        try (Connection root = DriverManager.getConnection(BASE_URL, USER, PASSWORD);
             Statement st = root.createStatement()) {
            st.execute("CREATE DATABASE `" + db + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        }

        try {
            String url = BASE_URL.replace("/?", "/" + db + "?");
            Flyway flyway = Flyway.configure()
                    .dataSource(url, USER, PASSWORD)
                    .locations("classpath:db/migration")
                    .load();

            MigrateResult first = flyway.migrate();
            // 迁移计数不写死：空库必须执行掉 classpath 里解析到的每个脚本，库版本停在最高迁移号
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

            assertThat(tables(url)).contains("c_ai_session", "c_ai_message", "c_ai_session_event",
                    "c_ai_goal", "c_ai_usage_log", "c_ai_steer_item",
                    "c_ai_webhook_subscription", "flyway_schema_history");
            // V15：内容安全退役（V1 基线仍建表、本迁移删除）——新库终态不得再有这张表
            assertThat(tables(url)).as("V15 已删除内容安全规则表").doesNotContain("c_ai_content_rule");
            assertThat(columns(url, "c_ai_agent"))
                    .as("V2 已删除 chatflow 列")
                    .doesNotContain("workflow_id");
            assertThat(tables(url)).as("V41 已建能力绑定表").contains("c_ai_agent_binding");
            assertThat(columns(url, "c_ai_agent"))
                    .as("V42 已删除能力列（绑定表接管）")
                    .doesNotContain("knowledge_base_ids", "knowledge_tags", "knowledge_filter",
                            "knowledge_scope", "knowledge_disabled",
                            "tool_knowledge", "tool_builtin", "tool_skill", "tool_artifact",
                            "tool_mcp", "tool_browser", "tool_websearch", "tool_http",
                            "tool_workflow", "tool_deny",
                            "skills", "mcps", "builtin_tools", "http_tools", "workflow_tools");
            assertThat(columns(url, "c_ai_agent"))
                    .as("V42 后身份/人设/策略列必须保留")
                    .contains("name", "icon", "description", "system_prompt",
                            "permission_preset", "tool_approval_mode", "memory_mode", "goal_enabled");
            assertThat(columns(url, "c_ai_agent_binding"))
                    .as("V41 绑定表结构")
                    .contains("tenant_id", "agent_id", "capability", "flag", "selection", "config");
            // V16：深度执行预算退役（V1 基线仍建列、本迁移删除；SchemaMigrator 以 RETIRED_COLUMNS 防复活）
            assertThat(columns(url, "c_ai_goal"))
                    .as("V16 已删除目标预算四列")
                    .doesNotContain("budget_tokens", "budget_ms", "budget_tool_calls", "budget_rounds");
            assertThat(columns(url, "c_ai_session"))
                    .as("V16 已删除输入框团队 chip 列")
                    .doesNotContain("team_chip");
            assertThat(columns(url, "c_ai_menu"))
                    .as("V3 已加企业面标记列")
                    .contains("enterprise_only");
            assertThat(columns(url, "c_ai_webhook_delivery"))
                    .as("V17 外部回调 outbox 列")
                    .contains("subscription_id", "event_id", "lease_until");
            assertThat(columns(url, "c_ai_webhook_subscription"))
                    .as("V17 回调订阅表").contains("tenant_id", "agent_id", "url", "secret", "status");
            // V4：插话待发队列（tenant_id 缺了运行期会炸，见多租户拦截器）；V5：插话可带附件
            assertThat(columns(url, "c_ai_steer_item"))
                    .as("V4 已建插话待发队列（含多租户列与收据列）、V5 已加附件列")
                    .contains("tenant_id", "session_id", "user_id", "status", "receipt_id", "images", "attachments");
            assertThat(columns(url, "c_ai_scheduled_job"))
                    .as("V6 已加通知偏好/重试/超时/到期")
                    .contains("notify_on", "max_retries", "retry_interval_sec", "timeout_sec", "end_at");
            assertThat(columns(url, "c_ai_scheduled_run"))
                    .as("V6 已加尝试次数与耗时")
                    .contains("attempt", "duration_ms");

            MigrateResult second = flyway.migrate();
            assertThat(second.migrationsExecuted).as("二次启动不应重复执行").isZero();
        } finally {
            try (Connection root = DriverManager.getConnection(BASE_URL, USER, PASSWORD);
                 Statement st = root.createStatement()) {
                st.execute("DROP DATABASE IF EXISTS `" + db + "`");
            }
        }
    }

    private static boolean canConnect() {
        try (Connection ignored = DriverManager.getConnection(BASE_URL, USER, PASSWORD)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static Set<String> tables(String url) throws Exception {
        Set<String> out = new LinkedHashSet<>();
        try (Connection c = DriverManager.getConnection(url, USER, PASSWORD);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("show tables")) {
            while (rs.next()) {
                out.add(rs.getString(1).toLowerCase());
            }
        }
        return out;
    }

    private static Set<String> columns(String url, String table) throws Exception {
        Set<String> out = new LinkedHashSet<>();
        try (Connection c = DriverManager.getConnection(url, USER, PASSWORD);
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
