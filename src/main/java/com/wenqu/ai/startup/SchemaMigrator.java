package com.wenqu.ai.startup;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import lombok.extern.slf4j.Slf4j;

/**
 * 存量库 schema 演进：启动时解析 classpath 的 V1 基线（CREATE TABLE 定义），
 * 与 information_schema 比对，缺失的**列**与**索引**自动 ALTER 补上（幂等：先查再补）。
 * <p>
 * 解决"存量表加列/加索引需手动 ALTER"的运维痛点——V1 基线变更后老库启动即自动升级，
 * 避免新装库与存量库结构漂移。补列/补索引失败仅告警不阻塞启动（保证只读/降级场景可用）。
 * <p>
 * 边界：只补列、补索引；**不建表、不改列类型、不删除列、不重建同名索引**。建表由 Flyway 独管——
 * 整表缺失说明该库没走过 V1 基线，属部署问题，启动时告警交运维，不在此重放 V1 建表语句
 * （V1 是历史基线，重放会把 V2+ 已 DROP 的列/表一并带回）。
 * 同名索引若定义与 V1 基线不一致只告警，需运维手工处理。
 * 大表补索引可能耗时较久，可用 ai-app.schema-auto-index=false 关闭索引自动补齐。
 */
@Slf4j
@Component
// @Order(0) —— 必须**最早**跑，不是"较早"：本类存在的唯一目的就是让后续启动任务能操作新列/新索引。
// 任何给已有表加列的改动都要求本类先跑，故取 0：ApplicationRunner 之间不存在需要更早的先决条件。
@Order(0)
public class SchemaMigrator implements ApplicationRunner {

    /** Flyway V1 基线（2026-12-21 已合并为单一基线）：与迁移脚本同一份文件，存量库补列/补索引时读取 */
    private static final String SCHEMA_RESOURCE = "db/migration/V1__baseline.sql";

    /** 已由 V2+ 迁移主动删除的列：SchemaMigrator 读 V1 时不得把它们补回来。 */
    private static final java.util.Set<String> RETIRED_COLUMNS = java.util.Set.of(
            "c_ai_agent.workflow_id",
            "c_ai_agent.subagent_mode",
            // V42：能力列已迁至 c_ai_agent_binding（AgentBindingCodec）。不登记会在下次启动
            // 被 V1 基线重新补回空列——那时读侧已切绑定表，补回来的列只会是长期无人写的死列。
            "c_ai_agent.knowledge_scope",
            "c_ai_agent.knowledge_base_ids",
            "c_ai_agent.knowledge_tags",
            "c_ai_agent.knowledge_filter",
            "c_ai_agent.knowledge_disabled",
            "c_ai_agent.tool_knowledge",
            "c_ai_agent.tool_builtin",
            "c_ai_agent.tool_skill",
            "c_ai_agent.tool_artifact",
            "c_ai_agent.tool_mcp",
            "c_ai_agent.tool_browser",
            "c_ai_agent.tool_websearch",
            "c_ai_agent.tool_http",
            "c_ai_agent.tool_workflow",
            "c_ai_agent.tool_deny",
            "c_ai_agent.skills",
            "c_ai_agent.mcps",
            "c_ai_agent.builtin_tools",
            "c_ai_agent.http_tools",
            "c_ai_agent.workflow_tools",
            "c_ai_goal.budget_tokens",
            "c_ai_goal.budget_ms",
            "c_ai_goal.budget_tool_calls",
            "c_ai_goal.budget_rounds",
            // V16：输入框团队 chip 退役（V5 加的 team_chip 列已随迁移删除，不进 V1 基线）。
            "c_ai_session.team_chip",
            // V45：单模型备注没有编辑入口，属死配置，随采样参数治理一并删除。
            "c_ai_model.remark",
            // V48：费用报表退役，模型单价两列删除。不登记会在下次启动被 V1 基线补回空列。
            "c_ai_model.input_price",
            "c_ai_model.output_price");

    /**
     * 已由 V2+ 迁移主动 DROP 的表：SchemaMigrator 读 V1 时不得把它们建回来（整表或逐列）。
     * 退役口径与列一致——V1 基线保持原样（新库 V1 建表、迁移删除），本清单负责拦住增量比对复活已删结构。
     */
    private static final java.util.Set<String> RETIRED_TABLES = java.util.Set.of(
            "c_ai_content_rule",
            // V48：站内用量配额整体退役，规则表删除；不登记会被 V1 基线在存量库重新建回来。
            "c_ai_quota");

    private static final Pattern CREATE_TABLE = Pattern.compile(
            "CREATE TABLE IF NOT EXISTS\\s+`([^`]+)`\\s*\\(([\\s\\S]*?)\\)\\s*ENGINE",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern COLUMN_LINE = Pattern.compile(
            "^\\s*`([^`]+)`\\s+(.+?)\\s*,?$");
    /** 索引定义：[UNIQUE] KEY `名` (`列`[ DESC][, `列`...]) */
    private static final Pattern INDEX_LINE = Pattern.compile(
            "^\\s*(UNIQUE\\s+)?KEY\\s+`([^`]+)`\\s*\\(([^)]+)\\)\\s*,?$", Pattern.CASE_INSENSITIVE);
    /** 非列定义行前缀（PRIMARY KEY / KEY / UNIQUE / 外键 / 全文索引等，列名均以反引号开头故不会误判） */
    private static final List<String> NON_COLUMN_PREFIX =
            List.of("PRIMARY", "KEY", "UNIQUE", "CONSTRAINT", "INDEX", "FULLTEXT", "FOREIGN", "--");

    private final JdbcTemplate jdbcTemplate;

    /** 索引自动补齐开关：大表 ALTER ADD INDEX 可能耗时，需要窗口期执行时可关闭改由运维手工执行 */
    @Value("${ai-app.schema-auto-index:true}")
    private boolean autoIndex;

    public SchemaMigrator(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            migrate();
        } catch (Exception e) {
            log.warn("[SchemaMigrator] schema 自动演进失败（不阻塞启动）: {}", e.getMessage());
        }
    }

    /** 解析 V1 基线→ 逐表比对补列、补索引 */
    void migrate() {
        Map<String, TableDef> tables = parseSchema();
        if (tables.isEmpty()) {
            log.warn("[SchemaMigrator] 未解析到任何建表定义（classpath V1 基线不可读？）");
            return;
        }
        int addedCols = 0, addedIdx = 0, missing = 0;
        for (Map.Entry<String, TableDef> e : tables.entrySet()) {
            String table = e.getKey();
            if (RETIRED_TABLES.contains(table)){ continue; }
            TableOutcome outcome = migrateTable(table, e.getValue());
            addedCols += outcome.addedCols();
            addedIdx += outcome.addedIdx();
            if (outcome.missing()){ missing++; }
        }
        log.info("[SchemaMigrator] schema 演进检查完成：{} 张表，补列 {} 个，补索引 {} 个{}{}",
                tables.size(), addedCols, addedIdx,
                missing > 0 ? "，缺表 " + missing + " 张（应由 Flyway 建，请核对迁移史）" : "",
                autoIndex ? "" : "（索引自动补齐已关闭）");
    }

    private TableOutcome migrateTable(String table, TableDef def) {
        // 表结构由 Flyway 独管（见 application.yml 迁移治理说明）：本类只补列/补索引，不建表。
        // 整表缺失意味着该库没走过 Flyway 基线，属部署问题，告警交运维，不在此重放 V1 建表语句
        // ——V1 是历史基线，重放会把 V2+ 已 DROP 的结构一并带回。
        if (!tableExists(table)) {
            log.warn("[SchemaMigrator] 表 {} 不存在，跳过补列/补索引：新表应由 Flyway V2+ 迁移创建，"
                    + "请核对该库的 flyway_schema_history 是否完整", table);
            return new TableOutcome(0, 0, true);
        }
        List<String> existingCols = queryColumns(table);
        if (existingCols == null) {
            log.warn("[SchemaMigrator] 跳过表 {} 的列补齐：查询现列失败（information_schema 不可读）", table);
            return new TableOutcome(0, 0, false);
        }
        int addedCols = addMissingColumns(table, def.columns(), existingCols);
        int addedIdx = autoIndex ? addMissingIndexes(table, def.indexes()) : 0;
        return new TableOutcome(addedCols, addedIdx, false);
    }

    private int addMissingColumns(String table, Map<String, String> columns, List<String> existingCols) {
        int added = 0;
        for (Map.Entry<String, String> col : columns.entrySet()) {
            if (RETIRED_COLUMNS.contains(table + "." + col.getKey())){ continue; }
            if (!existingCols.contains(col.getKey())) {
                if (addColumn(table, col.getKey(), col.getValue())){ added++; }
            }
        }
        return added;
    }

    private int addMissingIndexes(String table, List<IndexDef> indexes) {
        List<String> existingIdx = queryIndexNames(table);
        if (existingIdx == null) {
            log.warn("[SchemaMigrator] 跳过表 {} 的索引补齐：查询现索引失败", table);
            return 0;
        }
        int added = 0;
        for (IndexDef idx : indexes) {
            if (!existingIdx.contains(idx.name())) {
                if (addIndex(table, idx)){ added++; }
            }
        }
        return added;
    }

    private record TableOutcome(int addedCols, int addedIdx, boolean missing) {
    }

    /**
     * 表是否存在。<b>必须单独查</b>：{@code information_schema.COLUMNS} 对不存在的表返回
     * <b>空结果集而非 null</b>，靠 queryColumns 的返回值无法区分「表不存在」与「表存在但零列」。
     */
    private boolean tableExists(String table) {
        try {
            Integer n = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.TABLES WHERE"
                            + " TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
                    Integer.class, table);
            return n != null && n > 0;
        } catch (Exception ex) {
            log.warn("[SchemaMigrator] 查询表 {} 是否存在失败: {}", table, ex.getMessage());
            return false;
        }
    }

    /** 查表现有列（表存在时调用）；查询失败返回 null */
    private List<String> queryColumns(String table) {
        try {
            return jdbcTemplate.queryForList(
                    "SELECT COLUMN_NAME FROM information_schema.COLUMNS"
                            + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
                    String.class, table);
        } catch (Exception ex) {
            log.warn("[SchemaMigrator] 查询表 {} 列失败: {}", table, ex.getMessage());
            return null;
        }
    }

    /** 查表现有索引名；查询失败返回 null */
    private List<String> queryIndexNames(String table) {
        try {
            return jdbcTemplate.queryForList(
                    "SELECT DISTINCT INDEX_NAME FROM information_schema.STATISTICS "
                            + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
                    String.class, table);
        } catch (Exception ex) {
            log.warn("[SchemaMigrator] 查询表 {} 索引失败: {}", table, ex.getMessage());
            return null;
        }
    }

    private boolean addColumn(String table, String column, String definition) {
        try {
            jdbcTemplate.execute("ALTER TABLE `" + table + "` ADD COLUMN `" + column + "` " + definition);
            log.info("[SchemaMigrator] 自动补列完成: {}.{} = {}", table, column, definition);
            return true;
        } catch (Exception ex) {
            log.warn("[SchemaMigrator] 补列失败 {}.{}: {}", table, column, ex.getMessage());
            return false;
        }
    }

    private boolean addIndex(String table, IndexDef idx) {
        long start = System.currentTimeMillis();
        try {
            String sql = "ALTER TABLE `" + table + "` ADD " + (idx.unique() ? "UNIQUE " : "")
                    + "INDEX `" + idx.name() + "` (" + idx.columns() + ")";
            jdbcTemplate.execute(sql);
            log.info("[SchemaMigrator] 自动补索引完成: {}.{} ({}) 耗时 {}ms",
                    table, idx.name(), idx.columns(), System.currentTimeMillis() - start);
            return true;
        } catch (Exception ex) {
            log.warn("[SchemaMigrator] 补索引失败 {}.{}: {}", table, idx.name(), ex.getMessage());
            return false;
        }
    }

    /**
     * 解析 V1 基线的 CREATE TABLE 块（classpath 读取，兼容 jar 部署）。
    /**
     * 解析 V1 基线的 CREATE TABLE 块（classpath 读取，兼容 jar 部署）。
     * 只取列定义与索引定义——建表不归本类（见 {@link #migrate} 的缺表处理）。
     */
    Map<String, TableDef> parseSchema() {
        Map<String, TableDef> tables = new LinkedHashMap<>();
        String content = readSchemaFile();
        if (content == null){ return tables; }
        Matcher mt = CREATE_TABLE.matcher(content);
        while (mt.find()) {
            String table = mt.group(1);
            String body = mt.group(2);
            Map<String, String> cols = new LinkedHashMap<>();
            List<IndexDef> indexes = new ArrayList<>();
            for (String line : body.split("\n")) {
                String l = line.trim();
                if (l.isEmpty()){ continue; }
                Matcher im = INDEX_LINE.matcher(l);
                if (im.matches()) {
                    indexes.add(new IndexDef(im.group(2), im.group(3).trim(), im.group(1) != null));
                    continue;
                }
                if (NON_COLUMN_PREFIX.stream().anyMatch(p -> l.toUpperCase().startsWith(p))){ continue; }
                Matcher cm = COLUMN_LINE.matcher(l);
                if (cm.matches()) {
                    cols.put(cm.group(1), cm.group(2).trim());
                }
            }
            tables.put(table, new TableDef(cols, indexes));
        }
        return tables;
    }

    private String readSchemaFile() {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(SCHEMA_RESOURCE)) {
            if (in == null){ return null; }
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null){ sb.append(line).append("\n"); }
            return sb.toString();
        } catch (Exception e) {
            log.warn("[SchemaMigrator] V1 基线读取失败: {}", e.getMessage());
            return null;
        }
    }

    /** 建表定义：列（列名→定义）+ 索引（PRIMARY KEY 不参与自动补齐） */
    record TableDef(Map<String, String> columns, List<IndexDef> indexes) {
    }

    /** 索引定义：名称 + 列表达式（原样透传，含 DESC 等修饰）+ 是否唯一 */
    record IndexDef(String name, String columns, boolean unique) {
    }
}
