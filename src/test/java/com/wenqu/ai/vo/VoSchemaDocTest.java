package com.wenqu.ai.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 响应 VO 必须带 Swagger 字段说明（棘轮：只许变好，不许变坏）。
 *
 * <p>为什么需要这条：VO 化之后接口形状从「前端看着代码猜」变成「有类型可查」，
 * 但如果字段没有 {@code @Schema} 说明，Swagger UI 上只有一串裸字段名——
 * {@code status} 是 0/1 还是 0/1/2/3、{@code tokensThisMonth} 是本月还是累计，
 * 全靠读实现猜，等于把「看懂接口」的成本从后端转给了每个集成方。
 *
 * <p>校验两件事：类上要有说明；每个 record 组件都要有说明。
 * 存量清单见 {@code GRANDFATHERED}，策略与 Checkstyle 白名单一致——修好一个删一个。
 */
class VoSchemaDocTest {

    /** 存量未补注释的 VO（棘轮：只减不增）。新增 VO 一律不许进这张表。 */
    private static final List<String> GRANDFATHERED = List.of();

    private static final Path VO_ROOT = Path.of("src/main/java/com/wenqu/ai/vo");
    private static final Path DTO_ROOT = Path.of("src/main/java/com/wenqu/ai/dto");

    @Test
    @DisplayName("响应 VO 的类与每个字段都要有 @Schema 说明（棘轮）")
    void voFieldsDocumented() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Class<?> type : voClasses()) {
            if (GRANDFATHERED.contains(type.getName())) {
                continue;
            }
            if (type.getAnnotation(Schema.class) == null) {
                violations.add(type.getName() + "：类上缺 @Schema 说明");
            }
            if (!type.isRecord()) {
                continue;
            }
            for (RecordComponent rc : type.getRecordComponents()) {
                try {
                    Field f = type.getDeclaredField(rc.getName());
                    if (f.getAnnotation(Schema.class) == null) {
                        violations.add(type.getName() + "." + rc.getName() + "：字段缺 @Schema 说明");
                    }
                } catch (NoSuchFieldException e) {
                    violations.add(type.getName() + "." + rc.getName() + "：字段不可见");
                }
            }
        }
        assertTrue(violations.isEmpty(), "以下 VO 缺 Swagger 说明（新 VO 必须从第一天就带）：\n"
                + String.join("\n", violations));
    }

    @Test
    @DisplayName("白名单里不许留已修好的僵尸条目")
    void grandfatheredHasNoZombies() throws IOException {
        List<String> all = voClasses().stream().map(Class::getName).toList();
        List<String> zombies = GRANDFATHERED.stream().filter(n -> !all.contains(n)).toList();
        assertTrue(zombies.isEmpty(), "以下条目已不存在（请从 GRANDFATHERED 删除）：\n"
                + String.join("\n", zombies));
    }

    @Test
    @DisplayName("请求 DTO 的类与字段也要有 @Schema 说明（棘轮）")
    void dtoFieldsDocumented() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Class<?> type : dtoClasses()) {
            if (type.getName().equals("com.wenqu.ai.dto.ResultJson")) {
                continue;   // 统一响应壳，已在别处说明
            }
            if (DTO_GRANDFATHERED.contains(type.getName())) {
                continue;
            }
            if (type.getAnnotation(Schema.class) == null) {
                violations.add(type.getName() + "：类上缺 @Schema 说明");
            }
            for (Field f : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                // values/groups 是「按出现字段收集」的内部容器（非请求字段本身），不要求说明
                if (f.getName().equals("values") || f.getName().equals("groups")) {
                    continue;
                }
                if (f.getAnnotation(Schema.class) == null) {
                    violations.add(type.getName() + "." + f.getName() + "：字段缺 @Schema 说明");
                }
            }
        }
        assertTrue(violations.isEmpty(), "以下请求 DTO 缺 Swagger 说明：\n" + String.join("\n", violations));
    }

    /** 存量未补注释的请求 DTO（棘轮：只减不增）。 */
    private static final List<String> DTO_GRANDFATHERED = List.of();

    private static List<Class<?>> dtoClasses() throws IOException {
        return classesUnder(DTO_ROOT, "com.wenqu.ai.dto");
    }

    private static List<Class<?>> voClasses() throws IOException {
        return classesUnder(VO_ROOT, "com.wenqu.ai.vo");
    }

    private static List<Class<?>> classesUnder(Path root, String pkgPrefix) throws IOException {
        List<Class<?>> out = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                // Windows 路径分隔符是 '\'，不归一成 '.' 会拼出脏类名（NoClassDefFound wrong name）
                String rel = root.relativize(p).toString().replace('/', '.').replace('\\', '.').replace(".java", "");
                try {
                    out.add(Class.forName(pkgPrefix + "." + rel));
                } catch (ClassNotFoundException e) {
                    // 非响应类（如包级工具）忽略
                }
            }
        }
        return out;
    }
}
