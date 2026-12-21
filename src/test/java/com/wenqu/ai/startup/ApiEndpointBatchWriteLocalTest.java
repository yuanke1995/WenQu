package com.wenqu.ai.startup;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.wenqu.ai.mapper.ApiEndpointMapper;
import com.wenqu.ai.mapper.MenuApiMapper;
import com.wenqu.ai.mapper.PermissionCatalogMapper;
import com.wenqu.ai.model.ApiEndpoint;
import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 启动扫描器批量写入 SQL 的本地 MySQL 集成测试：幂等冲突、只绑真实接口、授权点中文名回填口径。
 * 不依赖 Docker；本机 3306 不可达时自动跳过。
 */
class ApiEndpointBatchWriteLocalTest {

    private static final String BASE_URL = System.getProperty("it.mysql.baseUrl",
            "jdbc:mysql://127.0.0.1:3306/?useUnicode=true&useSSL=false&allowPublicKeyRetrieval=true"
                    + "&serverTimezone=Asia/Shanghai&characterEncoding=utf8");
    private static final String USER = System.getProperty("it.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("it.mysql.password", "");

    @Test
    void batchWritesAreIdempotentAndPreserveAdminEdits() throws Exception {
        assumeTrue(canConnect(), "本机 MySQL 不可达，跳过本地集成测试");
        String db = "wenqu_api_batch_it_" + System.currentTimeMillis();
        String dbUrl = BASE_URL.replace("/?", "/" + db + "?");

        try {
            try (Connection root = DriverManager.getConnection(BASE_URL, USER, PASSWORD);
                 Statement st = root.createStatement()) {
                st.execute("CREATE DATABASE `" + db + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            }
            Flyway.configure().dataSource(dbUrl, USER, PASSWORD)
                    .locations("classpath:db/migration").load().migrate();

            DriverManagerDataSource ds = new DriverManagerDataSource(dbUrl, USER, PASSWORD);
            MybatisConfiguration configuration = new MybatisConfiguration();
            configuration.addMapper(ApiEndpointMapper.class);
            configuration.addMapper(MenuApiMapper.class);
            configuration.addMapper(PermissionCatalogMapper.class);
            MybatisSqlSessionFactoryBean bean = new MybatisSqlSessionFactoryBean();
            bean.setDataSource(ds);
            bean.setConfiguration(configuration);
            SqlSessionFactory factory = bean.getObject();
            SqlSessionTemplate template = new SqlSessionTemplate(factory);
            ApiEndpointMapper apiMapper = template.getMapper(ApiEndpointMapper.class);
            MenuApiMapper menuApiMapper = template.getMapper(MenuApiMapper.class);
            PermissionCatalogMapper catalogMapper = template.getMapper(PermissionCatalogMapper.class);

            List<ApiEndpoint> first = List.of(
                    endpoint("a1", "GET", "/api/ai/one"),
                    endpoint("a2", "POST", "/api/ai/two"));
            assertThat(apiMapper.insertBatchIgnore(first)).as("首批全部插入").isEqualTo(2);
            List<ApiEndpoint> second = List.of(
                    endpoint("a3", "GET", "/api/ai/one"),
                    endpoint("a4", "DELETE", "/api/ai/three"));
            assertThat(apiMapper.insertBatchIgnore(second)).as("同 method+path 冲突行跳过").isEqualTo(1);
            assertThat(count(dbUrl, "SELECT COUNT(*) FROM c_ai_api")).isEqualTo(3);

            assertThat(menuApiMapper.bindExistingBatch("menu-a", List.of("a1", "a2", "ghost")))
                    .as("只绑定真实存在的接口，悬空 id 忽略").isEqualTo(2);
            assertThat(menuApiMapper.bindExistingBatch("menu-a", List.of("a1", "a2"))).as("重复绑定幂等").isZero();

            Map<String, String> p1 = permission("p:read", "p:read", "P");
            Map<String, String> p2 = permission("q:read", "查看Q", "Q");
            catalogMapper.registerBatch(List.of(p1, p2));
            // p:read 库里 name==code 且未改名 → 回填中文名；q:read 管理员改过名 → 保留；r:read 新增
            Map<String, String> p1b = permission("p:read", "查看P", "P");
            Map<String, String> p2b = permission("q:read", "管理员改名", "Q");
            Map<String, String> p3 = permission("r:read", "查看R", "R");
            catalogMapper.registerBatch(List.of(p1b, p2b, p3));
            assertThat(single(dbUrl, "SELECT name FROM c_ai_permission WHERE code='p:read'")).isEqualTo("查看P");
            assertThat(single(dbUrl, "SELECT name FROM c_ai_permission WHERE code='q:read'")).isEqualTo("查看Q");
            assertThat(single(dbUrl, "SELECT name FROM c_ai_permission WHERE code='r:read'")).isEqualTo("查看R");
        } finally {
            try (Connection root = DriverManager.getConnection(BASE_URL, USER, PASSWORD);
                 Statement st = root.createStatement()) {
                st.execute("DROP DATABASE IF EXISTS `" + db + "`");
            }
        }
    }

    private static ApiEndpoint endpoint(String id, String method, String path) {
        ApiEndpoint api = new ApiEndpoint();
        api.setId(id);
        api.setMethod(method);
        api.setPath(path);
        api.setName("name-" + id);
        api.setModule("Test");
        api.setBuiltin(1);
        return api;
    }

    private static Map<String, String> permission(String code, String name, String module) {
        Map<String, String> row = new LinkedHashMap<>();
        row.put("code", code);
        row.put("name", name);
        row.put("module", module);
        return row;
    }

    private static boolean canConnect() {
        try (Connection ignored = DriverManager.getConnection(BASE_URL, USER, PASSWORD)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static int count(String url, String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(url, USER, PASSWORD);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private static String single(String url, String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(url, USER, PASSWORD);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }
}
