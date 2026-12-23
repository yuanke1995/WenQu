package com.wenqu.ai.service.knowledge;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.vo.kb.KbRowVo;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.service.agents.AgentBindingService;
import com.wenqu.ai.service.agents.DynamicEmbeddingModel;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.org.RoleService;
import lombok.extern.slf4j.Slf4j;

/**
 * 知识库服务：文档的容器、检索的作用域、检索参数的归属。
 * <p>
 * 这一层只负责「知识库自身」的读写与「库 → 文档集合」的解析，
 * 不做可见性判定（可见性由检索层与 {@link ResourceVisibilityService} 统一处理），
 * 避免两处各算一套导致口径不一致。
 */
@Slf4j
@Service
public class KnowledgeBaseService {

    /** 默认库固定图标：问渠品牌标（前端 KbIcon 按此值渲染 BrandMark；默认库图标不可修改） */
    public static final String ICON_BRAND = "wenqu";

    /** 个人默认知识库固定名称（问渠，与内置问渠智能体同品牌：智能体全局一个，默认库每人一个） */
    public static final String BUILTIN_NAME = "问渠";

    /**
     * 个人默认库「问渠」的固定描述（名称 / 图标 / 描述同为身份字段，对默认库不可编辑）。
     * <p>只作用于新创建的默认库（种子）；存量库不做迁移。
     */
    public static final String DEFAULT_DESC = "问渠默认知识库：你的个人默认库；文档可在「文档管理」里切换归入本库。";

    private final KnowledgeBaseMapper kbMapper;
    private final AiDocumentMapper docMapper;
    /** 能力绑定门面：知识库引用以绑定表为准 */
    private final AgentBindingService bindingService;
    /** 多表自愈用显式事务（同类内部自调用无法靠代理织入 @Transactional） */
    private final TransactionTemplate transactionTemplate;
    private final ModelRegistryService modelRegistryService;
    /** 归属人查询（谁建归谁，原全局默认库已划转给第一个管理员）；仅依赖 Mapper，无循环依赖 */
    private final UserMapper userMapper;
    /** 向量索引注册中心：删库时级联清理本库向量索引与数据（否则留孤儿索引占内存） */
    private final KbVectorStoreRegistry kbVectorStores;
    /** 读全局配置（chunk/解析参数等）；GraphRAG 抽取模型回落库主个人默认聊天模型——见 userMapper */
    private final ConfigService configService;
    /** 管理员级判定（含自定义 admin_flag=1 角色）：官方内置库的检索/解析参数维护放行走它 */
    private final RoleService roleService;
    /** 向量模型路由器：建库/换模型时探测维度并登记（避免后台动作反复远程探维度） */
    private final DynamicEmbeddingModel dynamicEmbeddingModel;

    /** 个人默认库 id 缓存（uid → kbId；任何库写入后整体清空，量小且请求内命中） */
    private final java.util.concurrent.ConcurrentHashMap<String, String> defaultIdByUid =
            new java.util.concurrent.ConcurrentHashMap<>();

    public KnowledgeBaseService(KnowledgeBaseMapper kbMapper, AiDocumentMapper docMapper,
                                ModelRegistryService modelRegistryService,
                                UserMapper userMapper,
                                KbVectorStoreRegistry kbVectorStores,
                                ConfigService configService, RoleService roleService,
                                DynamicEmbeddingModel dynamicEmbeddingModel,
                                AgentBindingService bindingService,
                                TransactionTemplate transactionTemplate) {
        this.kbMapper = kbMapper;
        this.docMapper = docMapper;
        this.modelRegistryService = modelRegistryService;
        this.userMapper = userMapper;
        this.kbVectorStores = kbVectorStores;
        this.configService = configService;
        this.roleService = roleService;
        this.dynamicEmbeddingModel = dynamicEmbeddingModel;
        this.bindingService = bindingService;
        this.transactionTemplate = transactionTemplate;
    }

    // ==================== 读写 ====================

    /** 未删除、未归档的知识库列表（按默认库优先、创建时间升序） */
    public List<KnowledgeBase> list() {
        return list(false);
    }

    /** @param includeArchived true=包含已归档库（知识库页的「归档」筛选/恢复入口用） */
    public List<KnowledgeBase> list(boolean includeArchived) {
        return kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getDeleted, 0)
                .and(!includeArchived, w -> w.isNull(KnowledgeBase::getArchived)
                        .or().eq(KnowledgeBase::getArchived, 0))
                .orderByDesc(KnowledgeBase::getIsDefault)
                .orderByAsc(KnowledgeBase::getCreateTime));
    }

    /** 归档/恢复：只改标记，不动文档与向量；归档时调用方负责从智能体绑定中摘除 */
    public void setArchived(String id, boolean archived) {
        kbMapper.update(null, new LambdaUpdateWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getId, id)
                .set(KnowledgeBase::getArchived, archived ? 1 : 0)
                .set(KnowledgeBase::getUpdateTime, LocalDateTime.now()));
    }

    public KnowledgeBase get(String id) {
        if (id == null || id.isBlank()){ return null; }
        return kbMapper.selectById(id);
    }

    /**
     * 官方内置知识库（ManualSeedService 同步的「问渠使用手册」；未同步返回 null）。
     * <p>内置库是平台全局行（tenant_id=default），但本方法常在特定租户的请求线程里被调用
     * （内置「问渠」的检索范围、帮助中心）。租户行级闸会给查询拼上当前租户谓词，直接使用会
     * 把 default 租户的内置库过滤掉——表现为非 default 租户的助手永远搜不到官手册。
     * 这里以平台视图读这一行，是刻意跨租户的全局读取，与内置库「全员可读」的口径一致。
     */
    public KnowledgeBase builtinKb() {
        return TenantContext.asPlatform(() -> kbMapper.selectOne(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getBuiltin, 1)
                .eq(KnowledgeBase::getDeleted, 0)
                .last("LIMIT 1")));
    }

    /**
     * 新建：名称/向量模型必填。默认库不再由用户创建（每人一个、系统经 {@link #defaultId(String)} 懒创建），
     * body 带 isDefault 一律忽略；问渠品牌标为默认库专属，任何新建都不可使用。
     */
    public KnowledgeBase create(Map<String, Object> body, String uid) {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setName(str(body.get("name")));
        kb.setDescription(str(body.get("description")));
        kb.setIsDefault(0);
        // 官方内置库只能由系统种子创建（ManualSeedService），任何用户创建路径都是普通库
        kb.setBuiltin(0);
        // 图标（与智能体同口径）：emoji 原样存；空=null 默认展示。品牌标为默认库专属：直接拒绝
        String icon = iconOf(body.get("icon"));
        if (ICON_BRAND.equals(icon)) {
            throw new com.wenqu.ai.common.BizException("问渠品牌标为默认知识库专属，其它知识库不可使用");
        }
        kb.setIcon(icon);
        // 库级检索参数只落白名单（阈值/两路权重/重排模型）：召回量归全局、重排开关归智能体，
        // 写进来也一律清掉，避免又出现“表单里填了、运行时没人读”的键
        kb.setQueryParams(KbParamCodec.normalize(str(body.get("queryParams"))));
        kb.setParseParams(str(body.get("parseParams")));
        // GraphRAG 库级开关（新建时同样可带；漏了会让"新建时开开关"被静默丢弃）
        kb.setGraphEnabled(toInt(body.get("graphEnabled"), 0));
        // GraphRAG 抽取模型（库级，归库主）：空=回落库主个人默认聊天模型 User.defaultModel
        kb.setGraphModelRef(validateGraphModelRef(str(body.get("graphModelRef"))));
        kb.setEmbeddingRef(validateEmbeddingRef(str(body.get("embeddingRef")), uid,
                com.wenqu.ai.util.RequestUser.role()));
        // 新建时探测一次向量维度并登记（用户主动操作，消耗可预期）：登记后本库所有后台动作
        // （删文档/删块/清索引/建 schema）取维度都走本地真值，不再打 embedding 网关——
        // 否则这些与用户无关的后台动作会持续消耗该库绑定供应商的额度（额度耗尽还会连带删不掉文档）。
        kb.setEmbeddingDimensions(probeEmbeddingDimension(kb.getEmbeddingRef()));
        // 开关开启时保存即校验抽取模型可用（库级优先、回落全局；对库主不可用一律拦下，
        // 避免"开关开着、解析后抽取永远失败"的静默状态）
        ensureGraphModelUsable(kb.getGraphEnabled(), kb.getGraphModelRef(), uid,
                com.wenqu.ai.util.RequestUser.role());
        // 库级参数里的模型引用归属校验（新建时全部视作"变更"）：防构造请求把重排/视觉引用指到他人供应商
        validateChangedQueryParamRefs(null, kb.getQueryParams(), uid, uid,
                com.wenqu.ai.util.RequestUser.role());
        validateChangedParseParamRefs(null, kb.getParseParams(), uid, uid,
                com.wenqu.ai.util.RequestUser.role());
        kb.setCreatedBy(uid);
        kb.setDeleted(0);
        var now = LocalDateTime.now();
        kb.setCreateTime(now);
        kb.setUpdateTime(now);
        kbMapper.insert(kb);
        defaultIdByUid.clear();
        return kb;
    }

    /** 更新：仅更新 body 中出现的字段；库被删除时不处理 */
    public KnowledgeBase update(String id, Map<String, Object> body) {
        KnowledgeBase kb = kbMapper.selectById(id);
        if (kb == null || kb.getDeleted() != null && kb.getDeleted() == 1){ return null; }
        // 官方内置库（builtin=1）：文档内容随版本自动同步（ManualSeedService），名称/图标
        // 不接受人工编辑（控制器 requireManage 已拦，这里再兜一层防未来新调用路径绕过控制器）。
        // 例外：**检索/解析参数与向量模型绑定是纯运行时配置，版本同步不主动覆盖**
        // （同步只在「原绑定已不可解析」时才换模型并全篇重建）：
        // ① 参数必须可改——官方库同样要能绑重排模型，不绑就拿不到重排分，引用门从重排门 0.6
        //    退化到融合分门（minFusionScore，默认 0.5），词面重叠的弱相关块更容易进引用面板；
        // ② 向量模型必须可改——供应商额度耗尽时，管理员唯一能救这个库的动作就是换一个能用的向量模型。
        validateBuiltinEditable(kb, body);
        // 只在 body 中出现的字段才写（含显式 null = 清空该维度回退到继承）
        LambdaUpdateWrapper<KnowledgeBase> upd = new LambdaUpdateWrapper<KnowledgeBase>().eq(KnowledgeBase::getId, id);
        applyNameIfPresent(kb, body, upd);
        applyDescriptionIfPresent(kb, body, upd);
        // 图标：emoji 原样存；空串归一为 null（= 默认展示）。
        // 品牌标为默认库专属：默认库恒为 wenqu（改其它值拒绝）；非默认库用 wenqu 也拒绝。
        // isDefault 不再是可写字段（每人一个、系统懒创建），body 带了也忽略——无「晋升为默认库」路径
        boolean isDefaultRow = kb.getIsDefault() != null && kb.getIsDefault() == 1;
        applyIconIfPresent(isDefaultRow, body, upd);
        // 库级检索参数：写入前归一（只保留 KbParamCodec.KEYS；已迁出的键随保存清除）。
        // 必须显式 set null 才能“清空并恢复继承”——NOT_NULL 策略会跳过 null 列。
        String nextQueryParams = applyQueryParams(kb, body, upd);
        applyParseParams(body, upd);
        applyEmbeddingRefIfPresent(body, upd);
        // GraphRAG 库级开关（默认关；开启后解析完成自动抽三元组，检索一跳图扩展）
        int resultingGraph = applyGraphEnabled(kb, body, upd);
        // GraphRAG 抽取模型（库级绑定，可清除=回落库主个人兜底）：提交即校验引用有效性/类型/归属
        String resultingGraphRef = applyGraphModelRef(kb, body, upd);
        // 开关开启时保存即校验抽取模型可用（含"仅改名字"的保存：存量开着开关却没模型的库
        // 在此被拦下并给出明确指引，不让它在运行时静默失败）
        ensureGraphModelUsable(resultingGraph, resultingGraphRef,
                kb.getCreatedBy() == null || kb.getCreatedBy().isBlank()
                        ? com.wenqu.ai.util.RequestUser.uid() : kb.getCreatedBy(),
                com.wenqu.ai.util.RequestUser.role());
        validateChangedParamRefsIfNeeded(kb, body, nextQueryParams);
        upd.set(KnowledgeBase::getUpdateTime, LocalDateTime.now());
        // 必须显式 set：updateById 走 NOT_NULL 策略会跳过 null 列，
        // 导致「清空检索参数 → 恢复继承全局」这类操作静默失效
        kbMapper.update(null, upd);
        defaultIdByUid.clear();
        return kbMapper.selectById(id);
    }

    private void validateBuiltinEditable(KnowledgeBase kb, Map<String, Object> body) {
        boolean builtin = kb.getBuiltin() != null && kb.getBuiltin() == 1;
        if (builtin) {
            if (!roleService.isAdminAny(com.wenqu.ai.util.RequestUser.roles())) {
                throw new com.wenqu.ai.common.BizException("官方内置知识库「" + kb.getName()
                        + "」仅管理员可维护检索/解析设置与向量模型（内容随版本自动同步）");
            }
            for (String k : body.keySet()) {
                if (!"queryParams".equals(k) && !"parseParams".equals(k) && !"embeddingRef".equals(k)) {
                    throw new com.wenqu.ai.common.BizException("官方内置知识库「" + kb.getName()
                            + "」仅可修改检索/解析设置与向量模型，不接受字段：" + k
                            + "（名称/图标与文档内容随版本自动同步）");
                }
            }
        }
    }

    private void applyNameIfPresent(KnowledgeBase kb, Map<String, Object> body,
                                    LambdaUpdateWrapper<KnowledgeBase> upd) {
        if (body.containsKey("name")) {
            // 默认库（问渠）名称固定：同内置智能体口径——与现值不同直接拒绝（fail-loud）；
            // 前端置灰回显原名，正常保存无差异不会被拦
            String requested = body.get("name") == null ? null : String.valueOf(body.get("name")).trim();
            if (kb.getIsDefault() != null && kb.getIsDefault() == 1 && !requested.equals(kb.getName())) {
                throw new com.wenqu.ai.common.BizException("默认知识库「" + kb.getName() + "」的名称不可修改");
            }
            upd.set(KnowledgeBase::getName, requested);
        }
    }

    private void applyDescriptionIfPresent(KnowledgeBase kb, Map<String, Object> body,
                                           LambdaUpdateWrapper<KnowledgeBase> upd) {
        if (body.containsKey("description")) {
            // 默认库（问渠）描述固定：与名称/图标同为身份字段（fail-loud；等值提交放行，旧前端整单保存不受影响）
            String reqDesc = str(body.get("description"));
            String curDesc = kb.getDescription();
            boolean sameDesc = java.util.Objects.equals(
                    reqDesc == null ? null : reqDesc.trim(),
                    curDesc == null ? null : curDesc.trim());
            if (kb.getIsDefault() != null && kb.getIsDefault() == 1 && !sameDesc) {
                throw new com.wenqu.ai.common.BizException("默认知识库「" + kb.getName() + "」的描述不可修改");
            }
            upd.set(KnowledgeBase::getDescription, reqDesc);
        }
    }

    private static void applyIconIfPresent(boolean isDefaultRow, Map<String, Object> body,
                                           LambdaUpdateWrapper<KnowledgeBase> upd) {
        if (body.containsKey("icon")) {
            String icon = iconOf(body.get("icon"));
            if (isDefaultRow && !ICON_BRAND.equals(icon)) {
                throw new com.wenqu.ai.common.BizException("默认知识库固定使用问渠品牌标，图标不可修改");
            }
            if (!isDefaultRow && ICON_BRAND.equals(icon)) {
                throw new com.wenqu.ai.common.BizException("问渠品牌标为默认知识库专属，其它知识库不可使用");
            }
            upd.set(KnowledgeBase::getIcon, icon);
        }
    }

    private static String applyQueryParams(KnowledgeBase kb, Map<String, Object> body,
                                           LambdaUpdateWrapper<KnowledgeBase> upd) {
        String nextQueryParams = kb.getQueryParams();
        if (body.containsKey("queryParams")) {
            nextQueryParams = KbParamCodec.normalize(str(body.get("queryParams")));
            upd.set(KnowledgeBase::getQueryParams, nextQueryParams);
        }
        return nextQueryParams;
    }

    private static void applyParseParams(Map<String, Object> body, LambdaUpdateWrapper<KnowledgeBase> upd) {
        if (body.containsKey("parseParams")){ upd.set(KnowledgeBase::getParseParams, str(body.get("parseParams"))); }
    }

    private void applyEmbeddingRefIfPresent(Map<String, Object> body, LambdaUpdateWrapper<KnowledgeBase> upd) {
        if (body.containsKey("embeddingRef")) {
            // 归属校验按**当前操作者**判（create/update 都只在请求线程里被控制器调用；
            // 能走到这里的操作者即该库的管理者，见 KnowledgeBaseController 的资源级判定）
            String newRef = validateEmbeddingRef(str(body.get("embeddingRef")),
                    com.wenqu.ai.util.RequestUser.uid(), com.wenqu.ai.util.RequestUser.role());
            upd.set(KnowledgeBase::getEmbeddingRef, newRef);
            // 模型切换：旧维度作废，但立即探新模型的维度登记——不留空是为了让换模型后的
            // 删文档/清索引等后台动作不必再远程探维度（换模型本就是用户主动操作，此刻探一次合理）。
            // 重嵌成功后 DocumentService.reembedKbAsync 会以实际维度再回写校正。
            upd.set(KnowledgeBase::getEmbeddingDimensions, probeEmbeddingDimension(newRef));
        }
    }

    private static int applyGraphEnabled(KnowledgeBase kb, Map<String, Object> body,
                                         LambdaUpdateWrapper<KnowledgeBase> upd) {
        int resultingGraph = kb.getGraphEnabled() == null ? 0 : kb.getGraphEnabled();
        if (body.containsKey("graphEnabled")) {
            Object v = body.get("graphEnabled");
            boolean on = Boolean.TRUE.equals(v) || "1".equals(String.valueOf(v)) || Integer.valueOf(1).equals(v);
            upd.set(KnowledgeBase::getGraphEnabled, on ? 1 : 0);
            resultingGraph = on ? 1 : 0;
        }
        return resultingGraph;
    }

    private String applyGraphModelRef(KnowledgeBase kb, Map<String, Object> body,
                                      LambdaUpdateWrapper<KnowledgeBase> upd) {
        String resultingGraphRef = kb.getGraphModelRef();
        if (body.containsKey("graphModelRef")) {
            resultingGraphRef = validateGraphModelRef(str(body.get("graphModelRef")));
            upd.set(KnowledgeBase::getGraphModelRef, resultingGraphRef);
        }
        return resultingGraphRef;
    }

    private void validateChangedParamRefsIfNeeded(KnowledgeBase kb, Map<String, Object> body, String nextQueryParams) {
        // 库级参数里的模型引用归属校验（仅校验本次变更的引用；未变更的存量直通）
        if (body.containsKey("queryParams") || body.containsKey("parseParams")) {
            String refOwner = kb.getCreatedBy() == null || kb.getCreatedBy().isBlank()
                    ? com.wenqu.ai.util.RequestUser.uid() : kb.getCreatedBy();
            validateChangedQueryParamRefs(kb.getQueryParams(), nextQueryParams, refOwner,
                    com.wenqu.ai.util.RequestUser.uid(), com.wenqu.ai.util.RequestUser.role());
            validateChangedParseParamRefs(kb.getParseParams(),
                    body.containsKey("parseParams") ? str(body.get("parseParams")) : kb.getParseParams(),
                    refOwner, com.wenqu.ai.util.RequestUser.uid(), com.wenqu.ai.util.RequestUser.role());
        }
    }

    /**
     * 逻辑删除知识库自身（删库行 + 摘智能体引用 + 清向量索引）。
     * <p><b>级联删除由调用方负责</b>：删库接口会先 {@code DocumentService.purgeByKb(id)} 把本库全部
     * 文档（含回收站）与库级图谱彻底清掉，再调本方法删库本体——避免「库删了、文档还在」导致文档失去归属、
     * 检索范围突变、向量成孤儿索引。本方法只做兜底：若仍检测到活跃文档（级联清理后并发新增等极端情况），
     * 拒绝删库本体，保护残留文档不失去归属。
     *
     * @return null 表示可删并已删除；否则返回不可删的原因
     */
    public String delete(String id) {
        KnowledgeBase kb = kbMapper.selectById(id);
        if (kb == null){ return "知识库不存在"; }
        if (kb.getIsDefault() != null && kb.getIsDefault() == 1){ return "默认知识库不可删除"; }
        if (kb.getBuiltin() != null && kb.getBuiltin() == 1){ return "官方内置知识库不可删除（内容随版本自动同步）"; }
        // 兜底：级联清理后理论上已无活跃文档；若仍有（并发新增等），拒绝删库本体而非留下孤儿文档
        long n = docMapper.selectCount(new LambdaQueryWrapper<AiDocument>().eq(AiDocument::getKbId, id));
        if (n > 0){ return "该知识库下仍有 " + n + " 个文档未完成清理，请稍后重试删除"; }
        // 必须走 deleteById（MyBatis-Plus 的逻辑删除语句）：deleted 是全局 logic-delete-field，
        // updateById 生成的 SET 子句会剔除该列（只在 WHERE 补 deleted=0）⇒
        // 「setDeleted(1) + updateById」静默无效，库删了还在列表里（与产物删除同一坑）。
        // update_time 由库侧 `on update CURRENT_TIMESTAMP` 随本行 UPDATE 自动刷新。
        kbMapper.deleteById(id);
        defaultIdByUid.clear();
        // 级联清理：从关联智能体（含子智能体）的 knowledgeBaseIds 里摘除本库 ID，避免悬挂引用
        cleanupAgentReferences(id);
        // 级联清理：本库独立向量索引 + 其 JSON 向量数据。
        // 不清会留下「孤儿索引」——库已删但 wenqu-kb-{id} 与 ai:chunkkb-{id}:* 常驻 Redis，
        // 既占内存（每条向量按维度数×4 字节，1024 维≈4KB/条），又会让人误以为该库仍可检索
        // （检索侧按 customKbs() 展开可见库，已删库不在其中故不会真被路由到，
        //  但残留数据不会被任何路径回收）。
        cleanupVectorIndex(id);
        return null;
    }

    /**
     * 删除本库向量索引与其 JSON 向量数据（库删除时调用；best-effort，失败不阻断删库）。
     *
     * <p><b>为什么必须清</b>：{@link KbVectorStoreRegistry#dropKbIndex} 用的是
     * {@code FT.DROPINDEX ... DD}（连数据删除），正是重嵌/清空绑定场景要的行为；
     * 但删库场景同样适用——库都没了，向量留着毫无意义。
     *
     * <p><b>失败不阻断删库</b>：删库是用户的显式意图，不能因为 Redis 抖动就失败
     * （否则用户会看到「删除失败」却其实库已删或反之）。残留数据最坏是占内存 + 成孤儿索引，
     * 可事后手工清理，<b>不构成正确性风险</b>（检索路由按 {@code customKbs()} 走，已删库不会被命中）。
     */
    private void cleanupVectorIndex(String kbId) {
        try {
            kbVectorStores.dropKbIndex(kbId);
            // dropKbIndex 已含「移除进程内缓存实例」，这里无需再 remove
        } catch (Exception e) {
            log.warn("[KB] 清理知识库 {} 的向量索引失败（残留数据可手工清理，不影响删库）: {}",
                    kbId, e.getMessage());
        }
    }

    /** 知识库删除后同步摘除各智能体对它的引用（由绑定门面统一处理 Agent 表写，不再跨领域直改）。 */
    private void cleanupAgentReferences(String kbId) {
        bindingService.removeKnowledgeReference(kbId);
    }

    /**
     * 校验并归一化本库绑定向量模型引用：**必填且必须为可解析的供应商引用**——向量空间与索引一一对应，
     * 没有任何运行时兜底（全局 embedding.* 网关与遗留裸模型名回落已移除，须使用可解析的供应商引用）。
     * <p>
     * 归属校验：引用必须对「绑定人」可用（仅该用户自己登记的供应商；管理员级另可见全部）——
     * 否则会出现「张三的知识库挂在李四的 Key 上」。
     *
     * @param ref  前端提交的向量模型引用
     * @param uid  操作者 uid（知识库归属人）
     * @param role 操作者角色编码
     * @return 归一化后的引用（trim 后）
     */
    public String validateEmbeddingRef(String ref, String uid, String role) {
        String v = ref == null ? "" : ref.trim();
        if (v.isEmpty()) {
            throw new com.wenqu.ai.common.BizException("请为本知识库选择向量模型（必填）");
        }
        modelRegistryService.assertUsable(v, uid, role);
        if (modelRegistryService.resolveReference(v) == null) {
            throw new com.wenqu.ai.common.BizException("向量模型无效或已被删除，请重新选择");
        }
        String type = modelRegistryService.referenceType(v);
        if (type != null && !com.wenqu.ai.service.model.ModelRegistryService.TYPE_EMBEDDING.equals(type)) {
            throw new com.wenqu.ai.common.BizException("知识库向量模型需为向量类型（当前所选为 " + type + " 类型）");
        }
        return v;
    }

    /**
     * 探测向量模型维度，供库级登记（{@code embedding_dimensions}）。
     *
     * <p><b>为什么建库/换模型时就要探</b>：维度只用于「取维度」这一件事，而
     * {@code RedisVectorStore} 的删除、建 schema 都会取它（Spring AI 1.1.8 查不到内置维度表
     * 就真发一次 embedding 请求）。不在这里登记，那些<b>与用户无关的后台动作</b>——删文档、
     * 删块、清索引、定时任务清库——每次都要打网关，持续消耗本库绑定供应商的额度；
     * 额度耗尽时更连带「文档删不掉」（删除链路在建埋点上下文时先取维度）。
     *
     * <p><b>探测失败不阻断保存</b>：维度只是缓存值，未登记时后续仍会回落远程探测。
     * 但要 WARN 留痕——否则表现为「偶发地删文档失败」，无从追查。
     */
    private Integer probeEmbeddingDimension(String ref) {
        try {
            int dim = dynamicEmbeddingModel.forRef(ref).dimensions();
            return dim > 0 ? dim : null;
        } catch (Exception e) {
            log.warn("[KB-VEC] 向量模型 {} 维度探测失败（不影响保存，维度留空后续按需回落探测）: {}",
                    ref, e.getMessage());
            return null;
        }
    }

    /**
     * 库级参数（queryParams / parseParams）里模型引用的归属校验：新增/变更的引用必须对
     * 「库主或当前操作者」可用——防构造请求把重排/视觉引用指到第三方的供应商上（借用他人 Key）。
     * 两人都属该库的合法配置者（共享管理场景各用各的模型），故任一归属即放行。
     * 未变更的存量引用放行：用现状值回刷旧库时可能已不满足新口径，
     * "改个名字"不应被历史数据卡住（真正防的是"把引用改到别人头上"这个动作）。
     */
    private void validateChangedQueryParamRefs(String oldQuery, String newQuery, String ownerUid,
                                               String uid, String role) {
        checkChangedRef(strJsonAttr(oldQuery, "rerank.model"), strJsonAttr(newQuery, "rerank.model"), ownerUid, uid,
                role);
    }

    private void validateChangedParseParamRefs(String oldParse, String newParse, String ownerUid,
                                               String uid, String role) {
        checkChangedRef(strJsonAttr(oldParse, "visionRef"), strJsonAttr(newParse, "visionRef"), ownerUid, uid, role);
        checkChangedRef(strJsonAttr(oldParse, "ocrRef"), strJsonAttr(newParse, "ocrRef"), ownerUid, uid, role);
    }

    private void checkChangedRef(String oldRef, String newRef, String ownerUid, String uid, String role) {
        if (newRef == null || newRef.isBlank()){ return; }// 清空/未设置：无引用// 清空/未设置：无引用
        if (newRef.equals(oldRef == null ? "" : oldRef.trim())){ return; }// 未变更：存量直通// 未变更：存量直通
        try {
            modelRegistryService.assertUsable(newRef, ownerUid, "");
        } catch (com.wenqu.ai.common.BizException e) {
            modelRegistryService.assertUsable(newRef, uid, role);                // 操作者自己的模型同样放行
        }
    }

    /** 读 JSON 字符串对象的指定属性（解析失败/非对象返回 null——参数 JSON 的合法性由各消费方兜底） */
    private static String strJsonAttr(String json, String attr) {
        if (json == null || json.isBlank()){ return null; }
        try {
            var o = com.alibaba.fastjson2.JSON.parseObject(json);
            return o == null ? null : o.getString(attr);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * GraphRAG 抽取模型校验（库级，可空=回落全局）：非空时必须可解析、对库主可用、且为对话类型
     * （chat/omni——全模态本质是对话模型，与 WorkflowEngine 的 chat 闸门同口径）。
     * 与 {@link #validateEmbeddingRef} 同口径（谁建库用谁的模型），差别在不强制必填。
     */
    public String validateGraphModelRef(String ref) {
        String v = ref == null ? "" : ref.trim();
        if (v.isEmpty()){ return null; }
        if (modelRegistryService.resolveReference(v) == null) {
            throw new com.wenqu.ai.common.BizException("GraphRAG 抽取模型无效或已被删除，请重新选择");
        }
        String type = modelRegistryService.referenceType(v);
        if (type != null && !com.wenqu.ai.service.model.ModelRegistryService.TYPE_CHAT.equals(type)
                && !com.wenqu.ai.service.model.ModelRegistryService.TYPE_OMNI.equals(type)) {
            throw new com.wenqu.ai.common.BizException("GraphRAG 抽取模型需为聊天类型（当前所选为 " + type + " 类型）");
        }
        return v;
    }

    /**
     * 开启 GraphRAG 时的抽取模型把关：库级引用优先，空则回落**库主个人默认聊天模型**
     * （User.defaultModel——uid 由调用方传库主：抽取异步执行、没有请求线程，运行时判权只认库主）。
     * 保存时即校验"对库主可用"——抽取是异步任务、没有请求身份，运行时判权只按库主，
     * 非库主可用的模型（他人个人供应商）必然被拒，不能等到抽取时才发现。
     */
    private void ensureGraphModelUsable(int graphEnabled, String kbRef, String uid, String role) {
        if (graphEnabled != 1){ return; }
        String effective = kbRef == null || kbRef.isBlank() ? "" : kbRef.trim();
        if (effective.isEmpty()) {
            var owner = userMapper.selectById(uid);
            effective = owner == null || owner.getDefaultModel() == null ? "" : owner.getDefaultModel().trim();
        }
        if (effective.isEmpty()) {
            throw new com.wenqu.ai.common.BizException(
                    "开启 GraphRAG 需先选择抽取模型（本库未绑定，库主也未设置个人默认聊天模型）");
        }
        try {
            modelRegistryService.assertUsable(effective, uid, role);
        } catch (com.wenqu.ai.common.BizException e) {
            // 补 GraphRAG 上下文：用户看到"无法使用"时未必知道生效的是库级绑定还是系统兜底模型
            throw new com.wenqu.ai.common.BizException("GraphRAG 抽取模型不可用：" + e.getMessage()
                    + "（请在知识库编辑里选择你登记过的聊天模型）");
        }
        String type = modelRegistryService.referenceType(effective);
        if (type != null && !com.wenqu.ai.service.model.ModelRegistryService.TYPE_CHAT.equals(type)
                && !com.wenqu.ai.service.model.ModelRegistryService.TYPE_OMNI.equals(type)) {
            throw new com.wenqu.ai.common.BizException("GraphRAG 抽取模型需为聊天类型（当前生效配置为 " + type + " 类型）");
        }
    }

    /** 绑定了向量模型的未删除知识库（per-KB 向量索引按此枚举；向量模型必绑后即全部知识库） */
    public List<KnowledgeBase> listCustomEmbedding() {
        return kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getDeleted, 0)
                .isNotNull(KnowledgeBase::getEmbeddingRef)
                .ne(KnowledgeBase::getEmbeddingRef, ""));
    }

    // ==================== 检索侧支撑 ====================

    /**
     * 个人默认知识库 id（get-or-create，懒创建）：每人一个「问渠」（is_default=1 且 created_by=本人），
     * 未指定归属的上传/导入/移库都落进自己的默认库。自动创建的库<b>不绑定向量模型</b>——
     * 绑定归使用者（只能用自己登记的供应商），首次使用前在知识库页自行绑定（storeForKb 对空绑定 fail-loud）。
     */
    public String defaultId(String uid) {
        if (uid == null || uid.isBlank() || com.wenqu.ai.util.RequestUser.SYSTEM.equals(uid)) {
            throw new com.wenqu.ai.common.BizException(401, "请先登录");
        }
        String owner = uid.trim();
        String cached = defaultIdByUid.get(owner);
        if (cached != null){ return cached; }
        synchronized (this) {
            cached = defaultIdByUid.get(owner);
            if (cached != null){ return cached; }
            KnowledgeBase def = kbMapper.selectOne(new LambdaQueryWrapper<KnowledgeBase>()
                    .eq(KnowledgeBase::getIsDefault, 1)
                    .eq(KnowledgeBase::getCreatedBy, owner)
                    .eq(KnowledgeBase::getDeleted, 0)
                    .last("LIMIT 1"));
            if (def == null) {
                def = new KnowledgeBase();
                def.setName(BUILTIN_NAME);
                def.setDescription(DEFAULT_DESC);
                def.setIsDefault(1);
                // 默认库恒为问渠品牌标（与新建/编辑的强制口径一致）
                def.setIcon(ICON_BRAND);
                def.setDeleted(0);
                def.setCreatedBy(owner);
                var now = LocalDateTime.now();
                def.setCreateTime(now);
                def.setUpdateTime(now);
                kbMapper.insert(def);
                log.info("[KB] 已为用户 {} 懒创建个人默认知识库「问渠」: {}（未绑定向量模型，使用前请先绑定）",
                        owner, def.getId());
            } else if (def.getId() == null || def.getId().isBlank()) {
                // 历史空主键行：ASSIGN_UUID 只补 null 不补 ''，空 id 会让编辑保存 404——触达即自愈
                healEmptyDefaultId(def);
            }
            defaultIdByUid.put(owner, def.getId());
            return def.getId();
        }
    }


    /**
     * 空主键默认库自愈本体：换新 id（兼容 '' 与 NULL）+ 迁移 kb_id 空值的历史文档引用。
     * <p>同一事务内完成；用「条件更新影响行数」判胜负替代进程内 synchronized——并发时只有赢家
     * 拿到新 id，输家重新读取赢家写入的 id，跨副本同样成立。
     */
    private void healEmptyDefaultId(KnowledgeBase def) {
        String newId = transactionTemplate.execute(status -> {
            String candidate = java.util.UUID.randomUUID().toString();
            // 只改本用户的默认标记行：不能把其它历史空主键行一并改成同一个 id（主键冲突）
            LambdaUpdateWrapper<KnowledgeBase> healKb = new LambdaUpdateWrapper<KnowledgeBase>()
                    .eq(KnowledgeBase::getIsDefault, 1)
                    .and(w -> w.eq(KnowledgeBase::getId, "").or().isNull(KnowledgeBase::getId))
                    .set(KnowledgeBase::getId, candidate);
            if (def.getCreatedBy() != null) {
                healKb.eq(KnowledgeBase::getCreatedBy, def.getCreatedBy());
            }
            int moved = kbMapper.update(null, healKb);
            if (moved <= 0) {
                return null;
            }
            docMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                    .eq(AiDocument::getKbId, "")
                    .or()
                    .isNull(AiDocument::getKbId)
                    .set(AiDocument::getKbId, candidate));
            return candidate;
        });
        if (newId != null) {
            def.setId(newId);
            log.warn("[KB] 默认知识库主键为空（历史数据），已自愈为新 id {}", newId);
            return;
        }
        // 输给并发方：重读对方已写入的 id，避免把引用迁到自己的候选 id
        KnowledgeBase fresh = def.getCreatedBy() == null ? null
                : kbMapper.selectOne(new LambdaQueryWrapper<KnowledgeBase>()
                        .eq(KnowledgeBase::getIsDefault, 1)
                        .eq(KnowledgeBase::getCreatedBy, def.getCreatedBy())
                        .eq(KnowledgeBase::getDeleted, 0)
                        .last("LIMIT 1"));
        if (fresh != null && fresh.getId() != null && !fresh.getId().isBlank()) {
            def.setId(fresh.getId());
        }
    }

    /**
     * 库 ID 集合 → 文档 ID 集合（检索按库过滤用）。文档 kb_id 必填。
     *
     * @return 文档 ID 集合；入参为空返回空集合
     */
    public Set<String> docIdsOf(Collection<String> kbIds) {
        if (kbIds == null || kbIds.isEmpty()){ return Set.of(); }
        Set<String> ids = new LinkedHashSet<>();
        for (AiDocument d : docMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                .select(AiDocument::getId)
                .in(AiDocument::getKbId, kbIds))) {
            if (d.getId() != null){ ids.add(d.getId()); }
        }
        return ids;
    }

    /**
     * 把文档移到某个知识库（文档管理页切换归属用）；kbId 空 = 移入**当前用户**的默认库（显式写库 ID）。
     *
     * @param uid 操作者 uid（默认库按人解析）
     * @return false 表示文档不存在
     */
    public boolean moveDoc(String docId, String kbId, String uid) {
        AiDocument doc = docMapper.selectById(docId);
        if (doc == null){ return false; }
        String target = kbId == null || kbId.isBlank() ? defaultId(uid) : kbId.trim();
        // 显式 set：避免 NOT_NULL 策略跳过导致移动静默失效
        docMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                .eq(AiDocument::getId, docId)
                .set(AiDocument::getKbId, target)
                .set(AiDocument::getUpdateTime, LocalDateTime.now()));
        return true;
    }

    /** 各库的文档数量（列表页展示用）：key=库ID */
    public Map<String, Integer> docCounts() {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (KnowledgeBase kb : list()) {
            long n = docMapper.selectCount(new LambdaQueryWrapper<AiDocument>().eq(AiDocument::getKbId, kb.getId()));
            m.put(kb.getId(), (int) n);
        }
        return m;
    }

    /** 列表页用：库 + 文档数 + 是否默认（默认不含已归档） */
    public List<KbRowVo> listWithCounts() {
        return listWithCounts(false);
    }

    /** @param includeArchived true=包含已归档库（知识库页筛选/恢复用） */
    public List<KbRowVo> listWithCounts(boolean includeArchived) {
        Map<String, Integer> counts = docCounts();
        List<KbRowVo> out = new ArrayList<>();
        for (KnowledgeBase kb : list(includeArchived)) {
            // 图标/向量引用/图谱开关/内置标记都随列表下发：卡片渲染与编辑弹窗回显的唯一来源
            out.add(KbRowVo.of(kb, counts.getOrDefault(kb.getId(), 0)));
        }
        return out;
    }

    // ==================== 内部工具 ====================

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    /** 图标归一化（与智能体 asText 同口径）：null/空串 → null（默认展示）；超长截断到 32（列宽 VARCHAR(32)） */
    private static String iconOf(Object o) {
        if (o == null){ return null; }
        String v = String.valueOf(o).trim();
        if (v.isEmpty()){ return null; }
        return v.length() > 32 ? v.substring(0, 32) : v;
    }

    private static int toInt(Object o, int def) {
        if (o == null){ return def; }
        if (o instanceof Number n){ return n.intValue(); }
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }

    /** 解析「逗号分隔 id」为集合（智能体的 knowledgeBaseIds 用） */
    public static Set<String> splitIds(String csv) {
        Set<String> s = new HashSet<>();
        if (csv == null || csv.isBlank()){ return s; }
        for (String p : csv.split(",")) {
            String t = p.trim();
            if (!t.isEmpty()){ s.add(t); }
        }
        return s;
    }
}
