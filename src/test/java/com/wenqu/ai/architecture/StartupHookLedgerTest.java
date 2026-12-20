package com.wenqu.ai.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 启动钩子总账守卫：每个 {@code ApplicationRunner} 实现都必须在 startup 包的总账里登记。
 * <p>启动钩子是「没人盯着也会跑」的代码，散落各处极难归因。总账（{@code startup/package-info.java}）
 * 是人工维护的清单，新增 runner 忘记登记就会漏出可审计范围。本测试把「实现 ApplicationRunner」
 * 与「总账有记录」绑定，漏登记即失败。
 */
class StartupHookLedgerTest {

    private static final Path LEDGER = Path.of("src/main/java/com/wenqu/ai/startup/package-info.java");
    private static Set<String> runners;
    private static String ledgerText;

    @BeforeAll
    static void load() throws IOException {
        var classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.wenqu.ai");
        runners = classes.stream()
                .filter(c -> c.getDirectDependenciesFromSelf().stream()
                        .map(d -> d.getTargetClass().getFullName())
                        .anyMatch(n -> n.equals("org.springframework.boot.ApplicationRunner")))
                .map(JavaClass::getSimpleName)
                .collect(Collectors.toCollection(TreeSet::new));
        ledgerText = Files.readString(LEDGER);
    }

    @Test
    void everyApplicationRunnerIsRegisteredInLedger() {
        Set<String> unregistered = runners.stream()
                .filter(name -> !ledgerText.contains(name))
                .collect(Collectors.toCollection(TreeSet::new));
        assertEquals(Set.of(), unregistered,
                "这些启动钩子未登记进 startup/package-info.java 总账：" + unregistered);
    }
}
