package com.wenqu.ai.run;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.wenqu.ai.mapper.QuotaCounterMapper;
import com.wenqu.ai.mapper.QuotaPolicyMapper;
import com.wenqu.ai.mapper.RunCommandMapper;
import com.wenqu.ai.mapper.RunEventMapper;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.mapper.RunSnapshotMapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;

/** Run 内核本地 MySQL 集成测试夹具：建临时库、跑全部迁移并返回 MyBatis 会话模板。 */
final class RunLocalDb implements AutoCloseable {

    private static final String BASE_URL = System.getProperty("it.mysql.baseUrl",
            "jdbc:mysql://127.0.0.1:3306/?useUnicode=true&useSSL=false&allowPublicKeyRetrieval=true"
                    + "&serverTimezone=Asia/Shanghai&characterEncoding=utf8");
    private static final String USER = System.getProperty("it.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("it.mysql.password", "");

    private final String db;
    private final String dbUrl;
    private final SqlSessionTemplate template;

    private RunLocalDb(String db, String dbUrl, SqlSessionTemplate template) {
        this.db = db;
        this.dbUrl = dbUrl;
        this.template = template;
    }

    static RunLocalDb open() throws Exception {
        String db = "wenqu_run_it_" + System.nanoTime();
        String dbUrl = BASE_URL.replace("/?", "/" + db + "?");
        if (!canConnect()) {
            return new RunLocalDb(db, dbUrl, null);
        }
        createDatabase(db);
        Flyway.configure().dataSource(dbUrl, USER, PASSWORD)
                .locations("classpath:db/migration").load().migrate();
        DriverManagerDataSource ds = new DriverManagerDataSource(dbUrl, USER, PASSWORD);
        return new RunLocalDb(db, dbUrl, new SqlSessionTemplate(sqlSessionFactory(ds)));
    }

    boolean available() {
        return template != null;
    }

    SqlSessionTemplate template() {
        return template;
    }

    @Override
    public void close() {
        if (template == null) {
            return;
        }
        try (Connection root = DriverManager.getConnection(BASE_URL, USER, PASSWORD);
             Statement st = root.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS `" + db + "`");
        } catch (Exception ignored) {
            // 清理失败不影响断言
        }
    }

    private static void createDatabase(String db) throws Exception {
        try (Connection root = DriverManager.getConnection(BASE_URL, USER, PASSWORD);
             Statement st = root.createStatement()) {
            st.execute("CREATE DATABASE `" + db + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        }
    }

    private static SqlSessionFactory sqlSessionFactory(DriverManagerDataSource ds) throws Exception {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(RunMapper.class);
        configuration.addMapper(RunEventMapper.class);
        configuration.addMapper(RunSnapshotMapper.class);
        configuration.addMapper(RunCommandMapper.class);
        configuration.addMapper(ToolApprovalMapper.class);
        configuration.addMapper(QuotaPolicyMapper.class);
        configuration.addMapper(QuotaCounterMapper.class);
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

    String dbUrl() {
        return dbUrl;
    }
}
