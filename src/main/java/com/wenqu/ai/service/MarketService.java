package com.wenqu.ai.service;

import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.vo.market.MarketCountsVo;
import com.wenqu.ai.vo.market.MarketDetailVo;
import com.wenqu.ai.vo.market.MarketInstallVo;
import com.wenqu.ai.vo.market.MarketInstalledPageVo;
import com.wenqu.ai.vo.market.MarketItemVo;
import com.wenqu.ai.vo.market.MarketStatsVo;
import com.wenqu.ai.vo.market.MarketUpdatesVo;
import com.wenqu.ai.vo.market.MarketVersionsVo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 市场：上架 → 发现 → 一键安装。物品类型（{@code item_type}）：
 * <ul>
 *   <li><b>skill</b> 技能：payload = zip 快照，安装 = 复制进本人技能目录（与上传 zip 同校验链）；</li>
 *   <li><b>agent</b> 应用模板：payload = {agent 配置快照, 可选绑定工作流 DSL}，安装 = <b>fork</b>
 *       成安装人自己的智能体（引用按安装人权限裁剪并逐项告警）；</li>
 *   <li><b>workflow</b> 工作流：payload = {name, description, dsl}，安装 = 创建为自己的草稿；</li>
 *   <li>官方条目（{@code author_uid=system}，内置模板启动期种入）：显示「平台官方」，不可删只可下架。</li>
 * </ul>
 *
 * <h3>核心语义：安装即复制（fork）</h3>
 * 物品包是上架那一刻的<b>快照</b>（skill=zip、agent/workflow=JSON，落 {@code user-data/market/{type}/{id}}），
 * 安装把快照完整复制进用户自己的资产，装完与市场条目再无引用关系——
 * 与全平台「业务资产归使用者」的所有权约定一致。因此：
 * <ul>
 *   <li>没有订阅/运行时依赖：作者改版、下架、删除都不影响已装副本；</li>
 *   <li>「有更新」由<b>内容指纹</b>（快照文件的 SHA-256）驱动，不依赖版本号——
 *       作者忘升版本号也能检出内容变化，反之只改市场卡片文案（简介/标签）不会误报；</li>
 *   <li>上架校验链与普通用户上传完全相同（市场快照内容来自其他用户，信任边界不放宽）。</li>
 * </ul>
 *
 * @author yuanke
 */
@Service
public class MarketService {

    /** 安装流水保留天数（作者趋势/最近安装人；固定口径，不做配置项） */
    public static final int INSTALL_LOG_RETENTION_DAYS = MarketStatsService.INSTALL_LOG_RETENTION_DAYS;

    private final MarketAccessGuard guard;
    private final MarketQueryService queryService;
    private final MarketPublishService publishService;
    private final MarketMcpCatalogService mcpCatalogService;
    private final MarketRemovalService removalService;
    private final MarketInstallService installService;
    private final MarketStatsService statsService;

    @Autowired
    public MarketService(MarketDeps deps) {
        MarketAccessGuard accessGuard = new MarketAccessGuard(deps.itemMapper, deps.installMapper, deps.roleService);
        MarketViewAssembler viewAssembler = new MarketViewAssembler(
                deps.userMapper, deps.userMcpMapper, deps.payloadStore);
        MarketPublishPayloadBuilder payloadBuilder = new MarketPublishPayloadBuilder(
                deps.skillStore, deps.agentService, deps.workflowService, deps.payloadStore);
        this.guard = accessGuard;
        this.queryService = new MarketQueryService(deps.itemMapper, deps.versionMapper, deps.userMcpMapper,
                deps.payloadStore, accessGuard, viewAssembler);
        this.publishService = new MarketPublishService(deps.itemMapper, deps.payloadStore, deps.audit,
                deps.txManager, accessGuard, viewAssembler, deps.versionMapper, payloadBuilder);
        this.mcpCatalogService = new MarketMcpCatalogService(deps.itemMapper, deps.payloadStore, deps.audit,
                accessGuard, viewAssembler, deps.versionMapper, payloadBuilder);
        this.removalService = new MarketRemovalService(deps.itemMapper, deps.installMapper, deps.installLogMapper,
                deps.payloadStore, deps.audit, accessGuard, deps.versionMapper);
        MarketAgentForker agentForker = new MarketAgentForker(deps.agentService, deps.kbMapper,
                deps.userMcpMapper, deps.skillStore, deps.visibility, deps.userRoleService, deps.userMapper);
        MarketMcpInstallService mcpInstall = new MarketMcpInstallService(deps.userMcpMapper,
                deps.mcpClientService, deps.payloadStore, deps.audit);
        MarketInstallRecorder installRecorder = new MarketInstallRecorder(deps.installMapper,
                deps.itemMapper, deps.installLogMapper, deps.audit, viewAssembler);
        this.installService = new MarketInstallService(accessGuard, deps.skillStore, deps.workflowService,
                deps.payloadStore, agentForker, mcpInstall, installRecorder);
        this.statsService = new MarketStatsService(deps.itemMapper, deps.installLogMapper, viewAssembler);
    }

    /**
     * 兼容旧测试直接构造的签名（17 个历史参与方按原顺序传入并由 {@link MarketDeps#of} 装配）；
     * Spring 注入走 {@link MarketService#MarketService(MarketDeps)}。
     */
    MarketService(Object itemMapper, Object installMapper, Object versionMapper,
                  Object installLogMapper, Object skillStore, Object userMapper,
                  Object roleService, Object agentService, Object workflowService,
                  Object kbMapper, Object userMcpMapper, Object mcpClientService,
                  Object visibility, Object userRoleService, Object payloadStore,
                  Object audit, Object txManager) {
        this(MarketDeps.of(itemMapper, installMapper, versionMapper, installLogMapper,
                skillStore, userMapper, roleService, agentService, workflowService, kbMapper,
                userMcpMapper, mcpClientService, visibility, userRoleService, payloadStore, audit, txManager));
    }

    // ==================== 读：列表 / 详情 ====================

    /**
     * 市场列表：上架中的物品 + 我自己上架的（含已下架，便于重新上架）。
     * 每条带 installed / hasUpdate / mine 徽标与作者显示名。
     *
     * <p>排序只接受白名单（update_time / install_count），分页在 SQL 层完成；
     * 越界参数按默认值收口，避免把前端传来的任意值拼进 LIMIT。</p>
     */
    /** 市场列表查询包：用户/类型/关键词/标签/仅自己/排序/分页。 */
    public record ListReq(String uid, String type, String keyword, String tag, boolean mineOnly,
                          String sort, int page, int pageSize) {
    }

    public List<MarketItemVo> list(ListReq req) {
        return queryService.list(req.uid(), req.type(), req.keyword(), req.tag(), req.mineOnly(),
                req.sort(), req.page(), req.pageSize());
    }

    /** 列表总数（与列表同筛选条件；排序与分页不参与）。 */
    public long total(String uid, String type, String keyword, String tag, boolean mineOnly) {
        return queryService.total(uid, type, keyword, tag, mineOnly);
    }

    /**
     * 我安装的：安装记录 join 现存条目，按最近一次安装时间倒序。
     * <p>个人安装量小，筛选与分页在内存完成；条目被删除时安装记录已随删除清理，不会出现幽灵行。</p>
     */
    public MarketInstalledPageVo installed(String uid, String type, String keyword, int page, int pageSize) {
        return queryService.installed(uid, type, keyword, page, pageSize);
    }

    /**
     * 可更新清单：已装、条目仍上架中且内容指纹变化。
     * MCP 没有覆盖更新动作（目录只负责首次接入），不参与更新与批量更新。
     */
    public MarketUpdatesVo updates(String uid) {
        return queryService.updates(uid);
    }

    /**
     * 版本历史 + 已装版本之后的新说明（更新弹窗用）。
     * <p>匹配用内容指纹而不是版本号：作者忘升版本号时仍能正确切出「装后新增的说明」。</p>
     */
    public MarketVersionsVo versions(String uid, String id) {
        return queryService.versions(uid, id);
    }

    /** 编辑展示信息：只动卡片文案，不动快照、版本与指纹，因此不会产生新版本、不会触发「有更新」。 */
    public MarketItemVo updateMeta(String uid, String id, String summary, String description, String tags) {
        return publishService.updateMeta(uid, id, summary, description, tags);
    }

    /** 作者数据：近 N 天安装趋势 + 最近安装人（流水聚合，仅作者/管理员可看）。 */
    public MarketStatsVo myStats(String uid, int days) {
        return statsService.myStats(uid, days);
    }

    /** 安装流水清理：保留期外的行直接删（固定 180 天，由调度中心按清理节拍调用）。 */
    public void cleanupInstallLogs() {
        statsService.cleanupInstallLogs();
    }

    /**
     * 页签计数：三个类型页签各数自己那一类，「我的上架」跨类型。
     * 计数不能跟着当前页签的类型过滤，否则切页签时三个角标会全变成同一类物品的数量。
     * 与列表共用关键词/标签条件；不套列表的条数上限，因此列表被截断时计数仍是全量。
     */
    public MarketCountsVo counts(String uid, String keyword, String tag) {
        return queryService.counts(uid, keyword, tag);
    }

    /** 详情：元信息 + 详细介绍 + 内容预览（skill=SKILL.md 原文；agent/workflow/mcp=载荷 JSON，装前可审阅）。 */
    public MarketDetailVo detail(String uid, String id) {
        return queryService.detail(uid, id);
    }

    // ==================== 上架 ====================

    /**
     * 上架（三类型）：skill=自己安装的技能（ref=技能名）；agent=自己可管理的智能体（ref=agentId）；
     * workflow=自己可管理的工作流（ref=workflowId）。
     * <p>同一作者同 item_type + item_key 重复上架 = 更新同一条（快照覆盖、重新上架）。
     * 更新要求内容指纹真的变化，并且必须填写「这次改了什么」——装过的人会看到这段说明；
     * 只改卡片文案请走 {@link #updateMeta}，不会产生新版本。</p>
     */
    /** 市场上架载荷：用户/类型/引用 + 卡片文案 + 版本与发布说明。 */
    public record PublishReq(String uid, String type, String ref, String summary, String description,
                             String tags, String version, String releaseNote) {
    }

    public MarketItemVo publish(PublishReq req) {
        return publishService.publish(req.uid(), req.type(), req.ref(), req.summary(), req.description(),
                req.tags(), req.version(), req.releaseNote());
    }

    /**
     * MCP 目录条目上架（<b>仅管理员</b>）：没有 ref 概念，管理员直接登记服务地址——
     * 不允许普通用户上架（目录面向全员展示，会变成内网地址外泄与 SSRF 放大面）。
     * <p>payload 只存 {@code {name, url, type, requiresAuth}}，<b>永不收凭据</b>（headers 由安装人
     * 在 MCP 页自行补充）；条目统一 {@code author_uid=system}（平台官方），重复保存同名 = 更新同一条。
     */
    @Transactional(rollbackFor = Exception.class)
    public MarketItemVo publishMcp(String uid, Map<String, Object> body) {
        return mcpCatalogService.publishMcp(uid, body);
    }

    // ==================== 安装 ====================

    /**
     * 一键安装（安装即复制）：
     * <ul>
     *   <li>skill：快照 zip → 本人技能目录（与上传 zip 同校验链），同名时按 overwrite 决定是否整包替换；</li>
     *   <li>agent / workflow：<b>每次安装都是新建一份</b>（fork），无同名冲突概念，overwrite 不参与；
     *       智能体模板里的引用（知识库 / MCP / 技能 / 绑定工作流）按安装人权限裁剪，逐项告警放进 warnings。</li>
     *   <li>mcp：落一条安装人自己的 c_ai_user_mcp（只含地址与传输类型，凭据由安装人后续补充），
     *       同名同址拒绝重复安装、同名不同址拒绝静默覆盖，超限走每人 10 个的既有配额。</li>
     * </ul>
     */
    public MarketInstallVo install(String uid, String id, boolean overwrite) {
        return installService.install(uid, id, overwrite);
    }

    // ==================== 管理：状态 / 删除 ====================

    /** 上架人/管理员：上下架。下架后列表不可见、安装被拒；已装副本不受影响。 */
    public MarketItemVo setStatus(String uid, String id, boolean online) {
        return publishService.setStatus(uid, id, online);
    }

    /** 上架人/管理员：删除条目（连快照与安装记录；已装进别人目录的技能副本动不了，也不该动）。 */
    @Transactional(rollbackFor = Exception.class)
    public void delete(String uid, String id) {
        removalService.delete(uid, id);
    }

    /** 下载快照包（装前留档/离线分发）：可见即可下（市场物品本身是公开内容）。 */
    public Path payloadZip(String uid, String id) {
        return queryService.payloadZip(uid, id);
    }

    public MarketItem requireItem(String id) {
        return guard.requireItem(id);
    }

    /** 写一条版本历史并裁剪到最近 20 条（版本号只展示，匹配与排序用时间）。 */
    void recordVersion(MarketItem item, String note) {
        publishService.recordVersion(item, note);
    }
}
