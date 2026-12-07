package com.wenqu.ai.service;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.model.ModelInfo;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 「前端模型登记表单 → {@link ModelInfo}」的归一（从 {@link ModelRegistryService#saveModels} 抽出）。
 *
 * <p>这里每个字段都是<b>三态</b>而不是布尔：图片理解/工具调用是「显式支持 / 显式不支持 / 自动判定」，
 * 思考强度是「auto / none / switchable / always」。把 null 当 false 存下来，会把「自动判定」写死成
 * 「不支持」，之后模型升级也救不回来——所以归一函数一律保留 null 语义。
 *
 * <p>两处跨字段校验必须在这里拦（存进库就晚了）：
 * <ul>
 *   <li>默认思考强度必须落在该模型已勾选的档位里，否则运行时无法判断该听谁的；</li>
 *   <li>对话类模型必须声明上下文窗口，且最大输出不能吃光「窗口 × 安全系数」的预算，
 *       否则运行时检索资料塞不进上下文，只能托底降级。</li>
 * </ul>
 *
 * <p>拆出来的理由：这是一整段「表单语义 + 一致性约束」，与注册表快照/缓存/CRUD 事务无关；
 * 混在一起时，改一个字段的默认值要在保存事务里翻找。
 */
final class ModelEntryMapper {

    /** 宿主提供的档位解析（归一后要按该模型已勾选的档位过滤覆盖值）。 */
    interface Deps {
        List<String> reasoningLevelsOf(ModelInfo mi);
    }

    private ModelEntryMapper() {}

    /**
     * 一条登记项 → ModelInfo；modelId 为空/重复由调用方先滤掉。
     *
     * @throws IllegalArgumentException 字段自相矛盾（默认档位越界、缺窗口、输出吃光预算、映射非法）
     */
    static ModelInfo of(String providerId, Map<String, Object> item, Deps deps) {
        String modelId = str(item.get("modelId")).trim();
        String type = str(item.get("modelType"));
        if (!ModelRegistryService.TYPES.contains(type)) type = ModelRegistryService.TYPE_CHAT;
        ModelInfo mi = new ModelInfo();
        mi.setProviderId(providerId);
        mi.setModelId(modelId);
        mi.setDisplayName(str(item.get("displayName")));
        mi.setModelType(type);
        // 能力位三态：显式 1/0 落库；"auto"/未传 → NULL=按类型与模型名自动判定（读时再解析）
        mi.setVisionCapable(visionTriState(item.get("visionCapable")));
        mi.setToolCapable(visionTriState(item.get("toolCapable")));
        applyThinking(mi, item, deps, modelId);
        mi.setContextWindow(intOrNull(item.get("contextWindow")));
        mi.setMaxOutput(intOrNull(item.get("maxOutput")));
        // 单价（元/百万 tokens，输入/输出分开）：费用报表的价格源；留空=未配置（该模型费用显示未计价）
        mi.setInputPrice(decOrNull(item.get("inputPrice")));
        mi.setOutputPrice(decOrNull(item.get("outputPrice")));
        assertWindowBudget(mi, modelId);
        Object en = item.get("enabled");
        mi.setEnabled(en == null || Boolean.parseBoolean(String.valueOf(en)) ? 1 : 0);
        mi.setRemark(str(item.get("remark")));
        return mi;
    }

    /** 思考开关 + 强度档位 + 参数映射（默认档位须在支持档位内，否则显式拒绝）。 */
    private static void applyThinking(ModelInfo mi, Map<String, Object> item, Deps deps, String modelId) {
        String thinking = str(item.get("thinking"));
        mi.setThinking(ModelReasoningCatalog.THINKING_LEVELS.contains(thinking) ? thinking
                : ModelReasoningCatalog.THINK_AUTO);
        mi.setReasoningLevels(normalizeReasoningLevels(item.get("reasoningLevels")));
        String defLevel = str(item.get("defaultReasoningLevel"));
        defLevel = defLevel == null ? null : defLevel.trim().toLowerCase();
        if (defLevel != null && !defLevel.isBlank() && !deps.reasoningLevelsOf(mi).contains(defLevel)) {
            throw new IllegalArgumentException("模型 " + modelId + " 的默认思考强度（" + defLevel
                    + "）不在其支持档位内（" + (mi.getReasoningLevels() == null ? "未登记任何档位" : mi.getReasoningLevels())
                    + "），请先勾选该档位或留空由网关默认决定");
        }
        mi.setDefaultReasoningLevel(defLevel == null || defLevel.isBlank() ? null : defLevel);
        mi.setReasoningParams(normalizeReasoningParams(
                item.get("reasoningParams"), deps.reasoningLevelsOf(mi), modelId));
    }

    /**
     * 窗口无全局兜底：对话类模型（chat/vision/omni 参与问答检索预算）必须声明窗口——
     * 不强制的话运行时该模型检索预算被托底 1000（fail-loud 降级），登记时就拦住。
     * 跨字段一致性：预算 = 窗口×安全系数−输出限制，两个都声明时输出不能吃光预算。
     */
    private static void assertWindowBudget(ModelInfo mi, String modelId) {
        String type = mi.getModelType();
        if (mi.getContextWindow() == null
                && (ModelRegistryService.TYPE_CHAT.equals(type) || ModelRegistryService.TYPE_VISION.equals(type)
                || ModelRegistryService.TYPE_OMNI.equals(type))) {
            throw new IllegalArgumentException("模型 " + modelId + " 未声明上下文窗口（对话类模型必填，"
                    + "窗口决定这一轮的输入总容量与折上下文的时机）；向量/重排/OCR/语音等能力型类型可留空");
        }
        if (mi.getContextWindow() == null || mi.getMaxOutput() == null) return;
        double safety = ModelRegistryService.CONTEXT_SAFETY_FACTOR;
        long windowBudget = (long) (mi.getContextWindow() * safety);
        if (mi.getMaxOutput() >= windowBudget) {
            throw new IllegalArgumentException("模型 " + modelId + " 的最大输出（" + mi.getMaxOutput()
                    + "）必须小于其上下文窗口预算（" + mi.getContextWindow() + " × 安全系数 " + safety
                    + " = " + windowBudget + "），否则该模型下检索资料将无法填入上下文");
        }
    }

    /** 图片理解能力入参三态归一：1/true→1，0/false→0；null/"auto"/""→null（按类型与模型名自动判定） */
    private static Integer visionTriState(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim().toLowerCase();
        if (s.isEmpty() || "auto".equals(s) || "null".equals(s)) return null;
        return ("1".equals(s) || "true".equals(s)) ? 1 : 0;
    }

    /**
     * 思考参数映射覆盖归一：只留合法且用得上的段，全空 → null（=完全跟随内置表）。
     * <p>档位不在该模型已勾选的支持档位里就丢掉——没勾的档位运行时根本不会被选中，
     * 留着覆盖只会让人以为改了没生效。非法值直接拒绝而不是静默吞：半截覆盖存进库后，
     * 运行时到底发内置值还是发覆盖值没人说得清。
     */
    private static String normalizeReasoningParams(Object v, List<String> levels, String modelId) {
        com.alibaba.fastjson2.JSONObject in = reasoningParamsInput(v, modelId);
        if (in == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        ModelRegistryService.ReasoningDialect dialect = dialectOf(in, modelId, out);
        Map<String, String> effort = effortOf(in, levels, modelId);
        Map<String, Integer> budget = budgetOf(in, levels, modelId);
        if (!effort.isEmpty()) out.put("effort", effort);
        if (!budget.isEmpty()) out.put("budget", budget);
        if (out.isEmpty()) return null;
        // 无强度语义这一家什么都不发，存着覆盖值等于骗自己「改了会生效」
        if (dialect == ModelRegistryService.ReasoningDialect.NONE && (!effort.isEmpty() || !budget.isEmpty())) {
            throw new IllegalArgumentException("模型 " + modelId + " 点名方言为「无强度语义」，"
                    + "档位参数映射不会下发——请改点名成网关真实那一家，或清空映射");
        }
        return JSON.toJSONString(out);
    }

    /** 入参（JSON 串或对象）→ JSONObject；空白=无覆盖（null），非法格式显式拒绝。 */
    private static com.alibaba.fastjson2.JSONObject reasoningParamsInput(Object v, String modelId) {
        if (v == null) return null;
        if (v instanceof CharSequence cs) {
            if (cs.toString().isBlank()) return null;
            try {
                return JSON.parseObject(cs.toString());
            } catch (Exception e) {
                throw new IllegalArgumentException("模型 " + modelId + " 的思考参数映射不是合法 JSON");
            }
        }
        Object j = JSON.toJSON(v);
        if (!(j instanceof com.alibaba.fastjson2.JSONObject o)) {
            throw new IllegalArgumentException("模型 " + modelId + " 的思考参数映射格式不对，应为对象");
        }
        return o;
    }

    /** 点名方言（缺省=不点名，按模型名判定）；非法名字直接拒绝并列出可选值。 */
    private static ModelRegistryService.ReasoningDialect dialectOf(com.alibaba.fastjson2.JSONObject in,
                                                                  String modelId, Map<String, Object> out) {
        String d = in.getString("dialect");
        if (d == null || d.isBlank()) return null;
        ModelRegistryService.ReasoningDialect dialect;
        try {
            dialect = ModelRegistryService.ReasoningDialect.valueOf(d.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("模型 " + modelId + " 点名的思考参数方言「" + d.trim()
                    + "」不存在，可选：" + java.util.Arrays.toString(ModelRegistryService.ReasoningDialect.values()));
        }
        out.put("dialect", dialect.name());
        return dialect;
    }

    private static Map<String, String> effortOf(com.alibaba.fastjson2.JSONObject in, List<String> levels,
                                                String modelId) {
        Map<String, String> effort = new LinkedHashMap<>();
        com.alibaba.fastjson2.JSONObject eo = in.getJSONObject("effort");
        if (eo == null) return effort;
        for (String lv : ModelReasoningCatalog.REASONING_LEVEL_LIST) {
            String val = eo.getString(lv);
            if (val == null || val.isBlank() || !levels.contains(lv)) continue;
            String trimmed = val.trim();
            if (trimmed.length() > 32) {
                throw new IllegalArgumentException("模型 " + modelId + " 的「" + lv + "」档 reasoning_effort 值过长（"
                        + trimmed.length() + " 字符），应是网关认的档位名");
            }
            effort.put(lv, trimmed);
        }
        return effort;
    }

    private static Map<String, Integer> budgetOf(com.alibaba.fastjson2.JSONObject in, List<String> levels,
                                                 String modelId) {
        Map<String, Integer> budget = new LinkedHashMap<>();
        com.alibaba.fastjson2.JSONObject bo = in.getJSONObject("budget");
        if (bo == null) return budget;
        for (String lv : ModelReasoningCatalog.REASONING_LEVEL_LIST) {
            Integer val = bo.getInteger(lv);
            if (val == null || val <= 0 || !levels.contains(lv)) continue;
            if (val > 1_000_000) {
                throw new IllegalArgumentException("模型 " + modelId + " 的「" + lv + "」档思考预算（" + val
                        + "）超过 1000000 token，明显不是预算值");
            }
            budget.put(lv, val);
        }
        return budget;
    }

    /**
     * 支持档位入参归一：接受逗号分隔字符串或数组，按合法档位去重并<b>按强度由弱到强排序</b>后回写规范串；
     * 非法档位静默丢弃（前端多选已限定合法值，这里防手改请求/脏数据），全空 → null（=只支持思考开关）。
     */
    private static String normalizeReasoningLevels(Object v) {
        List<String> raw = new ArrayList<>();
        if (v instanceof Collection<?> c) {
            for (Object o : c) if (o != null) raw.add(String.valueOf(o));
        } else if (v != null) {
            for (String s : String.valueOf(v).split(",")) if (!s.isBlank()) raw.add(s);
        }
        List<String> out = new ArrayList<>(5);
        for (String lv : ModelReasoningCatalog.REASONING_LEVEL_LIST) { // 遍历合法档位天然有序
            for (String s : raw) {
                if (lv.equals(s.trim().toLowerCase()) && !out.contains(lv)) out.add(lv);
            }
        }
        return out.isEmpty() ? null : String.join(",", out);
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    /** 前端表单值 → Integer（空串/null/非数字 → null=未声明；负数视为未声明） */
    private static Integer intOrNull(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try {
            int v = Integer.parseInt(s);
            return v > 0 ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 前端表单值 → 价格（元/百万 tokens）。空=未配置（NULL）；**0 是合法值**（免费模型）；
     *  负数/非数字视为未配置（登记噪声不落库，费用报表宁缺勿错）。 */
    private static BigDecimal decOrNull(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try {
            BigDecimal v = new BigDecimal(s);
            return v.signum() >= 0 ? v.setScale(2, RoundingMode.HALF_UP) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
