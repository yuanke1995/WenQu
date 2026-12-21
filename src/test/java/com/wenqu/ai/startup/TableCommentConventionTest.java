package com.wenqu.ai.startup;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 库表注释规范守卫。
 * <p>口径：表注释只写简洁的业务名称——不带 AI 前缀与“表”后缀，不写解释文案、
 * 括号标点、批次号与历史取代说明；每个字段都必须有注释。
 * <p>扫描 db/migration 下全部建表脚本（2026-12-21 起仅 V1 单一基线）。
 */
class TableCommentConventionTest {

    private static final Path MIGRATION_DIR = Path.of("src/main/resources/db/migration");
    private static final Pattern CREATE_TABLE = Pattern.compile(
            "CREATE TABLE(?:\\s+IF NOT EXISTS)?\\s+`(\\w+)`\\s*\\(");
    private static final Pattern COLUMN = Pattern.compile("^\\s*`(\\w+)`\\s+(.*?)(?:,)?\\s*$");
    private static final Pattern LEGACY_MARK = Pattern.compile("批次|Phase\\s*\\d|\\b[PMB]\\d\\b|取代|替代");
    private static final Pattern ASCII_PUNCT = Pattern.compile("[(),:;（）【】]");

    private record TableDef(String name, String comment, boolean columnsAllCommented, String file) {}

    private static List<Path> migrationFiles() throws IOException {
        List<Path> files = new ArrayList<>();
        try (var walk = Files.list(MIGRATION_DIR)) {
            walk.filter(p -> p.getFileName().toString().matches("V\\d+__.*\\.sql"))
                    .forEach(files::add);
        }
        files.sort(Comparator.comparingInt(TableCommentConventionTest::versionOf));
        return files;
    }

    private static int versionOf(Path p) {
        String name = p.getFileName().toString();
        return Integer.parseInt(name.substring(1, name.indexOf("__")));
    }

    private static TableDef parseCreate(String sql, int openParenEnd, String tableName, String file) {
        int depth = 1;
        int i = openParenEnd;
        while (i < sql.length() && depth > 0) {
            if (sql.charAt(i) == '(') {
                depth++;
            } else if (sql.charAt(i) == ')') {
                depth--;
            }
            i++;
        }
        String body = sql.substring(openParenEnd, i - 1);
        int semi = sql.indexOf(';', i);
        String tail = sql.substring(i, semi);
        Matcher cm = Pattern.compile("COMMENT\\s*=\\s*'((?:[^']|'')*)'").matcher(tail);
        String comment = cm.find() ? cm.group(1) : null;
        boolean allCommented = true;
        for (String line : body.split("\n")) {
            if (line.strip().startsWith("--")) {
                continue;
            }
            Matcher m = COLUMN.matcher(line);
            if (m.matches() && !m.group(2).contains("COMMENT")) {
                allCommented = false;
            }
        }
        return new TableDef(tableName, comment, allCommented, file);
    }

    private static List<TableDef> allCreateTables() throws IOException {
        List<TableDef> out = new ArrayList<>();
        for (Path file : migrationFiles()) {
            String sql = Files.readString(file);
            Matcher m = CREATE_TABLE.matcher(sql);
            while (m.find()) {
                out.add(parseCreate(sql, m.end(), m.group(1), file.getFileName().toString()));
            }
        }
        return out;
    }

    @Test
    void allTablesAndColumnsHaveNormalizedComments() throws IOException {
        List<String> bad = new ArrayList<>();
        for (TableDef def : allCreateTables()) {
            String comment = def.comment();
            String where = def.file() + " " + def.name();
            if (comment == null || comment.isBlank()) {
                bad.add(where + ": 缺少表注释");
                continue;
            }
            if (comment.startsWith("AI")) {
                bad.add(where + ": 表注释不应带 AI 前缀 -> " + comment);
            }
            if (comment.endsWith("表")) {
                bad.add(where + ": 表注释不应以“表”结尾 -> " + comment);
            }
            if (ASCII_PUNCT.matcher(comment).find()) {
                bad.add(where + ": 表注释应使用全角标点 -> " + comment);
            }
            if (LEGACY_MARK.matcher(comment).find()) {
                bad.add(where + ": 表注释不应写批次号或历史取代说明 -> " + comment);
            }
            if (comment.length() > 20) {
                bad.add(where + ": 表注释应简洁，超过 20 字 -> " + comment);
            }
            if (!def.columnsAllCommented()) {
                bad.add(where + ": 存在未写注释的字段");
            }
        }
        assertEquals(List.of(), bad, "表/列注释不符合规范");
    }
}
