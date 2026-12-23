package com.wenqu.ai.agent.hitl;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.vo.hitl.HitlToolApprovalVo;

/**
 * 本地 MySQL 卡片存储集成测试：恢复列表、live 标注、CAS 终态单写与孤儿收口。
 */
class ApprovalRecoveryLocalTest {

    private static final String BASE_URL = System.getProperty("it.mysql.baseUrl",
            "jdbc:mysql://127.0.0.1:3306/?useUnicode=true&useSSL=false&allowPublicKeyRetrieval=true"
                    + "&serverTimezone=Asia/Shanghai&characterEncoding=utf8");
    private static final String USER = System.getProperty("it.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("it.mysql.password", "");

    @Test
    void pendingApprovalIsRecoveredAndSettledByCas() throws Exception {
        assumeTrue(canConnect(), "本机 MySQL 不可达，跳过本地集成测试");
        String db = "wenqu_approval_it_" + System.currentTimeMillis();
        String dbUrl = BASE_URL.replace("/?", "/" + db + "?");

        try {
            try (Connection root = DriverManager.getConnection(BASE_URL, USER, PASSWORD);
                 Statement st = root.createStatement()) {
                st.execute("CREATE DATABASE `" + db + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            }
            Flyway.configure().dataSource(dbUrl, USER, PASSWORD)
                    .locations("classpath:db/migration").load().migrate();

            DriverManagerDataSource ds = new DriverManagerDataSource(dbUrl, USER, PASSWORD);
            SqlSessionFactory factory = sqlSessionFactory(ds);
            SqlSessionTemplate template = new SqlSessionTemplate(factory);
            ToolApprovalMapper mapper = template.getMapper(ToolApprovalMapper.class);

            insertApproval(mapper, "ap-1");
            insertApproval(mapper, "ap-2");

            HitlCardStore store = new HitlCardStore(
                    mock(ConfigService.class), mapper, mock(ToolRegistry.class), null, null);

            assertThat(store.getApproval("ap-1", "u1")).isNotNull();
            assertThat(store.getApproval("ap-1", "other")).as("非本人不可见").isNull();

            List<HitlToolApprovalVo> live = store.listPendingApprovals("s1", "u1", id -> true);
            assertThat(live).hasSize(2);
            assertThat(live.get(0).approvalId()).isEqualTo("ap-1");
            assertThat(live.get(0).live()).as("框架句柄在则 live").isTrue();
            assertThat(live.get(0).remainingMs()).isPositive();

            List<HitlToolApprovalVo> dead = store.listPendingApprovals("s1", "u1", id -> false);
            assertThat(dead).hasSize(2).allSatisfy(v -> assertThat(v.live()).isFalse());

            // 终态单写：PENDING→APPROVED 成功；终态不可被覆盖；CONTINUED 只能收尾成 ANSWERED
            assertThat(store.transition("ap-1", "PENDING", "APPROVED", null)).isTrue();
            assertThat(store.transition("ap-1", "PENDING", "REJECTED", null)).as("已被裁决，CAS 不命中").isFalse();
            assertThat(store.transition("ap-1", "APPROVED", "REJECTED", null)).as("终态不可覆盖").isFalse();
            assertThat(store.transition("ap-1", "CONTINUED", "ANSWERED", "x")).as("非法迁移").isFalse();
            assertThat(columnOf(dbUrl, "ap-1", "status")).isEqualTo("APPROVED");
            assertThat(resolvedAtOf(dbUrl, "ap-1")).isNotNull();

            // 孤儿收口只动仍 PENDING 的行
            assertThat(store.markPendingTerminal(List.of("ap-1", "ap-2"), "INTERRUPTED")).isEqualTo(1);
            assertThat(columnOf(dbUrl, "ap-1", "status")).isEqualTo("APPROVED");
            assertThat(columnOf(dbUrl, "ap-2", "status")).isEqualTo("INTERRUPTED");
            assertThat(store.listPendingApprovals("s1", "u1", id -> true)).isEmpty();
            assertThat(store.getApprovalView("ap-1", "u1").status()).isEqualTo("APPROVED");
        } finally {
            try (Connection root = DriverManager.getConnection(BASE_URL, USER, PASSWORD);
                 Statement st = root.createStatement()) {
                st.execute("DROP DATABASE IF EXISTS `" + db + "`");
            }
        }
    }

    private static void insertApproval(ToolApprovalMapper mapper, String id) {
        ToolApproval row = new ToolApproval();
        row.setId(id);
        row.setSessionId("s1");
        row.setUserId("u1");
        row.setTurnId("t1");
        row.setToolName("execute");
        row.setStatus("PENDING");
        row.setRequestArgs("{\"cmd\":\"ls\"}");
        row.setCreatedAt(LocalDateTime.now());
        mapper.insert(row);
    }

    private static String resolvedAtOf(String dbUrl, String id) throws Exception {
        return columnOf(dbUrl, id, "resolved_at");
    }

    private static String columnOf(String dbUrl, String id, String column) throws Exception {
        try (Connection c = DriverManager.getConnection(dbUrl, USER, PASSWORD);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "select " + column + " from c_ai_tool_approval where id='" + id + "'")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static SqlSessionFactory sqlSessionFactory(DriverManagerDataSource ds) throws Exception {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(ToolApprovalMapper.class);
        MybatisSqlSessionFactoryBean bean = new MybatisSqlSessionFactoryBean();
        bean.setDataSource(ds);
        bean.setConfiguration(configuration);
        return bean.getObject();
    }

    private static boolean canConnect() {
        try (Connection ignored = DriverManager.getConnection(BASE_URL, USER, PASSWORD)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
