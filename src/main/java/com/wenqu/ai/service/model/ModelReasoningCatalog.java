package com.wenqu.ai.service.model;

import com.wenqu.ai.vo.provider.ProviderReasoningDialectVo;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.model.ModelInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 思考档位与推理参数的下发口径（从 {@link ModelRegistryService} 抽出的纯映射集合）。
 *
 * <p>每家厂商对「思考强度」的字段、取值与预算量级都不同：OpenAI 认 reasoning_effort、
 * Claude 只认 thinking.budget_tokens、GLM 不接受 disabled、DeepSeek/豆包/Kimi 走 thinking.type。
 * 这一组常量与映射表就是「哪家认什么」的唯一出处——写错一家的表现是整轮 400 或思考静默失效。
 *
 * <p>拆出来的理由：它是纯查表 + 拼 body，与注册表快照/缓存/路由解析无关；
 * 放在注册表里时，改一家厂商的映射要在 1600 行里翻找。
 */
public final class ModelReasoningCatalog {

    ModelReasoningCatalog() {}

    /** 需要宿主提供的读取口（按引用查模型、能力判定）。 */
    public interface Host {
        ModelInfo modelInfoOf(String ref);

        List<String> reasoningLevelsOf(ModelInfo mi);

        ModelRegistryService.ModelRoute resolveReference(String ref);

        /** 按路由取模型登记行（引用无效时返回 null）。 */
        ModelInfo modelByRef(ModelRegistryService.ModelRoute r);
    }

    /** 思考能力合法值：auto=按模型名判定（存储默认） none=不支持 switchable=可开关 always=恒思考 */
    public static final String THINK_AUTO = "auto";
    public static final String THINK_NONE = "none";
    public static final String THINK_SWITCHABLE = "switchable";
    public static final String THINK_ALWAYS = "always";
    /** 同 TYPES：LinkedHashSet 容忍 saveModels 的 contains(null) 探测（缺失字段落 auto） */
    public static final Set<String> THINKING_LEVELS =
            Collections.unmodifiableSet(new LinkedHashSet<>(
                    List.of(THINK_AUTO, THINK_NONE, THINK_SWITCHABLE, THINK_ALWAYS)));

    /** 恒思考模型的名称特征（DeepSeek-R1 / QwQ / OpenAI o 系 / 带 thinking 字样） */
    private static final List<String> ALWAYS_THINK_TOKENS = List.of("r1", "qwq", "thinking");
    private static final List<String> ALWAYS_THINK_PREFIXES = List.of("o1", "o3", "o4");
    /**
     * 可开关思考模型的名称特征（2026 国产主力全量，按各家官方「思考模式」文档补齐）：
     * Qwen3.x/3.5/3.6/3.7/3.8、GLM-4.5+/5.x、Doubao-Seed 2.x、DeepSeek V3/V4（默认开思考）、
     * Kimi/Moonshot、MiniMax M2/M3、混元 Hunyuan、讯飞星火 Spark、Hunyuan-Large 等。
     * 旧名单只认 deepseek-v3，V4 已是主力 → 漏判成"不支持思考"，用户连思考都开不了。
     */
    private static final List<String> SWITCHABLE_THINK_TOKENS = List.of(
            "qwen3", "qwq", "qwen-vl",
            "glm-4", "glm-5", "glm-4v", "glm-5v",
            "doubao-seed", "doubao-1", "seed-2",
            "deepseek-v3", "deepseek-v4", "deepseek-flash", "deepseek-chat",
            "kimi", "moonshot",
            "minimax", "abab",
            "claude", "gemini", "grok-2-vision", "grok-4", "hybrid",
            // OpenAI 思考系（gpt-5 走 reasoning_effort，o1/o3/o4 已被 ALWAYS 前缀覆盖）
            "gpt-5", "gpt-oss",
            // 下列各家支持思考开关/强度但**方言未实证**（reasoningDialectOf 返回 NONE）：
            // 仍标为可开关，让用户能开思考（开关走各自网关的默认语义），
            // 强度档位在界面上不给（登记了也会被 fail-loud 提示"网关不支持强度调节"，不假装生效）
            "hunyuan", "混元", "spark", "xinghuo", "星火", "ernie", "文心", "step-", "stepfun");



    // ==================== 思考强度档位（厂商方言映射） ====================
    // 国产主力几乎全部支持 OpenAI 兼容的 reasoning_effort，
    // 差异只在「档位取值的收敛规则」与「是否需要额外的开关字段」。

    /** 按名称前缀判定的方言族（o 系前缀；gpt-5 走 contains，单列在判定里） */
    private static final List<String> OPENAI_FAMILY_PREFIXES = List.of("o1", "o3", "o4");

    /**
     * 名称关键字 → 方言（顺序敏感：先命中先返回，与旧的 if 链同序）。
     * <p>关键字不在表里的（中转改名的、方言未实证的）落 {@code NONE}，不假装生效。
     */
    private static final Map<String, ModelRegistryService.ReasoningDialect> DIALECT_TOKENS =
            new LinkedHashMap<>();

    static {
        DIALECT_TOKENS.put("claude", ModelRegistryService.ReasoningDialect.ANTHROPIC);
        DIALECT_TOKENS.put("deepseek", ModelRegistryService.ReasoningDialect.DEEPSEEK);
        DIALECT_TOKENS.put("glm", ModelRegistryService.ReasoningDialect.GLM);
        DIALECT_TOKENS.put("doubao", ModelRegistryService.ReasoningDialect.DOUBAO);
        DIALECT_TOKENS.put("seed", ModelRegistryService.ReasoningDialect.DOUBAO);
        DIALECT_TOKENS.put("kimi", ModelRegistryService.ReasoningDialect.KIMI);
        DIALECT_TOKENS.put("moonshot", ModelRegistryService.ReasoningDialect.KIMI);
        DIALECT_TOKENS.put("minimax", ModelRegistryService.ReasoningDialect.MINIMAX);
        DIALECT_TOKENS.put("abab", ModelRegistryService.ReasoningDialect.MINIMAX);
        DIALECT_TOKENS.put("qwen", ModelRegistryService.ReasoningDialect.QWEN);
        DIALECT_TOKENS.put("qwq", ModelRegistryService.ReasoningDialect.QWEN);
    }

    /** 思考强度档位（按推理预算由弱到强；max 为各家上限档） */
    public static final List<String> REASONING_LEVEL_LIST = List.of("low", "medium", "high", "xhigh", "max");
    public static final List<String> REASONING_LEVELS = REASONING_LEVEL_LIST;

    /** 档位 → 思考预算 token（Claude 等「只给 token 预算」的门网关） */
    private static final Map<String, Integer> LEVEL_TOKEN_BUDGET = Map.of(
            "low", 1024, "medium", 4096, "high", 16384, "xhigh", 32768, "max", 65536);

    /** 档位 → Anthropic thinking.budget_tokens（Claude 预算型，量级比 Qwen 系大） */
    private static final Map<String, Integer> LEVEL_CLAUDE_BUDGET = Map.of(
            "low", 2048, "medium", 8192, "high", 24576, "xhigh", 49152, "max", 98304);

    /**
     * 档位 → reasoning_effort 的收敛表（每家只认自己那几个值，多传的会被静默忽略或报错）。
     * <p>依据各厂商官方文档的映射表：
     * <ul>
     *   <li>OpenAI o 系 / gpt-5：low/medium/high（官方无 xhigh/max）</li>
     *   <li>DeepSeek V4：low/high/max，medium→high、xhigh→high</li>
     *   <li>GLM-5.2+：max(默认)/xhigh/high/medium/low/minimal/none，low/medium→high、xhigh→max</li>
     *   <li>豆包 Seed：none/minimal/low/medium/high/xhigh/max（官方七档，与本表同序）</li>
     *   <li>MiniMax M3.x：low/medium/high/xhigh/max（本表同序）</li>
     *   <li>Qwen3.5+：none/low/medium/high/max，xhigh→max</li>
     *   <li>Kimi K3 / K2 Code：max（恒思考档）或 low/high/max</li>
     * </ul>
     */
    private static final Map<String, String> EFFORT_FULL =
            Map.of("low", "low", "medium", "medium", "high", "high", "xhigh", "xhigh", "max", "max");
    private static final Map<String, String> EFFORT_OPENAI =
            Map.of("low", "low", "medium", "medium", "high", "high", "xhigh", "high", "max", "high");
    private static final Map<String, String> EFFORT_DEEPSEEK =
            Map.of("low", "low", "medium", "high", "high", "high", "xhigh", "high", "max", "max");
    private static final Map<String, String> EFFORT_GLM =
            Map.of("low", "high", "medium", "high", "high", "high", "xhigh", "max", "max", "max");
    private static final Map<String, String> EFFORT_QWEN =
            Map.of("low", "low", "medium", "medium", "high", "high", "xhigh", "max", "max", "max");
    private static final Map<String, String> EFFORT_MINIMAX =
            Map.of("low", "low", "medium", "medium", "high", "high", "xhigh", "xhigh", "max", "max");

    /**
     * 按模型族判定思考强度的方言（决定 extraBody 走哪种字段）：
     * <ul>
     *   <li>ANTHROPIC = thinking.type + budget_tokens（Claude 走 token 预算，无 effort 概念）</li>
     *   <li>QWEN_BUDGET = enable_thinking + thinking_budget（Qwen 除 effort 外另支持预算，双保险下发）</li>
     *   <li>EFFORT_* = 各家 reasoning_effort（OpenAI / DeepSeek / GLM / 豆包 / MiniMax / Kimi）</li>
     *   <li>NONE = 网关无强度语义，只透传思考开关，不假装生效</li>
     * </ul>
     */

    /**
     * 按模型名判定思考强度方言。
     * <p>归类依据 2026 年各家官方文档的思考模式说明；名字不在关键字表里的（中转改名的、混元/星火这类
     * 方言未实证的）一律 {@code NONE}=不下发强度，不假装生效。判定错了不必等这里加关键字：
     * 模型登记页可以把方言点名成真实那一家（{@code reasoning_params.dialect}，见 {@link #dialectOf}）。
     */
    public static ModelRegistryService.ReasoningDialect reasoningDialectOf(String modelId) {
        String m = modelId == null ? "" : modelId.toLowerCase();
        if (startsWithAny(m, OPENAI_FAMILY_PREFIXES) || m.contains("gpt-5")) {
            return ModelRegistryService.ReasoningDialect.OPENAI;
        }
        for (Map.Entry<String, ModelRegistryService.ReasoningDialect> e : DIALECT_TOKENS.entrySet()) {
            if (m.contains(e.getKey())){ return e.getValue(); }
        }
        return ModelRegistryService.ReasoningDialect.NONE;
    }

    private static boolean startsWithAny(String m, List<String> prefixes) {
        for (String p : prefixes) {
            if (m.startsWith(p)){ return true; }
        }
        return false;
    }

    /** 该模型的思考参数覆盖（{@code reasoning_params}）；未登记或解析不出=无覆盖段，与未填同口径 */
    static com.alibaba.fastjson2.JSONObject reasoningParamsOf(ModelInfo mi) {
        if (mi == null || mi.getReasoningParams() == null || mi.getReasoningParams().isBlank()){ return null; }
        try {
            return JSON.parseObject(mi.getReasoningParams());
        } catch (Exception e) {
            return null;
        }
    }

    private static com.alibaba.fastjson2.JSONObject paramsSection(ModelInfo mi, String section) {
        com.alibaba.fastjson2.JSONObject p = reasoningParamsOf(mi);
        return p == null ? null : p.getJSONObject(section);
    }

    /**
     * 该模型生效的思考方言：登记里点名的 {@code dialect} 优先，没点名按模型名判定。
     * <p>点名值不在方言枚举里按没点名处理（保存时已拦一道，这里防手改库把整轮问答复现成「不发参数」）。
     */
    public static ModelRegistryService.ReasoningDialect dialectOf(ModelInfo mi) {
        if (mi == null){ return ModelRegistryService.ReasoningDialect.NONE; }
        com.alibaba.fastjson2.JSONObject p = reasoningParamsOf(mi);
        String d = p == null ? null : p.getString("dialect");
        if (d != null && !d.isBlank()) {
            try {
                return ModelRegistryService.ReasoningDialect.valueOf(d.trim().toUpperCase());
            } catch (IllegalArgumentException ignored) {
                // 非法方言名不猜，退回模型名判定
            }
        }
        return reasoningDialectOf(mi.getModelId());
    }

    /** 该档位的 {@code reasoning_effort} 覆盖值（没覆盖返回 null=走内置收敛表） */
    private static String effortOverride(ModelInfo mi, String level) {
        com.alibaba.fastjson2.JSONObject e = paramsSection(mi, "effort");
        if (e == null){ return null; }
        String v = e.getString(level);
        return v == null || v.isBlank() ? null : v.trim();
    }

    /** 该档位的思考预算 token：登记覆盖优先，其次该方言的内置预算表；两者都没有=不下发预算 */
    private static Integer budgetOf(ModelInfo mi, String level, ModelRegistryService.ReasoningDialect d) {
        com.alibaba.fastjson2.JSONObject b = paramsSection(mi, "budget");
        if (b != null) {
            Integer over = b.getInteger(level);
            if (over != null && over > 0){ return over; }
        }
        return switch (d) {
            case QWEN -> LEVEL_TOKEN_BUDGET.get(level);
            case ANTHROPIC -> LEVEL_CLAUDE_BUDGET.get(level);
            default -> null;
        };
    }

    /** 方言在下拉里的名字（登记界面唯一出口，前端不另抄一份） */
    private static String dialectLabel(ModelRegistryService.ReasoningDialect d) {
        return switch (d) {
            case OPENAI -> "OpenAI（reasoning_effort 三档）";
            case DEEPSEEK -> "DeepSeek（effort + thinking.type）";
            case GLM -> "智谱 GLM（effort + thinking.type）";
            case DOUBAO -> "豆包 Seed（effort + thinking.type）";
            case KIMI -> "Kimi（effort + thinking.type）";
            case MINIMAX -> "MiniMax（effort + thinking.type）";
            case QWEN -> "通义 Qwen（effort + enable_thinking + 预算）";
            case ANTHROPIC -> "Claude（无 effort，只给 budget_tokens）";
            case NONE -> "无强度语义（只透传思考开关）";
        };
    }

    /**
     * 思考参数方言目录：登记界面的下拉、占位值与「此刻按谁下发」的唯一数据源。
     * <p>前端不抄内置收敛表——那些值是按各家文档调研来的，会随版本修正，抄一份就对不上账了。
     */
    public List<ProviderReasoningDialectVo> reasoningDialectCatalog() {
        List<ProviderReasoningDialectVo> out = new ArrayList<>();
        for (ModelRegistryService.ReasoningDialect d : ModelRegistryService.ReasoningDialect.values()) {
            out.add(new ProviderReasoningDialectVo(
                    d.name(),
                    dialectLabel(d),
                    effortTable(d),
                    d == ModelRegistryService.ReasoningDialect.QWEN ? LEVEL_TOKEN_BUDGET
                            : d == ModelRegistryService.ReasoningDialect.ANTHROPIC ? LEVEL_CLAUDE_BUDGET : null));
        }
        return out;
    }

    /** 该方言的 reasoning_effort 收敛表（NONE/ANTHROPIC 无 effort 概念，返回 null） */
    private static Map<String, String> effortTable(ModelRegistryService.ReasoningDialect d) {
        return switch (d) {
            case OPENAI -> EFFORT_OPENAI;
            case DEEPSEEK -> EFFORT_DEEPSEEK;
            case GLM -> EFFORT_GLM;
            case DOUBAO -> EFFORT_FULL;
            case KIMI -> EFFORT_FULL;
            case MINIMAX -> EFFORT_MINIMAX;
            case QWEN -> EFFORT_QWEN;
            case ANTHROPIC, NONE -> null;
        };
    }

    /**
     * 思考强度的请求体增量（方言映射结果）：调用方合入 extraBody。
     * <ul>
     *   <li>level 空 / 引用无效 / 模型无档位登记 → 空 Map（不强指定，由网关默认决定）</li>
     *   <li>方言 NONE（该网关无强度语义）→ 空 Map，且调用方应登记 fail-loud 提示，
     *       因为用户明确登记了档位却无处下发，属配置与网关不匹配，不能装作生效</li>
     *   <li>其余 → 该方言的强度字段；effort 型方言同时带 thinking.type=enabled
     *       （DeepSeek/GLM/豆包/Kimi/MiniMax/Qwen 的开关字段，缺省会走网关默认值）</li>
     * </ul>
     */
    /**
     * 思考强度的请求体增量（方言映射结果）：调用方合入 extraBody。
     * <p><b>不含 reasoning_effort</b>：该字段由 {@link #reasoningEffortValue} 单独返回，
     * 走 OpenAiChatOptions 的原生 setter。原因是 ChatCompletionRequest 同时有原生
     * {@code reasoningEffort} 组件与 {@code extraBody}，若把同名键放进 extraBody，
     * Spring AI 会把它写进两处，序列化出<重复字段>——DeepSeek 直接返回
     * 422 "duplicate field reasoning_effort"。
     * <ul>
     *   <li>level 空 / 引用无效 / 模型无档位登记 → 空 Map（不强指定，由网关默认决定）</li>
     *   <li>方言 NONE（该网关无强度语义）→ 空 Map，且调用方应登记 fail-loud 提示，
     *       因为用户明确登记了档位却无处下发，属配置与网关不匹配，不能装作生效</li>
     *   <li>其余 → 该方言的开关/预算字段（Claude budget、Qwen thinking_budget、
     *       DeepSeek/GLM/豆包等 thinking.type）</li>
     * </ul>
     */
    public Map<String, Object> reasoningExtraBody(Host host, String ref, String level, boolean thinkingOn) {
        if (level == null || level.isBlank()){ return Map.of(); }
        ModelInfo mi = host.modelInfoOf(ref);
        if (mi == null){ return Map.of(); }
        String lv = level.trim().toLowerCase();
        if (!REASONING_LEVEL_LIST.contains(lv)){ return Map.of(); }
        if (!host.reasoningLevelsOf(mi).contains(lv)){ return Map.of(); }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        ModelRegistryService.ReasoningDialect dialect = dialectOf(mi);
        switch (dialect) {
            case ANTHROPIC -> {
                // Claude 思考必须显式开并给预算；预算不可为 0，否则网关按「不思考」处理
                Integer budget = budgetOf(mi, lv, dialect);
                body.put("thinking", Map.of("type", "enabled",
                        "budget_tokens", budget == null ? LEVEL_CLAUDE_BUDGET.getOrDefault(lv, 24576) : budget));
            }
            case QWEN -> {
                if (thinkingOn) {
                    body.put("enable_thinking", true);
                    // thinking_budget 与原生 reasoning_effort 互补：部分网关只认其中之一
                    Integer budget = budgetOf(mi, lv, dialect);
                    body.put("thinking_budget", budget == null ? LEVEL_TOKEN_BUDGET.getOrDefault(lv, 16384) : budget);
                }
            }
            case NONE -> {
                return Map.of();
            }
            default -> {
                // 这些网关的思考开关字段（与 effort 独立，传 enabled 更稳）
                if (thinkingOn && dialect != ModelRegistryService.ReasoningDialect.OPENAI) {
                    body.put("thinking", Map.of("type", "enabled"));
                }
            }
        }
        return body;
    }

    /**
     * 思考关闭的请求体增量（与 {@link #reasoningExtraBody} 对称，「能关就关」的辅助调用用）：
     * 摘要/改写这类不需要推理的调用里，思考 token 与正文共享 max_tokens，默认开思考的模型
     * （DeepSeek V3/V4、GLM-5、豆包 Seed 等）会把输出预算花在推理上，正文返回空。
     * <p>返回空 Map = <b>关不掉或不敢关</b>：恒思考模型（R1/QwQ 等）没有关闭开关，发关闭字段
     * 多半被网关拒绝；未识别方言与 OpenAI 系同理不下发未知字段（宁可多给输出预算，也不冒 400 风险）。
     */
    public Map<String, Object> reasoningOffBody(Host host, String ref) {
        ModelInfo mi = host.modelInfoOf(ref);
        if (mi == null){ return Map.of(); }
        // 只有登记为「可开关思考」的模型才存在"关"这个动作
        if (!THINK_SWITCHABLE.equals(resolveThinking(mi))){ return Map.of(); }
        return switch (dialectOf(mi)) {
            case QWEN -> Map.of("enable_thinking", false);
            // GLM（Ark，如 glm-5-3-flash-260828）不接受 thinking.type=disabled：
            // 返回 400 InvalidParameter「thinking.type `disabled` is not supported by this model」——
            // 它只认 enabled，不带即不思考。所以 GLM 的「关」= 不下发该字段（落到 default），
            // 别把它和 DeepSeek/豆包/Kimi 归为一类发 disabled，否则引用自检等辅助调用全被 400 打断。
            case DEEPSEEK, DOUBAO, KIMI, MINIMAX -> Map.of("thinking", Map.of("type", "disabled"));
            default -> Map.of();
        };
    }

    /**
     * 思考强度的 {@code reasoning_effort} 取值（已按厂商收敛表映射）：供调用方走
     * OpenAiChatOptions 的<b>原生</b> setter 下发——不能经 extraBody（同名键会重复序列化）。
     * <p>返回 null 表示该方言不用 effort（Claude 走 token 预算、网关无强度语义），
     * 调用方此时不应设置该字段。
     */
    public String reasoningEffortValue(Host host, String ref, String level, boolean thinkingOn) {
        if (!thinkingOn || level == null || level.isBlank()){ return null; }
        ModelInfo mi = host.modelInfoOf(ref);
        if (mi == null){ return null; }
        String lv = level.trim().toLowerCase();
        if (!REASONING_LEVEL_LIST.contains(lv)){ return null; }
        if (!host.reasoningLevelsOf(mi).contains(lv)){ return null; }
        String over = effortOverride(mi, lv);
        if (over != null){ return over; }
        Map<String, String> table = effortTable(dialectOf(mi));
        return table == null ? null : table.getOrDefault(lv, "high");
    }


    /**
     * 按模型名启发式判定思考能力（仅 thinking=auto 档兜底；管理员在模型库可显式覆盖）：
     * 命中恒思考特征 → always；命中可开关特征 → switchable；其余 → none。
     */
    public static String guessThinking(String modelId) {
        String m = (modelId == null ? "" : modelId).toLowerCase();
        for (String t : ALWAYS_THINK_TOKENS) {
            if (m.contains(t)){
                return THINK_ALWAYS;
                }
        }
        for (String p : ALWAYS_THINK_PREFIXES) {
            if (m.startsWith(p)){
                return THINK_ALWAYS;
                }
        }
        for (String t : SWITCHABLE_THINK_TOKENS) {
            if (m.contains(t)){
                return THINK_SWITCHABLE;
                }
        }
        return THINK_NONE;
    }

    /** 解析登记行的最终思考能力：auto → 按模型名启发式；空 → auto */
    public static String resolveThinking(ModelInfo mi) {
        String v = mi == null || mi.getThinking() == null || mi.getThinking().isBlank()
                ? THINK_AUTO : mi.getThinking();
        return THINK_AUTO.equals(v) ? guessThinking(mi.getModelId()) : v;
    }

    /**
     * 按模型引用解析思考能力（问答入口归一 deepThink 用）：
     * 引用 → 查模型库登记（auto/空 → 启发式）；引用无效或遗留裸名 → switchable（保持现状行为）。
     */
    public String referenceThinking(Host host, String modelValue) {
        ModelRegistryService.ModelRoute r = host.resolveReference(modelValue);
        if (r == null){ return THINK_SWITCHABLE; }
        ModelInfo mi = host.modelByRef(r);
        return mi == null ? THINK_SWITCHABLE : resolveThinking(mi);
    }
}
