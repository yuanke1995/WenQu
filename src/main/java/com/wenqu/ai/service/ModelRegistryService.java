package com.wenqu.ai.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.mapper.ModelInfoMapper;
import com.wenqu.ai.mapper.ProviderMapper;
import com.wenqu.ai.model.ModelInfo;
import com.wenqu.ai.model.Provider;
import com.wenqu.ai.util.RequestUser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPubSub;

import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 模型供应商注册中心：供应商（OpenAI 兼容网关档案）+ 模型库（按类型分类登记）的统一管理入口。
 * <p>
 * <h3>模型引用格式</h3>
 * 所有存模型的位置（agent.model / 用户偏好 / 会话覆盖 / KB 绑定等）统一用 {@code {providerId}/{modelId}}
 * 引用格式；解析时按第一段 providerId 查本表得到网关（baseUrl/apiKey/路径），第二段起为原样模型名
 * （兼容 OpenRouter 等模型名自带斜杠的网关）。<b>无兜底</b>：引用解析不出（providerId 不存在或非引用
 * 格式）一律返回 null，由调用方 fail-loud 引导配置——没有全局 chat.* / embedding.* 网关兜底，
 * 知识库必须绑定可解析的供应商引用，遗留裸模型名需在知识库管理中重新绑定。
 * <p>
 * <h3>路由与缓存</h3>
 * {@link #chatRoute} / {@link #embeddingRoute} / {@link #visionRoute} / {@link #rerankRoute} 返回
 * {@link ModelRoute}（含解密后的网关信息），供 DynamicOpenAiChatModel / DynamicEmbeddingModel /
 * VisionService / RerankService 构建客户端；内存缓存 + Redis 广播失效（多实例同步，模式同 ConfigService）。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class ModelRegistryService {

    /** 供应商/模型变更广播 channel（多实例同步：任意实例变更 → 其他实例重载缓存） */
    public static final String PROVIDER_CHANNEL = "ai:provider:changed";

    /**
     * 上下文预算安全系数（平台固定策略，不再作为设置页配置项）：
     * 预算 = 窗口 × 0.7 − 最大输出。窗口/最大输出都按模型在「模型管理」声明（对话类窗口必填），
     * 系数全局统一——按模型各自配置只会让容量口径更乱，没有按模型差异化的需求。
     */
    public static final double CONTEXT_SAFETY_FACTOR = 0.7;

    public static final String TYPE_CHAT = "chat";
    public static final String TYPE_VISION = "vision";
    /** OCR 专用（文档解析/扫描件逐页识别，如 PaddleOCR-VL、DeepSeek-OCR）：只产出带版面标记的解析文本，
     *  不能用于聊天图片理解（输出 LOC 坐标标记+版面文本，注入对话上下文会产生乱码回答） */
    public static final String TYPE_OCR = "ocr";
    public static final String TYPE_EMBEDDING = "embedding";
    public static final String TYPE_RERANK = "rerank";
    public static final String TYPE_AUDIO = "audio";
    public static final String TYPE_OMNI = "omni";
    public static final String TYPE_OTHER = "other";
    /** 合法类型集：LinkedHashSet 而非 List.of/Set.of——saveModels 对缺失字段做 contains(null) 探测，
     *  不可变集合一律抛 NPE，这里必须容忍 null（返回 false 落默认 chat） */
    public static final Set<String> TYPES = Collections.unmodifiableSet(new LinkedHashSet<>(
            List.of(TYPE_CHAT, TYPE_VISION, TYPE_OCR, TYPE_EMBEDDING, TYPE_RERANK,
                    TYPE_AUDIO, TYPE_OMNI, TYPE_OTHER)));

    private final ProviderMapper providerMapper;
    private final ModelInfoMapper modelMapper;
    private final com.wenqu.ai.mapper.AgentMapper agentMapper;
    private final ConfigService configService;
    private final ConfigCryptoService crypto;
    private final StringRedisTemplate redisTemplate;
    private final RedisProperties redisProperties;
    /** 思考档位与推理参数的映射表（纯查表，无状态） */
    private final ModelReasoningCatalog reasoningCatalog = new ModelReasoningCatalog();

    private volatile Snapshot snap = Snapshot.of(List.of(), List.of());

    /**
     * 注册中心内存快照：列表与查询索引一次构建、单次 volatile 发布——读方拿到的是同版本数据，
     * 不会出现「列表已换、索引未换」的撕裂读。索引让路由解析与能力判定都走 O(1) 查询，
     * 不必每次线性扫全平台登记。
     */
    private record Snapshot(List<Provider> providers,
                            List<ModelInfo> models,
                            Map<String, Provider> providerIndex,
                            Map<String, ModelInfo> modelIndex,
                            Map<String, List<ModelInfo>> modelsByProvider) {

        static Snapshot of(List<Provider> ps, List<ModelInfo> ms) {
            Map<String, Provider> byId = new HashMap<>(Math.max(16, ps.size() * 2));
            for (Provider p : ps) byId.put(p.getId(), p);
            Map<String, ModelInfo> byRef = new HashMap<>(Math.max(16, ms.size() * 2));
            Map<String, List<ModelInfo>> byProvider = new HashMap<>();
            for (ModelInfo m : ms) {
                byRef.put(m.getProviderId() + "/" + m.getModelId(), m);
                byProvider.computeIfAbsent(m.getProviderId(), k -> new ArrayList<>()).add(m);
            }
            return new Snapshot(List.copyOf(ps), List.copyOf(ms), byId, byRef, byProvider);
        }

        /** 某供应商下的模型登记（保持读入时的相对顺序；无登记返回空列表） */
        List<ModelInfo> modelsOf(String providerId) {
            return modelsByProvider.getOrDefault(providerId, List.of());
        }
    }

    public ModelRegistryService(ProviderMapper providerMapper, ModelInfoMapper modelMapper,
                                com.wenqu.ai.mapper.AgentMapper agentMapper,
                                ConfigService configService, ConfigCryptoService crypto,
                                StringRedisTemplate redisTemplate, RedisProperties redisProperties) {
        this.providerMapper = providerMapper;
        this.modelMapper = modelMapper;
        this.agentMapper = agentMapper;
        this.configService = configService;
        this.crypto = crypto;
        this.redisTemplate = redisTemplate;
        this.redisProperties = redisProperties;
    }

    @PostConstruct
    public void init() {
        reload();
        startRedisSync();
        log.info("[Provider] 供应商注册中心加载完成: {} 个供应商, {} 个模型",
                snap.providers().size(), snap.models().size());
    }

    /**
     * 启动完成后的兜底重载：@PostConstruct 早于所有 ApplicationRunner，而 SchemaMigrator 要到
     * runner 阶段才补列/删列——首启带新列的版本时，上面那次 selectList 会撞 Unknown column 把快照
     * 留成空的。ApplicationReadyEvent 在所有 runner 之后触发，此时列已补齐，重读一遍即自愈。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void reloadAfterStartup() {
        reload();
        log.info("[Provider] 启动完成后重载注册中心: {} 个供应商, {} 个模型",
                snap.providers().size(), snap.models().size());
    }


    /** 全量重读供应商与模型库并重建索引（本地变更 / Redis 订阅通知时调用） */
    public void reload() {
        try {
            List<Provider> ps = providerMapper.selectList(new LambdaQueryWrapper<Provider>());
            List<ModelInfo> ms = modelMapper.selectList(new LambdaQueryWrapper<ModelInfo>());
            snap = Snapshot.of(ps, ms);
        } catch (Exception e) {
            log.warn("[Provider] 供应商缓存重载失败: {}", e.getMessage());
        }
    }

    /**
     * 外部服务直接写回供应商行（核验字段等）后的缓存刷新口。
     * 列表读的是内存快照，不刷新核验结果就永远看不见新值；广播让其他实例同步跟上。
     */
    public void refreshProviderCache() {
        reloadAndBroadcast();
    }

    /** 请求者可见的供应商行（归属过滤后；核验与矩阵等旁路服务复用同一判据，不各抄一份） */
    public List<Provider> visibleProviders(String uid, String role) {
        List<Provider> out = new ArrayList<>();
        for (Provider p : snap.providers()) {
            if (canUse(p, uid, role)) out.add(p);
        }
        return out;
    }

    /** 某供应商下的模型登记行（快照内对象；调用方只读） */
    public List<ModelInfo> modelsOf(String providerId) {
        return snap.modelsOf(providerId);
    }

    /** 全量供应商行（费用/矩阵等旁路服务构建单价映射用；旁路服务自己按归属过滤展示） */
    public List<Provider> allProvidersForUsage() {
        return snap.providers();
    }

    /** 多实例同步：daemon 线程订阅变更广播（模式同 ConfigService），Redis 不可用仅告警 */
    private void startRedisSync() {
        Thread t = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try (Jedis jedis = new Jedis(redisProperties.getHost(), redisProperties.getPort(), 5000)) {
                    if (redisProperties.getPassword() != null && !redisProperties.getPassword().isBlank()) {
                        jedis.auth(redisProperties.getPassword());
                    }
                    jedis.subscribe(new JedisPubSub() {
                        @Override
                        public void onMessage(String channel, String message) {
                            reload();
                        }
                    }, PROVIDER_CHANNEL);
                } catch (Exception e) {
                    log.warn("[Provider] Redis 同步订阅中断，5s 后重连: {}", e.getMessage());
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }, "provider-redis-sync");
        t.setDaemon(true);
        t.start();
    }

    /** 本地变更后：重载缓存 + 广播其他实例（Redis 异常不影响保存结果） */
    private void changed() {
        // 事务未提交就刷新/广播 = 把旧数据当新数据装进缓存：本实例订阅自己那条广播后另开连接重读，
        // 读不到未提交的插入，快照会被打回保存前的样子。事务里改挂到提交之后。
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            reloadAndBroadcast();
                        }
                    });
            return;
        }
        reloadAndBroadcast();
    }

    private void reloadAndBroadcast() {
        reload();
        try {
            redisTemplate.convertAndSend(PROVIDER_CHANNEL, "changed");
        } catch (Exception e) {
            log.debug("[Provider] 变更广播失败: {}", e.getMessage());
        }
    }

    // ==================== 引用格式与路由解析 ====================

    /**
     * 按引用格式解析网关路由：{@code {providerId}/{modelId}}（按第一个斜杠切分，模型名可自带斜杠）。
     * 非引用格式 / providerId 不存在 → null（调用方 fail-loud，不回落全局网关）。
     */
    public ModelRoute resolveReference(String value) {
        if (value == null) return null;
        String v = value.trim();
        int i = v.indexOf('/');
        if (i <= 0 || i == v.length() - 1) return null;
        Provider p = providerById(v.substring(0, i));
        if (p == null) return null;
        String modelId = v.substring(i + 1);
        String display = displayNameOf(p, modelId);
        return new ModelRoute(p.getId(), p.getBaseUrl(), crypto.decrypt(p.getApiKey()),
                p.getCompletionsPath(), p.getEmbeddingsPath(), modelId, display);
    }

    /**
     * 聊天模型路由：仅按引用解析（会话覆盖 / 个人默认均为 {@code {providerId}/{modelId}} 格式）。
     * 值为空 / 非引用 / 供应商不存在 → null，由调用方 fail-loud 引导配置
     * （没有全局 chat.* 网关兜底，遗留裸模型名无可用网关）。
     */
    public ModelRoute chatRoute(String modelValue) {
        return resolveReference(modelValue);
    }

    /**
     * 按引用 {@code {providerId}/{modelId}} 取模型登记行（含窗口/最大输出声明）。
     * 非引用格式 / 未登记 → null（调用方回落全局配置）。
     */
    public ModelInfo modelInfoOf(String reference) {
        if (reference == null) return null;
        String v = reference.trim();
        int i = v.indexOf('/');
        if (i <= 0 || i == v.length() - 1) return null;
        // 按第一个斜杠校验切分后，原串即索引键（providerId 无斜杠，模型名可自带斜杠）
        return snap.modelIndex().get(v);
    }

    /*     * 重排路由：只认本轮库级收敛写入线程覆盖的 rerank.model（知识库按命中库收敛，见
     *  KbRetrievalParamService.rerankConfFor）。平台默认（rerank.platformRef）、个人默认
     *  （rerank.model personalOnly）与 rerank.baseUrl 直连回落均已退役（2026-11-14）：
     *  重排模型唯一来源 = 知识库绑定 → 供应商网关，没绑定的轮次返回 null（重排不可用，
     *  检索退化到融合分门 minFusionScore）。 */
    public ModelRoute rerankRoute() {
        return resolveReference(nz(configService.get("rerank.model")));
    }

    /**
     * 模型路由（值对象）：providerId=null 表示遗留全局网关；apiKey 已解密（日志勿明文打印）。
     * 指纹方法用归一化后的网关信息（复用 DynamicOpenAiChatModel.normalize），等值即同一客户端。
     */
    public record ModelRoute(String providerId, String baseUrl, String apiKey,
                             String completionsPath, String embeddingsPath,
                             String modelId, String displayName) {

        /** 聊天客户端指纹：baseUrl|completionsPath|apiKey */
        public String chatFingerprint() {
            String[] np = DynamicOpenAiChatModel.normalize(baseUrl, completionsPath,
                    DynamicOpenAiChatModel.DEFAULT_COMPLETIONS_PATH, "/chat/completions");
            return np[0] + "|" + np[1] + "|" + s(apiKey);
        }

        /** 向量客户端指纹：baseUrl|embeddingsPath|model|apiKey */
        public String embeddingFingerprint() {
            String[] np = DynamicOpenAiChatModel.normalize(baseUrl, embeddingsPath,
                    DynamicEmbeddingModel.DEFAULT_EMBEDDINGS_PATH, "/embeddings");
            return np[0] + "|" + np[1] + "|" + s(modelId) + "|" + s(apiKey);
        }

        private static String s(String v) {
            return v == null ? "" : v;
        }
    }

    // ==================== 查询 ====================

    public Provider providerById(String id) {
        if (id == null || id.isBlank()) return null;
        return snap.providerIndex().get(id);
    }

    /** 已存供应商的解密后 apiKey（供连通性测试等需要真实 Key 的场景；供应商不存在返回 null） */
    public String decryptedApiKey(String providerId) {
        Provider p = providerMapper.selectById(providerId);
        return p == null ? null : crypto.decrypt(p.getApiKey());
    }

    // ==================== 归属（谁建归谁）与可用性 ====================

    /**
     * 该供应商是否对请求者可见可用：仅归属人本人（数据按 userId 隔离，任何角色都没有全量运维视角；
     * 管理员建的供应商也归管理员本人）。
     */
    public boolean canUse(Provider p, String uid, String role) {
        if (p == null) return false;
        return uid != null && !uid.isBlank() && uid.equals(p.getOwnerUid());
    }

    /** 该供应商是否对请求者可管理（改 / 删 / 启停 / 登记模型）：仅归属人本人 */
    public boolean canManage(Provider p, String uid, String role) {
        if (p == null) return false;
        return uid != null && !uid.isBlank() && uid.equals(p.getOwnerUid());
    }

    /**
     * 校验模型引用对请求者可用。**引用进入系统的三个入口统一走这里**：聊天请求 model、
     * 个人默认模型、知识库向量模型。
     * <p>
     * 只判定「引用命中他人登记的个人级供应商」这一种情形：非引用格式（遗留裸模型名）与
     * 不存在的引用不在此处理——由调用方原有的存在性 / 类型校验负责，免得改变既有报错口径。
     * 命中时 fail-loud：不静默回落全局网关，否则会拿平台 Key 去跑别人的模型名。
     *
     * @param uid  请求者 uid（可为空=未知身份，此时个人级一律不可用）
     * @param role 请求者角色编码
     */
    public void assertUsable(String value, String uid, String role) {
        ModelRoute r = resolveReference(value);
        if (r == null) return;
        Provider p = providerById(r.providerId());
        if (p != null && !canUse(p, uid, role)) {
            throw new com.wenqu.ai.common.BizException("模型「" + r.displayName()
                    + "」属于他人登记的个人供应商，你无法使用；请在模型选择器里选自己可用的模型");
        }
    }

    /**
     * 引用不可用的原因（界面按此出文案，不再各拼一遍）。
     * <p>为什么要有这一份：`resolveReference` 只看供应商行在不在册，`assertUsable` 只判归属，
     * 「停用供应商」「从模型库删掉这个模型」在问答链上都不构成失效——会话覆盖/个人默认里已存的引用串
     * 会照样发请求，用户读到的是上游 401 而不是「你选的模型已经不能用了」。
     */
    public static final String ISSUE_NOT_CONFIGURED = "notConfigured";
    public static final String ISSUE_PROVIDER_GONE = "providerGone";
    public static final String ISSUE_PROVIDER_OFF = "providerOff";
    public static final String ISSUE_MODEL_GONE = "modelGone";
    public static final String ISSUE_MODEL_OFF = "modelOff";
    public static final String ISSUE_NOT_YOURS = "notYours";

    /**
     * @param usable 现在还能不能用
     * @param issue  不可用原因（{@code ISSUE_*}；可用时为 null）
     * @param label  展示名（供应商模型库里登记的友好名，查不到退回引用里的模型名）
     */
    public record Usability(boolean usable, String issue, String label) {
    }

    /**
     * 一个模型引用此刻对请求者是否真的可用。选择器清单（{@link #available}）里查不到这个引用
     * 与这里判为不可用是同一件事，两种问法共用这一处判据。
     * <p>非引用格式的遗留裸模型名判为可用：它不带供应商，无从判停用/删除，改变它的口径会打断既有手填配置。
     */
    public Usability referenceUsability(String value, String uid, String role) {
        return referenceUsability(value, uid, role, true);
    }

    /**
     * @param checkOwnership 是否判「这个供应商是不是你的」。游客对话用的是分享主登记的模型，
     *                       按访客身份判必然判成「不属于你」，那一路上要关掉这一条。
     */
    public Usability referenceUsability(String value, String uid, String role, boolean checkOwnership) {
        if (value == null || value.isBlank()) return new Usability(false, ISSUE_NOT_CONFIGURED, "");
        String v = value.trim();
        int slash = v.indexOf('/');
        if (slash <= 0) return new Usability(true, null, v);
        if (slash == v.length() - 1) return new Usability(false, ISSUE_MODEL_GONE, v.substring(0, slash));
        Provider p = providerById(v.substring(0, slash));
        String modelId = v.substring(slash + 1);
        if (p == null) return new Usability(false, ISSUE_PROVIDER_GONE, modelId);
        String label = displayNameOf(p, modelId);
        if (checkOwnership && !canUse(p, uid, role)) return new Usability(false, ISSUE_NOT_YOURS, label);
        if (Integer.valueOf(0).equals(p.getEnabled())) return new Usability(false, ISSUE_PROVIDER_OFF, label);
        ModelInfo mi = snap.modelIndex().get(p.getId() + "/" + modelId);
        if (mi == null) return new Usability(false, ISSUE_MODEL_GONE, label);
        if (Integer.valueOf(0).equals(mi.getEnabled())) return new Usability(false, ISSUE_MODEL_OFF, label);
        return new Usability(true, null, label);
    }

    /**
     * 不可用原因的一句话文案（可用时返回空串）。拼在模型名后面要读得通：
     * 「deepseek-v4-pro」所在的供应商已停用。措辞只讲用户看得见的结果，不写引用/路由这些内部名词。
     */
    public String issueText(String issue) {
        if (issue == null) return "";
        return switch (issue) {
            case ISSUE_PROVIDER_GONE -> "已经不存在了";
            case ISSUE_PROVIDER_OFF -> "所在的供应商已停用";
            case ISSUE_MODEL_GONE -> "已经被移出模型列表";
            case ISSUE_MODEL_OFF -> "已停用";
            case ISSUE_NOT_YOURS -> "不是你登记的模型，你不能用";
            case ISSUE_NOT_CONFIGURED -> "还没有选择模型";
            default -> "现在不能用";
        };
    }

    /** 「这个模型为什么不能用」的一句话（可用时空串）。 */
    public String issueMessage(Usability u) {
        if (u == null || u.usable()) return "";
        String text = issueText(u.issue());
        return u.label() == null || u.label().isBlank() ? text : "「" + u.label() + "」" + text;
    }

    /** 上面两条的合用形态：给出「能不能用 + 该对用户说什么」。不可用时文案自带展示名。 */
    public String issueMessage(String value, String uid, String role) {
        return issueMessage(referenceUsability(value, uid, role));
    }

    private String displayNameOf(Provider p, String modelId) {
        ModelInfo m = snap.modelIndex().get(p.getId() + "/" + modelId);
        return m != null && m.getDisplayName() != null && !m.getDisplayName().isBlank()
                ? m.getDisplayName() : modelId;
    }

    /** 引用对应模型的登记类型（chat/vision/embedding/rerank/other；非引用或未登记返回 null） */
    public String referenceType(String value) {
        ModelRoute r = resolveReference(value);
        if (r == null) return null;
        ModelInfo mi = snap.modelIndex().get(r.providerId() + "/" + r.modelId());
        return mi == null ? null : mi.getModelType();
    }

    /**
     * 模型图片理解能力（三态判定）：显式登记（vision_capable=1/0）优先；
     * 未登记按类型（vision/omni 恒支持）与模型名启发式（{@link #guessVisionCapable}）——
     * 2024 后「聊天+视觉」一体是主流登记形态，单值 modelType 表达不了，靠能力位补齐。
     * 仅对话类类型（chat/vision/omni）可具备该能力：向量/重排/OCR 等即使误标也不放行，
     * 防止误标模型混进视觉下拉。
     */
    public boolean visionCapable(ModelInfo mi) {
        String t = mi.getModelType();
        if (!TYPE_CHAT.equals(t) && !TYPE_VISION.equals(t) && !TYPE_OMNI.equals(t)) return false;
        if (mi.getVisionCapable() != null) return mi.getVisionCapable() == 1;
        return TYPE_VISION.equals(t) || TYPE_OMNI.equals(t) || guessVisionCapable(mi.getModelId());
    }

    /**
     * 工具调用（Function Calling）能力判定（三态）：显式登记优先；未登记按类型
     * （chat/omni 主流模型普遍支持 → 默认可用，向量/重排/视觉/OCR 无工具语义 → 不放行）。
     * <p>不支持和未知走同一条保守路径：本轮不下发 tools（部分网关收到 tools 会直接 400），
     * 并向用户登记可见提示，不静默降级。
     */
    public boolean toolCapable(ModelInfo mi) {
        String t = mi.getModelType();
        if (!TYPE_CHAT.equals(t) && !TYPE_OMNI.equals(t)) return false;
        if (mi.getToolCapable() != null) return mi.getToolCapable() == 1;
        return true;
    }

    /** 按模型引用判定工具调用能力（引用无法解析→false：宁可不下发 tools，也不让网关 400） */
    public boolean toolCapableOf(String ref) {
        ModelInfo mi = modelInfoOf(ref);
        return mi != null && toolCapable(mi);
    }

    /**
     * 思考强度档位集合（该模型登记支持的强度，逗号分隔解析）。
     * 合法值 {@link #REASONING_LEVEL_LIST}；未登记/非法值一律视为空=只支持思考开关。
     */
    public List<String> reasoningLevelsOf(ModelInfo mi) {
        if (mi == null || mi.getReasoningLevels() == null || mi.getReasoningLevels().isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(4);
        for (String s : mi.getReasoningLevels().split(",")) {
            String v = s.trim().toLowerCase();
            if (REASONING_LEVEL_LIST.contains(v) && !out.contains(v)) out.add(v);
        }
        return out;
    }

    /** 按模型引用取支持档位（引用无法解析→空） */
    public List<String> reasoningLevelsOf(String ref) {
        return reasoningLevelsOf(modelInfoOf(ref));
    }

    /**
     * 思考强度默认值：模型登记的默认档位（须在其支持档位内，否则忽略——防止手改库配出自相矛盾的档位）；
     * 未登记 → 请求层不强指定，由网关默认决定（返回 null）。
     */
    public String defaultReasoningLevelOf(String ref) {
        ModelInfo mi = modelInfoOf(ref);
        if (mi == null) return null;
        String v = mi.getDefaultReasoningLevel();
        if (v == null || v.isBlank()) return null;
        v = v.trim().toLowerCase();
        return reasoningLevelsOf(mi).contains(v) ? v : null;
    }

    /**
     * 引用类型匹配（口径放宽）：期望 chat 时 omni 一并放行（全模态本质是对话模型，
     * 可对话只是还带视觉/音频，与 WorkflowEngine 的 chat 闸门同口径）；
     * 期望 vision 时，vision/omni 类型或具备图片理解能力（visionCapable，含自动判定）的模型均通过；
     * 其余期望类型维持严格相等——向量/重排/OCR 是能力性类型，混用会在运行时静默失效，不能放宽。
     * 类型未登记（actual=null）照旧放行（遗留手填名兼容，与原口径一致）。
     */
    public boolean referenceMatchesType(String value, String expected) {
        String actual = referenceType(value);
        if (actual == null || expected == null || expected.equals(actual)) return true;
        if (TYPE_OMNI.equals(actual)
                && (TYPE_CHAT.equals(expected) || TYPE_VISION.equals(expected))) return true;
        if (!TYPE_VISION.equals(expected)) return false;
        ModelRoute r = resolveReference(value);
        if (r == null) return false;
        ModelInfo mi = snap.modelIndex().get(r.providerId() + "/" + r.modelId());
        return mi != null && visionCapable(mi);
    }

    /**
     * 按模型引用判定图片理解能力（聊天直读图片链路的开关依据）：
     * 引用无法解析（遗留手填名）→ false，维持独立视觉模型描述链路，不赌。
     */
    public boolean visionCapableOf(String ref) {
        ModelRoute r = resolveReference(ref);
        if (r == null) return false;
        ModelInfo mi = snap.modelIndex().get(r.providerId() + "/" + r.modelId());
        return mi != null && visionCapable(mi);
    }

    /**
     * 供应商列表（管理界面；apiKey 脱敏为 ****后4位）。
     * 按归属过滤：仅见自己登记的（数据按 userId 隔离）。每行附 manageable，
     * 供前端决定是否给出编辑、删除、启停、模型登记入口。
     */
    public List<Map<String, Object>> listProviders(String uid, String role) {
        List<Provider> ps = new ArrayList<>();
        for (Provider p : snap.providers()) {
            if (canUse(p, uid, role)) ps.add(p);
        }
        ps.sort(ModelViews.providerOrder());
        List<Map<String, Object>> result = new ArrayList<>(ps.size());
        for (Provider p : ps) result.add(ModelViews.providerRow(p, role, providerViewDeps));
        return result;
    }

    /** 供应商行拼装依赖（脱敏/管理权/模型读取/类型表）。 */
    private final ModelViews.ProviderViewDeps providerViewDeps = new ModelViews.ProviderViewDeps() {
        @Override
        public String mask(String apiKey) {
            return ModelRegistryService.this.mask(apiKey);
        }

        @Override
        public boolean canManage(Provider p) {
            return ModelRegistryService.this.canManage(p, RequestUser.uid(), RequestUser.role());
        }

        @Override
        public List<ModelInfo> modelsOf(String providerId) {
            return snap.modelsOf(providerId);
        }

        @Override
        public List<String> types() {
            return new ArrayList<>(TYPES);
        }

        @Override
        public String otherType() {
            return TYPE_OTHER;
        }
    };

    /** 模型行拼装依赖（能力判定与思考档解析）。 */
    private final ModelViews.ModelViewDeps modelViewDeps = new ModelViews.ModelViewDeps() {
        @Override
        public boolean visionCapable(ModelInfo mi) {
            return ModelRegistryService.this.visionCapable(mi);
        }

        @Override
        public boolean toolCapable(ModelInfo mi) {
            return ModelRegistryService.this.toolCapable(mi);
        }

        @Override
        public List<String> reasoningLevelsOf(ModelInfo mi) {
            return ModelRegistryService.this.reasoningLevelsOf(mi);
        }

        @Override
        public String resolveThinking(ModelInfo mi) {
            return ModelRegistryService.this.resolveThinking(mi);
        }
    };

    /** 某供应商的模型列表（管理界面） */
    public List<Map<String, Object>> listModels(String providerId) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (ModelInfo mi : snap.modelsOf(providerId)) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("id", mi.getId());
            m.put("modelId", mi.getModelId());
            m.put("displayName", mi.getDisplayName());
            m.put("modelType", mi.getModelType());
            // 图片理解能力三态原值（null=自动判定）：编辑弹窗需要显式值回显，否则全量同步保存会把 1/0 冲成 NULL
            m.put("visionCapable", mi.getVisionCapable());
            // 工具调用能力三态原值（同上，编辑弹窗回显用）
            m.put("toolCapable", mi.getToolCapable());
            m.put("thinking", resolveThinking(mi));
            // 管理列表速览：图片能力解析结果（auto 已按类型/模型名判定）；思考登记原值（编辑回填须用原值，避免 auto 被解析结果写死）
            m.put("visionResolved", visionCapable(mi));
            // 工具能力也回显解析结果：登记值默认是"未填=chat/omni 一律放行"，
            // 管理员看不见"这个模型实际会不会被下发 tools"，私有化网关不认 function calling 时
            // 只能从整轮失败反推
            m.put("toolCapableResolved", toolCapable(mi));
            m.put("thinkingRaw", mi.getThinking());
            // 思考强度：支持档位数组 + 默认档位（编辑弹窗回显；无档位=只支持思考开关）
            m.put("reasoningLevels", reasoningLevelsOf(mi));
            m.put("defaultReasoningLevel", mi.getDefaultReasoningLevel());
            // 思考参数映射：编辑弹窗回显覆盖项；dialectAuto 是「不点名时按模型名判定」的结果，
            // 判定规则只在后端有一份，界面要显示「此刻按谁下发」就得从这里取
            m.put("reasoningParams", ModelReasoningCatalog.reasoningParamsOf(mi));
            m.put("reasoningDialectAuto", reasoningDialectOf(mi.getModelId()).name());
            m.put("contextWindow", mi.getContextWindow());
            m.put("maxOutput", mi.getMaxOutput());
            // 单价（元/百万 tokens）：编辑弹窗回显用；费用报表按 登记单价×台账 tokens 换算
            m.put("inputPrice", mi.getInputPrice());
            m.put("outputPrice", mi.getOutputPrice());
            m.put("enabled", !Integer.valueOf(0).equals(mi.getEnabled()));
            result.add(m);
        }
        result.sort(Comparator.comparing(m -> String.valueOf(m.get("modelId"))));
        return result;
    }

    // 思考档位与推理参数的映射表/常量/查表函数全部搬到 ModelReasoningCatalog（纯映射集合）。
    // 这里只留转发，保证既有调用点（AgentxModelConfig / CitationIntegrityService 等）零改动。

    public static final String THINK_AUTO = ModelReasoningCatalog.THINK_AUTO;
    public static final String THINK_NONE = ModelReasoningCatalog.THINK_NONE;
    public static final String THINK_SWITCHABLE = ModelReasoningCatalog.THINK_SWITCHABLE;
    public static final String THINK_ALWAYS = ModelReasoningCatalog.THINK_ALWAYS;
    public static final Set<String> THINKING_LEVELS = ModelReasoningCatalog.THINKING_LEVELS;
    public static final List<String> REASONING_LEVEL_LIST = ModelReasoningCatalog.REASONING_LEVEL_LIST;
    public static final List<String> REASONING_LEVELS = ModelReasoningCatalog.REASONING_LEVELS;

    public enum ReasoningDialect {
        /** reasoning_effort：OpenAI 通用档位（xhigh/max 收敛 high） */
        OPENAI,
        /** reasoning_effort + thinking.type（DeepSeek V4：medium/xhigh→high） */
        DEEPSEEK,
        /** reasoning_effort + thinking.type（GLM-5+：low/medium→high，xhigh→max） */
        GLM,
        /** reasoning_effort + thinking.type（豆包 Seed：官方七档，本表同序） */
        DOUBAO,
        /** reasoning_effort + thinking.type（Kimi：恒思考 max 档） */
        KIMI,
        /** reasoning_effort + thinking.type（MiniMax M3.x：五档同序，不可关思考） */
        MINIMAX,
        /** enable_thinking + reasoning_effort + thinking_budget（Qwen3.5+：xhigh→max） */
        QWEN,
        /** thinking.type + budget_tokens（Claude） */
        ANTHROPIC,
        /** 网关无强度语义 */
        NONE
    }


    public static ReasoningDialect reasoningDialectOf(String modelId) {
        return ModelReasoningCatalog.reasoningDialectOf(modelId);
    }

    public static ReasoningDialect dialectOf(ModelInfo mi) {
        return ModelReasoningCatalog.dialectOf(mi);
    }

    public List<Map<String, Object>> reasoningDialectCatalog() {
        return reasoningCatalog.reasoningDialectCatalog();
    }

    public Map<String, Object> reasoningExtraBody(String ref, String level, boolean thinkingOn) {
        return reasoningCatalog.reasoningExtraBody(reasoningHost, ref, level, thinkingOn);
    }

    public Map<String, Object> reasoningOffBody(String ref) {
        return reasoningCatalog.reasoningOffBody(reasoningHost, ref);
    }

    public String reasoningEffortValue(String ref, String level, boolean thinkingOn) {
        return reasoningCatalog.reasoningEffortValue(reasoningHost, ref, level, thinkingOn);
    }

    public static String guessThinking(String modelId) {
        return ModelReasoningCatalog.guessThinking(modelId);
    }

    public static String resolveThinking(ModelInfo mi) {
        return ModelReasoningCatalog.resolveThinking(mi);
    }

    public String referenceThinking(String modelValue) {
        return reasoningCatalog.referenceThinking(reasoningHost, modelValue);
    }

    /** 推理映射表用到的读取口（按引用查模型、能力判定、路由解析）。 */
    private final ModelReasoningCatalog.Host reasoningHost = new ModelReasoningCatalog.Host() {
        @Override
        public ModelInfo modelInfoOf(String ref) {
            return ModelRegistryService.this.modelInfoOf(ref);
        }

        @Override
        public List<String> reasoningLevelsOf(ModelInfo mi) {
            return ModelRegistryService.this.reasoningLevelsOf(mi);
        }

        @Override
        public ModelRoute resolveReference(String ref) {
            return ModelRegistryService.this.resolveReference(ref);
        }

        @Override
        public ModelInfo modelByRef(ModelRoute r) {
            return snap.modelIndex().get(r.providerId() + "/" + r.modelId());
        }
    };

    /**
     * 可用模型清单（选择器数据源，登录即可见）：enabled 供应商下 enabled 模型，按类型过滤，
     * 引用串预先拼好（ref = providerId/modelId）。不暴露 baseUrl/apiKey。
     * 按请求者归属过滤——个人级供应商的模型只出现在归属人自己的选择器里。
     */
    public List<Map<String, Object>> available(String type, String uid, String role) {
        List<Provider> ps = new ArrayList<>(snap.providers());
        ps.sort(ModelViews.providerOrder());
        List<Map<String, Object>> result = new ArrayList<>();
        for (Provider p : ps) {
            if (Integer.valueOf(0).equals(p.getEnabled()) || !canUse(p, uid, role)) continue;
            // 额度不足判定整供应商一次（同一 Key 下所有模型同时不可用，无需逐模型算）
            boolean quotaBlocked = ModelQuotaService.isBlocked(p);
            List<Map<String, Object>> ms = new ArrayList<>();
            for (ModelInfo mi : snap.modelsOf(p.getId())) {
                if (Integer.valueOf(0).equals(mi.getEnabled())) continue;
                if (!ModelViews.typeMatches(mi, type, modelViewDeps)) continue;
                ms.add(ModelViews.modelRow(p, mi, quotaBlocked, modelViewDeps));
            }
            if (ms.isEmpty()) continue;
            result.add(providerGroup(p, quotaBlocked, ms));
        }
        return result;
    }

    /** 选择器的供应商分组头（供应商级额度标记供前端只读分组头，不必逐行判断）。 */
    private static Map<String, Object> providerGroup(Provider p, boolean quotaBlocked,
                                                     List<Map<String, Object>> models) {
        Map<String, Object> g = new java.util.LinkedHashMap<>();
        g.put("providerId", p.getId());
        g.put("name", p.getName());
        g.put("icon", p.getIcon());
        g.put("quotaBlocked", quotaBlocked);
        g.put("quotaMessage", quotaBlocked ? p.getQuotaMessage() : null);
        g.put("models", models);
        return g;
    }

    /**
     * 第一个可用的向量模型引用（系统身份用，如官方内置库种子同步）：绕过「个人供应商归属」判权，
     * 按 sortOrder 取第一个 enabled 供应商下第一个 enabled 的 embedding 模型。
     * 系统级资源（官方库）挂平台已登记的向量模型与 {@code DynamicEmbeddingModel.forRef} 的系统级解析同口径；
     * 无任何可用向量模型时返回 null（调用方显式告警，不静默兜底）。
     */
    public String firstAvailableEmbeddingRef() {
        List<Provider> ps = new ArrayList<>(snap.providers());
        ps.sort(Comparator.comparingInt((Provider p) -> p.getSortOrder() == null ? 0 : p.getSortOrder())
                .thenComparing(p -> nz(p.getName())));
        for (Provider p : ps) {
            if (Integer.valueOf(0).equals(p.getEnabled())) continue;
            for (ModelInfo mi : snap.modelsOf(p.getId())) {
                if (Integer.valueOf(0).equals(mi.getEnabled())) continue;
                if (!TYPE_EMBEDDING.equals(mi.getModelType())) continue;
                return p.getId() + "/" + mi.getModelId();
            }
        }
        return null;
    }

    // ==================== 供应商 / 模型 CRUD ====================

    /**
     * 新建/更新供应商。rawApiKey 为空或 **** 掩码时保留库中已存密钥（编辑场景未重输 Key）。
     * <p>
     * 归属：谁建归谁——新建一律 ownerUid = 创建人（管理员建的也归管理员本人，不共享给他人）。
     * 编辑不改归属（谁登记的永远属于谁）。
     */
    public Provider saveProvider(String id, String name, String icon, String baseUrl, String rawApiKey,
                                 String completionsPath, String embeddingsPath, String apiType,
                                 Boolean enabled, String remark, Integer sortOrder, String operator) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("供应商名称不能为空");
        String url = baseUrl == null ? "" : baseUrl.trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new IllegalArgumentException("网关地址需以 http:// 或 https:// 开头");
        }
        for (String p : new String[]{completionsPath, embeddingsPath}) {
            if (p != null && !p.isBlank() && !p.trim().startsWith("/")) {
                throw new IllegalArgumentException("路径需以 / 开头（留空用默认值）");
            }
        }
        Provider p = id == null || id.isBlank() ? null : providerMapper.selectById(id);
        boolean isNew = p == null;
        if (isNew) {
            p = new Provider();
            p.setId(UUID.randomUUID().toString());
            p.setCreatedBy(operator);
            // 谁建归谁（管理员建的也归本人，不再有平台共享）
            p.setOwnerUid(operator);
        }
        p.setName(name.trim());
        p.setIcon(icon == null ? "" : icon.trim());
        p.setBaseUrl(url);
        // 空值/掩码 → 保留已存密钥（isNew 时空值存空，Ollama 等无 Key 网关）
        if (rawApiKey != null && !rawApiKey.isBlank() && !rawApiKey.startsWith("****")) {
            p.setApiKey(crypto.encrypt(rawApiKey.trim()));
        } else if (p.getApiKey() == null) {
            p.setApiKey("");
        }
        p.setCompletionsPath(completionsPath == null ? "" : completionsPath.trim());
        p.setEmbeddingsPath(embeddingsPath == null ? "" : embeddingsPath.trim());
        p.setApiType(apiType == null || apiType.isBlank() ? "openai" : apiType.trim());
        p.setEnabled(enabled == null || enabled ? 1 : 0);
        p.setRemark(remark == null ? "" : remark.trim());
        p.setSortOrder(sortOrder == null ? 0 : sortOrder);
        if (isNew) {
            providerMapper.insert(p);
            log.info("[Provider] 供应商已创建: {}（{}）by {}，归属={}", p.getName(), p.getBaseUrl(), operator, p.getOwnerUid());
        } else {
            providerMapper.updateById(p);
            log.info("[Provider] 供应商已更新: {}（{}）by {}", p.getName(), p.getBaseUrl(), operator);
        }
        changed();
        return p;
    }

    /**
     * 删除供应商（连同其模型登记）。被引用时拒绝；退役与个人专属（personalOnly）配置键的
     * 遗留行只告警不阻挡——前者界面无处可改，后者的引用归各用户个人设置管理，挡在这里只会
     * 形成删不掉又说不清的僵局。
     * <p>
     * 引用集合来自 {@link ModelReferenceScanner}（与「额度不足」「停用后引导」给用户看的
     * 「谁在用我」完全同一份口径）。
     */
    public void deleteProvider(String id, ModelReferenceScanner referenceScanner) {
        Provider p = providerMapper.selectById(id);
        if (p == null) throw new IllegalArgumentException("供应商不存在");
        List<ModelReferenceScanner.Reference> refs = referenceScanner.referencesOf(id);
        List<String> labels = new ArrayList<>();
        Map<String, Long> counted = new java.util.LinkedHashMap<>();
        for (ModelReferenceScanner.Reference r : refs) {
            // 不可就地修改的引用（如会话覆盖）不作为删除的阻挡项：它无处可改，
            // 挡在这里只会让用户无论如何都删不掉
            if (r.editable()) counted.merge(r.label(), 1L, Long::sum);
        }
        for (Map.Entry<String, Long> e : counted.entrySet()) {
            labels.add(e.getKey() + " ×" + e.getValue());
        }
        if (!labels.isEmpty()) {
            throw new IllegalArgumentException("供应商「" + p.getName() + "」仍被引用（" + String.join("、", labels)
                    + "），请先在知识库/系统设置/个人设置/定时任务/工作流里改用其他模型"
                    + "（点供应商卡片上的「查看引用」可逐处跳转）");
        }
        modelMapper.delete(new LambdaQueryWrapper<ModelInfo>().eq(ModelInfo::getProviderId, id));
        providerMapper.deleteById(id);
        log.info("[Provider] 供应商已删除: {}（{}）", p.getName(), p.getBaseUrl());
        changed();
    }

    /** 更新供应商启停状态（列表开关） */
    public void setProviderEnabled(String id, boolean enabled) {
        Provider p = providerMapper.selectById(id);
        if (p == null) throw new IllegalArgumentException("供应商不存在");
        p.setEnabled(enabled ? 1 : 0);
        providerMapper.updateById(p);
        changed();
    }

    /**
     * 批量保存供应商模型（全量同步语义）：入库/更新 incoming，删除该供应商下不在 incoming 中的登记。
     * modelId 重复时保留首条。先删后插必须整体事务化：中途失败回滚，不留下半同步的模型清单。
     */
    @org.springframework.transaction.annotation.Transactional
    public void saveModels(String providerId, List<Map<String, Object>> incoming) {
        Provider p = providerMapper.selectById(providerId);
        if (p == null) throw new IllegalArgumentException("供应商不存在");
        List<ModelInfo> desired = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Map<String, Object> item : incoming == null ? List.<Map<String, Object>>of() : incoming) {
            String modelId = str(item.get("modelId"));
            if (modelId == null || modelId.isBlank() || !seen.add(modelId)) continue;
            desired.add(ModelEntryMapper.of(providerId, item, this::reasoningLevelsOf));
        }
        // 全量同步：模型登记是纯配置数据且量小，顺序写即可；整体包在事务里，中途失败全量回滚
        for (ModelInfo mi : modelMapper.selectList(new LambdaQueryWrapper<ModelInfo>().eq(ModelInfo::getProviderId, providerId))) {
            boolean keep = desired.stream().anyMatch(d -> d.getModelId().equals(mi.getModelId()));
            if (!keep) modelMapper.deleteById(mi.getId());
        }
        for (ModelInfo d : desired) {
            ModelInfo exist = modelMapper.selectOne(new LambdaQueryWrapper<ModelInfo>()
                    .eq(ModelInfo::getProviderId, providerId).eq(ModelInfo::getModelId, d.getModelId()));
            if (exist != null) {
                d.setId(exist.getId());
                modelMapper.updateById(d);
            } else {
                d.setId(UUID.randomUUID().toString());
                modelMapper.insert(d);
            }
        }
        log.info("[Provider] 供应商 {} 模型库已保存: {} 个", p.getName(), desired.size());
        changed();
    }

    // ==================== 远程拉取模型列表 ====================

    /**
     * 远程拉取网关模型列表（GET {baseUrl}/v1/models，Bearer 鉴权），返回候选清单（不入库）：
     * {modelId, guessedType(名称启发式自动分类), exists(是否已登记)}。
     * 网关未实现 /v1/models 时抛出带原因的异常（前端提示改用手动添加）。
     */
    public List<Map<String, Object>> fetchRemoteModels(String providerId, String baseUrl, String rawApiKey) {
        // 编辑已存供应商且 Key 为掩码/空 → 用库中真实 Key
        String key = rawApiKey;
        if (providerId != null && !providerId.isBlank() && (key == null || key.isBlank() || key.startsWith("****"))) {
            Provider p = providerMapper.selectById(providerId);
            if (p != null) key = crypto.decrypt(p.getApiKey());
        }
        String url = baseUrl == null ? "" : baseUrl.trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new IllegalArgumentException("网关地址需以 http:// 或 https:// 开头");
        }
        String[] np = DynamicOpenAiChatModel.normalize(url, "", "/v1/models", "/models");
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(10000);
        String body;
        try {
            body = RestClient.builder().requestFactory(factory).build().get()
                    .uri(np[0] + np[1])
                    .header("Authorization", "Bearer " + (key == null ? "" : key))
                    .retrieve().body(String.class);
        } catch (org.springframework.web.client.RestClientResponseException e) {
            throw new IllegalArgumentException("网关返回 " + e.getStatusCode().value() + "："
                    + trim(e.getResponseBodyAsString()));
        } catch (Exception e) {
            throw new IllegalArgumentException("无法连接网关：" + trim(rootMessage(e)));
        }
        if (body == null || body.isBlank()) throw new IllegalArgumentException("网关返回为空");
        try {
            JSONObject root = JSON.parseObject(body);
            JSONArray data = root.getJSONArray("data");
            if (data == null || data.isEmpty()) throw new IllegalArgumentException("网关未返回模型列表（data 为空）");
            java.util.Set<String> registered = new java.util.HashSet<>();
            if (providerId != null && !providerId.isBlank()) {
                for (ModelInfo mi : snap.modelsOf(providerId)) registered.add(mi.getModelId());
            }
            List<Map<String, Object>> result = new ArrayList<>();
            for (int i = 0; i < data.size(); i++) {
                String modelId = data.getJSONObject(i).getString("id");
                if (modelId == null || modelId.isBlank()) continue;
                Map<String, Object> m = new java.util.LinkedHashMap<>();
                String guessedType = guessType(modelId);
                m.put("modelId", modelId);
                m.put("guessedType", guessedType);
                m.put("guessVisionCapable", TYPE_VISION.equals(guessedType) || TYPE_OMNI.equals(guessedType)
                        || guessVisionCapable(modelId));
                // 窗口/输出建议：候选导入时直接预填，前端不再维护一份模型族表
                m.put("contextWindow", ModelProfileResolver.suggestedContextWindow(modelId));
                m.put("maxOutput", ModelProfileResolver.suggestedMaxOutput(modelId));
                m.put("exists", registered.contains(modelId));
                result.add(m);
            }
            result.sort(Comparator.comparing(m -> String.valueOf(m.get("modelId"))));
            log.info("[Provider] 远程拉取模型列表成功: {} → {} 个模型", url, result.size());
            return result;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("网关响应不是有效的 OpenAI /v1/models 格式：" + trim(rootMessage(e)));
        }
    }

    /**
     * 模型类型名称启发式自动分类（拉取候选的默认值，用户在界面可改）：
     * rerank/ranker → 重排；embed/bge/gte → 向量；ocr → OCR 专用（先于视觉判定——OCR 模型名里常带 -vl，
     * 如 PaddleOCR-VL）；vision/vl/llava → 视觉；omni → 全模态；asr/tts/whisper 等 → 语音；
     * dall/moderation/davinci 等 → 其他；其余 → 聊天。
     */
    public static String guessType(String modelId) {
        String m = (modelId == null ? "" : modelId).toLowerCase();
        if (m.contains("rerank") || m.contains("ranker")) return TYPE_RERANK;
        if (m.contains("embed") || m.startsWith("bge-") || m.startsWith("gte-") || m.contains("/embedding")) return TYPE_EMBEDDING;
        if (m.contains("ocr")) return TYPE_OCR;
        if (m.contains("vision") || m.contains("llava") || m.contains("internvl") || m.contains("qvq")
                || VL_TOKEN.matcher(m).find()) return TYPE_VISION;
        if (m.contains("omni")) return TYPE_OMNI;
        if (m.contains("asr") || m.contains("tts") || m.contains("audio") || m.contains("speech")
                || m.contains("whisper") || m.contains("paraformer") || m.contains("cosyvoice")
                || m.contains("sensevoice") || m.contains("sambert")) return TYPE_AUDIO;
        if (m.contains("dall") || m.contains("moderation")
                || m.contains("davinci") || m.contains("babbage") || m.contains("stable-diffusion")
                || m.contains("flux") || m.contains("sora") || m.contains("video")) return TYPE_OTHER;
        return TYPE_CHAT;
    }

    /** 视觉模型名里的 vl 词元（前后非小写字母界定，如 qwen2-vl-72b / 4vl? 避免误伤普通词） */
    private static final Pattern VL_TOKEN = Pattern.compile(".*(^|[^a-z])vl([^a-z]|$).*");

    /**
     * 「聊天+图片理解」一体模型家族词元（登记/拉取时预填「图片理解=支持」，界面可改）：
     * GPT-4o/GPT-4.1/GPT-5/o 系、Gemini、Claude 3+、Grok-4、Qwen-VL/QvQ、GLM-4V、
     * 豆包 vision、DeepSeek-VL、Step、Yi-Vision、InternVL、LLaVA 等。
     * 仅作预填启发：判定不了的（如网关自定义别名）由用户手动标记。
     */
    private static final String[] VISION_CHAT_FAMILIES = {
            "gpt-4o", "gpt-4.1", "chatgpt-4o", "gpt-4-turbo", "gpt-5", "o1", "o3", "o4",
            "gemini", "claude-3", "claude-4", "claude-sonnet", "claude-opus", "claude-haiku",
            "grok-4", "grok-2-vision",
            "qwen-vl", "qwen2-vl", "qwen2.5-vl", "qwen3-vl", "qvq",
            "glm-4v", "glm-4.5v", "glm-4.6v",
            "doubao-vision", "doubao-1.5-vision", "doubao-1.6-vision",
            "deepseek-vl", "step-1v", "step-1o", "step-3", "yi-vision", "internvl", "llava"
    };

    /** 按模型名启发式判定「聊天+图片理解」一体模型（配合 guessType 的类型口径，供能力位自动预填） */
    public static boolean guessVisionCapable(String modelId) {
        String m = (modelId == null ? "" : modelId).toLowerCase();
        for (String f : VISION_CHAT_FAMILIES) {
            if (m.contains(f)) return true;
        }
        return false;
    }

    // ==================== 工具 ====================

    /** 供应商名称→图标 key 的合法值由前端约定；此处仅做字符串工具 */

    private static String nz(String v) {
        return v == null ? "" : v.trim();
    }

    /** apiKey 脱敏（快照/列表回显）：****后4位 */
    private static String mask(String stored) {
        String plain = stored == null ? "" : stored;
        if (plain.length() <= 4) return "****";
        return "****" + plain.substring(plain.length() - 4);
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String trim(String s) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > 300 ? t.substring(0, 300) + "…" : t;
    }

    private static String rootMessage(Throwable e) {
        Throwable c = e;
        while (c.getCause() != null && c.getCause() != c) c = c.getCause();
        return c.getMessage() == null ? c.getClass().getSimpleName() : c.getMessage();
    }
}
