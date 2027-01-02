package com.wenqu.ai.service.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import com.wenqu.ai.vo.config.ConfigParseRequest;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.config.ConfigSchemaService;
import com.wenqu.ai.util.RedisUtil;
import com.wenqu.ai.vo.config.ConfigDriftVo;
import com.wenqu.ai.service.knowledge.KeywordIndexService;
import lombok.extern.slf4j.Slf4j;

/**
 * 模型配置服务：DB（c_ai_config）存储 + 内存缓存
 * <p>
 * - 启动时表空则从 yml/env 默认值灌入
 * - 可编辑白名单：检索与解析参数等，保存即生效（图片描述提示词已固化为 ConfigDefaults.VISION_PROMPT，
 *   原 vision.prompt 设置项 2026-11-14 退役）；
 *   业务模型归属到使用者：知识库绑定向量/解析视觉/检索重排，聊天走会话覆盖>个人默认；
 *   问答对生成与 GraphRAG 抽取均回落库主个人默认聊天模型；
 *   仅 eval.judgeModel 等管理员自用工具保留全局
 * - chat.baseUrl / chat.apiKey / chat.completionsPath 支持跨厂商热切换（DynamicOpenAiChatModel
 *   每次请求校验配置指纹、变化即重建，配合 Redis 广播多实例同步生效）；embedding / vision / rerank
 *   各组的网关三要素保留为回落网关，不再作为运行时默认
 * - 敏感项（*.apiKey / *.clientSecret）RSA 加密入库（ConfigCryptoService）：启动自动迁移存量明文，读取透明解密
 *
 * @author yuanke
 */
@Slf4j
@Service
public class ConfigService {

    // 可编辑白名单与参数分层收敛到 classpath:config-schema.json，
    // 由 ConfigSchemaService 提供 isEditable() / tier() / help() / validate()（字段定义单一来源）。
    // MCP Server 归个人资产（c_ai_user_mcp），平台层面只剩 tool.enabled 总开关。

    /** @Lazy 打破循环依赖：KeywordIndexService 构造依赖本类，仅引擎切换校验/重建时使用 */
    private final KeywordIndexService keywordIndexService;
    /** 敏感项（见 {@link #isSensitiveKey}）RSA 加解密 */
    private final ConfigCryptoService crypto;
    /** 配置字段定义（可编辑白名单 / 分层 / 说明 / 校验规则的唯一来源） */
    private final ConfigSchemaService schema;
    /** 默认值种子表（从本类 defaults() 抽出） */
    private final ConfigDefaultsSeeder defaultsSeeder;
    /** c_ai_config 行级读写封装 */
    private final ConfigStore store;
    /** 启动期存量迁移 */
    private final ConfigMigrationSupport migration;
    /** 本地变更监听与 Redis 多实例同步 */
    private final ConfigRedisSync redisSync;
    /** AppProperties 回写 */
    private final ConfigPropertiesSynchronizer propertiesSynchronizer;

    /** 配置变更广播 channel（多实例同步：任意实例保存配置 → 其他实例订阅后重载缓存） */
    public static final String CONFIG_CHANNEL = "ai:config:changed";

    private volatile Map<String, String> cache = new HashMap<>();

    /**
     * 配置变更监听：只在**值真的变了**时通知（reload / update / reset / putInternal 四条写入路径统一发）。
     * <p>用途是「只能在 build 期定、但又必须保存即生效」的配置——当前是 {@code memory.*}：
     * flush 节流、consolidation 上限、硬上限都烤在常驻 HarnessAgent 实例里，不重建就会
     * 「管理员关了总闸，旧会话还在写」。监听器只标记实例失效，不阻塞保存。
     */
    public ConfigService(ConfigStore store, AppProperties properties, Environment environment,
                         RedisUtil redisUtil, RedisProperties redisProperties,
                         @org.springframework.context.annotation.Lazy KeywordIndexService keywordIndexService,
                         ConfigCryptoService crypto,
                         ConfigSchemaService schema,
                         ConfigDefaultsSeeder defaultsSeeder) {
        this.keywordIndexService = keywordIndexService;
        this.crypto = crypto;
        this.schema = schema;
        this.defaultsSeeder = defaultsSeeder;
        this.store = store;
        this.migration = new ConfigMigrationSupport(store, schema, defaultsSeeder);
        this.redisSync = new ConfigRedisSync(redisUtil, redisProperties);
        this.propertiesSynchronizer = new ConfigPropertiesSynchronizer(properties);
    }

    @jakarta.annotation.PostConstruct
    public void init() {
        // 参数收敛的值迁移**必须在 ensureDefaults() 之前**：新键一旦被告知默认值灌进库，
        // 「有行」就不再等于「管理员设过」，幂等哨兵与迁移都会失灵。
        migration.migrateMergedRetentionAndCadence();
        // 放宽默认值迁移同样必须在 ensureDefaults() 之前（理由同上：有行 ≠ 管理员设过）
        migration.migrateRelaxedLimits();
        // 以 .apiKey 结尾的数值配额键曾被敏感规则误加密；改名迁移同样须在灌默认值之前
        migrateQuotaApiKeyKeys();
        // 缺失的默认项自动补入（存量升级场景：新增 key 自动注入，不覆盖已有配置）
        ensureDefaults();
        reload();
        // 存量明文密钥（历史版本明文入库的 *.apiKey）自动迁移为 RSA 密文
        migratePlainSecrets();
        redisSync.start(this::reload);
        auditDefaultOnSwitches();
        auditConfigDrift();
        log.info("模型配置加载完成，共 {} 项", cache.size());
    }

    /**
     * 启动对账：一个键同时活在<b>三处清单</b>里——字段定义
     * （{@code config-schema.json}）、代码默认值（{@link #defaults()}）、库里的行。
     * 任一处错位都不报错，只会以「开关关不掉」「改了没生效」「回显永远默认」的面目出现，
     * 所以启动时一次点名，而不是等排查时去猜。
     * <p>三条判据：
     * <ol>
     *   <li><b>定义里有、defaults 里没有</b>：保存能落库，但 {@code snapshot()} 遍历 defaults 取不到值
     *       ⇒ 界面永远显示出厂默认，脏检测也比不出改动；</li>
     *   <li><b>defaults 里有、库里没有行</b>：{@link #ensureDefaults()} 本该补齐，缺了通常是
     *       {@code schema.sql} 的清理名单与 defaults 不一致；</li>
     *   <li><b>库里那行的值不合定义</b>：只能来自直接改库或历史迁移——保存路径上的校验与读侧诊断共用同一个
     *       {@code ConfigSchemaService.validate}，这里把它对存量行的结论摊出来，不留「界面写着 5、实际生效 99999」。</li>
     * </ol>
     * 只告警不自动改：自动补/自动改会把「有人动过库」这个事实洗成「系统本来就是这样」。
     */
    private void auditConfigDrift() {
        try {
            ConfigDriftVo r = driftReport();
            List<String> onlyDefined = r.definedNotInDefaults();
            List<String> noRow = r.defaultsWithoutRow();
            List<String> badRows = r.invalidStoredValues();
            List<String> defDrift = r.relaxedDefMismatch();
            if (onlyDefined.isEmpty() && noRow.isEmpty() && badRows.isEmpty() && defDrift.isEmpty()) {
                log.info("[Config][对账] 字段定义、默认值清单与库里三处一致（活跃键 {} 个）", r.liveKeys());
                return;
            }
            log.warn("[Config][对账] 配置三处清单有错位（定义有而默认无 {} 个 / 默认有而库里无行 {} 个 / 存量值不合定义 {} 个 / 放宽键 schema 与默认表不同值 {} 个）"
                            + "；前者会让界面回显永远默认，中者通常是被退役键清理名单误杀，后者的生效值与界面写的不一样，"
                            + "末项意味着「恢复默认」会把运行时默认洗成另一个数。"
                            + " 明细 definedOnly={} noRow={} badRows={} defDrift={}（全量见 GET /api/ai/config/trace）",
                    onlyDefined.size(), noRow.size(), badRows.size(), defDrift.size(),
                    head(onlyDefined), head(noRow), head(badRows), head(defDrift));
        } catch (Exception e) {
            log.warn("[Config][对账] 配置三处清单对账失败（不影响启动）: {}", e.toString());
        }
    }

    /**
     * 三处清单的对账结果（启动日志与 {@code GET /api/ai/config/trace} 共用同一份判据）。
     * <p>明细给全量而不截断：截断的清单正好是「查不到自己那一行」的那种难受。
     */
    public ConfigDriftVo driftReport() {
        Map<String, String> seeds = defaults();
        List<String> onlyDefined = definedNotInDefaults(seeds);
        List<String> noRow = defaultsWithoutRow(seeds);
        List<String> badRows = invalidStoredValues(seeds);
        java.util.Collections.sort(onlyDefined);
        java.util.Collections.sort(noRow);
        java.util.Collections.sort(badRows);
        // 判据四：放宽批次键的 schema def（×factor 折算存储口径）vs defaults() 字面量。
        // 只圈本批清单而不全量比对：defaults() 里大量键来自 yml/env（部署者有意覆盖），
        // 全量比对会把正常的环境覆盖报成错位，把真错位淹掉。
        List<String> defDrift = migration.relaxedDefMismatch(seeds);
        return new ConfigDriftVo(seeds.size(), onlyDefined, noRow, badRows, defDrift);
    }

    private List<String> definedNotInDefaults(Map<String, String> seeds) {
        List<String> onlyDefined = new ArrayList<>();
        for (String key : schema.fieldKeys()) {
            // personalOnly（模型引用这类个人层键）刻意不进 defaults：没有全局槽位语义，不算错位
            if (!seeds.containsKey(key) && !schema.isPersonalOnly(key)){ onlyDefined.add(key); }
        }
        return onlyDefined;
    }

    private List<String> defaultsWithoutRow(Map<String, String> seeds) {
        List<String> noRow = new ArrayList<>();
        for (String key : seeds.keySet()) {
            // personalOnly 键刻意不灌库（库里那行会变成「管理员的私有资产被全平台引用」的死配置，
            // 见 ensureDefaults 的同款跳过），没有行是设计而不是错位
            if (schema.isPersonalOnly(key)){ continue; }
            if (!cache.containsKey(key)){ noRow.add(key); }
        }
        return noRow;
    }

    private List<String> invalidStoredValues(Map<String, String> seeds) {
        List<String> badRows = new ArrayList<>();
        for (var e : cache.entrySet()) {
            // 退役键与刻意不进设置页的内部键都不判：前者改它也不生效，后者没有字段定义，
            // validate 一律回「未知配置项」——那是误报，会把真错位淹掉
            if (!seeds.containsKey(e.getKey()) || !schema.isEditable(e.getKey())){ continue; }
            String v = e.getValue();
            if (v == null || v.isBlank()){ continue; }
            String plain = isSensitiveKey(e.getKey()) ? crypto.decrypt(v) : v;
            String bad = schema.validate(e.getKey(), plain);
            if (bad == null){ bad = doubleWrappedSecret(e.getKey(), plain); }
            if (bad != null){ badRows.add(bad); }
        }
        return badRows;
    }

    /** 一个层的用户可读说法（诊断界面与日志共用，别在两端各写一遍措辞） */    public static String layerText(Layer layer) {
        return switch (layer) {
            case EVAL_OVERRIDE -> "本轮评估覆盖（临时，跑完即清）";
            case USER_OVERRIDE -> "成员个人覆盖";
            case PERSONAL_ONLY_UNSET -> "个人专属项，本人未设置（无全局层）";
            case PLATFORM_DB -> "平台设置（库里那行）";
            case CODE_DEFAULT -> "出厂默认（库里没有这一行）";
            case UNREGISTERED -> "三处都没登记（读到空）";
        };
    }

    /** 明细只点前 12 个：日志是给人看的，全量在 trace 端点上查得到 */
    private static List<String> head(List<String> in) {
        return in.size() <= 12 ? in : in.subList(0, 12);
    }

    /**
     * 启动自检：schema 里声明「默认开」的开关（type=switch + def=true）有没有落点。
     * <p>为什么查这个：这类键若既无配置行、也未在 {@link #defaults()} 登记，读到的就是关——
     * 设置页写着开、行为是关，而且不报错。ensureDefaults 会把 defaults() 的键全部灌成配置行，
     * 所以「无配置行」等价于「两处都没登记」。
     * <p>只告警、不自动补一行：补行会把「忘了登记」变成「这是管理员设的值」，掩盖问题而不是暴露它。
     */
    private void auditDefaultOnSwitches() {
        try {
            List<String> missing = new ArrayList<>();
            Map<String, String> seeds = defaults();
            for (String key : schema.defaultOnSwitchKeys()) {
                // personalOnly 键没有全局槽位（值只存在 c_ai_user_config，按用户），
                // 本来就不会有配置行也不该进 defaults()——不跳过会把「默认开」误报成漏登记。
                if (schema.isPersonalOnly(key)){ continue; }
                if (cache.get(key) == null && !seeds.containsKey(key)) {
                    missing.add(key);
                }
            }
            if (missing.isEmpty()) {
                return;
            }
            log.warn("[Config][自检] {} 个「默认开」的开关既无配置行也未在 defaults() 登记，读到按关闭处理"
                    + "（确认调用方用的是 getBoolean(key, true)，否则整条特性静默不生效）: {}",
                    missing.size(), missing);
        } catch (Exception e) {
            log.warn("[Config][自检] 默认开开关自检失败（不影响启动）: {}", e.getMessage());
        }
    }

    /**
     * 存量明文密钥迁移：敏感项（*.apiKey / *.clientSecret）无 JWE: 前缀的值加密回写 DB 与缓存。
     * 读取兼容明文（get 透明解密对无前缀值原样返回），迁移只为尽快消除库中明文；
     * 多实例部署由 Redis 广播 reload 触发各自迁移，幂等。
     *
     * <p><b>只认明文，不碰旧密文</b>（{@code RSA:…} 与 {@code JWE:…} 开头都算密文，判据见
     * {@link ConfigCryptoService#looksLikeCiphertext}）：旧密文形态当前版本解不出真值，
     * 从旧备份恢复出来时既不迁移也不解密（读侧按原值返回，参与调用即 401），
     * 要用对应版本旧私钥手工解出后重填。本方法跑在构造期（早于任何启动钩子），若把旧密文
     * 当明文再封一层 JWE，token 本体就埋进两层密文而彻底解不开
     * （界面提示见 {@link #doubleWrappedSecret}）。
     */
    private void migratePlainSecrets() {
        try {
            Map<String, String> encrypted = new HashMap<>();
            for (var e : cache.entrySet()) {
                String k = e.getKey();
                String v = e.getValue();
                if (isSensitiveKey(k) && v != null && !v.isBlank()
                        && !crypto.looksLikeCiphertext(v)) {
                    encrypted.put(k, crypto.encrypt(v));
                }
            }
            if (encrypted.isEmpty()) {
                return;
            }
            for (var e : encrypted.entrySet()) {
                store.updateExisting(e.getKey(), e.getValue());
            }
            Map<String, String> newCache = new HashMap<>(cache);
            newCache.putAll(encrypted);
            cache = newCache;
            syncProperties();
            log.info("[Config] 存量明文密钥已迁移为 JWE 加密存储: {}", encrypted.keySet());
        } catch (Exception e) {
            log.warn("[Config] 明文密钥加密迁移失败（不影响启动，读取兼容明文）: {}", e.getMessage());
        }
    }

    /**
     * 旧键名以 {@code .apiKey} 结尾，被 {@link #isSensitiveKey} 当成密钥 JWE 加密；
     * 它们其实是数值型并发行（API Key 维度的并发上限），改名并解密回普通数值行。
     * 幂等：旧行迁移后即删；解不开的旧密文不写新键（留旧行备查，新键走出厂默认）。
     */
    private static final String[][] RENAMED_QUOTA_KEYS = {
            {"quota.run.maxActive.apiKey", "quota.run.maxActive.perApiKey"},
            {"quota.suspended.maxActive.apiKey", "quota.suspended.maxActive.perApiKey"}
    };

    void migrateQuotaApiKeyKeys() {
        for (String[] pair : RENAMED_QUOTA_KEYS) {
            String oldKey = pair[0];
            String newKey = pair[1];
            try {
                String raw = store.get(oldKey);
                if (raw == null){ continue; }
                String plain = crypto.decrypt(raw);
                if (plain != null && crypto.looksLikeCiphertext(plain)) {
                    log.warn("[Config][改名] {} 的旧密文解不开，保留旧行不迁新键：{} → {}", oldKey, oldKey, newKey);
                    continue;
                }
                if (!store.exists(newKey)) {
                    store.insert(newKey, plain, schema.helpOrDefault(newKey, "只读配置"));
                }
                store.delete(oldKey);
                log.info("[Config][改名] {} → {}（值 {}）", oldKey, newKey, plain);
            } catch (Exception e) {
                log.warn("[Config][改名] {} 迁移失败: {}", oldKey, e.getMessage());
            }
        }
    }

    /** 全量重读 c_ai_config 进缓存（本地更新 / Redis 订阅通知 / schedule 包周期兜底均调用） */
    public void reload() {
        try {
            Map<String, String> before = cache;
            Map<String, String> map = store.loadAll();
            cache = map;
            syncProperties();
            redisSync.notifyChanged(diff(before, map));
        } catch (Exception e) {
            log.warn("[Config] 配置重载失败: {}", e.getMessage());
        }
    }

    /** 注册配置变更监听（只在值真的变化时回调；回调异常只告警，不影响保存）。 */
    public void addChangeListener(java.util.function.Consumer<Set<String>> listener) {
        redisSync.addListener(listener);
    }

    private static Set<String> diff(Map<String, String> before, Map<String, String> after) {
        Map<String, String> b = before == null ? Map.of() : before;
        Map<String, String> a = after == null ? Map.of() : after;
        Set<String> changed = new LinkedHashSet<>();
        for (var e : b.entrySet()) {
            if (!java.util.Objects.equals(e.getValue(), a.get(e.getKey()))){ changed.add(e.getKey()); }
        }
        for (String k : a.keySet()) {
            if (!b.containsKey(k)){ changed.add(k); }
        }
        return changed;
    }

    /** 遍历 defaults()，DB 中缺失的 key 自动灌入默认值（单条失败不影响其余） */
    private void ensureDefaults() {
        for (var e : defaults().entrySet()) {
            // 个人专属键（schema personalOnly）没有全局槽位：种一行全局值也读不到（get 会直接返回空），
            // 只会在库里留下一条永远不生效的“死配置”，故不灌库。
            if (schema.isPersonalOnly(e.getKey())){ continue; }
            try {
                if (!store.exists(e.getKey())) {
                    // 敏感项默认值灌入即加密（JWE: 前缀密文）
                    String value = isSensitiveKey(e.getKey()) ? crypto.encrypt(e.getValue()) : e.getValue();
                    store.insert(e.getKey(), value, schema.helpOrDefault(e.getKey(), "只读配置"));
                }
            } catch (Exception ex) {
                log.warn("配置默认值灌入失败: {} error={}", e.getKey(), ex.getMessage());
            }
        }
    }

    /** 从 yml/env 读取默认值 */
    private Map<String, String> defaults() {
        return defaultsSeeder.seed();
    }

    private void syncProperties() {
        propertiesSynchronizer.sync(this::get);
    }

    /** 线程局部覆盖与 typed getter 兜底链 */
    private final ConfigReadSupport readSupport = new ConfigReadSupport();

    /** 设置线程局部参数覆盖（评估用），返回 this 便于 finally 中 clearOverride */
    public void putOverrides(Map<String, String> overrides) {
        readSupport.putOverrides(overrides);
    }

    /**
     * 敏感配置项：值以 RSA 密文入库、快照脱敏为 {@code ****后4位}、恢复默认时跳过。
     * <p>按后缀判定而不是枚举键名——否则每加一个含密钥的配置项（如 OIDC 的 clientSecret）
     * 都要回来补一处判断，漏掉就会明文落库且界面回显完整密钥。</p>
     */
    /** 敏感键判定（个人层存储/脱敏共用同一口径，见 {@link UserConfigService}） */
    public static boolean isSensitiveKey(String key) {
        return key != null && (key.endsWith(".apiKey") || key.endsWith(".clientSecret")
                || key.endsWith(".token") || key.endsWith("Password"));
    }

    /**
     * 敏感项解密后的明文<b>仍是密文</b> ⇒ 这行是「双重加密」（旧 RSA 密文被明文迁移再封一层 JWE），
     * 当前版本解不出真值。发出去只会被对端拒（401/403），而界面上一律表现成「key 不对」。
     * <p>这里把它点名成配置错位，三条通路共用同一判据：启动对账日志、{@code GET /api/ai/config/trace}、
     * 设置页该字段的徽标（{@code SchemaField} 读 snapshot 的 invalid）。
     * <p>不自动改、也不回退出厂默认：那会把「这行被某次迁移弄坏了」这个事实洗成系统本来就这样。
     *
     * @param plainValue {@link #get} 口径的解密后明文（非敏感项不判：普通文本以这两个前缀开头不算异常）
     */
    private String doubleWrappedSecret(String key, String plainValue) {
        if (!isSensitiveKey(key) || plainValue == null || plainValue.isBlank()){ return null; }
        return crypto.looksLikeCiphertext(plainValue)
                ? key + " 存的是套了两层的旧密文，解不出真实密钥，请在设置页重填该项" : null;
    }

    /**
     * 键是否为「活跃槽位」：只有 {@link #defaults()} 定义的键才会被设置页渲染、保存校验、默认值灌入。
     * <p>退役键（chat.model / vision.model / embedding.model）不在其中——存量行对用户不可见也不可改，
     * 引用校验若仍认它们，会形成界面无处解除的死锁（删供应商被看不见的槽位挡住）。</p>
     */
    public boolean isLiveKey(String key) {
        return key != null && defaults().containsKey(key);
    }

    /** 这一层是否真有库里的行（{@code false}＝此刻生效的是代码默认值，设置页改它等于新增一行） */
    public boolean hasStoredRow(String key) {
        return key != null && cache.containsKey(key);
    }

    /**
     * 个人专属键（schema personalOnly：模型引用类，无全局槽位语义）。
     * 供删除供应商守门等场景区分「可见可改的活跃槽位」与「个人层键」——后者的引用去留
     * 由各归属用户自己管理，不该以"系统配置槽位"的名义挡住供应商删除（也挡不明白）。
     */
    public boolean isPersonalOnly(String key) {
        return schema.isPersonalOnly(key);
    }

    /** 清除线程局部参数覆盖（评估结束后必须调用） */
    public void clearOverride() {
        readSupport.clearOverride();
    }

    /**
     * 装载本轮用户的个人配置覆盖（键仅限 schema 标记 personal 的字段）。
     * 调用方（问答流水线线程）负责 finally 里 {@link #clearUserOverrides()}；空/null 视为清除。
     */
    public void putUserOverrides(Map<String, String> overrides) {
        readSupport.putUserOverrides(overrides);
    }

    /** 清除个人配置覆盖（池化线程复用，本轮问答结束必须调用） */
    public void clearUserOverrides() {
        readSupport.clearUserOverrides();
    }

    /** 取当前线程个人配置覆盖的快照（副本，可能为空；供并行子线程重放，见 SubAgentOrchestrator） */
    public Map<String, String> currentUserOverrides() {
        return readSupport.currentUserOverrides();
    }

    /**
     * 取当前线程参数覆盖的快照（副本，可能为空）。
     * <p>用途：把本轮覆盖**显式**交给并行子线程——ThreadLocal 不随任务提交跨线程继承，
     * 池化线程里读到的永远是空覆盖（静默退化为全局配置）。调用方在子线程内 putOverrides(snapshot)
     * 并在 finally 里 clearOverride()（线程复用，必须清）。
     */
    public Map<String, String> currentOverrides() {
        return readSupport.currentOverrides();
    }

    /**
     * 读取配置（显式覆盖 → 个人覆盖 → 缓存 → 默认值）。
     * 敏感项 JWE 密文在此透明解密（见 {@link #isSensitiveKey}）：缓存/DB 存密文，消费方拿明文（无前缀的历史明文原样返回，兼容存量）。
     * <p>
     * <b>个人专属键（schema personalOnly）没有全局层</b>：值引用的是某个用户登记的私有资产
     * （模型），残留的全局行一旦被无个人覆盖的线程读到，就是"管理员的模型被全平台使用"——
     * 这里是隔离的最后一道闸：未装载个人覆盖（或未设置）时一律返回空，各消费方按自身口径降级/回落。
     * <p>
     * 本方法刻意<b>不</b>自己走一遍优先级：链在 {@link #resolveChain} 里只有一份，
     * {@link #resolve} 与设置页的「谁在说话」都从它取，避免「读的是 A 口径、诊断报的是 B 口径」。
     */
    public String get(String key) {
        return resolveChain(key, null);
    }

    /**
     * 一个键此刻由哪一层说话（轻量版：只跑一次优先级链，不做 {@link #resolve} 的 schema 校验）。
     * 供出站地址的可信度判定：平台全局层由部署方配置，个人覆盖层由普通用户填写，二者不可混为一谈。
     */
    public Layer layerOf(String key) {
        Layer[] box = new Layer[1];
        resolveChain(key, box);
        return box[0] == null ? Layer.UNREGISTERED : box[0];
    }

    /** 一个键此刻由哪一层说话（分层可追溯） */
    public enum Layer {
        /** 评估/参数对比用的线程内临时覆盖（最高，跑完即清） */
        EVAL_OVERRIDE,
        /** 成员个人覆盖（schema 标 personal 的键，问答线程装载） */
        USER_OVERRIDE,
        /** 个人专属键（personalOnly）且本人未设置：没有全局层，一律空 */
        PERSONAL_ONLY_UNSET,
        /** 平台配置行（{@code c_ai_config}）——设置页保存的就是这一层 */
        PLATFORM_DB,
        /** 代码默认值（{@link #defaults()}，由 yml/env/AppProperties 派生）：库里没有这一行 */
        CODE_DEFAULT,
        /** 三处都没登记，读到空串 */
        UNREGISTERED
    }

    /**
     * 一个键的解析结果：值、哪一层在说话、以及声明口径（类型/出厂默认/这行值合不合定义）。
     *
     * @param invalid 库里/覆盖层里那行的值不符合字段定义时给原因（null=正常）。保存时走的是同一个
     *                {@code ConfigSchemaService.validate}，所以「界面写着 5 而实际生效 99999」这种
     *                只能来自直接改库或历史迁移的值，在这里当场摊出来而不是静默生效
     */
    public record Resolution(String key, String value, Layer layer, String type,
                             String seed, String invalid) {
    }

    /**
     * 解析一个键并说清是谁在说话（诊断入口，见 {@code GET /api/ai/config/trace}）。
     * <p>热路径别用这个：它每条键都要查 schema 与 validate；读值请走 {@link #get}。
     */
    public Resolution resolve(String key) {
        Layer[] box = new Layer[1];
        String value = resolveChain(key, box);
        var f = schema.field(key);
        String type = f == null ? "" : (f.type() == null ? "" : f.type());
        String seed = defaults().get(key);
        String invalid = invalidStored(key, box, value);
        return new Resolution(key, value, box[0] == null ? Layer.UNREGISTERED : box[0],
                type, seed == null ? "" : seed, invalid);
    }

    /** 库里那行的合法性（null=正常）：敏感项先解密再校验，不能拿 JWE 密文去验数字/枚举。 */
    private String invalidStored(String key, Layer[] box, String resolvedValue) {
        // 只对「这一层的原始那行」判合法性：覆盖层是代码/评估给的临时值，判它没意义。
        // 且只判字段定义里登记过的键——defaults 里刻意不进设置页的内部键（chat.resumeEnabled、
        // sandbox.* 等）没有定义，validate 会一律回「未知配置项」，那是误报不是错位。
        if (box[0] != Layer.PLATFORM_DB || !schema.isEditable(key)){ return null; }
        String stored = cache.get(key);
        if (stored == null || stored.isBlank()){ return null; }
        String plain = isSensitiveKey(key) ? crypto.decrypt(stored) : stored;
        String invalid = schema.validate(key, plain);
        // 敏感项另判双重加密（解出来还是密文）：value 已是解密口径，直接判形态，不再解一次
        return invalid != null ? invalid : doubleWrappedSecret(key, resolvedValue);
    }

    /** 优先级链的唯一实现；{@code out} 非空时顺带把命中的那一层写回去（读值路径传 null，零额外分配） */
    private String resolveChain(String key, Layer[] out) {
        Map<String, String> ov = readSupport.evalOverrides();
        if (ov != null && ov.containsKey(key)) {
            if (out != null){ out[0] = Layer.EVAL_OVERRIDE; }
            return ov.get(key);
        }
        Map<String, String> pv = readSupport.userOverrides();
        if (pv != null) {
            String u = pv.get(key);
            if (u != null && !u.isBlank()) {
                if (out != null){ out[0] = Layer.USER_OVERRIDE; }
                // 个人层敏感键（如 webSearch.apiKey）与平台层同口径：密文入库，读取处透明解密
                return isSensitiveKey(key) ? crypto.decrypt(u) : u;
            }
        }
        if (schema.isPersonalOnly(key)) {
            if (out != null){ out[0] = Layer.PERSONAL_ONLY_UNSET; }
            return "";
        }
        return resolveStored(key, out);
    }

    private String resolveStored(String key, Layer[] out) {
        String v = cache.get(key);
        if (v != null) {
            if (out != null){ out[0] = Layer.PLATFORM_DB; }
        } else {
            v = defaults().getOrDefault(key, "");
            if (out != null){ out[0] = v.isEmpty() ? Layer.UNREGISTERED : Layer.CODE_DEFAULT; }
        }
        return isSensitiveKey(key) ? crypto.decrypt(v) : v;
    }

    public double getDouble(String key) {
        return ConfigReadSupport.getOrDefaultParsed(new ConfigParseRequest<>(
                key, Double::parseDouble, 0.0, this::get, schema, this::defaults));
    }

    public double getDouble(String key, double def) {
        String v = get(key);
        if (v == null || v.isBlank()){ return def; }
        try {
            return Double.parseDouble(v.trim());
        } catch (Exception e) {
            return def;
        }
    }

    public int getInt(String key) {
        return ConfigReadSupport.getOrDefaultParsed(new ConfigParseRequest<>(
                key, Integer::parseInt, 0, this::get, schema, this::defaults));
    }

    public int getInt(String key, int def) {
        String v = get(key);
        if (v == null || v.isBlank()){ return def; }
        try {
            return Integer.parseInt(v.trim());
        } catch (Exception e) {
            return def;
        }
    }

    public long getLong(String key) {
        return ConfigReadSupport.getOrDefaultParsed(new ConfigParseRequest<>(
                key, Long::parseLong, 0L, this::get, schema, this::defaults));
    }

    public long getLong(String key, long def) {
        String v = get(key);
        if (v == null || v.isBlank()){ return def; }
        try {
            return Long.parseLong(v.trim());
        } catch (Exception e) {
            return def;
        }
    }

    /**
     * 读取布尔开关（无显式默认值）。
     * <p>注意：本方法对「既无配置行、也未在 {@link #defaults()} 登记」的键返回 <b>false</b>。
     * 默认应开启的开关请用 {@link #getBoolean(String, boolean)} 显式给出默认值，或在 defaults() 登记；
     * 启动时 {@link #auditDefaultOnSwitches()} 会把漏登记的「默认开」键点名告警。
     */
    public boolean getBoolean(String key) {
        return ConfigReadSupport.getOrDefaultParsed(new ConfigParseRequest<>(
                key, Boolean::parseBoolean, false, this::get, schema, this::defaults));
    }

    /**
     * 读取布尔开关，键缺失/空值/非法时用调用方给的默认值。
     * <p>新增「默认开」的开关一律用本方法（与 {@link #getInt(String, int)} 同模式）：
     * 只靠 {@link #defaults()} 登记也能生效，但登记点离使用点越远越容易漏，形参默认值是就地声明。
     */
    public boolean getBoolean(String key, boolean def) {
        return ConfigReadSupport.getOrDefaultParsed(new ConfigParseRequest<>(
                key, Boolean::parseBoolean, def, this::get, schema, this::defaults));
    }

    /** 保存可编辑项（白名单校验）→ 写 DB + 刷新缓存 */
    public Map<String, String> update(Map<String, Map<String, String>> groups) {
        Map<String, String> updates = new HashMap<>();
        // 不认识项的清单：必须在任何写入之前整笔拒绝，不能丢弃后继续——
        // 否则接口会返回"配置已保存并生效"而库里一个字没改。
        // 个人配置侧（UserConfigService.save）已是拒绝口径，管理端对齐同一行为。
        Set<String> unknownKeys = new LinkedHashSet<>();
        collectUpdates(groups, updates, unknownKeys);
        if (!unknownKeys.isEmpty()) {
            throw new IllegalArgumentException("这些项系统不认，本次未保存任何改动："
                    + String.join("、", unknownKeys)
                    + "（可能是页面版本过旧，或该项已改名/取消）。请刷新设置页后重试");
        }
        // 掩码回写保护：快照对敏感项脱敏为 "****后4位"，仍可能有客户端把掩码原样回传
        // （设置页不回填、留空不提交）；掩码值（**** 开头）一律跳过更新，
        // 避免覆盖库中真实 key（真实 master key 不可能以 **** 开头）
        updates.entrySet().removeIf(kv ->
                isSensitiveKey(kv.getKey()) && kv.getValue() != null && kv.getValue().startsWith("****"));

        validatePersonalOnly(updates);
        validateSchema(updates);
        probeMeilisearch(updates);
        // 值真的变了才通知（前端保存总是提交当前值；不能把「点了一次保存」当成配置变更）
        Set<String> changedKeys = detectChangedKeys(updates);

        // 敏感 key RSA 加密入库：明文→密文（已加密值原样保留；空值不加密直接存空）
        encryptSensitiveValues(updates);
        persistUpdates(updates);
        // 引擎切换检测：仅当 keyword.engine 值真正变化（如 mysql→meilisearch）才全量重建。
        // 必须在刷新缓存前取旧值——前端保存总是提交当前 engine 值，若无条件重建，
        // 每次"改任意配置保存"都会误触发全量灌库（资源浪费 + 日志误导）
        boolean engineSwitchedToMeili = detectEngineSwitch(updates);
        // 刷新缓存
        refreshCacheAndNotify(updates, changedKeys);
        // 自动全量重建（仅真实切换 mysql→meilisearch 时；reindexAll 内部有防重入与可用性检查）
        if (engineSwitchedToMeili) {
            reindexIfSwitched();
        }
        return updates;
    }

    private void collectUpdates(Map<String, Map<String, String>> groups, Map<String, String> updates,
                                Set<String> unknownKeys) {
        if (groups != null) {
            for (var g : groups.entrySet()) {
                String prefix = g.getKey() + ".";
                for (var kv : g.getValue().entrySet()) {
                    String fullKey = prefix + kv.getKey();
                    if (schema.isEditable(fullKey)) {
                        updates.put(fullKey, kv.getValue() == null ? "" : kv.getValue().trim());
                    } else {
                        unknownKeys.add(fullKey);
                    }
                }
            }
        }
    }

    private void validatePersonalOnly(Map<String, String> updates) {
        // 个人专属键（模型引用，schema personalOnly）拒绝管理端写入：这类值的归属人是单个用户，
        // 放进全局槽位就是把"某人的模型"用成全平台默认（隔离原则）。设置页已不下发这些字段，
        // 这里拦住构造请求；请到「个人设置」配置（模型引用只允许归属于操作者本人）
        for (String k : updates.keySet()) {
            if (schema.isPersonalOnly(k)) {
                throw new IllegalArgumentException("「" + schema.helpOrDefault(k, k)
                        + "」已调整为个人设置项（模型归属登记人本人），请在「个人设置」中配置");
            }
        }
    }

    private void validateSchema(Map<String, String> updates) {
        // ---------- schema 驱动校验（类型 / 范围 / 枚举 / 布尔）----------
        // 规则全部来自 classpath:config-schema.json（与下发前端渲染的是同一份定义）。
        // 窗口与输出的跨字段一致性归模型管理登记时校验（窗口已无全局兜底）。
        for (var kv : updates.entrySet()) {
            String err = schema.validate(kv.getKey(), kv.getValue());
            if (err != null){ throw new IllegalArgumentException(err); }
        }
    }

    private void probeMeilisearch(Map<String, String> updates) {
        // 切换到 meilisearch：保存前强制探测服务可用性，不可用则阻止保存（避免切到不可用的空索引）。
        // 这是"服务可达性"而不是"取值合法性"，故留在代码里而不进 schema。
        // 探测必须用**本次提交的值**（updates 里的新地址/新 Key），不能用 checkAvailable() 读已保存的旧值：
        // 「改地址 + 切引擎」常在同一次保存里完成（地址与 Key 只有选中 meilisearch 后才可见，用户是
        // 填好地址后一起保存的），拿旧值探测等于用上一次的服务地址去验这一次的新地址——首次配置
        // 必然被误判为不可用而拒绝保存，用户陷入死锁。updates 未带的键才回落已保存配置。
        String engine = updates.get("keyword.engine");
        if (engine != null && "meilisearch".equalsIgnoreCase(engine.trim())) {
            boolean ok = keywordIndexService.checkAvailable(updates.get("keyword.baseUrl"),
                    updates.get("keyword.apiKey"));
            if (!ok) {
                String url = updates.getOrDefault("keyword.baseUrl", keywordIndexService.debugUnavailableReason());
                throw new IllegalArgumentException("Meilisearch 服务不可用（"
                        + (url == null || url.isBlank() ? "探测失败" : "地址 " + url + " 探测失败")
                        + "），请先启动 Meilisearch（docker compose 或本地）再切换");
            }
        }
    }

    private Set<String> detectChangedKeys(Map<String, String> updates) {
        // 值真的变了才通知（前端保存总是提交当前值；不能把「点了一次保存」当成配置变更）
        Set<String> changedKeys = new LinkedHashSet<>();
        for (String key : updates.keySet()) {
            if (!java.util.Objects.equals(get(key), updates.get(key))){ changedKeys.add(key); }
        }
        return changedKeys;
    }

    private void encryptSensitiveValues(Map<String, String> updates) {
        // 敏感 key RSA 加密入库：明文→密文（已加密值原样保留；空值不加密直接存空）
        for (var kv : updates.entrySet()) {
            String v = kv.getValue();
            if (isSensitiveKey(kv.getKey()) && v != null && !v.isBlank() && !crypto.isEncrypted(v)) {
                kv.setValue(crypto.encrypt(v));
            }
        }
    }

    private void persistUpdates(Map<String, String> updates) {
        if (updates.isEmpty()) {
            return;
        }
        // 多键写库同一事务（ConfigStore.saveAll 上 @Transactional）：中途失败不留半成品；缓存与广播等提交后再动
        store.saveAll(updates, schema::help);
    }

    private boolean detectEngineSwitch(Map<String, String> updates) {
        if (updates.containsKey("keyword.engine") && "meilisearch".equalsIgnoreCase(updates.get("keyword.engine"))) {
            String oldEngine = get("keyword.engine"); // 刷新前 cache 仍是旧值
            return oldEngine == null || !"meilisearch".equalsIgnoreCase(oldEngine);
        }
        return false;
    }

    private void refreshCacheAndNotify(Map<String, String> updates, Set<String> changedKeys) {
        Map<String, String> newCache = new HashMap<>(cache);
        newCache.putAll(updates);
        cache = newCache;
        syncProperties();
        log.info("模型配置已更新: {}", updates.keySet());
        redisSync.notifyChanged(changedKeys);
        // 广播其他实例刷新（多副本部署配置同步）
        redisSync.publish();
    }

    private void reindexIfSwitched() {
        try {
            keywordIndexService.reindexAll();
            log.info("[Config] 关键词引擎已切换至 Meilisearch，自动触发索引全量重建");
        } catch (Exception e) {
            log.warn("[Config] 自动触发索引重建失败（可稍后手动调 /api/ai/search-index/reindex）: {}", e.getMessage());
        }
    }

    /**
     * 将指定分组恢复为出厂默认值（defaults() 值写库 + 刷新缓存 + Redis 广播）。
     * <ul>
     *   <li>白名单分组与 snapshot 对齐，但<b>排除 embedding</b>：向量模型恢复会触发全量重嵌入，
     *       必须走设置页正常流程（探测→确认）；</li>
     *   <li><b>跳过敏感项</b>（*.apiKey / *.clientSecret）：密钥以 RSA 加密存于 DB，恢复默认不得清空用户已配置的密钥
     *       （env 回退值可能为空导致模型不可用）；</li>
     *   <li>keyword.engine 不触发索引联动（恢复 mysql 后关键词走 MySQL LIKE，Meili 索引可留待后续重建）。</li>
     * </ul>
     *
     * @param groups 待恢复分组：优先按 schema 面板 key 解析（goal/tool/sandbox 等面板）；
     *               不命中面板时回退 backendKey 首段前缀语义（parse/rerank/keyword 这类分组名）
     * @return 实际恢复的键值
     */
    public Map<String, String> resetDefaults(Collection<String> groups) {
        Set<String> targetKeys = new HashSet<>();
        Set<String> targetPrefixes = new HashSet<>();
        Set<String> targets = new HashSet<>();
        resolveResetTargets(groups, targetKeys, targetPrefixes, targets);
        Map<String, String> defs = defaults();
        Map<String, String> reset = new LinkedHashMap<>();
        collectResetEntries(defs, targetKeys, targetPrefixes, reset);
        Set<String> changedKeys = new LinkedHashSet<>();
        for (var e : reset.entrySet()) {
            if (!java.util.Objects.equals(get(e.getKey()), e.getValue())){ changedKeys.add(e.getKey()); }
        }
        Map<String, String> next = new HashMap<>(cache);
        next.putAll(reset);
        cache = next;
        syncProperties();
        redisSync.notifyChanged(changedKeys);
        redisSync.publish();
        log.info("[Config] 分组恢复默认完成: {}（{} 项）", targets, reset.size());
        return reset;
    }

    private void resolveResetTargets(Collection<String> groups, Set<String> targetKeys,
                                     Set<String> targetPrefixes, Set<String> targets) {
        Set<String> panelKeys = schema.panelKeys();
        Set<String> legacyPrefixes = new HashSet<>(List.of(
                "chat", "chunk", "parse", "upload", "retrieval",
                "keyword", "context", "ratelimit"));
        for (String g : groups) {
            if (g == null || g.isBlank()) {
                throw new IllegalArgumentException("请至少指定一个分组");
            }
            if (panelKeys.contains(g)) {
                targetKeys.addAll(schema.keysOfPanel(g));
            } else if (legacyPrefixes.contains(g)) {
                targetPrefixes.add(g);
            } else {
                throw new IllegalArgumentException("不支持恢复默认的分组: " + g);
            }
            targets.add(g);
        }
        if (targets.isEmpty()) {
            throw new IllegalArgumentException("请至少指定一个分组");
        }
    }

    private void collectResetEntries(Map<String, String> defs, Set<String> targetKeys,
                                     Set<String> targetPrefixes, Map<String, String> reset) {
        for (var e : defs.entrySet()) {
            String k = e.getKey();
            if (!matchesResetTarget(k, targetKeys, targetPrefixes)){ continue; }
            if (isSensitiveKey(k) // 密钥不随"恢复默认"清空；个人专属键无全局槽位
                || schema.isPersonalOnly(k)){ continue; }
            String v = e.getValue();
            try {
                store.save(k, v, schema.helpOrDefault(k, "只读配置"));
            } catch (Exception ex) {
                log.warn("[Config] 恢复默认写库失败 {}: {}", k, ex.getMessage());
                continue;
            }
            reset.put(k, v);
        }
    }

    private static boolean matchesResetTarget(String k, Set<String> targetKeys, Set<String> targetPrefixes) {
        int dot = k.indexOf('.');
        return targetKeys.contains(k) || (dot > 0 && targetPrefixes.contains(k.substring(0, dot)));
    }

    /**
     * 系统内部回写（不经字段定义白名单）：供运行流程记录"既成事实"型配置，
     * 当前唯一用途是评估体检报告写 eval.lastReport（看板红绿灯读取）。
     * 与 update() 的区别：不做业务校验、不加密、不触发重嵌入/重建索引等联动，
     * 只落库 + 刷新本地缓存 + 广播其他副本。失败仅告警（记录性数据，不阻断主流程）。
     */
    public void putInternal(String key, String value) {
        try {
            String old = get(key);
            store.save(key, value, "只读配置");
            Map<String, String> newCache = new HashMap<>(cache);
            newCache.put(key, value);
            cache = newCache;
            syncProperties();
            if (!java.util.Objects.equals(old, value)) {
                redisSync.notifyChanged(Set.of(key));
            }
            redisSync.publish();
            log.info("[Config] 系统内部记录已更新: {}={}", key, value);
        } catch (Exception e) {
            log.warn("[Config] 系统内部记录写入失败: {}={} error={}", key, value, e.getMessage());
        }
    }

    /** 全量配置（供配置界面展示；敏感项脱敏） */
    public Map<String, Object> snapshot() {
        return ConfigSnapshotAssembler.assemble(defaults(), schema, this::resolve, ConfigService::isSensitiveKey);
    }
}
