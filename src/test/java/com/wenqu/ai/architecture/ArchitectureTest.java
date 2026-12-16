package com.wenqu.ai.architecture;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 分层与解耦闸门。
 *
 * <p>此前这些约定只写在 {@code AGENTS.md} 里，靠人自觉——于是出现了 service 反向 import
 * controller、十几个 Controller 直连 Mapper、18 个 Service 依赖超 12 个的情况，
 * 而 {@code mvn verify} 全绿。本类把它们变成会失败的断言。
 *
 * <p>存量违规登记在各测试的冻结清单里，策略与 Checkstyle 白名单一致：
 * <b>只许变少，不许变多</b>。新增违规立刻失败；修好一处却不删清单条目，会被判「僵尸条目」。
 *
 * <p>为什么不用 ArchUnit 的 {@code FreezingArchRule}：它的违规存储是文本 diff，
 * 无法区分「修复」与「重命名」，也不会在修复后强制删条目；而本仓库的白名单策略明确要求
 * 已修复条目必须删掉。这里用显式类名清单，语义更窄、评审时一眼能看懂。
 *
 * @author yuanke
 */
class ArchitectureTest {

    private static JavaClasses classes;

    @BeforeAll
    static void importClasses() {
        classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.wenqu.ai");
    }

    @Test
    @DisplayName("service 不得依赖 controller")
    void service_不得依赖_controller() {
        assertRatchet(dependentsOn("..service..", "..controller.."), Set.of());
    }

    @Test
    @DisplayName("agentx 不得依赖 controller")
    void agentx_不得依赖_controller() {
        assertRatchet(dependentsOn("..agentx..", "..controller.."), Set.of());
    }

    @Test
    @DisplayName("Controller 不得依赖 Mapper")
    void controller_不得依赖_mapper() {
        assertRatchet(
                dependentsOn("..controller..", "..mapper..", c -> c.getSimpleName().endsWith("Controller")),
                Set.of(
                        "ApiKeyController",
                        "ChatMessageGroupController",
                        "IdentityAdminController",
                        "KnowledgeController",
                        "MailController",
                        "ManualController",
                        "McpController",
                        "MenuController",
                        "NotificationController",
                        "OpenApiMeController",
                        "QaController",
                        "RetrievalDebugController",
                        "ShareController"));
    }

    @Test
    @DisplayName("Controller 依赖字段不超过 8")
    void controller_依赖字段不超过8个() {
        assertRatchet(
                classesWithMoreThan(8, c -> c.getSimpleName().endsWith("Controller")),
                Set.of(
                        "KnowledgeBaseController",
                        "KnowledgeController",
                        "RetrievalDebugController",
                        "ShareController",
                        "TenantController"));
    }

    @Test
    @DisplayName("Service 依赖字段不超过 12")
    void service_依赖字段不超过12个() {
        assertRatchet(
                classesWithMoreThan(12, c -> c.getPackageName().contains(".service")
                        && c.getSimpleName().endsWith("Service")),
                Set.of(
                        "AgentService",
                        "ChatService",
                        "DocumentIngestService",
                        "DocumentRecycleService",
                        "DocumentService",
                        "GoalService",
                        "HybridRetrievalService",
                        "KbInsightsService",
                        "MarketService",
                        "McpServerService",
                        "OpsCheckupService",
                        "OrgService",
                        "RetrievalEvaluationService",
                        "RoleService",
                        "WorkflowService"));
    }

    @Test
    @DisplayName("禁止 @Autowired / @Resource 字段注入")
    void 禁止字段注入() {
        assertRatchet(fieldInjectedClasses(), Set.of(
                "SubAgentBranchRuntime",
                "UsageLedgerService"));
    }

    /** 某包下直接依赖另一包的顶层类名。 */
    private static Set<String> dependentsOn(String from, String to) {
        return dependentsOn(from, to, c -> true);
    }

    private static Set<String> dependentsOn(String from, String to, Predicate<JavaClass> extra) {
        return classes.stream()
                .filter(c -> !c.isInterface() && !c.getModifiers().contains(JavaModifier.ABSTRACT))
                .filter(c -> matchesPackage(c.getPackageName(), from))
                .filter(extra)
                .filter(c -> c.getDirectDependenciesFromSelf().stream()
                        .map(Dependency::getTargetClass)
                        .anyMatch(t -> matchesPackage(t.getPackageName(), to)))
                .map(JavaClass::getSimpleName)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static boolean matchesPackage(String packageName, String pattern) {
        if (pattern.startsWith("..")) {
            return packageName.contains(pattern.substring(2, pattern.length() - 2));
        }
        return packageName.equals(pattern) || packageName.startsWith(pattern + ".");
    }

    private static Set<String> classesWithMoreThan(int limit, Predicate<JavaClass> filter) {
        return classes.stream()
                .filter(filter)
                .filter(c -> injectedFields(c).size() > limit)
                .map(JavaClass::getSimpleName)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> fieldInjectedClasses() {
        return classes.stream()
                .filter(c -> c.getFields().stream().anyMatch(ArchitectureTest::isFieldInjected))
                .map(JavaClass::getSimpleName)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static boolean isFieldInjected(JavaField field) {
        return !field.getModifiers().contains(JavaModifier.STATIC)
                && (field.isAnnotatedWith("org.springframework.beans.factory.annotation.Autowired")
                || field.isAnnotatedWith("jakarta.annotation.Resource"));
    }

    private static List<JavaField> injectedFields(JavaClass item) {
        return item.getFields().stream()
                .filter(f -> !f.getModifiers().contains(JavaModifier.STATIC))
                .filter(f -> f.getModifiers().contains(JavaModifier.FINAL))
                .toList();
    }

    private static void assertRatchet(Set<String> actual, Set<String> frozen) {
        Set<String> unexpected = new TreeSet<>(actual);
        unexpected.removeAll(frozen);
        Set<String> stale = new TreeSet<>(frozen);
        stale.removeAll(actual);

        StringBuilder message = new StringBuilder();
        if (!unexpected.isEmpty()) {
            message.append("\n新增违规（必须修复，不得加入冻结清单）：\n  ")
                    .append(String.join("\n  ", unexpected));
        }
        if (!stale.isEmpty()) {
            message.append("\n僵尸条目（已不再违规，请从冻结清单删除）：\n  ")
                    .append(String.join("\n  ", stale));
        }
        assertTrue(unexpected.isEmpty() && stale.isEmpty(), message.toString());
    }
}
