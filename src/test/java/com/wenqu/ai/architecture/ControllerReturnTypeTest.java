package com.wenqu.ai.architecture;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.JavaParameterizedType;
import com.tngtech.archunit.core.domain.JavaType;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

/**
 * 返回值形状闸门（清单 R19）。
 *
 * <p>锁两件事：
 * <ol>
 *   <li><b>返回类型白名单</b>：Controller 端点的返回类型只能是
 *       {@code ResultJson<T>}、{@code SseEmitter}、{@code ResponseEntity}、{@code void}、
 *       {@code Object}（二进制流）——出现别的类型说明有人绕开了统一包装；</li>
 *   <li><b>裸泛型清零 + Map 响应只减不增</b>：{@code ResultJson} 必须带具体泛型；
 *       仍以 {@code Map}/{@code List<Map>} 承载 payload 的端点登记在冻结清单里，
 *       策略与 Checkstyle 白名单一致——<b>只许变少，不许变多</b>，修好一处必须删条目。</li>
 * </ol>
 *
 * <p>协议端点（SCIM / OpenAI 兼容 / 开放运行 API / 执行器设备协议）按清单 §2.2 是
 * <b>有意例外</b>：它们必须保持上游协议的原生 JSON 形状，不套 {@code ResultJson}，
 * 故整类进 {@link #PROTOCOL_CONTROLLERS} 豁免。
 *
 * @author yuanke
 */
class ControllerReturnTypeTest {

    /** 允许的返回类型简单名（不含泛型部分）。 */
    private static final Set<String> ALLOWED_RETURN_TYPES = Set.of(
            "ResultJson", "SseEmitter", "ResponseEntity", "void", "Object", "CompletableFuture");

    /**
     * 协议端点：按清单 §2.2 保持上游原生 JSON，不套 ResultJson、不要求 VO。
     * <p>新增条目等于放宽闸门，必须同步在清单里说明理由。
     */
    private static final Set<String> PROTOCOL_CONTROLLERS = Set.of(
            "ScimController",
            "OpenRunController",
            "OpenApiMeController",
            "OpenApiSpecController",
            "OpenAiCompatController",
            "OpenAiEmbeddingsController",
            "ExecutorController");

    /**
     * 仍以 Map 承载 payload 的端点（冻结清单）。
     * <p>分三类，都是「结构本身是动态的」：配置快照/面板分组、历史消息行、
     * 聚合映射（菜单→角色、权限→角色）、请求级 settings 键值表。
     * <p><b>只减不增</b>：新增 Map 响应会让本测试失败；修好一处请删掉对应条目。
     */
    private static final Set<String> FROZEN_MAP_RESPONSES = Set.of(
            "ApiEndpointController.list",
            "ChatSessionController.getHistory",
            "ChatTurnChangesController.turnChangesDiff",
            "ConfigController.getConfig",
            "ConfigController.schema",
            "ConfigController.publicConfig",
            "ConfigController.updateConfig",
            "ConfigController.resetGroup",
            "DocumentController.stats",
            "DocumentController.vectorDiagnose",
            "EvaluationController.exemptGate",
            "EvaluationController.getLastReport",
            "EvaluationController.runAuto",
            "KbApiController.retrieval",
            "KbApiController.listKbs",
            "KbApiController.getKb",
            "KbApiController.listDocs",
            "KbApiController.createKb",
            "KbApiController.uploadDoc",
            "KnowledgeBaseController.paramDefaults",
            "KnowledgeBaseController.paramTips",
            "KnowledgeBaseController.importFiles",
            "KnowledgeBaseController.importPreview",
            "KnowledgeBaseController.moveDoc",
            "KnowledgeController.listUnmatched",
            "KnowledgeController.listByDoc",
            "KnowledgeController.listQa",
            "KnowledgeController.searchKnowledge",
            "MenuController.list",
            "MenuController.create",
            "MenuController.update",
            "MenuController.myLayout",
            "MenuController.saveMyLayout",
            "RetrievalDebugController.debug",
            "RoleController.menuRoles",
            "RoleController.memberCounts",
            "RoleController.permissionRoles",
            "ShareController.history",
            "TeamController.memberHistory",
            "UserController.getSettings",
            "UserController.saveSettings");

    private static JavaClasses classes;

    @BeforeAll
    static void importClasses() {
        classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.wenqu.ai");
    }

    @Test
    @DisplayName("Controller 端点返回类型只能是 ResultJson / SSE / 文件流 / 协议白名单")
    void endpointReturnTypeWhitelist() {
        Set<String> violations = new TreeSet<>();
        for (JavaClass c : controllers()) {
            if (PROTOCOL_CONTROLLERS.contains(c.getSimpleName())) {
                continue;
            }
            for (JavaMethod m : c.getMethods()) {
                if (m.getModifiers().contains(JavaModifier.STATIC)) {
                    continue;
                }
                String rt = m.getRawReturnType().getSimpleName();
                if (!ALLOWED_RETURN_TYPES.contains(rt)) {
                    violations.add(c.getSimpleName() + "." + m.getName() + " -> " + rt);
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "以下端点的返回类型不在白名单（应返回 ResultJson / SseEmitter / ResponseEntity / void / Object）：\n  "
                        + String.join("\n  ", violations));
    }

    @Test
    @DisplayName("ResultJson 必须带具体泛型（禁止裸 ResultJson）")
    void noRawResultJson() {
        Set<String> violations = new TreeSet<>();
        for (JavaClass c : controllers()) {
            if (PROTOCOL_CONTROLLERS.contains(c.getSimpleName())) {
                continue;
            }
            for (JavaMethod m : c.getMethods()) {
                if (m.getModifiers().contains(JavaModifier.STATIC)) {
                    continue;
                }
                JavaClass rt = m.getRawReturnType();
                if (!"ResultJson".equals(rt.getSimpleName())) {
                    continue;
                }
                // ArchUnit 的 getReturnType() 对泛型返回 JavaParameterizedType，裸返回 JavaClass
                if (!(m.getReturnType() instanceof JavaParameterizedType)) {
                    violations.add(c.getSimpleName() + "." + m.getName());
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "以下端点返回裸 ResultJson（必须补具体泛型）：\n  " + String.join("\n  ", violations));
    }

    @Test
    @DisplayName("Map 承载 payload 的端点冻结清单只减不增")
    void mapPayloadResponseRatchet() {
        Set<String> actual = new TreeSet<>();
        for (JavaClass c : controllers()) {
            if (PROTOCOL_CONTROLLERS.contains(c.getSimpleName())) {
                continue;
            }
            for (JavaMethod m : c.getMethods()) {
                if (m.getModifiers().contains(JavaModifier.STATIC)) {
                    continue;
                }
                if (!"ResultJson".equals(m.getRawReturnType().getSimpleName())) {
                    continue;
                }
                if (usesMapPayload(m.getReturnType())) {
                    actual.add(c.getSimpleName() + "." + m.getName());
                }
            }
        }
        Set<String> unexpected = new TreeSet<>(actual);
        unexpected.removeAll(FROZEN_MAP_RESPONSES);
        Set<String> stale = new TreeSet<>(FROZEN_MAP_RESPONSES);
        stale.removeAll(actual);

        StringBuilder message = new StringBuilder();
        if (!unexpected.isEmpty()) {
            message.append("\n新增 Map 响应（应定义 VO，不得加入冻结清单）：\n  ")
                    .append(String.join("\n  ", unexpected));
        }
        if (!stale.isEmpty()) {
            message.append("\n僵尸条目（已不再用 Map 响应，请从冻结清单删除）：\n  ")
                    .append(String.join("\n  ", stale));
        }
        assertTrue(unexpected.isEmpty() && stale.isEmpty(), message.toString());
    }

    /** 泛型实参里出现 Map（含 List&lt;Map&gt;、Map&lt;String,Long&gt; 等）。 */
    private static boolean usesMapPayload(JavaType returnType) {
        if (!(returnType instanceof JavaParameterizedType p)) {
            return false;
        }
        for (JavaType arg : p.getActualTypeArguments()) {
            if ("Map".equals(arg.toErasure().getSimpleName())) {
                return true;
            }
            if (arg instanceof JavaParameterizedType nested && usesMapPayload(nested)) {
                return true;
            }
        }
        return false;
    }

    private static List<JavaClass> controllers() {
        List<JavaClass> out = new ArrayList<>();
        for (JavaClass c : classes) {
            if (!c.getPackageName().equals("com.wenqu.ai.controller")) {
                continue;
            }
            if (c.getSimpleName().endsWith("Controller")) {
                out.add(c);
            }
        }
        return out;
    }
}
