package com.wenqu.ai.service;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.assertThat;
import com.wenqu.ai.mapper.GoalEvidenceMapper;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;

/** 目标相关本地 MySQL 集成测试的建库、迁移与连接辅助。 */
final class GoalMysqlTestSupport {

    private static final String BASE_URL = System.getProperty("it.mysql.baseUrl",
            "jdbc:mysql://127.0.0.1:3306/?useUnicode=true&useSSL=false&allowPublicKeyRetrieval=true"
                    + "&serverTimezone=Asia/Shanghai&characterEncoding=utf8");
    private static final String USER = System.getProperty("it.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("it.mysql.password", "");

    private GoalMysqlTestSupport() {
    }

    static boolean canConnect() {
        try (Connection ignored = DriverManager.getConnection(BASE_URL, USER, PASSWORD)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static String dbUrl(String db) {
        return BASE_URL.replace("/?", "/" + db + "?");
    }

    static void createDatabase(String db) throws Exception {
        try (Connection root = DriverManager.getConnection(BASE_URL, USER, PASSWORD);
             Statement st = root.createStatement()) {
            st.execute("CREATE DATABASE `" + db + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        }
    }

    static void migrate(String db) {
        Flyway.configure().dataSource(dbUrl(db), USER, PASSWORD)
                .locations("classpath:db/migration").load().migrate();
    }

    static DriverManagerDataSource dataSource(String db) {
        return new DriverManagerDataSource(dbUrl(db), USER, PASSWORD);
    }

    static SqlSessionTemplate template(DriverManagerDataSource ds) throws Exception {
        return new SqlSessionTemplate(sqlSessionFactory(ds));
    }

    static void dropDatabase(String db) throws Exception {
        try (Connection root = DriverManager.getConnection(BASE_URL, USER, PASSWORD);
             Statement st = root.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS `" + db + "`");
        }
    }

    static String[] goalStatusRow(String dbUrl, String goalId) throws Exception {
        try (Connection c = DriverManager.getConnection(dbUrl, USER, PASSWORD);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "select status, end_reason from c_ai_goal where id='" + goalId + "'")) {
            assertThat(rs.next()).isTrue();
            return new String[]{rs.getString("status"), rs.getString("end_reason")};
        }
    }

    private static SqlSessionFactory sqlSessionFactory(DriverManagerDataSource ds) throws Exception {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(GoalMapper.class);
        configuration.addMapper(GoalRoundMapper.class);
        configuration.addMapper(GoalEvidenceMapper.class);
        MybatisSqlSessionFactoryBean bean = new MybatisSqlSessionFactoryBean();
        bean.setDataSource(ds);
        bean.setConfiguration(configuration);
        return bean.getObject();
    }
}
