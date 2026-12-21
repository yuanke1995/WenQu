package com.wenqu.ai.config;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 配置字段定义服务：`classpath:config-schema.json` 是配置字段的**唯一定义源**。
 * <p>
 * 同一份定义同时服务三件事，避免"后端白名单 / 分层 / 前端表单 / 校验规则"四处各写一遍：
 * <ol>
 *   <li><b>下发给前端</b>：{@link #describe()} 供 {@code GET /api/ai/config/schema}，设置页据此渲染字段与校验提示；</li>
 *   <li><b>可编辑白名单与分层</b>：由字段定义唯一给出；</li>
 *   <li><b>保存校验</b>：{@link #validate(String, String)} 按字段类型/范围/枚举校验。</li>
 * </ol>
 * 字段定义改这一处即可；{@code ConfigService.defaults()} 仍只负责"运行时默认值"（yml/env 种子）。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class ConfigSchemaService {

    /** 字段定义（内部用；下发给前端的是原始 JSON，保留 group/key/path/submitKey 等表单属性） */
    public record Field(String key, String panel, String label, String type,
                        Double min, Double max, Double step, Double factor,
                        int tier, List<String> options, String help, boolean personal,
                        boolean personalOnly, String modelType) {
    }

    private final List<JSONObject> panels;
    private final List<JSONObject> rawFields;
    private final List<Field> fields;
    private final Map<String, Field> byKey = new LinkedHashMap<>();
    private final Map<String, String> tips;
    /** type=switch 且 def=true 的 backendKey（「默认开」的开关；启动自检据此发现没落库也没登记默认值的键） */
    private final List<String> defaultOnSwitches;
    /** 后端键 → 中文说明（原 EDITABLE 的 value，落库进 c_ai_config.remark） */
    private final Map<String, String> help;

    public ConfigSchemaService() {
        JSONObject root = loadRoot();
        this.panels = parsePanels(root);
        this.tips = parseStringTable(root, "tips");
        Map<String, String> h = parseStringTable(root, "editable");
        this.help = Map.copyOf(h);
        ParsedFields parsed = parseFields(root, this.tips, this.help);
        this.rawFields = parsed.raws();
        this.fields = parsed.fields();
        this.byKey.putAll(parsed.byKey());
        // 「默认开」的开关清单（type=switch 且 def=true）：供 ConfigService 启动自检比对。
        // 从原始字段定义取而非 Field 记录——def 是表单默认值属性，没有进 Field。
        this.defaultOnSwitches = parseDefaultOnSwitches(this.rawFields);
        log.info("[Config] 配置字段定义已加载：{} 面板 / {} 字段（可编辑 {} 项，默认开的开关 {} 个）",
                panels.size(), fields.size(), byKey.size(), defaultOnSwitches.size());
    }

    private static JSONObject loadRoot() {
        try (InputStream in = new ClassPathResource("config-schema.json").getInputStream()) {
            return JSON.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            // 定义文件随应用分发：缺失/损坏就是部署错误。此处**不做降级**——静默成"零字段"会让
            // 设置页空白、且所有保存被当成"未知配置项"拒绝，比启动即失败更难排查
            throw new IllegalStateException("配置字段定义 config-schema.json 加载失败: " + e.getMessage(), e);
        }
    }

    private static ParsedFields parseFields(JSONObject root, Map<String, String> tips,
                                            Map<String, String> help) {
        List<JSONObject> raws = new ArrayList<>();
        List<Field> fs = new ArrayList<>();
        Map<String, Field> byKey = new LinkedHashMap<>();
        JSONArray fa = root.getJSONArray("fields");
        if (fa != null) {
            for (Object o : fa) {
                JSONObject j = (JSONObject) o;
                raws.add(j);
                String key = requireBackendKey(j);
                List<String> opts = parseOptions(j);
                validateTipsKey(j, key, tips);
                Field f = toField(j, key, opts, help);
                if (byKey.put(key, f) != null) {
                    throw new IllegalStateException("config-schema.json 字段 backendKey 重复: " + key);
                }
                validateSubmitKey(j, key);
                validateGroupPrefix(j, key);
                fs.add(f);
            }
        }
        return new ParsedFields(List.copyOf(raws), List.copyOf(fs), byKey);
    }

    private static String requireBackendKey(JSONObject j) {
        String key = j.getString("backendKey");
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("config-schema.json 字段缺少 backendKey: " + j);
        }
        return key;
    }

    private static List<String> parseOptions(JSONObject j) {
        List<String> opts = new ArrayList<>();
        JSONArray oa = j.getJSONArray("options");
        if (oa != null) {
            for (Object oo : oa) {
                Object v = (oo instanceof JSONObject jo) ? jo.get("value") : oo;
                if (v != null){ opts.add(String.valueOf(v)); }
            }
        }
        return opts;
    }

    private static void validateTipsKey(JSONObject j, String key, Map<String, String> tips) {
        // 声明了 tips 就必须在 tips 表里有文案：否则前端按 tips 键查不到 ⇒ 问号图标静默不渲染
        // （配置项"没有 tip"最难自查——定义为空即失败，不让它悄悄少一个提示）
        String tipsKey = j.getString("tips");
        if (tipsKey != null && !tipsKey.isBlank() && !tips.containsKey(tipsKey)) {
            throw new IllegalStateException("config-schema.json 字段 " + key
                + " 的 tips 键不存在于 tips 表: " + tipsKey);
        }
    }

    private static Field toField(JSONObject j, String key, List<String> opts, Map<String, String> help) {
        return new Field(key, j.getString("panel"), j.getString("label"), j.getString("type"),
                dbl(j, "min"), dbl(j, "max"), dbl(j, "step"), dbl(j, "factor"),
                j.getIntValue("tier", 2), List.copyOf(opts), help.get(key),
                j.getBooleanValue("personal", false),
                j.getBooleanValue("personalOnly", false), j.getString("modelType"));
    }

    private static void validateSubmitKey(JSONObject j, String key) {
        // group + 短键(submitKey||key) 必须拼回 backendKey：设置页读写是两段式
        // （ConfigService.update 用 group 前缀拼全键查白名单、snapshot 按首点拆组回显），
        // 拼不齐时该字段的保存会被 isEditable 静默丢弃——界面提示「已保存」但值没变、
        // 后端不报错、日志无痕（parse.queue.* 曾因此写成 parse.queueScanIntervalMs，暂停开关点了没反应）
        String shortKey = j.getString("submitKey");
        if (shortKey == null || shortKey.isBlank()){ shortKey = j.getString("key"); }
        String group = j.getString("group");
        if (group != null && !group.isBlank() && shortKey != null && !shortKey.isBlank()
                && !(group + "." + shortKey).equals(key)) {
            throw new IllegalStateException("config-schema.json 字段 " + key
                    + " 的 group + 短键拼接不等于 backendKey（实际拼出 " + group + "." + shortKey + "）");
        }
    }

    private static void validateGroupPrefix(JSONObject j, String key) {
        // group 还必须正好是 backendKey 首点前的那一段：snapshot() 回显时按**首个**点拆组，
        // 拼出的是 group="chat" / 短键="goalMode.enabled"。写成 group="chat.goalMode" + key="enabled"
        // 上面那条拼接照样成立（保存能落库），但回显查的是 data["chat.goalMode"]["enabled"]——
        // 取不到值，开关一律显示成关、数字显示成 schema 默认，改完保存「生效了却看不到」。
        String group = j.getString("group");
        int firstDot = key.indexOf('.');
        if (group != null && !group.isBlank() && firstDot > 0 && !key.substring(0, firstDot).equals(group)) {
            throw new IllegalStateException("config-schema.json 字段 " + key
                    + " 的 group 必须是 backendKey 首点前的那一段（应为 " + key.substring(0, firstDot)
                    + "，实际 " + group + "）：设置页回显按首点拆组，深一层的 group 永远读不到值");
        }
    }

    private static List<String> parseDefaultOnSwitches(List<JSONObject> raws) {
        List<String> ons = new ArrayList<>();
        for (JSONObject j : raws) {
            if ("switch".equals(j.getString("type")) && Boolean.TRUE.equals(j.getBoolean("def"))) {
                ons.add(j.getString("backendKey"));
            }
        }
        return List.copyOf(ons);
    }

    private record ParsedFields(List<JSONObject> raws, List<Field> fields, Map<String, Field> byKey) {
    }

    /** panels 数组 → 不可变列表；缺失按空处理。 */
    private static List<JSONObject> parsePanels(JSONObject root) {
        JSONArray pa = root.getJSONArray("panels");
        if (pa == null) { return List.of(); }
        List<JSONObject> ps = new ArrayList<>();
        for (Object o : pa) { ps.add((JSONObject) o); }
        return List.copyOf(ps);
    }

    /** 字符串表（editable/tips）→ 不可变 Map；缺失按空处理。 */
    private static Map<String, String> parseStringTable(JSONObject root, String name) {
        JSONObject j = root.getJSONObject(name);
        if (j == null) { return Map.of(); }
        Map<String, String> out = new LinkedHashMap<>();
        for (String k : j.keySet()) { out.put(k, j.getString(k)); }
        return Map.copyOf(out);
    }

    private static Double dbl(JSONObject j, String k) {
        Object v = j.get(k);
        return v == null ? null : j.getDouble(k);
    }

    /** 是否可编辑（替代原 EDITABLE 白名单） */
    public boolean isEditable(String key) {
        return byKey.containsKey(key);
    }

    /** 字段定义本体（类型/范围/枚举）；未登记返回 null。诊断与读侧越界判定共用同一份定义 */
    public Field field(String key) {
        return key == null ? null : byKey.get(key);
    }

    /** 字段定义里登记的全部 backendKey（启动对账用：与 defaults() 做差集） */
    public java.util.Set<String> fieldKeys() {
        return java.util.Set.copyOf(byKey.keySet());
    }

    /** 面板 key 集合（设置页分组；恢复默认按面板解析用） */
    public java.util.Set<String> panelKeys() {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (JSONObject j : rawFields) {
            String p = j.getString("panel");
            if (p != null && !p.isBlank()){ out.add(p); }
        }
        return out;
    }

    /** 指定面板下登记的全部 backendKey（含 hidden；面板不存在返回空表） */
    public java.util.List<String> keysOfPanel(String panel) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (panel == null){ return out; }
        for (JSONObject j : rawFields) {
            if (panel.equals(j.getString("panel"))) {
                String bk = j.getString("backendKey");
                if (bk != null && !bk.isBlank()){ out.add(bk); }
            }
        }
        return out;
    }

    /**
     * schema 声明的基础默认值（存储层口径），供 {@code ConfigService.defaults()} 作为基座。
     * <p>与 {@link #defStoredValue(String)} 的区别：这里额外收字符串/选择类字段，只用于“默认值底稿”；
     * 启动对账仍用 {@code defStoredValue} 的旧口径，避免把动态 env 项误报成漂移。
     */
    public Map<String, String> storedDefaults() {
        Map<String, String> out = new LinkedHashMap<>();
        for (JSONObject j : rawFields) {
            String key = j.getString("backendKey");
            if (key == null || key.isBlank()){ continue; }
            String type = j.getString("type");
            String val = null;
            if ("switch".equals(type)) {
                Boolean d = j.getBoolean("def");
                val = d == null ? null : String.valueOf(d);
            } else if ("number".equals(type)) {
                java.math.BigDecimal d = j.getBigDecimal("def");
                if (d != null) {
                    java.math.BigDecimal factor = j.getBigDecimal("factor");
                    if (factor != null && factor.compareTo(java.math.BigDecimal.ZERO) != 0) {
                        d = d.multiply(factor);
                    }
                    val = d.stripTrailingZeros().toPlainString();
                }
            } else {
                Object raw = j.get("def");
                if (raw instanceof String s){ val = s; }
            }
            if (val != null){ out.put(key, val); }
        }
        return out;
    }

    /**
     * schema 表单默认值折算到存储层口径：number 乘 factor（字段声明了才折算，未声明不折算），
     * switch 出 "true"/"false"；未登记 def 或非数值/开关类型返回 null。
     * <p>用途：启动对账比对 schema def 与 {@code ConfigService.defaults()} 是否同值——
     * 两层不一致时「恢复默认」按钮会把运行时权威值洗成另一个数。
     */
    public String defStoredValue(String key) {
        for (JSONObject j : rawFields) {
            if (!key.equals(j.getString("backendKey"))){ continue; }
            String type = j.getString("type");
            if ("switch".equals(type)) {
                Boolean d = j.getBoolean("def");
                return d == null ? null : String.valueOf(d);
            }
            if (!"number".equals(type)){ return null; }
            java.math.BigDecimal d = j.getBigDecimal("def");
            if (d == null){ return null; }
            java.math.BigDecimal factor = j.getBigDecimal("factor");
            if (factor != null && factor.compareTo(java.math.BigDecimal.ZERO) != 0) {
                d = d.multiply(factor);
            }
            return d.stripTrailingZeros().toPlainString();
        }
        return null;
    }

    /**
     * 「默认开」的开关键清单（type=switch 且 def=true）。
     * <p>用途只有一个：启动自检。这类键若既没有配置行、也没在 {@code ConfigService.defaults()} 登记默认值，
     * 读到的就是关——界面写着「默认开」而行为是关，是新增开关最静默的一种错法。
     */
    public List<String> defaultOnSwitchKeys() {
        return defaultOnSwitches;
    }

    /** 分层：1 必需 / 2 调优 / 3 工程排障（替代原 TIER；未定义按 2） */
    public int tier(String key) {
        Field f = byKey.get(key);
        return f == null ? 2 : f.tier();
    }

    /**
     * 字段是否允许个人覆盖（个人设置 → 默认模型；值存 c_ai_user_config，覆盖系统全局值）。
     * 未定义字段按 false（fail-closed：个人保存接口只接受 schema 显式标记 personal 的键）。
     */
    public boolean isPersonal(String key) {
        Field f = byKey.get(key);
        return f != null && f.personal();
    }

    /**
     * 字段是否「无全局槽位」（仅个人层或资源级可配，不存在系统全局值）。
     * <p>
     * 用于模型引用这类「值 = 某个用户登记的私有资产」的字段：全局槽位天然会把归属人的模型
     * 用成全平台默认（隔离原则：用户级数据不得被全局消费），故这类键：
     * <ul>
     *   <li>不出现在管理员设置页（{@link #describe()} 剔除）、管理端保存拒绝；</li>
     *   <li>{@code ConfigService.get} 跳过全局缓存/默认值层——未装载个人值的线程一律视为未配置。</li>
     * </ul>
     * 消费面随字段而异：parse.qaModel 不单独配置，问答对生成回落库主默认聊天模型；
     * rerank.model 归知识库检索设置绑定；graphrag.modelRef 不单独配置，
     * GraphRAG 抽取回落库主默认聊天模型。
     */
    public boolean isPersonalOnly(String key) {
        Field f = byKey.get(key);
        return f != null && f.personalOnly();
    }

    /** 字段类型（switch/number/model/...；未定义返回 null）。个人保存校验按类型分流用 */
    public String type(String key) {
        Field f = byKey.get(key);
        return f == null ? null : f.type();
    }

    /** 模型类字段声明的模型类型（chat/embedding/rerank/...；非模型字段或未声明返回 null） */
    public String modelType(String key) {
        Field f = byKey.get(key);
        return f == null ? null : f.modelType();
    }

    /**
     * 字段所属设置面板 key（未登记返回 null）。
     * <p>用途：模型引用扫描器报「系统配置里某槽位还在用这个供应商」时，光给一个 backendKey
     * 等于把人丢进整页设置里自己找；带上面板 key 前端才能直接开到对应分组。
     * 面板在设置页里的合并归组（RAG 三组进「检索设置」等）由前端决定，这里只给 schema 原始面板。
     */
    public String panelOf(String key) {
        Field f = byKey.get(key);
        return f == null ? null : f.panel();
    }

    /**
     * 表单 path → backendKey 归一：两者通常相同，但个别字段表单 path 带面板前缀而运行键不带
     * （如 {@code retrieval.rerank.enabled} → {@code rerank.enabled}）。
     * 个人设置页提交的是表单 path，个人值必须落成运行键（ConfigService.get / 检索覆盖用的键），
     * 故保存前统一经此归一；未匹配原样返回（由 isPersonal 白名单判定拒绝）。
     */
    public String backendKeyOf(String pathOrKey) {
        if (pathOrKey == null){ return null; }
        if (byKey.containsKey(pathOrKey)){ return pathOrKey; }
        for (JSONObject j : rawFields) {
            if (pathOrKey.equals(j.getString("path"))) {
                String bk = j.getString("backendKey");
                if (bk != null && !bk.isBlank()){ return bk; }
            }
        }
        return pathOrKey;
    }

    /** backendKey → 表单 path（个人设置页 values/globals 按 path 回显；未知键原样返回） */
    public String pathOf(String backendKey) {
        if (backendKey == null){ return null; }
        for (JSONObject j : rawFields) {
            if (backendKey.equals(j.getString("backendKey"))) {
                String p = j.getString("path");
                return p == null || p.isBlank() ? backendKey : p;
            }
        }
        return backendKey;
    }

    /** schema 中标记 personal 的字段原始定义（个人设置页渲染用，保留 label/type/min/max/def 等表单属性） */
    public List<JSONObject> personalFields() {
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject j : rawFields) {
            if (j.getBooleanValue("personal", false)){ out.add(j); }
        }
        return out;
    }

    /** 指定 tips 键的文案子集（个人设置页只下发个人字段用到的 tips，避免整体文案包过大） */
    public Map<String, String> tipsOf(Collection<String> tipsKeys) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String k : tipsKeys) {
            String v = tips.get(k);
            if (v != null){ out.put(k, v); }
        }
        return out;
    }

    /**
     * 按 backendKey 取字段问号文案（经字段定义的 tips 引用解析）：知识库参数弹窗等
     * 「非设置页」表单复用同一份文案，避免同一参数两处解释漂移。
     */
    public Map<String, String> tipsByKey(Collection<String> backendKeys) {
        java.util.Set<String> wanted = new java.util.HashSet<>(backendKeys);
        Map<String, String> out = new LinkedHashMap<>();
        for (JSONObject j : rawFields) {
            String key = j.getString("backendKey");
            if (key == null || !wanted.contains(key)){ continue; }
            String tipsKey = j.getString("tips");
            String text = tipsKey == null ? null : tips.get(tipsKey);
            if (text != null && !text.isBlank()){ out.put(key, text); }
        }
        // 不在设置页字段面里的键（如库级 rerank.minHits/maxHits——已下放知识库，设置页无字段）：
        // 回落 keyDescriptions 同源说明，弹窗问号不因键不在设置页而断文案
        for (String key : wanted) {
            if (out.containsKey(key)){ continue; }
            String text = help.get(key);
            if (text != null && !text.isBlank()){ out.put(key, text); }
        }
        return out;
    }

    /** 字段中文说明（落 c_ai_config.remark）；未知键返回 null */
    public String help(String key) {
        return help.get(key);
    }

    public String helpOrDefault(String key, String def) {
        return help.getOrDefault(key, def);
    }

    /** 下发给前端的完整定义（面板/字段/文案），字段保留原始表单属性 */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("panels", panels);
        // personalOnly 字段（模型引用这类个人私有资产）不下发给管理端设置页：全局槽位不存在，
        // 渲染出来只会诱导管理员把个人模型配成"全平台默认"（真正的消费方都不再读全局层）
        List<JSONObject> adminFields = new ArrayList<>(rawFields.size());
        for (JSONObject j : rawFields) {
            if (!j.getBooleanValue("personalOnly", false)){ adminFields.add(j); }
        }
        m.put("fields", adminFields);
        m.put("tips", tips);
        return m;
    }

    /**
     * 保存前校验：按字段定义的类型与范围判断。返回 {@code null} = 通过，否则为给用户看的错误信息。
     * <p>空值一律放行（清空 = 回落默认值，由各消费方兜底）；未定义字段一律拒绝（白名单语义，防越权写配置）。
     */
    public String validate(String key, String raw) {
        Field f = byKey.get(key);
        if (f == null){ return "未知配置项：" + key; }
        if (raw == null || raw.isBlank()){ return null; }
        String v = raw.trim();
        String type = f.type() == null ? "" : f.type();
        switch (type) {
            case "switch" -> {
                return validateSwitch(key, v);
            }
            case "select" -> {
                return validateSelect(f, key, v);
            }
            case "number" -> {
                return validateNumber(f, key, v);
            }
            default -> {
                // text / textarea / password：无通用约束（敏感项另走掩码保护与加密）
            }
        }
        return null;
    }

    private static String validateSwitch(String key, String v) {
        if (!"true".equalsIgnoreCase(v) && !"false".equalsIgnoreCase(v)) {
            return key + " 仅允许 true / false";
        }
        return null;
    }

    private static String validateSelect(Field f, String key, String v) {
        if (!f.options().contains(v)) {
            return key + " 仅允许 " + String.join(" / ", f.options());
        }
        return null;
    }

    private static String validateNumber(Field f, String key, String v) {
        double n;
        try {
            n = Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return key + " 必须是数字";
        }
        if (isIntStep(f.step()) && n != Math.floor(n)) {
            return key + " 必须是整数";
        }
        // factor：表单值 × factor = 落库值（如上传上限表单用 MB、落库存字节）⇒ 范围按表单单位提示
        double factor = f.factor() == null || f.factor() == 0 ? 1 : f.factor();
        if (f.min() != null && n < f.min() * factor){ return key + " 需 ≥ " + num(f.min()); }
        if (f.max() != null && n > f.max() * factor){ return key + " 需 ≤ " + num(f.max()); }
        return null;
    }

    /** 整数步长（1/5/100…）⇒ 该字段只接受整数；小数步长（0.1/0.05）⇒ 允许小数 */
    private static boolean isIntStep(Double step) {
        return step == null || step == Math.floor(step);
    }

    private static String num(double d) {
        return d == Math.floor(d) && !Double.isInfinite(d) ? String.valueOf((long) d) : String.valueOf(d);
    }
}
