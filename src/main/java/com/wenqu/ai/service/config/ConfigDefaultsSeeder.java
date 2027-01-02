package com.wenqu.ai.service.config;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.config.ConfigSchemaService;
import lombok.RequiredArgsConstructor;

/**
 * 配置默认值种子表（从 {@link ConfigService#defaults()} 抽出的装配协作者）。
 *
 * <p>基座来自 config-schema.json 的 storedDefaults()（字段定义单一源），这里只覆盖 env/properties
 * 动态值与隐藏/部署项。新增带 def 的 schema 字段即使不写 d.put 也会自动进入默认值。
 * 无状态读取：不改库、不广播，只产出「键 → 默认值字符串」。
 */
@Component
@RequiredArgsConstructor
public class ConfigDefaultsSeeder {

    private final Environment environment;
    private final ConfigSchemaService schema;
    private final AppProperties properties;

    private String env(String key, String def) {
        String v = environment.getProperty(key);
        return v == null || v.isBlank() ? def : v;
    }

    public Map<String, String> seed() {
        // 基座来自 config-schema.json（字段定义单一源）；下面只覆盖 env/properties 动态值与隐藏/部署项。
        Map<String, String> d = new LinkedHashMap<>(schema.storedDefaults());
        seedPart1(d);
        seedPart2(d);
        seedPart3(d);
        return d;
    }

    private void seedPart1(Map<String, String> d) {
        // 角色提示词归智能体管
        // （c_ai_agent.system_prompt，问渠内置智能体已自带），未绑定智能体的会话回落内置默认
        // （AppProperties.systemPrompt，yml/env 可覆盖）；附加指令不提供平台/个人层
        // 引用语义一致性自检（生成后校验：编造/张冠李戴的引用是 RAG 信任根基，默认开；判定走关思考快调用通常 1~3 秒，15 秒硬超时/失败自动跳过不阻塞）
        // 聊天档/工作区档自动分流：关掉=所有轮次都走工作区（旧行为，用于回滚）
        // 聊天档宿主临时目录；相对路径按应用工作目录解析。多副本必须指向共享卷
        // 断线重连接流恒开，不露在设置页：刷新/换设备要接回在飞的那一轮，关掉没有任何收益。
        // 配置行与默认值仍登记，排障时可直接改库/env 关闭；
        // 与调用方 getBoolean("chat.resumeEnabled", true) 的形参默认值互为双保险：
        // 空值必须短路（Boolean.parseBoolean("") 返回 false 且不抛异常，兜底链走不到第二级，
        // 「默认开的开关」在键未入库时静默变关）。
        d.put("chat.resumeEnabled", "true");                // 刷新/换设备后接回正在跑的那一轮
        d.put("chat.detachGraceMs", "180000");              // 没人观看多久后按中断收束本轮；-1=一律跑完，0=关掉就停
        // ---------- 问答引擎：单引擎（只保留 AgentScope 框架运行时）----------
        // 框架会话状态目录：AgentScope 默认写 ~/.agentscope/state/**，
        // 在问渠受管数据目录之外（容器里等于丢）
        d.put("chat.agentscopeStateDir", env("AI_AGENTSCOPE_STATE_DIR",
                java.nio.file.Path.of(System.getProperty("user.dir"), "user-data", "agentscope").toString()));
        // 压缩阈值不由配置键控制：
        // 框架里 .maxContextTokens(...) 是 WorkspaceContextMiddleware 的「工作区材料注入预算」
        // （AGENTS.md/MEMORY.md/knowledge 注入上限，框架默认 8000），不是压缩阈值；压缩阈值由
        // model.getContextWindowSize() 推导（CompactionMiddleware: window-reserved 20k）。
        // OpenAIChatModel.contextWindowSize 恒取模型登记上限（AgentscopeChatEngine.modelContextWindow）。
        // 框架引擎状态恒存 Redis（RedisAgentStateStore），没有本地文件兜底：
        // 容器一重建本地文件就没了，会话上下文随之丢失，多轮对话退化成每轮独立问答。
        // 因此 Redis 是硬依赖——连不上时应用启动失败，不静默退回本地实现。
        // 连接 host/port/password 复用 spring.data.redis（REDIS_HOST/REDIS_PORT/REDIS_PASSWORD），
        // 不再作为 c_ai_config 字段；这里只保留一个 key 前缀，避免与缓存/配置广播混用命名空间。
        // 会话事件日志归档：归档开关固定开（ConfigDefaults.CHAT_SESSION_LOG_ARCHIVE_ENABLED）——
        // 正文之外的过程明细（工具入参/结果、思考段、压缩留痕）只存在于事件日志，不归档则容器重建即丢。
        // 归档保留期走「用户资产」档（cleanup.assetRetentionDays），清理任务走共用节拍（cleanup.intervalMs）；
        // 这里只剩归档目录一个设置页键，必须登记进 defaults()——snapshot() 只遍历 defaults()，
        // 漏登记的表现是页面永远按 schema 的 def 回显初值、脏检测也比不出改动。
        // 留空=落在 {chat.agentscopeStateDir}/session-archive；多副本必须指共享卷
        // 会话事件日志换代：框架每轮开始要把整条事件链从头读几遍，代价按事件数的平方算
        // 耗时全花在模型出第一个字之前，事件多了起轮就明显变慢。
        // 阈值固定 12000 事件（按「起轮税不超过约 1.5 秒」定，不是按轮数定）。
        // 工具大输出留存默认开启；本机工作区是例外——工作区文件原文不落服务端磁盘。
        d.put("tool.spillLocalWorkspace", "false");         // true=本机工作区的工具原文也外溢落盘（默认不落）
        // vision.prompt 不注默认值：图片描述提示词已固化为平台常量（ConfigDefaults.VISION_PROMPT，
        // 2026-11-14 拍板），设置项退役——它是缓存键的一部分，改提示词即全量重新描述，不宜随手改
        // vision.baseUrl / vision.apiKey 不注默认值：视觉网关统一来自「模型供应商」表（知识库
        // parse_params.visionRef 引用 → 供应商网关）。这两键既不在可编辑白名单、也没有运行时读取点，
        // 灌进库里只会让"设置值看起来生效"（VisionService.routeFor 对无引用直接跳过，不回落这两键）
        // 平台内置向量化模型（全局、管理员可编辑、非 personalOnly）：运营方登记一个 embedding 模型引用，
        // 作为全体用户记忆语义能力的统一来源——用户零配置即可获得语义记忆。留空=不提供向量化
        // （记忆去重降级为精确匹配、语义注入关闭）。记忆向量化已不再暴露为个人设置项
        // 分块/解析/检索权重参数的全局槽位已整体退役（2026-11-14）：默认值只归知识库弹窗展示的
        // 内置常量（解析读点回落 AppProperties、检索走 KbRetrievalParamService 常量），
        // 库级覆盖照旧经线程局部覆盖层生效（它先于 DB/defaults，删种子不影响）
        d.put("parse.embedRetryCount", // 向量化批次失败自动重试次数
                String.valueOf(ConfigDefaults.PARSE_EMBED_RETRY_COUNT));
        // 重排平台层已整体退役（2026-11-14）：rerank.enabled（总开关）/rerank.model（个人默认）/
        // rerank.platformRef（平台默认）/rerank.baseUrl（直连回落）/rerank.minHits/maxHits（窗口）
        // 都不再有全局槽位——重排模型与窗口归知识库检索设置（KbParamCodec），选了才重排；
        // rerank.enabled 仅剩智能体级「强制关」（显式 false 经线程覆盖下发）。隐藏键
        // rerank.timeoutMillis/rerank.failCooldownMs 保留（运行时调优，见下方隐藏键段）。
        // 知识块填充上限已下放个人层（2026-11-14）：context.maxContextHits 标 personalOnly，
        // 无全局槽位、不灌库、env/yml 槽位退役——默认 8 由 schema def（个人设置页占位展示）
        // 与读点 fallback（TurnSourceRegistry/评测证据窗口）共同承担，不再在此登记
        // （personalOnly 键的空值在 getOrDefaultParsed 里即终态，defaults() 的种子也顶不上去）。
        // 主检索覆盖使用者全部可见库，没有每库配额就会被"块多且词面泛"的那个库占满名额
        // 读点共用默认值的 key：defaults() 与读点 fallback 共用 ConfigDefaults 常量（改默认值只改常量一处）

        // 检索门四键（minContextScore/minFusionScore/lowConfidencePolicy/top1Floor）与召回量两键
        // （vectorTopK/keywordLimit）、两路权重、向量阈值的全局槽位已整体退役（2026-11-14）：
        // 全部下沉为知识库检索参数（KbParamCodec.KEYS），默认值只归知识库弹窗展示的内置常量；
        // WebSearch/工作流节点等无库归属读点回落 ConfigDefaults 常量（线程覆盖层照旧最优先）
        // 分享游客日额度：0/负=关闭该层；访客级防换 visitorId 刷
        d.put("share.guestDailyTurns", "0");              // 每条分享每日游客轮次上限
        d.put("share.guestDailyTurnsPerVisitor", "0");     // 每访客每条分享每日轮次上限
        d.put("share.guestDailyTokens", "0");          // 每条分享每日游客 token 上限（台账累加，下一轮前拦）
        d.put("retrieval.searchTimeoutMs", "8000");        // 混合检索总超时
        // 关键词召回引擎（mysql=LIKE；meilisearch=外部索引，中文分词+相关度；index 只走 yml 不入库）
        d.put("keyword.engine", properties.getKeyword().getEngine());
        d.put("keyword.baseUrl", properties.getKeyword().getBaseUrl());
        d.put("keyword.apiKey", properties.getKeyword() // master key RSA 加密入库（设置页可改，改后客户端自动重建）；未配置时回退 env AI_MEILI_KEY
            .getApiKey());
        // 启动首轮对账：默认关闭。启动首轮没有不可替代的价值——
        // 虽然不烧额度，但多副本各跑一遍纯属无谓扫描（对账已由上面的周期任务覆盖）。
        // 解析行为参数
        // 文档解析 worker 并发数（队列worker 数；下游 OCR/视觉/embedding 另有闸门限流）
        // 解析队列容量：排队满则上传直接拒（不再是"收下再丢解析任务"）
        // 单个解析任务总超时（超时中断线程；租约随后回收，崩溃也能自愈）
        // 任务租约时长(秒)；0=按 taskTimeoutMs+300 自动算
        d.put("parse.embedConcurrency", // 向量化并发闸（多文档并行解析时防打爆 embedding 服务）
                String.valueOf(ConfigDefaults.PARSE_EMBED_CONCURRENCY));
        // 版面引擎并发闸：自托管单实例服务一次只吃一份，默认守住 1
        d.put("parse.recoverStuckOnStartup", "true");      // 启动对账：复位崩溃残留的"解析中"文档（多副本部署应置 false）
        // QA 增强：解析时按块生成问答对并按问法向量化（消耗对话模型 token；需重解析生效）
        // QA 增强：每块生成问法条数（1~5）
        // QA 增强：逐块生成的并发数（1~8；区别于 parse.concurrency，后者是文档级）
        // 问答对生成回落库主个人默认聊天模型（User.defaultModel，QaIndexService 显式查询）
        // 父子分块：超长块切子块向量化，命中后返回父块正文（确定性切分，无 LLM；需重解析生效）
        // 问答行为参数
        // 深度思考默认偏好（personal；个人设置可改，前端据此决定新模型默认开/关，按模型的手动记忆仍存浏览器）
        d.put("chat.pipelineThreads", "8");                // 问答流水线线程数（重活不占 Tomcat 请求线程）
        // 工具执行审批等待上限(ms)：超时按拒绝处理（阻塞工具线程，必须有界）
        // 计划模式：计划批准等待上限(ms)（人工等待不计入整轮预算）；超时按未批准终止本轮
        // H4：问答 SSE 超时(ms)
        // 人在回路提问卡等待上限(ms)
        // 单次模型调用的静默判死上限(ms)：0=不判（框架默认 5 分钟），见 AgentscopeChatEngine.modelExecutionConfig
        // 接续窗口(分钟)：只接窗口内没答完的轮
        // 目标模式：平台层已无配置项（目标模式设置面板整体退役，自动推进轮数上限恒为
        // GoalSettings.MAX_ROUNDS=20）；没有确认卡等待——目标建好就自己往下跑，助手自报完成即停；
        // 开关只剩智能体级 goal_enabled 那一格。
        // 调试显示总开关（归属徽标 / 路由提示 / 降级提示）。默认开：
        // 它管的已不只是排障项——「无命中 / 改写失败 / 图片剔除」这类降级信息默认不显示，等于系统性地
        // 不告诉用户这一轮检索没按预期发生，与「答得准、也敢被查」的定位直接冲突：产品承诺的是可被
        // 核对，若用户看不到自己踩了哪条路，就没有可核对的入口。真正的排障项（分值、步数、路由理由）
        // 仍只对管理员露出（前端按 isAdminSync 二次收窄），对普通用户开的是降级与归属这类诚实性信息。
        // 接口限流（按用户/IP 固定窗口）
        d.put("ratelimit.enabled", String.valueOf(properties.getRatelimit().isEnabled()));
        d.put("ratelimit.chatPerMinute", String.valueOf(properties.getRatelimit().getChatPerMinute()));
        d.put("ratelimit.uploadPerMinute", String.valueOf(properties.getRatelimit().getUploadPerMinute()));
        // 嵌入桶由 RateLimitService 按 bucket=embedding 动态读取；/v1/me 自检回显同一键
        d.put("ratelimit.embeddingPerMinute", "60");
        // 并发配额（活跃顶层 Run；QuotaPolicyResolver 每次热读，0=该层不限）
        d.put("quota.run.maxActive.user", "8");        // 单用户并发 Run 上限
        d.put("quota.run.maxActive.perApiKey", "64");     // 单 API Key 并发 Run 上限（与代表账号独立）
        d.put("quota.run.maxActive.system", "16");     // 系统任务并发 Run 上限
        d.put("quota.run.maxActive.share", "64");      // 单分享并发 Run 上限（游客轮）
        d.put("quota.run.maxActive.tenant", "512");    // 租户内活跃 Run 合计上限
        d.put("quota.run.maxChildrenPerParent", "8");  // 单父轮子智能体分支并发上限
        // 挂起配额（WAITING_HUMAN 同时存在数；不计入并发；挂起满时新挂起 fail-closed）
        d.put("quota.suspended.maxActive.user", "8");
        d.put("quota.suspended.maxActive.perApiKey", "32");
        d.put("quota.suspended.maxActive.system", "16");
        d.put("quota.suspended.maxActive.share", "32");
        d.put("quota.suspended.maxActive.tenant", "256");
        // 工作流运行并发上限（concurrency.workflow）：主体层 + 租户聚合层；0=不限
        d.put("quota.workflow.maxActive", "32");
        d.put("quota.workflow.maxActiveTenant", "512");
        // 未绑定租户的运行/配额独立池（不再兜底 default）
        d.put("quota.unboundTenantBucket", "_unbound");
        // 新增速率桶默认（retrieval / kbWrite / workflowRun；数值与 RateLimitService 默认一致）
        d.put("ratelimit.retrievalPerMinute", "60");
        d.put("ratelimit.kbWritePerMinute", "10");
        d.put("ratelimit.workflowRunPerMinute", "10");
        // 自动体检 LLM 评判（默认关，评估集大时耗时/成本明显）
        // 评判用独立模型（留空=跳过 LLM 自动评判）
        // 自动体检周期(ms，≤0=暂停)
        // 退化判定：指标相对跌幅百分比阈值
        // 参数组灰度应用后的观察期（小时，期间下滑自动回滚）
        // 智能体评测与发布门禁（智能体评测立项方案.md §6.5）：与检索评估 eval.* 是两条线，键前缀区分
        // 总开关（关=评测端点全部拒绝，门禁查询按「未评测」处理）
        // 定时任务（schedule 包读取；≤0=暂停对应任务）
        // 清理/回收类任务的**共用节拍**：一个键统一控制所有清理任务的扫描间隔。
        d.put("cleanup.intervalMs", String.valueOf(ConfigDefaults.CLEANUP_INTERVAL_MS)); // 清理/回收共用节拍(ms，≤0=暂停全部清理任务)
        // 保留期三档：单位统一为「天」，≤0 = 不清理。
        d.put("cleanup.tempFileRetentionDays", // 临时件保留天数（附件/临时目录/外溢原文/执行日志/聊天图片）
                String.valueOf(ConfigDefaults.CLEANUP_TEMP_FILE_RETENTION_DAYS));
        d.put("cleanup.recordRetentionDays", // 过程记录保留天数（会话/事件账本/访客/通知/工作流运行/旧日志）
                String.valueOf(ConfigDefaults.CLEANUP_RECORD_RETENTION_DAYS));
        d.put("cleanup.assetRetentionDays", // 用户资产保留天数（产物/会话日志归档）
                String.valueOf(ConfigDefaults.CLEANUP_ASSET_RETENTION_DAYS));
        // 安全与运维：系统巡检（报告落库后自动巡检、趋势与告警的旋钮都在这里）
        d.put("ops.checkupIntervalMs", String.valueOf(ConfigDefaults.OPS_CHECKUP_INTERVAL_MS)); // 自动巡检间隔(ms，≤0=暂停)
        d.put("ops.checkupRetentionDays", String.valueOf(ConfigDefaults.OPS_CHECKUP_RETENTION_DAYS)); // 巡检报告保留天数
        d.put("ops.checkupAlertEnabled", String.valueOf(ConfigDefaults.OPS_CHECKUP_ALERT_ENABLED)); // fail 时给管理员发站内通知
        // 每人定时任务数上限（0=不限）
        // 单次执行超时(ms)
        // 原 yml 参数开放为可配置（默认值取 bean，yml/env 可覆盖；再由 syncProperties 回写 AppProperties，
        // 读取点无需改动）。与 chunk / retrieval / ratelimit 同口径：这里写死字面量会让 yml 配置无声失效。
    }

    private void seedPart2(Map<String, String> d) {
        d.put("session.maxHistory", String.valueOf(properties.getSession().getMaxHistory()));     // 会话保留轮数
        d.put("session.expireMinutes", String.valueOf(properties.getSession().getExpireMinutes())); // 会话过期(分钟)
        // 行为参数（直读 configService，保存即生效）
        // 单条提问字数上限（ShareController 读取点）：默认防滥用口径；表单设计助手等
        // 每轮要整份 schema 回传的分享按需调大，消息落 c_ai_message.content（MEDIUMTEXT）
        // 聊天附件：上传换 fileId 落盘，超保留期由 ScheduleCenter 清理（0=不清理）
        d.put("parse.embedBatchSize", String.valueOf(ConfigDefaults.PARSE_EMBED_BATCH_SIZE));
        // PDF 深度解析引擎：none=文本抽取+扫描件视觉兜底（默认）/ vision=整份逐页视觉OCR / pp_structure_v3 / mineru=外部版面解析服务（失败 fail-loud 不回落）
        d.put("parse.ocrPpUri", env("OCR_PP_STRUCTURE_URI", ""));       // PP-StructureV3 服务地址（环境变量；未配置则引擎 fail-loud）
        d.put("parse.ocrMineruUri", env("OCR_MINERU_URI", ""));         // MinerU 服务地址（环境变量；未配置则引擎 fail-loud）
        d.put("parse.ocrMineruBackend", // pipeline=CPU 稳 / hybrid-auto-engine=本地 VLM 高精度
                env("OCR_MINERU_BACKEND", "pipeline"));
        d.put("parse.ocrTimeoutMs", // 版面引擎单次调用超时(ms)
                env("OCR_TIMEOUT_MS", String.valueOf(ConfigDefaults.PARSE_OCR_TIMEOUT_MS)));
        d.put("ratelimit.windowSeconds", "60");
        d.put("cache.docMetaTtlSeconds", "600");
        // 问渠工具总开关（只管理问渠注册的工具；AgentScope 原生文件/命令/记忆/技能由权限档位与各自配置控制）
        d.put("tool.mcpCiteMaxRefs", "10");                // MCP 引用注册单轮上限（隐藏参数，DB 可调；无设置页字段）
        // ---------- 联网搜索（工具 webSearch；结果注册进引用体系，与知识库来源同 [N] 编号）----------
        // 注意：webSearch.apiKey 以 .apiKey 结尾 → 走敏感项 RSA 密文入库（isSensitiveKey），改不得命名
        // webSearch.enabled 保持默认关：联网搜索的 provider/baseUrl/apiKey 三个键默认值全为空，
        // 默认开等于让新装用户的模型去调一个必然失败的接口——每轮白烧 token 并把外部错误透给用户。
        // 联网搜索总开关（需 tool.enabled 总闸开启）
        // 服务商：tavily / bocha / generic（自建 SearXNG）
        // 服务地址（留空用服务商默认；generic 必填，如 http://127.0.0.1:8888）
        // 服务 Key（RSA 密文入库；generic 自建可留空）
        // 单轮搜索次数上限（防模型反复搜烧配额；0=不限制）
        // 「纳入执行审批」设置项已退役（2026-11-14）：联网搜索不再要求执行前确认，
        // 启停只由全局开关 + 智能体三态决定（声明在 WebSearchToolProvider）。
        // ---------- HTTP 工具（OpenAPI 导入的宿主 API 工具集；配置存智能体行 http_tools）----------
        // 无独立全局开关（httpTool.enabled / httpTool.allowPrivateNetwork 均已退役）：
        // 没有配置工具集的智能体该族天然不挂，只受「工具调用」总闸制约；内网地址一律允许调用。
        // ---------- 工作流工具（已发布工作流挂载为对话工具；配置存智能体行 workflow_tools）----------
        // 与 HTTP 工具同一理由没有独立全局开关：没有配置工作流的智能体该族天然不挂。
        // 工作流工具总开关（需 tool.enabled 总闸开启）
        // agentWebhook.retryMax 已退役（2026-12-11）：重试固定为 4 次、每次间隔 60s，
        // 固化在 AgentWebhookService.RETRY_MAX / RETRY_INTERVAL_MS，改行为需改代码发版。
        // 开放 API 跨域白名单：设置页已退役，保留为运行时键（OpenApiCorsConfig 每请求现读）。
        // 空=不回 CORS 头；逗号分隔，如 "https://hr.example.com,https://crm.example.com"。只作用于 /api/ai/v1/**。
        d.put("apiOpen.allowedOrigins", "");
        // 技能：内置随版本分发 + 用户自装（user-data/skills-users/{uid}）+ 助手在对话里沉淀到沙盒工作区。
        // 平台侧不做任何开关：平台停用清单（skill.disabled）与 URL 安装域名白名单
        // （skill.remoteAllowedHosts）均已退役——停用只留个人层，URL 安装不限制来源域名。
        // 技能正文读取上限是平台常量（SKILL_MAX_FILE_CHARS），不作为设置项。

        // ---------- 沙盒（隔离执行环境）----------
        // 语义与问渠新栈的环境变量一一对应（SANDBOX_PROVISIONER_URL / TOKEN / DELETE_TIMEOUT_SECONDS /
        // KEEPALIVE_INTERVAL_SECONDS / VIRTUAL_PATH_PREFIX / EXEC_TIMEOUT_SECONDS / MAX_OUTPUT_BYTES），
        // 沙盒连接参数属于部署配置，走环境变量而不是设置页：
        //   SANDBOX_PROVISIONER_URL / SANDBOX_PROVISIONER_TOKEN / SANDBOX_VIRTUAL_PATH_PREFIX /
        //   SANDBOX_CALLBACK_BASE_URL
        // token 仍走敏感项（.token 后缀 ⇒ RSA 密文入库 + 快照只回显后 4 位）。
        d.put("sandbox.provisionerUrl", env("SANDBOX_PROVISIONER_URL",
                environment.getProperty("ai-app.sandbox.provisioner-url", "")));
        d.put("sandbox.token", env("SANDBOX_PROVISIONER_TOKEN", ""));
        d.put("sandbox.virtualPathPrefix", env("SANDBOX_VIRTUAL_PATH_PREFIX", "/home/gem/user-data"));
        // 单条命令超时（秒）
        d.put("sandbox.maxOutputBytes", "262144");                // 单条命令输出上限（字节）
        d.put("sandbox.keepaliveIntervalSeconds", "30");          // keepalive 间隔（秒，≤0 关闭）
        d.put("sandbox.deleteTimeoutSeconds", "120");             // 删除沙盒的超时（秒）
        // 空闲多久回收沙盒（分钟，0=不回收）
        // 每个用户最多持有几个沙盒连接；超出按 LRU 回收最久未用（0=不限）
        // 隐式会话工作区走本机执行器（本地目录）；执行器离线时退回云端沙盒
        // 会话目录根（执行器工作根下的相对路径）
        // 无工作区会话按用户级共享沙盒（热池/热复用）；默认关，保持会话级作用域
        // 启动时预热最近 N 个用户的沙盒（需 userScope=true；0=不预热）
        d.put("sandbox.cleanupIntervalMs", // 空闲回收扫描间隔（ms，≤0=暂停）
                String.valueOf(ConfigDefaults.SANDBOX_CLEANUP_INTERVAL_MS));
        // 沙盒里的脚本要回调平台工具时的回程地址。容器各自挂在自己的 bridge 网络上，
        // 开发环境 host.docker.internal 可解析且能打到应用端口；生产拓扑不同，所以这项必须显式配置。
        // 留空 = 不提供子调用（run_code 会明确说"回调地址没配"，而不是让脚本每次都超时）。
        // 默认留空：本地/容器拓扑各不相同，未显式配置时 run_code 明确报"回调地址没配"，而不是用
        // Docker Desktop 专属的 host.docker.internal 在原生 Linux Docker 上静默超时。
        d.put("sandbox.callbackBaseUrl", env("SANDBOX_CALLBACK_BASE_URL", ""));
        // ---------- 沙盒脚本（一次做完一批同类活）----------
        // 默认关：能力形态变化，由管理员决定谁先开
        // 单次运行的子调用总上限（脚本扇出去的工具调用次数）
        // 服务器沙盒数据在宿主上的根：只服务「会话」栏与平台内部轮次的会话沙盒目录；
        // 工作区的文件在用户电脑上，不经这里（本机执行器读写）。
        // 远端 provisioner 部署下这里读不到，接口会如实返回「不可用」而不是假装空列表。
        d.put("sandbox.userDataHostDir", java.nio.file.Path.of(System.getProperty("user.dir"), "user-data").toString());
        // 沙盒 API / 工作流节点开关（不是聊天里的文件/命令工具）
        // ---------- 权限档位（沙盒执行档 × 工具执行确认，捆成具名预设）----------
        // 档位取值见 PermissionPreset：research=只读调研 standard=常规 autonomous=全自主。
        // 上限默认放到最高档=不钳制（存量智能体行为逐字不变），管理员收紧后选得更高的档位按上限执行。
        // 智能体未选档时的平台默认档
        // 平台允许的最高档（管理员收紧处）
        // 平台级工具黑名单（逗号分隔工具名）：管理员一次性停掉某一个工具，不用逐个智能体改。
        // 族级开关（tool.websearch.enabled 等）粒度太粗——关一族会连带关掉同族其它能力；
        // 智能体级黑名单又要求每个智能体都改一遍。这一项补的是中间那一档。
        // 平台禁用工具名单（空=不禁）
        // ---------- 子智能体分支的执行形态----------
        // 默认 digest = 引入本档之前的行为逐字相同（只并行检索 + 一次短调用提炼要点，不跑工具循环）。
        // full 那一档才是"分支里真有一个完整智能体在跑"，按子智能体逐个开，代价是每支都等于一轮问答。
        // 平台默认档（子智能体没自己选时用它）
        d.put("workflow.maxSteps", // 工作流单次运行的最大图步数（StateGraph recursionLimit；循环回跳也受此闸）
                String.valueOf(ConfigDefaults.WORKFLOW_MAX_STEPS));
        // 工作流子智能体节点等待回答的超时（ms，下限 30s）
        // 工作流单次运行硬超时（秒，0=不限制；超时按 timeout 终态收口，防长管线占死执行线程）
        // 工作流事件触发总闸（kb.docIndexed 源；异常时一键停用，不用改代码/重启）
        // 问答轮次与目标的站内通知总闸（平台级）：个人想收哪几类走个人静音偏好
        // 同类通知合并窗口(分钟)：同目标重复发生的同类通知合并为一条，0=关闭合并
        // ---------- 通知外发：邮件通道 ----------
        // 总闸：关闭时全站零外发，站内通知与 WebPush 不受影响
        // SMTP 主机
        // SMTP 端口
        // none / ssl / starttls
        // SMTP 认证账号（空=不认证）
        // SMTP 口令（以 Password 结尾 → RSA 加密入库、快照脱敏）
        // 发件人地址（空=用认证账号）
        // 发件人显示名
        // 邮件深链基址（空=邮件不带「去处理」按钮）
        // Web Push 总闸：站内通知同时推到浏览器系统级通知（还需 env 里有 VAPID 密钥对，缺钥时这条开了也不动）
        // 异步运行并发上限（派发池 core=max；保存即生效，池已建时直接调大小）
        d.put("workflow.runQueueCapacity", // 异步运行排队容量（队列满即拒绝，fail-loud 不无限堆积；入队前现读，保存即生效）
                String.valueOf(ConfigDefaults.WORKFLOW_RUN_QUEUE_CAPACITY));
        // Trace 线上采样间隔（ms，默认每日；≤0 暂停）
        // 会话事件账本：每轮结构过程按写入顺序留痕（默认开；关掉后一行不写，问答行为不变）
        d.put("trace.turnIdBackfill", "false");             // 一次性补账开关：默认关（开着等于每次重启都扫一遍历史消息）
        // 每日随机采样条数（温和策略；0=不采）
        // 每日无引用采样条数（0=不采）；差评恒为必采
        // 数据看板（P2）：阈值告警与周报（ScheduleCenter 读间隔；≤0=暂停）
        d.put("dashboard.alertIntervalMs", String.valueOf(ConfigDefaults.DASHBOARD_ALERT_INTERVAL_MS));
        d.put("dashboard.noHitAlertRate", String.valueOf(ConfigDefaults.DASHBOARD_NO_HIT_ALERT_RATE));
        d.put("dashboard.likeAlertRate", String.valueOf(ConfigDefaults.DASHBOARD_LIKE_ALERT_RATE));
        d.put("dashboard.weeklyReportIntervalMs", String.valueOf(ConfigDefaults.DASHBOARD_WEEKLY_INTERVAL_MS));
        // 检索时图扩展并入的块数上限（0=不扩展）
        // 用户长期记忆（跨会话个性化）
        // 总开关：关掉后全平台问答不再自动提炼记忆（已沉淀的仍会注入）
        // 记忆容量上限固定 3000 token（ConfigDefaults.MEMORY_MAX_MD_TOKENS），
        // consolidation 的提示词目标由它按 2/3 推导；日账保留期沿用框架默认 90 天。
        // 智能体配置版本快照固定保留最近 20 份（超出按版本号最小先删）。
        // MCP **客户端**按每人自己的 c_ai_user_mcp（见 McpClientService）
        // MCP **服务端**（对外提供端点）：把已发布的智能体暴露给 Claude/Cursor 等外部客户端
        // MCP 端点总开关（默认关：不主动对外暴露能力）
        // 允许的 Origin 列表（逗号分隔；空=仅允许回环地址）
        // 问答链路等待 MCP 连接收敛的上限(ms)：0=不在本轮等，已有工具/缓存照用，后台继续连
        // 读取点历史上直接带魔法默认值的键：统一登记为运行时默认，避免「改库能生效」的隐形键。
    }

    private void seedPart3(Map<String, String> d) {
        d.put("chat.maxAttachmentsPerMessage", "5");
        d.put("chat.maxAttachmentMb", "15");
        d.put("chat.maxMentionsPerMessage", "10");
        d.put("chat.maxHistoryRefsPerMessage", "10");
        d.put("chat.attachmentMaxChars", "8000");
        d.put("chat.attachmentTotalChars", "24000");
        // 会话级工具放行的 TTL（SessionToolGrants 根会话 Redis 键的过期时间；小时）
        d.put("chat.toolGrantTtlHours", "168");
        // chunk.maxImages/maxChunks、parse.childSize/ocrDpi/ocrMinText 全局槽位已退役（2026-11-14）：
        // 默认值只归知识库弹窗（ConfigDefaults 常量经 param-defaults 下发），读点 fallback 兜底
        d.put("graphrag.chunkViewMaxChars", "4000");
        d.put("keyword.timeoutMillis", String.valueOf(properties.getKeyword().getTimeoutMillis()));
        d.put("keyword.failCooldownMs", "60000");
        d.put("rerank.timeoutMillis", "0");
        d.put("rerank.failCooldownMs", "60000");
        d.put("retrieval.keywordMaxTerms", "6");
        d.put("retrieval.keywordMaxTotal", "12");
        d.put("retrieval.keywordTimeoutMs", "800");
        d.put("tenant.autoApprove.enabled", "false");
    }

}
