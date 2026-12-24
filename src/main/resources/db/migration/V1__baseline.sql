-- ============================================
-- 问渠 WenQu —— AI 智能体工作台 数据库基线（Flyway V1）
-- 数据库: wenqu_ai（库名经 DB_NAME 按环境配置；已有存量库改名需数据迁移）
--
-- 本文件是 2026-12-21 合并后的唯一基线（原 V1 + V2~V52 的终态结构）：
-- 空库首次启动执行一次即可建出当前完整结构（96 张表），存量库由 Flyway 迁移史跳过，
-- 不再重放。新增结构变更一律追加 V2+ 迁移，不再改本文件。
-- 存量库的列/索引补齐仍由 SchemaMigrator 读同一份文件做（只加不删，幂等）；
-- 大表补索引耗时较久时，可用 ai-app.schema-auto-index=false 关闭索引自动补齐，改由运维在窗口期执行。
-- ============================================

CREATE TABLE IF NOT EXISTS `c_ai_knowledge_base` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `kb_id` varchar(50) NOT NULL COMMENT '知识库ID（c_ai_document.kb_id 的外键）',
    `name` varchar(200) NOT NULL COMMENT '知识库名称',
    `description` varchar(500) DEFAULT NULL COMMENT '描述',
    `icon` varchar(32) DEFAULT NULL COMMENT '图标: wenqu=问渠品牌标 / emoji 字符; NULL=默认库图标（默认库恒为 wenqu 且不可修改，其余库空=默认库图标）',
    `query_params` text COMMENT '检索参数(库级召回池: retrieval.vecThreshold/vectorWeight/keywordWeight + rerank.model; 空=继承全局)',
    `parse_params` text COMMENT '解析参数(JSON: chunk.maxSize/overlap/maxChunks/maxImages/structural/structuralRatio/headingDepth + visionRef; 空=全部继承全局解析设置)',
    `embedding_ref` varchar(255) DEFAULT NULL COMMENT '本库绑定向量模型（引用 providerId/modelId；必填）',
    `embedding_dimensions` int DEFAULT NULL COMMENT '本库向量索引维度（绑定/切换向量模型重嵌后回写）',
    `graph_enabled` int DEFAULT '0' COMMENT 'GraphRAG 开关（库级，默认关）: 1=解析后抽实体关系三元组，检索时一跳图扩展',
    `graph_model_ref` varchar(255) DEFAULT NULL COMMENT 'GraphRAG 抽取模型（引用 providerId/modelId；归库主，判权按库主可用；空=回落库主个人默认聊天模型，再空则抽取 fail-loud）',
    `is_default` int DEFAULT '0' COMMENT '是否个人默认库: 1=该归属人的默认库（问渠，每人一张、系统懒创建；未指定库的文档兜底归属）',
    `builtin` int DEFAULT '0' COMMENT '官方内置库: 1=系统随版本同步的内置知识库（如问渠使用手册；全员只读、不接受上传/编辑/删除，内容按源文件指纹增量重建）',
    `archived` int DEFAULT '0' COMMENT '归档标记: 1=已归档（保留文档与向量，从列表默认视图/智能体绑定/检索中摘除，可恢复）',
    `created_by` varchar(64) DEFAULT NULL COMMENT '创建人（登录用户 uid；系统内置为 system）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted` int DEFAULT '0' COMMENT '逻辑删除: 0=未删除, 1=已删除',
    PRIMARY KEY (`kb_id`),
    KEY `idx_deleted_default` (`deleted`,`is_default`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='知识库';

CREATE TABLE IF NOT EXISTS `c_ai_document` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `file_name` varchar(200) DEFAULT NULL COMMENT '文件名',
    `file_type` varchar(20) DEFAULT NULL COMMENT '文件类型: docx/pdf/xlsx/url(url=网页导入,源文件为HTML快照)',
    `chunk_count` int DEFAULT '0' COMMENT '分块数量',
    `status` int DEFAULT '0' COMMENT '状态: 0=生效, 1=已弃用, 2=解析中, 3=解析失败',
    `fail_reason` varchar(500) DEFAULT NULL COMMENT '解析失败原因(status=3)',
    `parse_progress` int DEFAULT '0' COMMENT '解析进度0-100',
    `parse_desc` varchar(64) DEFAULT '' COMMENT '解析阶段描述',
    `file_size` bigint DEFAULT '0' COMMENT '文件大小(字节)',
    `description` varchar(500) DEFAULT NULL COMMENT '文档描述',
    `source_url` varchar(1024) DEFAULT NULL COMMENT '网页导入的源URL（file_type=url 时记录；普通上传为空）',
    `source_hash` varchar(64) DEFAULT NULL COMMENT '源内容指纹(SHA-256 hex；官方内置库手册同步用：指纹不变跳过重建，普通上传为空)',
    `content_sha256` varchar(64) DEFAULT NULL COMMENT '文件字节 SHA-256（上传前置去重/版本提示；空=存量文档）',
    `kb_id` varchar(50) DEFAULT NULL COMMENT '所属知识库ID（必填；启动迁移会把历史空值归入默认库）',
    `vision_ref` varchar(255) DEFAULT NULL COMMENT '文档级视觉模型覆盖（上传时指定，引用 providerId/modelId；空=跟随知识库。对本文档所有图片理解生效）',
    `tags` varchar(500) DEFAULT NULL COMMENT '文档标签（逗号分隔，如 部门A,合同,2026；空=无标签。供智能体检索标签收窄与文档筛选用）',
    `version` int DEFAULT '0' COMMENT '版本号（每次解析+1，用于版本管理）',
    `created_by` varchar(64) DEFAULT NULL COMMENT '创建人（登录用户 uid；系统内置为 system）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `auto_refresh` int DEFAULT '0' COMMENT '网页源自动刷新: 0=关闭 1=开启（仅 file_type=url 生效）',
    `refresh_cron` varchar(60) DEFAULT NULL COMMENT '自动刷新 cron（5段: 分 时 日 月 周，如 0 3 * * * 每日3点）',
    `last_refresh_at` datetime DEFAULT NULL COMMENT '上次自动刷新时刻',
    `next_refresh_at` datetime DEFAULT NULL COMMENT '下次自动刷新时刻（ScheduleCenter 扫描据此触发）',
    `deleted` int DEFAULT '0' COMMENT '逻辑删除: 0=未删除, 1=已删除',
    `deleted_at` datetime DEFAULT NULL COMMENT '进入回收站时刻（软删保留内容，可恢复/彻底删除）；NULL=非回收站删除',
    PRIMARY KEY (`id`),
    KEY `idx_status_deleted` (`status`,`deleted`),
    KEY `idx_file_status` (`file_name`,`status`),
    KEY `idx_next_refresh` (`next_refresh_at`),
    KEY `idx_kb_status_deleted` (`kb_id`,`status`,`deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='文档';

CREATE TABLE IF NOT EXISTS `c_ai_parse_task` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `doc_id` varchar(50) NOT NULL COMMENT '所属文档ID（与 c_ai_document.id 对应）',
    `kb_id` varchar(50) DEFAULT NULL COMMENT '所属知识库ID',
    `status` tinyint NOT NULL DEFAULT '0' COMMENT '状态: 0=queued待解析, 1=running执行中, 2=succeeded成功, 3=retryable可重试, 4=dead终态失败',
    `attempt` int NOT NULL DEFAULT '0' COMMENT '已尝试次数',
    `max_attempt` int NOT NULL DEFAULT '3' COMMENT '最大尝试次数（超过转 dead）',
    `next_run_at` datetime NOT NULL COMMENT '最早可执行时刻（退避重试由此推迟）',
    `lease_until` datetime DEFAULT NULL COMMENT '租约到期时刻：进程崩溃或任务卡死超时后由扫描器回收回 queued',
    `priority` tinyint NOT NULL DEFAULT '0' COMMENT '优先级（大者优先，如用户手动重解析优先）',
    `error` varchar(500) DEFAULT NULL COMMENT '失败原因（status=3/4 时可见）',
    `worker` varchar(128) DEFAULT NULL COMMENT '执行者标识（实例+线程，仅本实例执行自己抢到的任务）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `start_time` datetime DEFAULT NULL COMMENT '开始执行时刻',
    `finish_time` datetime DEFAULT NULL COMMENT '结束时刻',
    PRIMARY KEY (`id`),
    KEY `idx_due` (`status`,`next_run_at`),
    KEY `idx_doc` (`doc_id`),
    KEY `idx_worker` (`worker`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='文档解析任务';

CREATE TABLE IF NOT EXISTS `c_ai_knowledge` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `doc_id` varchar(50) DEFAULT NULL COMMENT '所属文档ID',
    `title` varchar(200) DEFAULT NULL COMMENT '片段标题',
    `content` text COMMENT '片段正文（净内容：不含章节路径前缀与分块重叠）',
    `images` text COMMENT '关联图片URL(JSON数组)',
    `chunk_index` int DEFAULT '0' COMMENT '片段序号',
    `status` int DEFAULT '0' COMMENT '启停用: 0=生效, 1=停用（停用块不参与召回，块级诊断用）',
    `vector_id` varchar(50) DEFAULT NULL COMMENT 'Redis向量库中的文档ID',
    `content_hash` varchar(64) DEFAULT NULL COMMENT '内容指纹(SHA-256: title+title_path+净content+images)，重解析增量对比用',
    `title_path` varchar(500) DEFAULT NULL COMMENT '章节路径(如 一级/二级/三级)，检索与向量化时拼装上下文，正文不含前缀',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `deleted` int DEFAULT '0' COMMENT '逻辑删除: 0=未删除, 1=已删除',
    PRIMARY KEY (`id`),
    KEY `idx_doc_id` (`doc_id`),
    KEY `idx_doc_deleted` (`doc_id`,`deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='知识块';

CREATE TABLE IF NOT EXISTS `c_ai_kb_feedback` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `kb_id` varchar(50) NOT NULL COMMENT '知识库ID',
    `knowledge_id` varchar(50) DEFAULT NULL COMMENT '被反馈的引用知识块ID',
    `doc_id` varchar(50) DEFAULT NULL COMMENT '来源文档ID',
    `question` varchar(500) DEFAULT NULL COMMENT '触发该引用的用户问题（可能为空）',
    `useful` int NOT NULL DEFAULT '1' COMMENT '引用是否有用: 1=有用 0=没用',
    `uid` varchar(64) DEFAULT NULL COMMENT '反馈人',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '反馈时间',
    PRIMARY KEY (`id`),
    KEY `idx_kb_time` (`kb_id`,`create_time`),
    KEY `idx_knowledge` (`knowledge_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='知识库引用反馈';

CREATE TABLE IF NOT EXISTS `c_ai_knowledge_qa` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID（同时作为问答对向量的 vector id）',
    `doc_id` varchar(50) DEFAULT NULL COMMENT '所属文档ID',
    `knowledge_id` varchar(50) NOT NULL COMMENT '来源知识块ID（问答对命中后取回该块正文）',
    `question` varchar(500) NOT NULL COMMENT '生成的问法（向量化索引文本）',
    `answer` text COMMENT '生成的答案（排查展示用，不参与召回）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_qa_doc` (`doc_id`),
    KEY `idx_qa_knowledge` (`knowledge_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='知识块问答对索引';

CREATE TABLE IF NOT EXISTS `c_ai_knowledge_child` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID（同时作为子块向量的 vector id）',
    `doc_id` varchar(50) DEFAULT NULL COMMENT '所属文档ID',
    `knowledge_id` varchar(50) NOT NULL COMMENT '父块ID（命中子块后取回父块完整正文进上下文）',
    `content` text NOT NULL COMMENT '子块正文（向量化索引文本；父块完整内容仍存 c_ai_knowledge）',
    `chunk_seq` int DEFAULT '0' COMMENT '在父块内的切片序号',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_child_doc` (`doc_id`),
    KEY `idx_child_knowledge` (`knowledge_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='知识子块索引';

CREATE TABLE IF NOT EXISTS `c_ai_agent_share` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `agent_id` varchar(50) NOT NULL COMMENT '被分享的智能体ID',
    `token` varchar(64) NOT NULL COMMENT '分享令牌（/s/{token} 免登录访问；唯一）',
    `model_ref` varchar(255) DEFAULT NULL COMMENT '游客对话模型引用（providerId/modelId，须为平台级供应商或创建者可用；空=回退创建者个人默认模型）',
    `enabled` int DEFAULT '1' COMMENT '启用: 1=可访问, 0=暂停（保留 token，恢复即用）',
    `mcp_enabled` int DEFAULT '0' COMMENT 'MCP 端点: 1=对外提供 /ai/mcp/{token}（Streamable HTTP，Token 即凭据），0=关闭',
    `guest_images_enabled` int DEFAULT '0' COMMENT '游客发图: 1=允许访客在分享页发图，0=关闭（默认）。默认关而非跟开：游客模型由发布者选定，非视觉模型收到图片只会报错或静默忽略，视觉 token 成本却记在发布者账上',
    `guest_files_enabled` int DEFAULT '0' COMMENT '游客文档附件: 1=允许访客上传 PDF/Word/代码等附件（逐访客隔离落盘 + 24h 清理 + 按发布者身份解析），0=关闭（默认）',
    `variables_enabled` int DEFAULT '0' COMMENT '调用变量: 1=允许游客请求携带 variables 并注入本轮上下文，0=关闭（默认；fail-closed，关闭时变量静默丢弃与不存在不可区分）',
    `guest_mcp_servers` varchar(500) DEFAULT NULL COMMENT '游客可用 MCP server 名单（逗号分隔，空/NULL=关闭）。按 server 粒度勾选而非布尔：MCP 是发布者个人资产，名单必须是发布者自己登记且启用的 server（发布时校验过滤），游客轮连接池按发布者 uid 解析、这里只做可见性收窄',
    `created_by` varchar(64) DEFAULT NULL COMMENT '创建人（登录用户 uid；游客对话与 MCP 调用以该用户身份执行检索可见性与工具）',
    `visit_count` int DEFAULT '0' COMMENT '游客对话累计访问次数（每次成功发起一次游客对话 +1；发布访问统计）',
    `last_visit_at` datetime DEFAULT NULL COMMENT '最近一次游客对话时间',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_share_token` (`token`),
    KEY `idx_share_agent` (`agent_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='智能体公开分享';

CREATE TABLE IF NOT EXISTS `c_ai_user_config` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    `uid` varchar(64) NOT NULL COMMENT '归属用户（c_ai_user.uid）',
    `config_key` varchar(128) NOT NULL COMMENT '配置键（config-schema.json 的 backendKey，须标记 personal）',
    `config_value` text COMMENT '个人覆盖值（与全局配置同格式；空=未设置）',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_uid_config_key` (`uid`,`config_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='个人配置覆盖';

CREATE TABLE IF NOT EXISTS `c_ai_session` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID无横线)',
    `user_id` varchar(64) NOT NULL DEFAULT 'system' COMMENT '归属用户（登录用户 uid；system=无真实用户身份）',
    `title` varchar(200) DEFAULT NULL COMMENT '会话标题 (取自首条用户问题)',
    `message_count` int DEFAULT '0' COMMENT '消息条数',
    `is_pinned` int DEFAULT '0' COMMENT '置顶: 0=否, 1=是',
    `is_favorite` int DEFAULT '0' COMMENT '收藏: 0=否, 1=是',
    `agent_id` varchar(50) DEFAULT NULL COMMENT '最近一次作答的智能体（P5：不再是会话锁定值，每轮按请求重新解析；供分享页按智能体列会话与访客会话回收使用）',
    `agent_name` varchar(100) DEFAULT NULL COMMENT '绑定时的智能体名称快照（智能体改名/删除后会话仍可展示原名称）',
    `model` varchar(190) DEFAULT NULL COMMENT '会话级模型覆盖（聊天页手动切换模型时写入，引用 providerId/modelId；NULL=跟随个人默认）',
    `history_summary` mediumtext COMMENT '滚动历史摘要（上下文压缩：更早轮次压缩后的摘要，注入 prompt 的「早期对话摘要」段；NULL=未压缩过）',
    `summary_until_seq` bigint DEFAULT '0' COMMENT '摘要已覆盖的消息条数（压缩由 AgentScope 框架执行，问渠只在压缩完成后把摘要与这一计数落一份，供「已压缩上下文」那条线的「查看摘要」读；0=本会话从没压过）',
    `todos` text COMMENT '会话当前任务清单 (JSON: {turnId,items:[{content,status}],updatedAt})；整表覆盖，只留最新一份——清单是"现在还剩几步"的状态，不是历史；历史写入由 c_ai_session_event 留痕；NULL=本会话没有清单',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted` int DEFAULT '0' COMMENT '逻辑删除: 0=未删除, 1=已删除',
    `kind` varchar(16) NOT NULL DEFAULT 'chat' COMMENT '会话种类：chat=用户对话；temp=平台内部临时会话（跑完即删）；team=智能体团队的持久成员会话（可恢复、可被消息唤醒，不进普通会话列表）',
    `workspace_id` varchar(64) NOT NULL COMMENT '所属工作区（c_ai_workspace.id；每用户 conversation 工作区或用户建的 project 工作区）',
    `permission_preset` varchar(32) DEFAULT NULL COMMENT '会话级权限档位：research=仅可查看 / standard=工作区内修改 / autonomous=完全权限；NULL=跟随智能体与平台默认（高于平台上限时按上限执行）',
    `knowledge_disabled` tinyint DEFAULT NULL COMMENT '会话级知识库检索开关：NULL=跟随智能体；1=本会话关闭检索（不挂知识工具；内置问渠也能被这一层关掉）',
    `ws_backend` varchar(16) DEFAULT NULL COMMENT '会话工作区后端：local=本机执行器目录 / cloud=服务器沙盒（本机离线时兜底）；NULL=尚未解析（隐式会话首次用到文件时解析并落库）',
    `ws_executor_id` varchar(64) DEFAULT NULL COMMENT '本机后端所在执行器（c_ai_executor.id）；cloud=本机执行器离线兜底',
    `ws_root` varchar(1024) DEFAULT NULL COMMENT '本机后端的会话目录（执行器上的绝对路径，首次使用时创建）；cloud=本机执行器离线兜底',
    `team_enabled` int NOT NULL DEFAULT '0' COMMENT '会话级团队开关：1=本会话开启智能体团队模式（仅根会话有意义，成员会话恒为0）；0=关闭。不是系统配置',
    `root_session_id` varchar(50) DEFAULT NULL COMMENT '所属团队根会话 id（父子传递，便于成员发现与冷恢复；根会话自身为 NULL）',
    `parent_session_id` varchar(50) DEFAULT NULL COMMENT '直接创建者会话 id（成员树边；根会话自身为 NULL）',
    `member_name` varchar(64) DEFAULT NULL COMMENT '团队内模型可见名（短名 reviewer 或全路径 reviewer/checker）；仅 kind=team 有值',
    `member_state` varchar(24) DEFAULT NULL COMMENT '成员在线快照：IDLE/RUNNING/WAITING/STOPPED/OFFLINE；仅 kind=team 有值，重启后按活实例重建',
    `last_read_event_id` bigint NOT NULL DEFAULT '0' COMMENT '团队成员已读消息的事件游标（c_ai_session_event.id）；仅 kind=team 有意义，避免未读消息重复注入',
    PRIMARY KEY (`id`),
    KEY `idx_deleted_update` (`deleted`,`update_time` DESC),
    KEY `idx_user_update` (`user_id`,`deleted`,`update_time` DESC),
    KEY `idx_workspace` (`workspace_id`),
    KEY `idx_team_root` (`tenant_id`,`root_session_id`,`deleted`),
    KEY `idx_team_parent` (`tenant_id`,`parent_session_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='会话';

CREATE TABLE IF NOT EXISTS `c_ai_message` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID无横线)',
    `session_id` varchar(50) NOT NULL COMMENT '所属会话ID',
    `role` varchar(20) NOT NULL COMMENT '角色: user / assistant',
    `content` mediumtext NOT NULL COMMENT '消息内容（表单设计助手等分享每轮回传整份 schema，几万字起步，TEXT 的 64KB 字节上限装不下）',
    `thinking` text COMMENT '思考过程全文(深度思考)',
    `images` text COMMENT '关联图片URL (JSON数组字符串)',
    `sources` text COMMENT '引用来源 (JSON数组字符串)',
    `retrieved` text COMMENT '检索状态行数据 (JSON: keywords/refs/terms)',
    `related` text COMMENT '相关推荐问句 (JSON数组字符串)；不落库则刷新后"接下来可以"整块消失',
    `degradations` text COMMENT '本轮降级事件 (JSON数组: [{level,code,msg}])；只随 done 事件下发时刷新即消失，而"当时降了什么级"是这一轮的事实，回头看不见不等于没发生过。空列表不写=NULL',
    `warn_msg` text COMMENT '本轮警示条（最后一条 warn 帧原文，如沙盒基建异常/权限档位拒绝）；只随流下发一次时刷新即消失，用户当场看见的异常回头读成"没发生过"。NULL=本轮没有警示',
    `artifacts` text COMMENT '产物交付 (JSON数组: [{url,filename,size,description}])',
    `tool_calls` mediumtext COMMENT '工具调用过程 (JSON数组: [{name,status,startedAtMs,elapsedMs,waitedMs,args,result|error}]；startedAtMs 是服务端墙上开始时刻、elapsedMs 是这一次实际跑掉的时长、waitedMs 是其中被等你读卡答题盖住的时长（整段跨度要减它），三者缺位表示没计时、前端不显示；入参/输出存≤8KB全文，供前端卡片展开)',
    `timeline` text COMMENT '回答时间线 (JSON数组：正文区间段 / 过程区间段 / 工具下标段 / 产物下标段，记录交错顺序，刷新后还原过程视图)',
    `process_text` text COMMENT '过程独白全文 (<process> 标签内的模型思考叙述，与正文分流；时间线 process 段区间指向本字段)',
    `blocks` mediumtext COMMENT '显示块投影 (JSON: {v,turnId,blocks:[{id,kind,...}]})：正文/思考/过程/工具/插话/产物各成一块，文本块自带全文、工具块自带完整条目，不再依赖字符区间与并行数组下标；NULL=旧消息，前端按 timeline/process_text 兜底',
    `tokens` text COMMENT '本轮运行统计 (JSON: context/budget/hits/output/prompt/outputIsReal/total/thinkingChars; compacted=这一轮内框架自动压缩过上下文，「已压缩上下文」分隔线只认这一个键; turnElapsedMs=这一轮机器耗时即墙钟扣掉人在回路、humanWaitMs=其中被等你读卡答题盖住的时长且只在真等过时才写、turnWallMs=从服务端收到提问到答完的整轮墙钟含开轮前准备、turnPrepMs=其中开轮前准备那一段) —— 气泡顶部那条整轮耗时读 turnWallMs（存量消息退回 turnElapsedMs+humanWaitMs），不落库则刷新即没数',
    `model` varchar(190) DEFAULT NULL COMMENT '本轮生效模型引用（助手消息落库；用量统计按模型分组的依据，NULL 归入未知）',
    `changes` text COMMENT '每轮文件改动 (JSON: {turnId, files:[{path,added,deleted,binary?,oversized?}], total, added, deleted})。只存工作区内相对路径与增删行数，不含任何文件内容——内容留在执行器本机的快照/捕获里，点开差异时由执行器现算。NULL=该轮没记录（非本机工作区/执行器离线/快照失败/没有改动）',
    `attachments` text COMMENT '附件元信息 (JSON数组: [{name,mime,size}]，不含内容本体)',
    `agent_id` varchar(50) DEFAULT NULL COMMENT '本轮生效的智能体（取自会话级绑定的当轮快照；NULL=未使用智能体）',
    `agent_name` varchar(100) DEFAULT NULL COMMENT '本轮智能体名称快照（智能体改名/删除后历史消息仍可展示原名称）',
    `variant_group` varchar(64) DEFAULT NULL COMMENT '分支版本组键（编辑重发/重新生成的同一位置各版本共用一个组；NULL=不属于任何版本组）',
    `variant_tail` text COMMENT '该版本被替换时刻的可见尾部消息ID快照（JSON数组，含本条），切回分支时按此恢复；sessionRetentionDays 物理清理后恢复返回 0',
    `mentions` text COMMENT '@ 引用 (JSON数组字符串: [{type,id,name,kbId}])；用户消息常驻标注，刷新/历史回显均保留',
    `history_refs` text COMMENT '# 历史引用 (JSON数组字符串: [{messageId,role,content}])；用户消息常驻标注，刷新/历史回显均保留',
    `plan` text COMMENT '计划批准卡 (JSON: {plan,status=approved|rejected})；助手消息落库，刷新/历史按轮重建执行计划卡；NULL=本轮未走计划模式',
    `goal_command` varchar(64) DEFAULT NULL COMMENT '目标指令回声（值=目标 id）：这条**用户提问**是把一件事设为目标，气泡上挂命令标注、不挂普通消息动作。目标行只留「什么时候定的什么目标」；NULL=普通提问',
    `turn_id` varchar(64) DEFAULT NULL COMMENT '本轮身份（一问一答共用一个 turnId，与 c_ai_session_event.turn_id 同源）；消息→事件账本的关联键，逐气泡「过程回放」靠它。NULL=该轮没有过程记录可回放',
    `end_reason` varchar(16) DEFAULT NULL COMMENT '本轮终止原因（记在**用户提问**上）：stopped=用户叫停且本轮没产出任何回答。刻意不落一条「已停止」的空回答——空的回答留在对话里比不留更碍眼；「这一问没有回答」本就是那一问的事实',
    `fail_msg` text COMMENT '本轮失败原因（最后一条 error 帧原文）：有回答挂在回答上，什么都没产出挂在那一问上。只随流下发一次时用户当场看见的「模型不可用/额度不足/被拒绝」刷新即蒸发，而这一轮确实没答出来。NULL=本轮没失败',
    `sequence` int NOT NULL DEFAULT '0' COMMENT '消息序号 (会话内递增)',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `deleted` int DEFAULT '0' COMMENT '逻辑删除: 0=未删除, 1=已删除',
    PRIMARY KEY (`id`),
    KEY `idx_session_id` (`session_id`,`sequence`),
    KEY `idx_deleted_create` (`deleted`,`create_time`),
    KEY `idx_variant_group` (`variant_group`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='消息';

CREATE TABLE IF NOT EXISTS `c_ai_qa_log` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `session_id` varchar(50) DEFAULT NULL COMMENT '会话ID',
    `question` text COMMENT '用户问题',
    `deep_think` int DEFAULT '0' COMMENT '是否深度思考: 0=否,1=是',
    `answer_summary` varchar(1000) DEFAULT NULL COMMENT '回答摘要(前500字)',
    `hit_doc_ids` varchar(1000) DEFAULT NULL COMMENT '命中文档ID列表(逗号分隔)',
    `kb_ids` varchar(500) DEFAULT NULL COMMENT '本轮检索范围的知识库ID列表(逗号分隔；NULL=存量或未限定范围)',
    `has_citation` int DEFAULT '0' COMMENT '是否有引用标注',
    `retrieval_attempted` int DEFAULT NULL COMMENT '本轮是否调用过知识检索: 1=调用过(含零命中),0=未调用,NULL=存量未记录',
    `elapsed_ms` int DEFAULT '0' COMMENT '回答耗时(ms)',
    `message_id` varchar(50) DEFAULT NULL COMMENT 'P1：本轮回答消息ID（trace 详情还原 toolCalls/sources/tokens 的关联键；NULL=无关联）',
    `agent_id` varchar(50) DEFAULT NULL COMMENT 'P1：本轮生效智能体ID（trace 按智能体筛选；未用智能体为 NULL）',
    `created_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_created` (`created_at`),
    KEY `idx_agent_time` (`agent_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='问答日志';

CREATE TABLE IF NOT EXISTS `c_ai_qa_feedback` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `message_id` varchar(50) NOT NULL COMMENT '关联消息ID',
    `rating` int DEFAULT '0' COMMENT '1=有帮助 0=没帮助',
    `feedback_text` varchar(500) DEFAULT NULL COMMENT '反馈文本',
    `created_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_message` (`message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='问答反馈';

CREATE TABLE IF NOT EXISTS `c_ai_image_desc` (
    `cache_key` varchar(128) NOT NULL COMMENT '缓存键(v{版本}_{sha256: model+prompt+图片字节})',
    `description` text NOT NULL COMMENT '图片描述',
    `model` varchar(128) DEFAULT NULL COMMENT '视觉模型名',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最近命中时间(TTL基准)',
    PRIMARY KEY (`cache_key`),
    KEY `idx_update` (`update_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='图片描述缓存';

CREATE TABLE IF NOT EXISTS `c_ai_config` (
    `config_key` varchar(64) NOT NULL COMMENT '配置键（chat.model/chat.temperature/vision.model/...）',
    `config_value` text NOT NULL COMMENT '配置值（TEXT 以容纳长 system prompt）',
    `remark` varchar(255) DEFAULT NULL COMMENT '说明',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`config_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台全局配置';

CREATE TABLE IF NOT EXISTS `c_ai_document_version` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `doc_id` varchar(50) NOT NULL COMMENT '文档ID',
    `version` int DEFAULT '0' COMMENT '版本号',
    `chunk_count` int DEFAULT '0' COMMENT '该版本知识块数量',
    `snapshot_json` mediumtext COMMENT '知识块快照(JSON数组:[{id,title,content,titlePath,images}])',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `deleted` int DEFAULT '0' COMMENT '逻辑删除: 0=未删除,1=已删除',
    PRIMARY KEY (`id`),
    KEY `idx_doc_version` (`doc_id`,`version`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='文档版本快照';

CREATE TABLE IF NOT EXISTS `c_ai_api_key` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `name` varchar(200) DEFAULT NULL COMMENT '用途名称（如"报表系统集成"）',
    `key_hash` varchar(64) NOT NULL COMMENT 'Key 的 SHA-256 哈希（十六进制小写；请求校验凭据）',
    `key_prefix` varchar(32) DEFAULT NULL COMMENT '明文前缀（列表展示用）',
    `key_cipher` text COMMENT 'Key 明文的 JWE 密文（部署密钥加密保管，列表「眼睛」回显/复制用；与模型供应商 api_key 同一套加密。NULL=无密文，不可回显）',
    `disabled` int DEFAULT '0' COMMENT '是否停用: 0=启用, 1=停用（吊销）',
    `scopes` varchar(256) DEFAULT NULL COMMENT '能力范围 JSON 数组（chat/embedding/kb.read/kb.write/workflow.run）；NULL=按默认集生效（含 kb.write 之外的全部），仅 API Key 通道参与判定',
    `mcp_enabled` int DEFAULT '0' COMMENT 'MCP 端点: 1=该 Key 可访问平台级 MCP 入口 /ai/mcp（元工具集），0=不可',
    `expire_at` datetime DEFAULT NULL COMMENT '过期时间（NULL=长期有效）',
    `last_used_at` datetime DEFAULT NULL COMMENT '最近使用时间',
    `act_as_uid` varchar(64) DEFAULT NULL COMMENT '恒为签发人本人（Key 以谁签发的身份发问，不支持指定/改绑别人）',
    `created_by` varchar(64) DEFAULT NULL COMMENT '创建人',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_key_hash` (`key_hash`),
    KEY `idx_disabled` (`disabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='开放 API 密钥';

CREATE TABLE IF NOT EXISTS `c_ai_agent` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `name` varchar(200) NOT NULL COMMENT '智能体名称',
    `icon` varchar(32) DEFAULT NULL COMMENT '图标: wenqu=问渠品牌标 / emoji 字符; NULL=默认展示（内置「问渠」默认用问渠品牌标，其余用机器人图标）',
    `description` varchar(500) DEFAULT NULL COMMENT '描述',
    `created_by` varchar(64) DEFAULT NULL COMMENT '创建人（登录用户 uid；系统内置为 system）',
    `query_params` text COMMENT '检索开关覆盖(JSON: {"rerank.enabled":"false"}; 空=继承全局; 阈值/权重/召回量归知识库或全局)',
    `system_prompt` text COMMENT '系统提示词覆盖（空=继承全局）',
    `goal_enabled` int DEFAULT NULL COMMENT '目标模式开关: 1=开 0=关 NULL=开（平台级总闸已去掉，这一格是唯一判据）。关=界面无入口、引擎不接目标上下文、续跑不接管',
    `tool_approval_mode` varchar(10) DEFAULT NULL COMMENT '有副作用工具(沙盒/MCP)执行审批: auto=自动执行 ask=执行前需用户确认 off=禁用 NULL=跟随权限档位建议值(只读→确认/全自主→自动)',
    `permission_preset` varchar(32) DEFAULT NULL COMMENT '权限档位(P2,捆沙盒执行档+审批建议值): research=仅可查看 standard=工作区内修改 autonomous=完全权限; NULL=跟随平台默认 agent.permissionPreset.default,高于 agent.permissionPreset.max 时按上限执行',
    `max_tool_steps` int DEFAULT NULL COMMENT '单轮工具调用步数上限(全部工具合计; NULL=用全局 agent.maxToolSteps; 0=不限制)',
    `callback_url` varchar(512) DEFAULT NULL COMMENT '轮终回调地址(对外能力第二批): 非空时每轮结束 POST 签名结果(X-Wenqu-Event=agent.turn.finished, 持久化重试见 c_ai_webhook_delivery); NULL=不回调',
    `callback_secret` varchar(1024) DEFAULT NULL COMMENT '轮终回调签名密钥(JWE 密文, 回显脱敏, 值不变不重加密); 空=只带事件头不带签名',
    `memory_mode` int DEFAULT NULL COMMENT '记忆域(对外能力第二批·agent级记忆): NULL/0=跟随全局(用户级记忆) 1=专属(记忆根 {uid}/agents/{agentId}, 不再注入全局) 2=叠加(专属根活跃写+全局只读注入)',
    `is_subagent` int DEFAULT '0' COMMENT '是否子智能体: 0=主智能体（对话页可选） 1=子智能体（供主智能体委派）',
    `sub_agent_ids` varchar(1000) DEFAULT NULL COMMENT '主智能体可委派的子智能体ID: NULL/空=走默认多视角策略 逗号分隔=用这些',
    `is_builtin` int DEFAULT '0' COMMENT '内置标记: 1=系统内置问渠（全局唯一，禁止删除，仅管理员可配置） 0=普通',
    `is_default` int DEFAULT '0' COMMENT '是否默认智能体: 0=否 1=是',
    `disabled` int NOT NULL DEFAULT '0' COMMENT '停用标记: 0=启用 1=停用（对话页/委派/分享不可用，配置与版本保留）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_default` (`is_default`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='智能体';

CREATE TABLE IF NOT EXISTS `c_ai_agent_version` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '版本记录ID（UUID）',
    `agent_id` varchar(50) NOT NULL COMMENT '智能体ID',
    `version` int NOT NULL COMMENT '版本号（同一智能体内递增，从 1 起）',
    `config` text NOT NULL COMMENT '配置快照(JSON：人设/知识范围/工具集等调优字段白名单)',
    `operator` varchar(64) DEFAULT NULL COMMENT '产生该版本的操作人 uid',
    `reason` varchar(100) DEFAULT NULL COMMENT '来源说明：创建 / 保存 / 回滚自 vX',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '快照时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_agent_version` (`agent_id`,`version`),
    KEY `idx_agent_version_time` (`agent_id`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='智能体版本快照';

CREATE TABLE IF NOT EXISTS `c_ai_department` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID无横线)',
    `parent_id` varchar(50) DEFAULT NULL COMMENT '父部门ID（c_ai_department.id，空=根节点；2026-09-26 升级树形）',
    `name` varchar(100) NOT NULL COMMENT '部门名称',
    `description` varchar(255) DEFAULT NULL COMMENT '部门描述',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted` int DEFAULT '0' COMMENT '逻辑删除: 0=未删除, 1=已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_name` (`name`),
    KEY `idx_parent` (`parent_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='部门';

CREATE TABLE IF NOT EXISTS `c_ai_user` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `uid` varchar(64) NOT NULL COMMENT '用户标识（登录账号，与鉴权一致）',
    `username` varchar(100) DEFAULT NULL COMMENT '显示名称',
    `email` varchar(160) DEFAULT NULL COMMENT '通知邮件地址（空=不接收邮件外发）',
    `department_id` varchar(50) DEFAULT NULL COMMENT '所属部门ID（外键 c_ai_department.id，可空=未分配）',
    `status` int DEFAULT '1' COMMENT '状态: 1=启用, 0=禁用',
    `password_hash` varchar(255) DEFAULT NULL COMMENT '密码哈希（PBKDF2；空=未设置，不能本地登录）',
    `login_fail_count` int DEFAULT '0' COMMENT '连续登录失败次数',
    `locked_until` datetime DEFAULT NULL COMMENT '锁定至（失败过多时；空=未锁定）',
    `token_epoch` bigint DEFAULT '0' COMMENT '会话代数（会话治理）：改密/管理员强制下线时 +1，已签发令牌的 ep 声明与代数不符即全端失效',
    `last_login_time` datetime DEFAULT NULL COMMENT '最近一次登录成功时间（本地登录与 SSO 回调均记；空=从未登录）',
    `default_model` varchar(255) DEFAULT NULL COMMENT '个人默认聊天模型（引用 providerId/modelId；空=不设默认，对话时手动选择）',
    `memory_enabled` int DEFAULT '1' COMMENT '用户级长期记忆自动提炼开关（个人设置可改）: 1=开, 0=关',
    `menu_pref` text COMMENT '个人侧栏偏好 JSON：{"order":[menuId...],"hidden":[menuId...]}。仅重排/隐藏「本人有权看到」的菜单，不越权；空=未自定义（走菜单表默认顺序与显隐）',
    `avatar` varchar(512) DEFAULT NULL COMMENT '用户头像：空=昵称首字；emoji=表情头像；以 / 开头=上传图片 URL（/ai/images/avatar/...）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`uid`),
    UNIQUE KEY `uk_username` (`username`),
    KEY `idx_department` (`department_id`),
    KEY `idx_user_last_login` (`tenant_id`,`last_login_time`),
    KEY `idx_user_lock_fail` (`tenant_id`,`locked_until`,`login_fail_count`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户';

CREATE TABLE IF NOT EXISTS `c_ai_provider` (
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID)',
    `name` varchar(100) NOT NULL COMMENT '供应商显示名（如 DeepSeek / 智谱GLM）',
    `icon` varchar(255) DEFAULT NULL COMMENT '图标：内置图标key（deepseek/zhipu/...）或 http(s) 图片URL（空=前端字母头像）',
    `base_url` varchar(512) NOT NULL COMMENT '网关地址（OpenAI 兼容）',
    `api_key` text COMMENT 'API Key（JWE 信封加密存储，JWE: 前缀，header 带密钥版本 kid）',
    `completions_path` varchar(255) DEFAULT NULL COMMENT '聊天补全路径（空=默认 /v1/chat/completions）',
    `embeddings_path` varchar(255) DEFAULT NULL COMMENT '向量路径（空=默认 /v1/embeddings）',
    `api_type` varchar(32) DEFAULT 'openai' COMMENT '协议类型（预留: openai=OpenAI 兼容）',
    `enabled` int DEFAULT '1' COMMENT '启用: 1=启用 0=停用（停用后其模型不可选）',
    `remark` varchar(255) DEFAULT NULL COMMENT '备注',
    `sort_order` int DEFAULT '0' COMMENT '排序（小在前）',
    `created_by` varchar(64) DEFAULT NULL COMMENT '创建人 uid',
    `owner_uid` varchar(64) DEFAULT NULL COMMENT '归属用户：谁建归谁（仅归属人可见可用，不存在平台共享）',
    `quota_status` varchar(16) DEFAULT NULL COMMENT '额度状态: NULL=正常 exhausted=额度不足（余额耗尽/配额用尽/套餐到期）。纯被动：真实调用失败时登记，任一次成功调用即清除',
    `quota_message` varchar(512) DEFAULT NULL COMMENT '额度异常原因（网关返回原文摘要，供界面与通知展示；正常时 NULL）',
    `quota_model_id` varchar(255) DEFAULT NULL COMMENT '触发额度不足的模型名（裸模型名，不含 providerId 前缀；正常时 NULL）',
    `quota_checked_at` datetime DEFAULT NULL COMMENT '额度状态最近判定时刻（正常时 NULL；超时效未复现视为已自愈）',
    `last_verified_at` datetime DEFAULT NULL COMMENT '最近一次主动核验时刻（GET /v1/models 免费探测；NULL=从未核验）。被动额度登记只说「撞过墙」，这一列说「最后一次体检是什么时候」',
    `last_verify_ms` int DEFAULT NULL COMMENT '核验往返耗时（毫秒；未核验 NULL）',
    `verify_status` varchar(16) DEFAULT NULL COMMENT '核验结果: ok=可达 unreachable=网络不通 rejected=网关拒绝(鉴权/路径) expired=额度不足；NULL=从未核验。与 quota_status 独立——后者被动等真实调用失败才登记',
    `verify_message` varchar(512) DEFAULT NULL COMMENT '核验失败原因摘要（网关返回原文截断；ok 时 NULL）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='模型供应商';

CREATE TABLE IF NOT EXISTS `c_ai_model` (
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID)',
    `provider_id` varchar(50) NOT NULL COMMENT '所属供应商（c_ai_provider.id）',
    `model_id` varchar(255) NOT NULL COMMENT '模型名（调用 API 时 model 参数原样透传）',
    `display_name` varchar(255) DEFAULT NULL COMMENT '展示名（空=同 model_id）',
    `model_type` varchar(16) DEFAULT 'chat' COMMENT '类型: chat=聊天 vision=视觉 embedding=向量 rerank=重排 audio=语音 omni=全模态 other=其他',
    `vision_capable` int DEFAULT NULL COMMENT '图片理解能力(可与聊天并存): NULL=按类型与模型名自动判定 1=支持 0=不支持',
    `tool_capable` int DEFAULT NULL COMMENT '工具调用/Function Calling 能力: NULL=按类型与模型名自动判定 1=支持 0=不支持(下发 tools 会 400)',
    `thinking` varchar(16) DEFAULT 'auto' COMMENT '思考能力(仅聊天模型有意义): auto=按模型名判定 none=不支持 switchable=可开关 always=恒思考',
    `reasoning_levels` varchar(64) DEFAULT NULL COMMENT '该模型支持的思考强度档位(逗号分隔: low,medium,high,xhigh,max；空=不支持强度调节，仅开关思考)',
    `default_reasoning_level` varchar(16) DEFAULT NULL COMMENT '默认思考强度档位(须在本模型 reasoning_levels 内；空=不指定，由请求层/网关默认决定)',
    `reasoning_params` varchar(512) DEFAULT NULL COMMENT '思考强度参数映射覆盖(JSON: {"dialect":"GLM","effort":{"low":"minimal"},"budget":{"high":20000}}；各段可缺省，缺省即跟随内置方言表与收敛表)',
    `context_window` int DEFAULT NULL COMMENT '上下文窗口 token（对话类模型必填，无全局兜底；对话页按此上限取窗口，不可调；决定输入总容量与折上下文的时机）',
    `max_output` int DEFAULT NULL COMMENT '最大输出 token（NULL=未声明，不下发 max_tokens 交由厂商默认；作为 max_tokens 随请求下发，同时从窗口预算中预留）',
    `enabled` int DEFAULT '1' COMMENT '启用: 1=启用 0=停用',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_provider_model` (`provider_id`,`model_id`),
    KEY `idx_provider` (`provider_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='模型';

CREATE TABLE IF NOT EXISTS `c_ai_user_mcp` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID)',
    `uid` varchar(64) NOT NULL COMMENT '归属用户（c_ai_user.uid；平台级行为 __platform__）',
    `scope` varchar(16) NOT NULL DEFAULT 'personal' COMMENT '归属维度: platform=平台为全员提供（管理员维护、不可删除、个人只读） personal=本人登记的个人资产（默认，存量行即此值）',
    `name` varchar(60) NOT NULL COMMENT '服务显示名（个人维度唯一；同时作为工具名前缀防冲突）',
    `url` varchar(512) NOT NULL COMMENT '服务地址（可含路径；streamable 默认端点 /mcp、sse 默认 /sse）',
    `type` varchar(16) DEFAULT 'streamable' COMMENT '传输类型: streamable | sse',
    `headers` text COMMENT '自定义请求头（JSON 对象，整块 JWE 信封加密存储；JWE: 前缀）',
    `enabled` int DEFAULT '1' COMMENT '启用: 1=启用 0=停用（停用后不建立连接、不暴露其工具）',
    `tool_labels` text COMMENT '工具中文名（JSON）：{items:{裸工具名:中文名}}。用户在 MCP 页逐条手工起名，没起名的展示原名',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_uid_name` (`uid`,`name`),
    KEY `idx_uid` (`uid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='个人 MCP 服务';

CREATE TABLE IF NOT EXISTS `c_ai_role` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（批次 F：角色按租户隔离；内置角色每个租户各有一套种子）',
    `code` varchar(20) NOT NULL COMMENT '角色编码（租户内唯一，小写字母开头）',
    `name` varchar(50) NOT NULL COMMENT '角色名称',
    `description` varchar(255) DEFAULT NULL COMMENT '角色描述',
    `admin_flag` int DEFAULT '0' COMMENT '管理员级: 1=视同管理员（放行全部接口与菜单；仅自定义角色可改）',
    `builtin` int DEFAULT '0' COMMENT '内置角色: 1=预置（superadmin/admin/user 等，不可删、admin_flag/状态不可改）',
    `status` int DEFAULT '1' COMMENT '状态: 1=启用, 0=停用（停用后该角色仅保留问答白名单能力）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`tenant_id`,`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='角色';

CREATE TABLE IF NOT EXISTS `c_ai_menu` (
    `id` varchar(50) NOT NULL COMMENT '主键（内置菜单固定 id 如 menu-chat，自定义为 UUID）',
    `parent_id` varchar(50) DEFAULT NULL COMMENT '父菜单ID（空=顶级）',
    `name` varchar(50) NOT NULL COMMENT '菜单名称',
    `icon` varchar(50) DEFAULT NULL COMMENT '图标名（@ant-design/icons-vue 组件名，如 SettingOutlined）',
    `path` varchar(200) DEFAULT NULL COMMENT '前端路由路径（如 /members）。tab 型可空（跳转由父页 ?tab= 承担）；group 型必须为空',
    `render_as` varchar(10) DEFAULT 'sidebar' COMMENT '渲染位置: sidebar=侧栏入口(默认) | tab=父页内Tab(须有parent_id) | group=侧栏分组标题(不可点) | hidden=纯权限容器(任何UI不渲染)',
    `sort_order` int DEFAULT '0' COMMENT '排序（小在前）',
    `visible` int DEFAULT '1' COMMENT '是否显示: 1=显示, 0=隐藏（隐藏后不进侧边栏，仍可作权限归属）',
    `builtin` int DEFAULT '0' COMMENT '内置菜单: 1=预置不可删除',
    `enterprise_only` int DEFAULT '0' COMMENT '企业面专属: 1=仅 enterprise 档下发/可管理',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted` int DEFAULT '0' COMMENT '逻辑删除: 0=未删除, 1=已删除',
    PRIMARY KEY (`id`),
    KEY `idx_parent` (`parent_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='菜单';

CREATE TABLE IF NOT EXISTS `c_ai_api` (
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID)',
    `method` varchar(10) NOT NULL COMMENT 'HTTP 方法（大写；ALL=任意方法）',
    `path` varchar(200) NOT NULL COMMENT '接口路径（应用内路径，如 /api/ai/agent/{id}）',
    `name` varchar(100) DEFAULT NULL COMMENT '接口名称（展示用）',
    `module` varchar(50) DEFAULT NULL COMMENT '所属模块（Controller 分组，可编辑）',
    `builtin` int DEFAULT '0' COMMENT '扫描登记: 1=启动期自动登记（路径删除后重启会重新登记）',
    `permission_code` varchar(50) DEFAULT NULL COMMENT '授权点编码（@Permission 注解，扫描器写入；NULL=未标注）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_method_path` (`method`,`path`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='接口';

CREATE TABLE IF NOT EXISTS `c_ai_role_menu` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（批次 F：跟随角色租户）',
    `role_code` varchar(50) NOT NULL COMMENT '角色编码（c_ai_role.code，租户内）',
    `menu_id` varchar(50) NOT NULL COMMENT '菜单ID（c_ai_menu.id，菜单全局共享）',
    PRIMARY KEY (`tenant_id`,`role_code`,`menu_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='角色菜单关联';

CREATE TABLE IF NOT EXISTS `c_ai_permission` (
    `code` varchar(50) NOT NULL COMMENT '授权点编码（domain:action，如 kb:read / document:delete）',
    `name` varchar(100) NOT NULL COMMENT '授权点名称（展示用）',
    `module` varchar(50) DEFAULT NULL COMMENT '所属模块（Controller 分组，扫描器写入）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='授权点';

CREATE TABLE IF NOT EXISTS `c_ai_role_data_scope` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（批次 F：跟随角色租户）',
    `role_code` varchar(50) NOT NULL COMMENT '角色编码（c_ai_role.code，每角色一行）',
    `scope_type` varchar(30) NOT NULL DEFAULT 'own' COMMENT '范围: all | own | department | department_and_children',
    `department_id` varchar(50) DEFAULT NULL COMMENT '生效部门（department/department_and_children 时可为空=取成员自己部门）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`tenant_id`,`role_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='角色数据范围';

CREATE TABLE IF NOT EXISTS `c_ai_service_account` (
    `id` varchar(50) NOT NULL COMMENT '主键（UUID）；角色绑定行用 svc:{id} 作为 uid 挂 c_ai_user_role',
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '归属租户（表身不参与行级过滤，令牌全局唯一；校验通过后按这一列装载租户上下文，角色绑定才看得见）',
    `name` varchar(100) NOT NULL COMMENT '名称（展示与审计可读）',
    `description` varchar(255) DEFAULT NULL COMMENT '说明（用途/负责人）',
    `token_hash` char(64) NOT NULL COMMENT '令牌 SHA-256（明文只在创建/轮换时返回一次）',
    `status` int DEFAULT '1' COMMENT '状态: 1=启用, 0=停用（停用即全部调用 401）',
    `expire_at` datetime DEFAULT NULL COMMENT '到期时刻（NULL=永久，到期自动失效）',
    `created_by` varchar(64) DEFAULT NULL COMMENT '创建人',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_sa_token` (`token_hash`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='服务账号';

CREATE TABLE IF NOT EXISTS `c_ai_role_permission` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（批次 F：跟随角色租户）',
    `role_code` varchar(50) NOT NULL COMMENT '角色编码（c_ai_role.code，租户内）',
    `permission_code` varchar(50) NOT NULL COMMENT '授权点编码（c_ai_permission.code）',
    `effect` varchar(8) NOT NULL DEFAULT 'allow' COMMENT '效果: allow | deny（deny 优先于 allow，方案 D3）',
    `exempt` int DEFAULT '0' COMMENT '豁免: 1=本条 deny 只在该角色内部生效，不压其它角色给的 allow（D3 豁免开关）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`tenant_id`,`role_code`,`permission_code`),
    KEY `idx_rp_perm` (`permission_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='角色授权点关联';

CREATE TABLE IF NOT EXISTS `c_ai_menu_api` (
    `menu_id` varchar(50) NOT NULL COMMENT '菜单ID（c_ai_menu.id）',
    `api_id` varchar(50) NOT NULL COMMENT '接口ID（c_ai_api.id）',
    PRIMARY KEY (`menu_id`,`api_id`),
    KEY `idx_api` (`api_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='菜单接口关联';

CREATE TABLE IF NOT EXISTS `c_ai_artifact` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID)',
    `uid` varchar(64) NOT NULL COMMENT '归属用户（c_ai_user.uid）',
    `session_id` varchar(64) DEFAULT NULL COMMENT '产生该产物的会话（可空：会话清理后成果仍归人）',
    `workspace_id` varchar(64) DEFAULT NULL COMMENT '所属工作区（c_ai_workspace.id；由 session_id 反推写入，NULL=没挂工作区。删工作区时置 NULL 而不删行——"成果归人"这条设计意图不许被级联删除破坏）',
    `filename` varchar(120) NOT NULL COMMENT '产物文件名（已净化，含扩展名）',
    `display_name` varchar(120) DEFAULT NULL COMMENT '用户重命名后的显示名（不含扩展名；不改 filename/object_key）',
    `ext` varchar(10) DEFAULT NULL COMMENT '扩展名（小写，无点）',
    `size` int DEFAULT '0' COMMENT '字节数',
    `object_key` varchar(255) NOT NULL COMMENT '存储相对路径 artifacts/{uid}/{yyyyMM}/{id}_{name}',
    `description` varchar(255) DEFAULT NULL COMMENT '给用户的产物说明',
    `deleted` int DEFAULT '0' COMMENT '软删: 0=正常 1=已删除（文件同时删除）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_uid_time` (`uid`,`create_time`),
    KEY `idx_session` (`session_id`),
    KEY `idx_project` (`workspace_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='产物';

CREATE TABLE IF NOT EXISTS `c_ai_workspace` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(64) NOT NULL COMMENT '主键ID (UUID)',
    `uid` varchar(64) NOT NULL COMMENT '归属用户（c_ai_user.uid；单用户容器，不做共享）',
    `name` varchar(255) DEFAULT NULL COMMENT '工作区名；conversation 工作区为空（界面显示为侧栏「快速对话」）',
    `purpose` varchar(20) NOT NULL DEFAULT 'project' COMMENT 'project=用户工作区 / conversation=快速对话的隐藏工作区（每用户一个）',
    `executor_id` varchar(64) DEFAULT NULL COMMENT '本机执行器 id（c_ai_executor.id）：工作区的源文件夹都在这台电脑上；conversation 工作区为空',
    `backend_type` varchar(16) NOT NULL DEFAULT 'local' COMMENT '执行后端：local=本机执行器目录 / ssh=远端 SSH 主机（conversation 工作区无实际后端）',
    `ssh_alias` varchar(128) DEFAULT NULL COMMENT '本机 OpenSSH 别名（Host 名，如 wenqu）；backend_type=ssh_alias 时必填',
    `icon` varchar(32) DEFAULT NULL COMMENT '工作区图标（预设图标名，空=默认文件夹）',
    `color` varchar(16) DEFAULT NULL COMMENT '工作区颜色（十六进制，空=默认色）',
    `memory_isolated` int NOT NULL DEFAULT '0' COMMENT '记忆隔离: 1=本区会话是「干净房间」——不注入本人已沉淀的个人记忆（MEMORY.md/记忆工具全关），也不往里写；上下文由目录文件与工作区记忆承担。0=照常共用个人记忆。给敏感项目/客户现场一个不串味的场子',
    `status` varchar(20) NOT NULL DEFAULT 'active' COMMENT 'active=正常 / archived=归档（只读保留，二期）',
    `deleted` int NOT NULL DEFAULT '0' COMMENT '逻辑删除: 0=正常, 1=已删除（删工作区不删其下会话与产物，只把它们的 workspace_id 置 NULL）',
    `idempotency_key` varchar(128) DEFAULT NULL COMMENT '幂等创建键（自动建 conversation 工作区时防并发重复插）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_uid_idem` (`uid`,`idempotency_key`),
    KEY `idx_uid_status` (`uid`,`purpose`,`deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作区';

CREATE TABLE IF NOT EXISTS `c_ai_workspace_root` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户）',
    `id` varchar(64) NOT NULL COMMENT '主键ID (UUID)',
    `uid` varchar(64) NOT NULL COMMENT '归属用户（c_ai_user.uid）',
    `workspace_id` varchar(64) NOT NULL COMMENT '所属工作区（c_ai_workspace.id）',
    `alias` varchar(120) NOT NULL COMMENT '展示名 / 虚拟路径首段（工作区内唯一，不含斜杠）',
    `path` varchar(1024) NOT NULL COMMENT '执行器上的绝对路径（本机目录）',
    `primary_root` int NOT NULL DEFAULT '0' COMMENT '1=主目录（cwd 与相对路径基准，每个工作区恰好一个）',
    `sort_no` int NOT NULL DEFAULT '0' COMMENT '展示顺序（0 起）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_project_alias` (`workspace_id`,`alias`),
    KEY `idx_project` (`workspace_id`,`sort_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作区源文件夹';

CREATE TABLE IF NOT EXISTS `c_ai_workspace_item` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户）',
    `id` varchar(64) NOT NULL COMMENT '主键ID (UUID)',
    `uid` varchar(64) NOT NULL COMMENT '归属用户（c_ai_user.uid）',
    `workspace_id` varchar(64) NOT NULL COMMENT '所属工作区（c_ai_workspace.id）',
    `title` varchar(200) NOT NULL COMMENT '事项标题（清单里的一句话）',
    `note` text COMMENT '补充说明（可空）',
    `status` varchar(16) NOT NULL DEFAULT 'open' COMMENT 'open=未完成 / doing=进行中 / done=已完成',
    `session_id` varchar(64) DEFAULT NULL COMMENT '最近关联会话（去聊落在哪条对话；空=新建对话）',
    `sort_no` int NOT NULL DEFAULT '0' COMMENT '展示顺序（0 起）',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_project_status` (`tenant_id`,`workspace_id`,`status`,`sort_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作区事项';

CREATE TABLE IF NOT EXISTS `c_ai_executor` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户）',
    `id` varchar(64) NOT NULL COMMENT '执行器 id',
    `uid` varchar(64) NOT NULL COMMENT '归属用户（c_ai_user.uid）',
    `name` varchar(128) DEFAULT NULL COMMENT '设备名（用户可改）',
    `token_hash` varchar(128) NOT NULL COMMENT '设备令牌的 SHA-256（只存哈希）',
    `os` varchar(32) DEFAULT NULL COMMENT '执行器上报的操作系统',
    `last_seen` datetime DEFAULT NULL COMMENT '最近一次轮询时间（在线判据）',
    `revoked` int NOT NULL DEFAULT '0' COMMENT '1=已撤销，令牌立即失效',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_uid` (`uid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='本机执行器';

CREATE TABLE IF NOT EXISTS `c_ai_scheduled_job` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID)',
    `uid` varchar(64) NOT NULL COMMENT '归属用户（c_ai_user.uid）',
    `name` varchar(100) NOT NULL COMMENT '任务名（同时作为结果会话标题）',
    `agent_id` varchar(50) DEFAULT NULL COMMENT '执行的智能体（空=当轮生效的默认智能体）',
    `prompt` varchar(2000) NOT NULL COMMENT '每轮发送给智能体的问题/指令',
    `cron` varchar(100) NOT NULL COMMENT 'cron 表达式（5 段：分 时 日 月 周）',
    `timezone` varchar(64) NOT NULL DEFAULT 'Asia/Shanghai' COMMENT '时区（cron 与 next_run_at 按它计算）',
    `workspace_id` varchar(64) DEFAULT NULL COMMENT 'cron 的时区解释',
    `deep_think` int DEFAULT '0' COMMENT '本轮是否深度思考: 0=否 1=是',
    `model_ref` varchar(255) DEFAULT NULL COMMENT '模型覆盖（{providerId}/{modelId}；空=个人默认）',
    `notify_on` varchar(16) NOT NULL DEFAULT 'all' COMMENT '通知偏好: all=完成和失败 failure=仅失败 none=不通知',
    `max_retries` int NOT NULL DEFAULT '0' COMMENT '失败后最多重试次数（0=不重试；重试仍在同一任务串行）',
    `retry_interval_sec` int NOT NULL DEFAULT '60' COMMENT '两次尝试之间的等待秒数（10~3600）',
    `timeout_sec` int DEFAULT NULL COMMENT '单轮超时秒数（NULL=跟随全局 scheduled.timeoutMs）',
    `end_at` datetime DEFAULT NULL COMMENT '任务到期时刻（到点自动停用并记一条 skipped）',
    `enabled` int DEFAULT '1' COMMENT '启用: 1=启用 0=停用（停用时 next_run_at 清空）',
    `paused_by_archive` int DEFAULT '0' COMMENT '归档联动停用快照: 1=因工作区归档被自动停用（恢复工作区时只还原这些，用户自己停用的不动）',
    `next_run_at` datetime DEFAULT NULL COMMENT '下次执行时刻（按 timezone 计算得出）',
    `last_run_at` datetime DEFAULT NULL COMMENT '上次触发时刻',
    `session_id` varchar(50) DEFAULT NULL COMMENT '该任务的结果会话（懒创建，之后每轮追加）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted` int DEFAULT '0' COMMENT '软删: 0=正常 1=已删除',
    PRIMARY KEY (`id`),
    KEY `idx_uid` (`uid`),
    KEY `idx_due` (`enabled`,`next_run_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='定时任务';

CREATE TABLE IF NOT EXISTS `c_ai_scheduled_run` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID)',
    `job_id` varchar(50) NOT NULL COMMENT '任务ID（c_ai_scheduled_job.id）',
    `uid` varchar(64) NOT NULL COMMENT '归属用户',
    `session_id` varchar(50) DEFAULT NULL COMMENT '执行结果会话',
    `trigger_type` varchar(16) NOT NULL DEFAULT 'scheduled' COMMENT '触发方式: scheduled | manual',
    `attempt` int NOT NULL DEFAULT '1' COMMENT '第几次尝试（失败重试时递增）',
    `status` varchar(16) NOT NULL COMMENT '状态: running | succeeded | failed',
    `answer` varchar(1000) DEFAULT NULL COMMENT '回答摘录（列表快速预览用）',
    `error` varchar(500) DEFAULT NULL COMMENT '失败原因',
    `started_at` datetime NOT NULL COMMENT '开始时刻',
    `finished_at` datetime DEFAULT NULL COMMENT '结束时刻',
    `duration_ms` int DEFAULT NULL COMMENT '本轮执行耗时毫秒（finished_at - started_at，落库避免前端重算）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_job_time` (`job_id`,`create_time`),
    KEY `idx_uid_time` (`uid`,`create_time`),
    KEY `idx_create_time` (`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='定时任务执行记录';

CREATE TABLE IF NOT EXISTS `c_ai_tool_approval` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '审批请求ID（UUID，与 SSE approval_required 事件一致）',
    `session_id` varchar(50) DEFAULT NULL COMMENT '归属会话',
    `user_id` varchar(64) DEFAULT NULL COMMENT '发起问答的用户（仅本人可裁决）',
    `tool_name` varchar(100) DEFAULT NULL COMMENT '挂的是哪张卡：审批类=工具名、提问类=askUser、计划类=planApproval。三类各有各的超时窗口，遗留清理按它分开收（缺这一列整条清理静默失败，只剩一行 WARN）',
    `turn_id` varchar(64) DEFAULT NULL COMMENT '归属轮次（与 c_ai_message.turn_id 同源）：断线重连时把卡片挂回它自己那一轮；NULL=无问答轮次',
    `parent_session_id` varchar(50) DEFAULT NULL COMMENT '子助手分支的父会话：审批卡上翻后按父会话恢复/通知；NULL=顶层轮',
    `parent_turn_id` varchar(64) DEFAULT NULL COMMENT '子助手分支的父轮：刷新恢复时把卡挂回父轮气泡；NULL=顶层轮',
    `status` varchar(16) NOT NULL DEFAULT 'PENDING' COMMENT '状态: PENDING/APPROVED/REJECTED/TIMEOUT/STOPPED(用户叫停本轮)/INTERRUPTED(无人查看宽限中止)/REVISED/SUPERSEDED(计划版本链)',
    `request_args` text COMMENT '工具入参摘要（审批类截 2000 字符；计划类存 {plan} JSON、提问类存 {questions} JSON，一份多步计划常态超 2000 字，故整列放宽成 TEXT）',
    `answer` text COMMENT '裁决内容：提问类（askUser）记录存用户所选/输入的答案；超时/忽略不代答时落给模型的「未作答」说明',
    `created_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '挂起时刻',
    `resolved_at` datetime DEFAULT NULL COMMENT '裁决/超时时刻',
    PRIMARY KEY (`id`),
    KEY `idx_status_created` (`status`,`created_at`),
    KEY `idx_user` (`user_id`),
    KEY `idx_parent_session` (`parent_session_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工具审批记录';

CREATE TABLE IF NOT EXISTS `c_ai_goal` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(64) NOT NULL COMMENT '目标ID（UUID，续跑幂等键 goal:{id}:{n} 用它，永不复用）',
    `session_id` varchar(50) NOT NULL COMMENT '归属会话',
    `user_id` varchar(64) DEFAULT NULL COMMENT '发起用户（仅本人可操作）',
    `agent_id` varchar(50) DEFAULT NULL COMMENT '发起时绑定的智能体（换智能体即换实例，目标照旧）',
    `objective` varchar(4000) NOT NULL COMMENT '目标原文（续跑提示词逐字带上；产品上限 4000）',
    `status` varchar(32) NOT NULL DEFAULT 'PAUSED' COMMENT '阶段: RUNNING=自动推进/PAUSED=停下可继续/ACHIEVED=已完成/CANCELLED=已删除',
    `used_turns` int NOT NULL DEFAULT '0' COMMENT '目标区间内的问答轮数（含用户插话轮）',
    `used_tokens` bigint NOT NULL DEFAULT '0' COMMENT '已用 token（按 c_ai_usage_log 聚合）',
    `used_tool_calls` int NOT NULL DEFAULT '0' COMMENT '已用工具调用（按目标区间累计）',
    `used_ms` bigint NOT NULL DEFAULT '0' COMMENT '已用机器毫秒（每轮 machineMs 累计）',
    `first_turn_id` varchar(64) DEFAULT NULL COMMENT '目标覆盖的首轮（过程面板按它聚合）',
    `last_turn_id` varchar(64) DEFAULT NULL COMMENT '目标覆盖的末轮',
    `turn_counter` int NOT NULL DEFAULT '0' COMMENT '自动续跑已起的轮数（幂等键 goal:{id}:{n} 的 n）',
    `end_reason` varchar(32) DEFAULT NULL COMMENT '停下的原因: achieved/paused/preempted/round-limit/blocked/turn-failed/budget/no-progress/orphaned/cleared',
    `blocked_reason` varchar(1000) DEFAULT NULL COMMENT '助手报告的受阻原因（end_reason=blocked 时有值）',
    `phase` varchar(32) NOT NULL DEFAULT 'QUEUED' COMMENT '内部阶段: QUEUED/EXECUTING/VERIFYING/WAITING_APPROVAL/WAITING_EVENT/RECOVERING/DONE',
    `objective_version` int NOT NULL DEFAULT '0' COMMENT '目标原文版本（edit 递增；轮次输入快照按版本取）',
    `lease_owner` varchar(64) DEFAULT NULL COMMENT '当前执行者（实例ID）：同一目标同一时刻只允许一个 worker',
    `lease_until` datetime(3) DEFAULT NULL COMMENT '执行租约到期时刻（崩溃后由调度器回收）',
    `heartbeat_at` datetime(3) DEFAULT NULL COMMENT '执行者心跳时刻',
    `next_run_at` datetime(3) DEFAULT NULL COMMENT '下一轮最早可开始时刻（NULL=有轮在飞，不可调度）',
    `continuation_json` json DEFAULT NULL COMMENT '续跑上下文：目标/阶段/计划/事实/产物/失败尝试/缺口/预算/权限',
    `outcome_json` json DEFAULT NULL COMMENT '完成或失败的结构化结果（state/code/summary/evidence/remaining）',
    `last_event_id` bigint DEFAULT NULL COMMENT '最近一条 goal 事件的账本ID（前端断线重连游标）',
    `error_class` varchar(32) DEFAULT NULL COMMENT '最近一次失败分类: TRANSIENT/CONFIG/ENVIRONMENT/PERMISSION/BUSINESS/UNKNOWN/ORPHANED',
    `attempt` int NOT NULL DEFAULT '0' COMMENT '连续失败次数（成功一轮清零）',
    `no_progress_rounds` int NOT NULL DEFAULT '0' COMMENT '连续无进展轮数（产物/事实/计划/缺口都没变）',
    `recovery_count` int NOT NULL DEFAULT '0' COMMENT '崩溃恢复次数（超过阈值转 PAUSED，避免无限重跑）',
    `last_progress_at` datetime(3) DEFAULT NULL COMMENT '最近一次有进展的时刻',
    `waiting_reason` varchar(500) DEFAULT NULL COMMENT 'WAITING_* 阶段在等什么（审批/外部事件/用户输入）',
    `row_version` bigint NOT NULL DEFAULT '0' COMMENT '乐观锁版本（状态迁移与调度竞争用）',
    `created_at` datetime(3) DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时刻',
    `started_at` datetime(3) DEFAULT NULL COMMENT '进入 RUNNING 时刻',
    `ended_at` datetime(3) DEFAULT NULL COMMENT '终态时刻',
    PRIMARY KEY (`id`),
    KEY `idx_goal_session_status` (`session_id`,`status`),
    KEY `idx_goal_user` (`user_id`),
    KEY `idx_goal_ready` (`status`,`next_run_at`),
    KEY `idx_goal_lease` (`lease_until`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='目标';

CREATE TABLE IF NOT EXISTS `c_ai_goal_round` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
    `goal_id` varchar(64) NOT NULL COMMENT '归属目标',
    `n` int NOT NULL COMMENT '第几轮（从 1 起，幂等键 goal:{id}:{n} 的 n）',
    `status` varchar(32) NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/SETTLED/FAILED/INTERRUPTED',
    `turn_id` varchar(64) DEFAULT NULL COMMENT '应用层轮号 goal:{id}:{n}',
    `lease_owner` varchar(64) DEFAULT NULL COMMENT '起这一轮的执行者（fencing：租约被接管后旧回调不得写状态）',
    `input_hash` varchar(64) DEFAULT NULL COMMENT '本轮输入快照的 sha256（幂等：同 key 不同输入即冲突）',
    `prompt` text COMMENT '本轮完整输入（审计/恢复用，不参与模型上下文）',
    `started_at` datetime(3) DEFAULT NULL COMMENT '开跑时刻',
    `ended_at` datetime(3) DEFAULT NULL COMMENT '收尾时刻',
    `error_class` varchar(32) DEFAULT NULL COMMENT '失败分类',
    `used_tokens` bigint NOT NULL DEFAULT '0' COMMENT '本轮 token（按用量台账时间窗聚合）',
    `used_ms` bigint NOT NULL DEFAULT '0' COMMENT '本轮机器毫秒',
    `used_tool_calls` int NOT NULL DEFAULT '0' COMMENT '本轮工具调用数',
    `summary` text COMMENT '本轮交付说明（报告正文或 goal_submit.summary）',
    `proposal_json` json DEFAULT NULL COMMENT '模型提交的完成申请（goal_submit）',
    `evidence_json` json DEFAULT NULL COMMENT '本轮证据快照',
    `created_at` datetime(3) DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时刻',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_goal_round` (`goal_id`,`n`),
    KEY `idx_round_goal` (`goal_id`,`n`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='目标轮次';

CREATE TABLE IF NOT EXISTS `c_ai_goal_evidence` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
    `goal_id` varchar(64) NOT NULL COMMENT '归属目标',
    `round_n` int NOT NULL DEFAULT '0' COMMENT '产生/引用该证据的轮次',
    `kind` varchar(32) NOT NULL COMMENT 'artifact/file/command/test/url/text',
    `ref` varchar(1000) DEFAULT NULL COMMENT '证据引用（产物ID/文件名/路径/URL/命令）',
    `note` varchar(2000) DEFAULT NULL COMMENT '说明',
    `hash` varchar(128) DEFAULT NULL COMMENT '内容指纹（可选）',
    `verified` tinyint NOT NULL DEFAULT '0' COMMENT '0=未核验 1=通过 2=失败',
    `created_at` datetime(3) DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时刻',
    PRIMARY KEY (`id`),
    KEY `idx_evidence_goal` (`goal_id`,`round_n`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='目标证据';

CREATE TABLE IF NOT EXISTS `c_ai_mcp_call_log` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '调用记录ID（UUID）',
    `channel` varchar(16) NOT NULL COMMENT '渠道: agent=智能体端点/ai/mcp/{token}，platform=平台级/ai/mcp，outbound=平台调用用户接入的外部工具',
    `tool_name` varchar(128) DEFAULT NULL COMMENT '被调用的工具名（ask-{slug} / wenqu_*）',
    `owner_uid` varchar(64) DEFAULT NULL COMMENT '身份归属：端点=发布者uid，平台级=Key创建者uid',
    `credential_ref` varchar(128) DEFAULT NULL COMMENT '凭据指代（脱敏）：token:前6位 / key:{id}，不存明文',
    `api_key_id` varchar(64) DEFAULT NULL COMMENT '平台级入口的 API Key ID（agent 渠道为空）',
    `agent_id` varchar(64) DEFAULT NULL COMMENT '智能体ID（agent 渠道必填，platform 指定时有值）',
    `caller_ip` varchar(64) DEFAULT NULL COMMENT '调用者IP（X-Forwarded-For 首段）',
    `duration_ms` bigint NOT NULL DEFAULT '0' COMMENT '耗时（毫秒）',
    `success` tinyint NOT NULL DEFAULT '1' COMMENT '结果: 1=成功 0=失败（isError 或抛异常）',
    `error_msg` varchar(512) DEFAULT NULL COMMENT '失败原因（截断 500 字符）',
    `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '调用时刻',
    PRIMARY KEY (`id`),
    KEY `idx_created` (`created_at`),
    KEY `idx_channel_time` (`channel`,`created_at`),
    KEY `idx_tool` (`tool_name`),
    KEY `idx_owner` (`owner_uid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='MCP 调用日志';

CREATE TABLE IF NOT EXISTS `c_ai_workflow` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '工作流ID（UUID）',
    `uid` varchar(64) NOT NULL COMMENT '创建者 uid',
    `name` varchar(100) NOT NULL COMMENT '工作流名称',
    `description` varchar(500) DEFAULT NULL COMMENT '描述',
    `dsl` mediumtext NOT NULL COMMENT '工作流 DSL（JSON：version/nodes/edges，画布坐标存 position）',
    `status` varchar(16) NOT NULL DEFAULT 'draft' COMMENT '状态: draft=草稿 published=已发布（M4 启用发布语义）',
    `published_dsl` mediumtext COMMENT 'M4：已发布版本锁定的 DSL（发布时从 dsl 拷贝；草稿继续改不影响已发布行为）',
    `published_version` int DEFAULT NULL COMMENT 'M4：当前发布版本号（对应 c_ai_workflow_version.version）',
    `published_at` datetime DEFAULT NULL COMMENT 'M4：最近一次发布时间',
    `published_by` varchar(64) DEFAULT NULL COMMENT 'M4：最近一次发布者 uid',
    `schedule_cron` varchar(64) DEFAULT NULL COMMENT '定时触发 cron（5 段：分 时 日 月 周；NULL=未配置定时）',
    `workspace_id` varchar(64) DEFAULT NULL COMMENT '归属工作区（c_ai_workspace.id；空=不属于任何工作区）。挂工作区的运行：运行记录与运行期临时会话都归到该工作区，产物随之前进',
    `schedule_timezone` varchar(64) DEFAULT NULL COMMENT '定时 cron 解释时区（默认 Asia/Shanghai）',
    `schedule_enabled` tinyint NOT NULL DEFAULT '0' COMMENT '定时触发开关（1=启用；只跑已发布版本）',
    `schedule_next_run_at` datetime DEFAULT NULL COMMENT '下次定时执行时刻（扫描器据此触发；未启用为 NULL）',
    `callback_url` varchar(500) DEFAULT NULL COMMENT '运行终态回调地址（POST JSON；NULL=不回调）',
    `callback_secret` varchar(128) DEFAULT NULL COMMENT '回调 HMAC-SHA256 签名密钥（NULL=不签名）',
    `webhook_enabled` tinyint NOT NULL DEFAULT '0' COMMENT '第4期：webhook入站触发开关（1=启用；外部系统 POST /api/ai/v1/workflows/webhook/{token} 即触发已发布版本）',
    `webhook_token` varchar(64) DEFAULT NULL COMMENT '第4期：webhook入站令牌（高熵随机，URL自证明身份；服务端生成、可重置）',
    `event_triggers` text COMMENT '第4期：事件触发订阅（JSON数组 [{"type":"kb.docIndexed","kbId":"…"}]；NULL=未订阅）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_uid_time` (`uid`,`update_time`),
    KEY `idx_schedule_next` (`schedule_next_run_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作流';

CREATE TABLE IF NOT EXISTS `c_ai_workflow_run` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '运行ID（UUID）',
    `workflow_id` varchar(50) NOT NULL COMMENT '工作流ID',
    `dsl_snapshot` mediumtext NOT NULL COMMENT '本次运行锁定的 DSL 快照（执行不可变，改画布不影响历史回放）',
    `trigger_type` varchar(16) NOT NULL DEFAULT 'manual' COMMENT '触发方式: manual=调试 agent=智能体绑定 api=外部Key schedule=定时 webhook=入站钩子 event=平台事件',
    `triggered_by` varchar(64) DEFAULT NULL COMMENT '触发者 uid',
    `status` varchar(20) NOT NULL DEFAULT 'running' COMMENT '状态: running/success/failed/timeout/waiting_approval',
    `inputs` text COMMENT '开始节点入参（JSON）',
    `outputs` text COMMENT '结束节点出参（JSON）',
    `node_traces` mediumtext COMMENT '节点级 trace（JSON 数组：nodeId/type/status/输入输出摘要/耗时）',
    `state_snapshot` mediumtext COMMENT '人工审核挂起时的执行快照（已完成节点全量输出+挂起节点；恢复时短路重放用，终态运行置空）',
    `version` int DEFAULT NULL COMMENT 'M4：本次运行基于的发布版本号（NULL=草稿调试运行）',
    `dsl_source` varchar(16) NOT NULL DEFAULT 'draft' COMMENT 'M4：本次运行用的 DSL 来源: draft=草稿 published=已发布版本',
    `api_key_id` varchar(50) DEFAULT NULL COMMENT 'M4：API 触发所用的 Key id（人工/智能体触发为 NULL）',
    `workspace_id` varchar(64) DEFAULT NULL COMMENT '本次运行所属工作区（快照自工作流；空=无工作区）。供工作区页按工作区查运行记录',
    `error` varchar(1000) DEFAULT NULL COMMENT '失败原因（截断 1000 字符）',
    `started_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '开始时刻',
    `finished_at` datetime DEFAULT NULL COMMENT '结束时刻',
    `duration_ms` bigint DEFAULT NULL COMMENT '总耗时（毫秒）',
    PRIMARY KEY (`id`),
    KEY `idx_wf_time` (`workflow_id`,`started_at`),
    KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作流运行记录';

CREATE TABLE IF NOT EXISTS `c_ai_workflow_version` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '版本记录ID（UUID）',
    `workflow_id` varchar(50) NOT NULL COMMENT '工作流ID',
    `version` int NOT NULL COMMENT '版本号（同一工作流内递增，从 1 起）',
    `dsl` mediumtext NOT NULL COMMENT '该版本锁定的 DSL 快照（回滚取用）',
    `note` varchar(500) DEFAULT NULL COMMENT '发布说明',
    `published_by` varchar(64) DEFAULT NULL COMMENT '发布者 uid',
    `published_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '发布时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_wf_version` (`workflow_id`,`version`),
    KEY `idx_wf_time` (`workflow_id`,`published_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作流版本';

CREATE TABLE IF NOT EXISTS `c_ai_credential` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '凭据ID（UUID）',
    `uid` varchar(64) NOT NULL COMMENT '归属人 uid（个人资产，不共享）',
    `name` varchar(64) NOT NULL COMMENT '凭据名称（工作流里以 {{credential:名称}} 引用；同一用户内唯一）',
    `value` varchar(4000) DEFAULT NULL COMMENT '凭据值（RSA 密文，复用 ConfigCryptoService；出参一律脱敏）',
    `remark` varchar(200) DEFAULT NULL COMMENT '用途备注',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_cred_uid_name` (`uid`,`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作流凭据';

CREATE TABLE IF NOT EXISTS `c_ai_trace_sample` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '采样ID',
    `qa_log_id` varchar(50) NOT NULL COMMENT '问答日志ID（唯一：一条日志只进一次池）',
    `message_id` varchar(50) DEFAULT NULL COMMENT '回答消息ID（标注时还原全过程）',
    `source` varchar(16) NOT NULL COMMENT '采样来源: bad=差评 nohit=无引用 random=随机',
    `status` varchar(16) NOT NULL DEFAULT 'pending' COMMENT '状态: pending=待标注 labeled=已回流评测集 dismissed=已忽略',
    `note` varchar(500) DEFAULT NULL COMMENT '差评原因/标注备注',
    `labeled_by` varchar(64) DEFAULT NULL COMMENT '标注人 uid',
    `created_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '入池时间',
    `labeled_at` datetime DEFAULT NULL COMMENT '处理时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_qalog` (`qa_log_id`),
    KEY `idx_status_time` (`status`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Trace 采样';

CREATE TABLE IF NOT EXISTS `c_ai_graph_entity` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '实体ID',
    `kb_id` varchar(50) NOT NULL COMMENT '知识库ID（图按库隔离）',
    `name` varchar(128) NOT NULL COMMENT '实体显示名（首次见到的写法）',
    `name_norm` varchar(128) NOT NULL COMMENT '归一名（去空白/全角转半角/小写，匹配与唯一键用）',
    `aliases` varchar(1000) DEFAULT NULL COMMENT '别名(JSON数组，同一实体的其它写法)',
    `type` varchar(32) DEFAULT NULL COMMENT '实体类型: 人物/机构/法规/概念/产品/地点/时间/其他；空=存量未分类',
    `mention_count` int DEFAULT '0' COMMENT '提及次数（图扩展排序的弱权重）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_kb_norm` (`kb_id`,`name_norm`),
    KEY `idx_kb_mention` (`kb_id`,`mention_count`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='知识图谱实体';

CREATE TABLE IF NOT EXISTS `c_ai_graph_triple` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '三元组ID',
    `kb_id` varchar(50) NOT NULL COMMENT '知识库ID',
    `subject_id` varchar(50) NOT NULL COMMENT '主体实体ID（c_ai_graph_entity.id）',
    `predicate` varchar(64) NOT NULL COMMENT '关系谓词（如 母公司/位于/成立于）',
    `object_id` varchar(50) NOT NULL COMMENT '客体实体ID',
    `chunk_id` varchar(50) DEFAULT NULL COMMENT '溯源知识块ID（检索扩展反查真实块用）',
    `doc_id` varchar(50) DEFAULT NULL COMMENT '溯源文档ID（按文档清图用）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_triple` (`kb_id`,`subject_id`,`predicate`,`object_id`),
    KEY `idx_kb_subj` (`kb_id`,`subject_id`),
    KEY `idx_kb_obj` (`kb_id`,`object_id`),
    KEY `idx_kb_doc` (`kb_id`,`doc_id`),
    KEY `idx_chunk` (`chunk_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='知识图谱三元组';

CREATE TABLE IF NOT EXISTS `c_ai_graph_extract` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '抽取记录ID',
    `doc_id` varchar(50) NOT NULL COMMENT '文档ID',
    `chunk_id` varchar(50) NOT NULL COMMENT '知识块ID',
    `content_hash` varchar(64) NOT NULL COMMENT '抽取时的块内容哈希（哈希增量：一致即跳过）',
    `status` varchar(16) NOT NULL DEFAULT 'done' COMMENT '状态: done=成功 failed=失败（失败不重试，计数可见）',
    `triple_count` int DEFAULT '0' COMMENT '抽出三元组条数',
    `created_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '抽取时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_chunk` (`chunk_id`),
    KEY `idx_doc` (`doc_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='知识图谱抽取记录';

CREATE TABLE IF NOT EXISTS `c_ai_session_share` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '分享ID（UUID）',
    `session_id` varchar(50) NOT NULL COMMENT '被分享的会话ID',
    `token` varchar(64) NOT NULL COMMENT '公开访问令牌（链接即凭据，重新开启会换新 token 使旧链接失效）',
    `enabled` int NOT NULL DEFAULT '1' COMMENT '1=链接可访问 0=已停止',
    `title_snapshot` varchar(200) DEFAULT NULL COMMENT '分享时刻的会话标题快照（会话改名/删除后仍能认出分享过哪一段）',
    `created_by` varchar(64) DEFAULT NULL COMMENT '发起分享的 uid（仅会话所有者可分享）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '首次分享时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `visit_count` int NOT NULL DEFAULT '0' COMMENT '链接访问次数',
    `last_visit_at` datetime DEFAULT NULL COMMENT '最近访问时刻',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_ss_token` (`token`),
    UNIQUE KEY `uk_ss_session` (`session_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='会话分享';

CREATE TABLE IF NOT EXISTS `c_ai_schedule_run` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '执行记录ID（UUID）',
    `task_name` varchar(64) NOT NULL COMMENT '任务名（ScheduleCenter 注册名，中文）',
    `trigger_type` varchar(16) NOT NULL DEFAULT 'auto' COMMENT '触发方式: startup=启动首轮 auto=周期触发 manual=手动触发',
    `success` int NOT NULL DEFAULT '1' COMMENT '结果: 1=成功 0=失败',
    `error_msg` varchar(1000) DEFAULT NULL COMMENT '失败原因（截断 1000 字符）',
    `duration_ms` bigint DEFAULT NULL COMMENT '耗时（毫秒）',
    `started_at` datetime NOT NULL COMMENT '开始时刻',
    `finished_at` datetime DEFAULT NULL COMMENT '结束时刻（与 started_at 同值附近，仅完成时落行）',
    PRIMARY KEY (`id`),
    KEY `idx_task_time` (`task_name`,`started_at`),
    KEY `idx_started` (`started_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='定时任务执行日志';

CREATE TABLE IF NOT EXISTS `c_ai_notification` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '通知ID（UUID）',
    `uid` varchar(64) NOT NULL COMMENT '接收人（uid；每人只看自己的通知）',
    `type` varchar(32) NOT NULL COMMENT '类型: parse.done=解析完成 parse.failed=解析失败 parse.batch.failed=知识库批量解析失败 workflow.failed=运行失败 workflow.timeout=运行超时 workflow.approval=待人工审核 web.refresh.failed=网页源刷新失败 schedule.done=定时任务完成 schedule.failed=定时任务失败 eval.decline=检索评估下滑预警 tool.approval=工具审批待决 tool.ask=智能体提问待答 plan.approval=执行计划待确认 chat.turn.done=一轮对话跑完 chat.turn.failed=一轮对话没跑成或提前停了 goal.achieved=目标达成 goal.failed=目标停住(预算耗尽/连续无进展/受阻) model.quota=模型供应商额度不足',
    `title` varchar(200) NOT NULL COMMENT '一句话标题（列表主文本）',
    `content` varchar(1000) DEFAULT NULL COMMENT '详情（块数/失败原因等，落库前截断）',
    `ref_type` varchar(16) DEFAULT NULL COMMENT '跳转目标类型: kb=知识库文档 workflow=工作流 session=会话（/chat?sid=） provider=模型供应商（/providers）',
    `ref_id` varchar(50) DEFAULT NULL COMMENT '跳转目标 ID（kbId / workflowId / sessionId；空=不可跳转）',
    `ref_sub` varchar(64) DEFAULT NULL COMMENT '二级跳转目标: 工作流审批=runId 工具审批=approvalId（前端据此直达可裁决位置）',
    `hit_count` int NOT NULL DEFAULT '1' COMMENT '同类事件合并计数（同 dedup_key 未读期内重复发生 → +1 而非新增行；列表可显示「×N」）',
    `dedup_key` varchar(64) DEFAULT NULL COMMENT '去重键（uid+type+dedup_key 未读期内合并；如 wf:<workflowId>/doc:<docId>/tool:<approvalId>）',
    `read_flag` int NOT NULL DEFAULT '0' COMMENT '0=未读 1=已读（read 是 MySQL 保留字，列名带 _flag 后缀）',
    `read_time` datetime DEFAULT NULL COMMENT '已读时刻',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '产生时刻',
    PRIMARY KEY (`id`),
    KEY `idx_nt_uid_time` (`uid`,`create_time`),
    KEY `idx_nt_uid_unread` (`uid`,`read_flag`),
    KEY `idx_nt_uid_dedup` (`uid`,`dedup_key`,`read_flag`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='站内通知';

CREATE TABLE IF NOT EXISTS `c_ai_mail_delivery` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `uid` varchar(64) NOT NULL COMMENT '接收人',
    `notification_id` varchar(50) DEFAULT NULL COMMENT '来源通知（聚合时为合并窗口内的首条）',
    `notify_type` varchar(64) DEFAULT NULL COMMENT '通知类型（聚合窗口与白名单判据）',
    `dedup_key` varchar(64) DEFAULT NULL COMMENT '来源通知去重键（同键聚合窗口内只发一封）',
    `to_addr` varchar(160) NOT NULL COMMENT '收件地址',
    `subject` varchar(240) NOT NULL COMMENT '邮件主题',
    `status` varchar(16) NOT NULL DEFAULT 'pending' COMMENT 'pending=待投递/success=已送达/exhausted=重试耗尽/skipped=按规则未发送',
    `attempts` int NOT NULL DEFAULT '0' COMMENT '已尝试次数（含首发）',
    `next_retry_at` datetime DEFAULT NULL COMMENT '下次投递时刻（pending 行扫描判据）',
    `last_error` varchar(500) DEFAULT NULL COMMENT '最近一次失败原因',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_mail_pending` (`status`,`next_retry_at`),
    KEY `idx_mail_uid_time` (`uid`,`create_time`),
    KEY `idx_mail_type_time` (`notify_type`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='邮件投递记录';

CREATE TABLE IF NOT EXISTS `c_ai_announcement` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '公告ID（UUID）',
    `title` varchar(200) NOT NULL COMMENT '标题（横幅主文本）',
    `content` varchar(2000) DEFAULT NULL COMMENT '正文（点开看详情；停机窗口/升级内容/影响范围）',
    `level` varchar(10) NOT NULL DEFAULT 'info' COMMENT '级别: info=通知 warn=警示 danger=紧急（横幅按级别配色，danger 常驻不可关）',
    `enabled` int NOT NULL DEFAULT '1' COMMENT '1=发布中 0=下线（下线保留行，历史可查，不真删）',
    `content_format` varchar(16) NOT NULL DEFAULT 'plain' COMMENT '正文格式: plain=纯文本 markdown=Markdown（横幅按对应渲染器展示）',
    `audience_type` varchar(16) NOT NULL DEFAULT 'all' COMMENT '展示对象: all=全员 department=指定部门 role=指定角色',
    `audience_ids` varchar(1000) DEFAULT NULL COMMENT '展示对象 ID 清单（部门 ID / 角色 code，逗号分隔；all 时为空）',
    `start_time` datetime DEFAULT NULL COMMENT '生效开始（空=发布时间起）',
    `end_time` datetime DEFAULT NULL COMMENT '生效结束（空=直到手动下线）',
    `created_by` varchar(64) DEFAULT NULL COMMENT '发布人 uid',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '发布时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_ann_tenant_enabled` (`tenant_id`,`enabled`),
    KEY `idx_ann_window` (`tenant_id`,`start_time`,`end_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台公告';

CREATE TABLE IF NOT EXISTS `c_ai_announcement_read` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `ann_id` varchar(50) NOT NULL COMMENT '公告ID（c_ai_announcement.id）',
    `uid` varchar(64) NOT NULL COMMENT '已读人 uid',
    `read_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '已读时刻（横幅关闭或展开详情时写入）',
    PRIMARY KEY (`ann_id`,`uid`),
    KEY `idx_ann_read_tenant` (`tenant_id`,`ann_id`),
    KEY `idx_ann_read_uid` (`uid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台公告已读记录';

CREATE TABLE IF NOT EXISTS `c_ai_ops_checkup_report` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '巡检报告ID（UUID）',
    `at` datetime NOT NULL COMMENT '巡检完成时刻（趋势按它聚合）',
    `trigger_type` varchar(16) NOT NULL DEFAULT 'manual' COMMENT '触发方式: manual=手动 schedule=定时',
    `overall` varchar(8) NOT NULL COMMENT '整体结论: ok/warn/fail（取最差项）',
    `took_ms` bigint NOT NULL DEFAULT '0' COMMENT '本次巡检总耗时（毫秒）',
    `fail_count` int NOT NULL DEFAULT '0' COMMENT '必须处理项数量',
    `warn_count` int NOT NULL DEFAULT '0' COMMENT '需留意项数量',
    `checks_json` text NOT NULL COMMENT '逐项结果 JSON（key/group/name/level/detail/ms/hint）',
    `created_by` varchar(64) DEFAULT NULL COMMENT '触发人 uid（定时任务为空）',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '落库时刻',
    PRIMARY KEY (`id`),
    KEY `idx_ops_report_time` (`tenant_id`,`at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='系统巡检报告';

CREATE TABLE IF NOT EXISTS `c_ai_usage_log` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '流水ID（UUID）',
    `uid` varchar(64) DEFAULT NULL COMMENT '归属用户（NULL=无用户上下文的系统调用：索引/评测/探测等）',
    `session_id` varchar(64) DEFAULT NULL COMMENT '触发该次调用的会话（可空）',
    `message_id` varchar(64) DEFAULT NULL COMMENT '触发该次调用的回答消息（可空：调用先于消息落库或无归属回答）',
    `model` varchar(190) DEFAULT NULL COMMENT '模型引用 providerId/modelId',
    `kind` varchar(32) NOT NULL DEFAULT 'chat' COMMENT '调用用途: chat=问答主链路 subagent=子智能体分支 memory=记忆提取 compress=历史压缩 citecheck=引用自检 workflow=工作流节点 graphrag=图谱 index=索引 probe=探测 eval=评测 other',
    `api_key_id` varchar(50) DEFAULT NULL COMMENT '发起本笔调用的 API Key id(对外能力第二批: OpenAI 兼容端点按 Key 计量归属, 与 c_ai_api_key.id 同形); NULL=非 Key 通道',
    `prompt_tokens` bigint NOT NULL DEFAULT '0' COMMENT '输入 token（含缓存命中部分，与网关 usage.prompt_tokens 同口径）',
    `completion_tokens` bigint NOT NULL DEFAULT '0' COMMENT '输出 token（含思考过程与工具调用参数生成）',
    `cached_tokens` bigint NOT NULL DEFAULT '0' COMMENT '命中 prompt 缓存的输入 token',
    `total_tokens` bigint NOT NULL DEFAULT '0' COMMENT 'prompt+completion，与供应商计费总量同口径',
    `estimated` tinyint(1) NOT NULL DEFAULT '0' COMMENT '1=估算值（流被取消且网关 usage 末块未达：ESC停止/断开/护栏截断，按下发内容估算）；0=网关真实 usage',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发生时刻',
    PRIMARY KEY (`id`),
    KEY `idx_ul_uid_time` (`uid`,`create_time`),
    KEY `idx_ul_time` (`create_time`),
    KEY `idx_ul_model_time` (`model`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='推理用量日志';

CREATE TABLE IF NOT EXISTS `c_ai_session_event` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID（自增即全局写入顺序，回放按它排序）',
    `session_id` varchar(50) NOT NULL COMMENT '归属会话',
    `user_id` varchar(64) DEFAULT NULL COMMENT '发起本轮的用户（数据按人隔离，仅本人可见）',
    `turn_id` varchar(50) DEFAULT NULL COMMENT '本轮唯一ID（一轮的多条事件按它聚成一条轨迹）',
    `goal_id` varchar(64) DEFAULT NULL COMMENT '归属目标（c_ai_goal.id；目标态变更/验证/跨轮帧按它聚合，不新建表）',
    `type` varchar(32) NOT NULL COMMENT '事件类型: tool/approval/ask_user/plan/artifact/subagent/agent/done/error/stop/goal_state/goal_turn/goal_verify…',
    `payload` mediumtext COMMENT '事件载荷摘要（工具名/状态/耗时/入参截断，上限 4000 字符；子智能体运行过程 type=subagent 为整段关键帧流，上限 200k 字符）',
    `created_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '发生时刻',
    PRIMARY KEY (`id`),
    KEY `idx_se_session_turn` (`session_id`,`turn_id`),
    KEY `idx_se_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='会话事件';

CREATE TABLE IF NOT EXISTS `c_ai_market_item` (
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID)',
    `item_type` varchar(20) NOT NULL DEFAULT 'skill' COMMENT '物品类型: skill（预留 agent/workflow/mcp）',
    `item_key` varchar(64) NOT NULL COMMENT '稳定标识（skill=技能名；同一作者同名物品重复上架=更新同一条）',
    `name` varchar(128) NOT NULL COMMENT '展示名',
    `summary` varchar(256) DEFAULT NULL COMMENT '一句话简介（列表卡片）',
    `description` mediumtext COMMENT '详细介绍（详情页，Markdown）',
    `author_uid` varchar(64) NOT NULL COMMENT '上架人（c_ai_user.uid；本人与管理员可管理）',
    `tags` varchar(256) DEFAULT NULL COMMENT '标签（逗号分隔，供列表过滤）',
    `version` varchar(32) NOT NULL DEFAULT '1' COMMENT '版本号（纯展示；「有更新」不依赖它，见 content_hash）',
    `content_hash` char(64) DEFAULT NULL COMMENT '快照内容指纹（zip 的 SHA-256）：与安装记录比对出「有更新」——作者忘升版本号也能检出内容变化，反之只改卡片文案不误报',
    `status` varchar(16) NOT NULL DEFAULT 'online' COMMENT '状态: online=上架中 offline=已下架（下架后列表不可见、安装被拒，安装过的副本不受影响）',
    `payload_path` varchar(512) NOT NULL COMMENT '物品包相对路径（user-data/market 下；skill=zip 包，复用技能安装校验链）',
    `install_count` int NOT NULL DEFAULT '0' COMMENT '累计安装次数（覆盖重装也计入）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_type_key_author` (`item_type`,`item_key`,`author_uid`),
    KEY `idx_type_status` (`item_type`,`status`),
    KEY `idx_author` (`author_uid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='市场物品';

CREATE TABLE IF NOT EXISTS `c_ai_market_install` (
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID)',
    `uid` varchar(64) NOT NULL COMMENT '安装人（c_ai_user.uid）',
    `item_id` varchar(50) NOT NULL COMMENT '市场物品（c_ai_market_item.id）',
    `item_type` varchar(20) NOT NULL DEFAULT 'skill' COMMENT '物品类型（冗余，便于按类型对账）',
    `version` varchar(32) NOT NULL COMMENT '安装时的物品版本（展示用）',
    `content_hash` char(64) DEFAULT NULL COMMENT '安装时的内容指纹（条目当前指纹 ≠ 此值即提示「有更新」）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '首次安装时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最近一次安装时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_uid_item` (`uid`,`item_id`),
    KEY `idx_item` (`item_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='市场安装记录';

CREATE TABLE IF NOT EXISTS `c_ai_market_version` (
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID)',
    `item_id` varchar(50) NOT NULL COMMENT '市场物品（c_ai_market_item.id）',
    `version` varchar(32) NOT NULL COMMENT '发布时的版本号（展示用，不参与更新判定）',
    `content_hash` char(64) NOT NULL COMMENT '发布时的内容指纹（SHA-256）',
    `release_note` mediumtext COMMENT '这次改了什么（重新上架必填；平台种子为系统文案）',
    `released_at_ms` bigint NOT NULL DEFAULT '0' COMMENT '发布序号（毫秒时间戳，进程内单调递增；同秒多次发布也能排序）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '发布时间',
    PRIMARY KEY (`id`),
    KEY `idx_item_time` (`item_id`,`create_time`),
    KEY `idx_item_seq` (`item_id`,`released_at_ms`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='市场版本';

CREATE TABLE IF NOT EXISTS `c_ai_market_install_log` (
    `id` varchar(50) NOT NULL COMMENT '主键ID (UUID)',
    `item_id` varchar(50) NOT NULL COMMENT '市场物品（c_ai_market_item.id）',
    `uid` varchar(64) NOT NULL COMMENT '安装人（c_ai_user.uid）',
    `item_type` varchar(20) NOT NULL COMMENT '物品类型（冗余，便于按类型统计）',
    `version` varchar(32) NOT NULL COMMENT '本次安装到的版本（展示用）',
    `content_hash` char(64) DEFAULT NULL COMMENT '本次安装到的内容指纹',
    `action` varchar(16) NOT NULL COMMENT 'install=首次安装 update=覆盖更新 copy=新增副本',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '发生时间',
    PRIMARY KEY (`id`),
    KEY `idx_item_time` (`item_id`,`create_time`),
    KEY `idx_uid_time` (`uid`,`create_time`),
    KEY `idx_time` (`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='市场安装流水';

CREATE TABLE IF NOT EXISTS `c_ai_webpush_subscription` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    `uid` varchar(64) NOT NULL COMMENT '归属用户（登录用户 uid；一条通知只推给本人订阅的设备）',
    `endpoint_hash` char(32) NOT NULL COMMENT 'endpoint 的 MD5：推送服务给的地址可达数百字符，唯一键建在这上面（同一地址重复订阅＝刷新这一行）',
    `endpoint` varchar(1000) NOT NULL COMMENT '推送服务给的回调地址（载荷 POST 给它才算投递）',
    `p256dh` varchar(200) NOT NULL COMMENT '浏览器订阅的 ECDH 公钥（base64url，载荷加密用；公钥换了必须重新订阅）',
    `auth_secret` varchar(200) NOT NULL COMMENT '浏览器订阅的鉴权秘密（base64url，HKDF 派生用；列名避开 auth 这个潜在保留字）',
    `user_agent` varchar(200) DEFAULT NULL COMMENT '订阅时的 UA：只用来在个人设置里认「这是哪台设备」，不参与任何判定',
    `fail_count` int NOT NULL DEFAULT '0' COMMENT '连续发送失败次数（推送服务回 4xx/5xx 累加，达阈值自动摘掉；成功即归零）',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次订阅时刻',
    `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最近一次订阅或发送成功时刻',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_wp_endpoint_hash` (`endpoint_hash`),
    KEY `idx_wp_uid` (`uid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Web Push 订阅';

CREATE TABLE IF NOT EXISTS `c_ai_identity_provider` (
    `id` varchar(50) NOT NULL COMMENT '主键 (UUID)',
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `type` varchar(20) NOT NULL COMMENT 'oidc | saml | ldap | scim',
    `name` varchar(100) NOT NULL COMMENT '认证源名称（登录按钮/同步源名）',
    `enabled` int DEFAULT '1' COMMENT '启用: 1=启用 0=停用',
    `config` text NOT NULL COMMENT '协议参数 JSON（按 type 不同；整块 JWE 信封加密存储，JWE: 前缀）',
    `default_role` varchar(20) DEFAULT 'user' COMMENT '自动建档默认角色（须是 c_ai_role.code 已启用值）',
    `default_department` varchar(50) DEFAULT NULL COMMENT '自动建档默认部门（c_ai_department.id）',
    `auto_create_user` int DEFAULT '1' COMMENT '首次登录自动建号（关闭则须管理员预先建好并绑定）',
    `sort_order` int DEFAULT '0' COMMENT '排序（小在前，决定登录页按钮顺序）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_tenant` (`tenant_id`),
    KEY `idx_type` (`type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='身份认证源';

CREATE TABLE IF NOT EXISTS `c_ai_user_identity` (
    `id` varchar(50) NOT NULL COMMENT '主键 (UUID)',
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `uid` varchar(64) NOT NULL COMMENT '本地账号 (c_ai_user.uid)',
    `provider_id` varchar(50) NOT NULL COMMENT 'c_ai_identity_provider.id',
    `external_id` varchar(255) NOT NULL COMMENT 'IdP 侧唯一标识（OIDC sub / SAML NameID / SCIM id / LDAP dn 摘要）',
    `external_attrs` text COMMENT '最近同步的映射属性快照 JSON',
    `last_synced` datetime DEFAULT NULL COMMENT '最近一次同步时间',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_ident` (`provider_id`,`external_id`),
    KEY `idx_uid` (`uid`),
    KEY `idx_tenant` (`tenant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户外部身份';

CREATE TABLE IF NOT EXISTS `c_ai_user_role` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `uid` varchar(64) NOT NULL COMMENT 'c_ai_user.uid',
    `role_code` varchar(20) NOT NULL COMMENT 'c_ai_role.code',
    `granted_by` varchar(20) DEFAULT 'manual' COMMENT '授权来源: idp | manual',
    `expire_at` datetime DEFAULT NULL COMMENT '到期时刻（NULL=永久；批次 C1 临时授权，到期自动回收）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`uid`,`role_code`),
    KEY `idx_role` (`role_code`),
    KEY `idx_ur_expire` (`expire_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户角色关联';

CREATE TABLE IF NOT EXISTS `c_ai_group_role_mapping` (
    `id` varchar(50) NOT NULL COMMENT '主键 (UUID)',
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `provider_id` varchar(50) NOT NULL COMMENT 'c_ai_identity_provider.id',
    `external_group` varchar(255) NOT NULL COMMENT 'IdP 侧组名/组标识',
    `role_code` varchar(20) DEFAULT NULL COMMENT '映射到的角色（c_ai_role.code）',
    `department_id` varchar(50) DEFAULT NULL COMMENT '映射到的部门（c_ai_department.id）',
    `priority` int DEFAULT '0' COMMENT '多组命中裁决用，大优先',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_grp` (`provider_id`,`external_group`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='组角色映射';

CREATE TABLE IF NOT EXISTS `c_ai_sync_job_log` (
    `id` varchar(50) NOT NULL COMMENT '主键 (UUID)',
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `source_type` varchar(20) NOT NULL COMMENT 'scim | ldap | saml | oidc',
    `source_id` varchar(50) DEFAULT NULL COMMENT '对应 c_ai_identity_provider.id',
    `users_created` int DEFAULT '0' COMMENT '本次新建账号数',
    `users_updated` int DEFAULT '0' COMMENT '本次更新账号数',
    `users_disabled` int DEFAULT '0' COMMENT '本次禁用账号数',
    `status` varchar(20) DEFAULT 'success' COMMENT 'success | partial | failed',
    `detail` text COMMENT '摘要/错误信息',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_source` (`source_type`,`source_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='身份同步日志';

CREATE TABLE IF NOT EXISTS `c_ai_group_member` (
    `id` varchar(50) NOT NULL COMMENT '主键 (UUID)',
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `provider_id` varchar(50) NOT NULL COMMENT 'c_ai_identity_provider.id',
    `external_group` varchar(255) NOT NULL COMMENT 'IdP 侧组名/组标识（同 c_ai_group_role_mapping.external_group）',
    `uid` varchar(64) NOT NULL COMMENT '本地账号 (c_ai_user.uid)',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '入组时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_grp_member` (`provider_id`,`external_group`,`uid`),
    KEY `idx_member_uid` (`uid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='组成员';

CREATE TABLE IF NOT EXISTS `c_ai_audit_event` (
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增序号（哈希链按此顺序）',
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `ts` datetime(3) NOT NULL COMMENT '事件时刻（毫秒）',
    `level` varchar(8) NOT NULL DEFAULT 'info' COMMENT 'info=常规治理动作 warn=需人工看一眼（如无权限跳过）',
    `action` varchar(64) NOT NULL COMMENT '动作名（中文，与日志里 [AUDIT] 后那段同源）',
    `actor_uid` varchar(64) DEFAULT NULL COMMENT '操作人 uid（NULL=系统/无请求上下文）',
    `actor_ip` varchar(64) DEFAULT NULL COMMENT '来源 IP（登录/分享侧审计要按 IP 追）',
    `target_type` varchar(32) DEFAULT NULL COMMENT '对象类型（doc/kb/agent/user/role/menu/config…）',
    `target_id` varchar(190) DEFAULT NULL COMMENT '对象标识（文档 ID、uid、模型引用…）',
    `session_id` varchar(64) DEFAULT NULL COMMENT '关联会话（问答/游客类事件才有）',
    `detail` text COMMENT '其余键值（JSON，按插入序）',
    `replica` varchar(64) DEFAULT NULL COMMENT '产生该事件的副本标识（多副本排障）',
    `seq` bigint DEFAULT NULL COMMENT '本副本内单调序号：哈希链按 (replica, seq) 排序，不依赖自增 id（多副本并发插入会交错）',
    `prev_hash` char(64) DEFAULT NULL COMMENT '同副本上一条的 row_hash（链头为 GENESIS）',
    `row_hash` char(64) DEFAULT NULL COMMENT '本行规范化字段的 SHA-256',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '入库时刻（与 ts 可差一个批量窗口）',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_ae_replica_seq` (`replica`,`seq`),
    KEY `idx_ae_ts` (`ts`),
    KEY `idx_ae_actor` (`actor_uid`,`ts`),
    KEY `idx_ae_action` (`action`,`ts`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='审计事件';

CREATE TABLE IF NOT EXISTS `c_ai_tenant` (
    `id` varchar(32) NOT NULL COMMENT '租户标识（行内 tenant_id 的取值；default=单租户部署的那个租户）',
    `name` varchar(100) NOT NULL COMMENT '租户显示名',
    `status` int NOT NULL DEFAULT '1' COMMENT '1=启用 0=停用（停用后该租户成员无法登录） 2=归档（只读、可导出、可恢复）',
    `contact` varchar(100) DEFAULT NULL COMMENT '联系人/对接人',
    `note` varchar(300) DEFAULT NULL COMMENT '备注：这个租户是谁、怎么开通的',
    `brand_name` varchar(100) DEFAULT NULL COMMENT '登录页展示名（空=用 name）',
    `brand_logo` varchar(200) DEFAULT NULL COMMENT '登录页 logo 相对路径（空=问渠默认标）',
    `brand_color` varchar(20) DEFAULT NULL COMMENT '登录页主色（仅登录页按钮与细线，不改全站主题）',
    `login_hint` varchar(200) DEFAULT NULL COMMENT '登录页副标题（空=默认欢迎语）',
    `plan` varchar(20) NOT NULL DEFAULT 'standard' COMMENT '套餐：trial=试用 standard=标准 dedicated=专属',
    `domain` varchar(190) DEFAULT NULL COMMENT '企业域名（SSO 与自动开通白名单用）',
    `sso_requested` int NOT NULL DEFAULT '0' COMMENT '1=开通申请时勾选了需要单点登录，待配置',
    `archive_time` datetime DEFAULT NULL COMMENT '归档时刻（审计与恢复提示）',
    `archive_by` varchar(64) DEFAULT NULL COMMENT '归档操作人',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='租户';

CREATE TABLE IF NOT EXISTS `c_ai_tenant_request` (
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `org_name` varchar(80) NOT NULL COMMENT '机构名称（批准后即租户显示名）',
    `desired_id` varchar(32) DEFAULT NULL COMMENT '期望的租户标识；NULL=由批准人定',
    `contact_name` varchar(60) DEFAULT NULL COMMENT '联系人',
    `contact_email` varchar(160) NOT NULL COMMENT '联系邮箱（校验格式；唯一性只用于拦重复提交）',
    `purpose` varchar(500) NOT NULL COMMENT '用途说明：审批要看这条',
    `scale` varchar(20) DEFAULT NULL COMMENT '团队规模：1-50/51-200/201-1000/1000+',
    `domain` varchar(190) DEFAULT NULL COMMENT '企业域名（SSO / 自动开通白名单）',
    `sso_requested` int NOT NULL DEFAULT '0' COMMENT '1=申请时勾选需要单点登录',
    `materials` text COMMENT '企业认证材料 JSON：[{name,url,size}]',
    `resubmit_of` varchar(50) DEFAULT NULL COMMENT '由哪一单驳回后重新提交',
    `status` varchar(20) NOT NULL DEFAULT 'pending' COMMENT 'pending=待审 approved=已开通 rejected=已驳回',
    `opened_tenant` varchar(32) DEFAULT NULL COMMENT '批准后开出的租户标识（审批结果，不是行归属）',
    `admin_uid` varchar(64) DEFAULT NULL COMMENT '批准时建出的首位管理员账号（口令不落库）',
    `reviewer` varchar(64) DEFAULT NULL COMMENT '审批人',
    `review_note` varchar(500) DEFAULT NULL COMMENT '驳回/批准说明',
    `reviewed_at` datetime DEFAULT NULL COMMENT '审批完成时刻（SLA 计算）',
    `delivered_at` datetime DEFAULT NULL COMMENT '凭据送达时刻',
    `reminded_at` datetime DEFAULT NULL COMMENT '最近一次 SLA 提醒时刻（防重复催办）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_tenant_request_status` (`status`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='租户开通申请';

CREATE TABLE IF NOT EXISTS `c_ai_tenant_open_invite` (
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `token_hash` char(64) NOT NULL COMMENT '邀请 token 的 SHA-256（明文只在生成时返回一次）',
    `token_prefix` varchar(8) NOT NULL COMMENT '前 8 位，列表辨识用',
    `org_name` varchar(80) DEFAULT NULL COMMENT '预填机构名称（空=客户自填）',
    `desired_id` varchar(32) DEFAULT NULL COMMENT '预填租户标识（空=客户自填）',
    `contact_name` varchar(60) DEFAULT NULL COMMENT '预填联系人',
    `contact_email` varchar(160) NOT NULL COMMENT '限定联系邮箱（空=不限定）',
    `note` varchar(300) DEFAULT NULL COMMENT '给客户的说明',
    `max_uses` int NOT NULL DEFAULT '1' COMMENT '可用次数（0=不限）',
    `used_count` int NOT NULL DEFAULT '0' COMMENT '已用次数',
    `expires_at` datetime NOT NULL COMMENT '到期时刻',
    `status` varchar(16) NOT NULL DEFAULT 'active' COMMENT 'active=有效 revoked=已撤销 exhausted=已用尽 expired=已过期',
    `opened_tenant` varchar(32) DEFAULT NULL COMMENT '接受后开出的租户标识',
    `created_by` varchar(64) NOT NULL COMMENT '创建人 uid',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_open_invite_token` (`token_hash`),
    KEY `idx_open_invite_status` (`status`,`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='租户邀请开通';

CREATE TABLE IF NOT EXISTS `c_ai_tenant_invite` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `token_hash` char(64) NOT NULL COMMENT '邀请 token 的 SHA-256（明文只在生成时返回一次）',
    `token_prefix` varchar(8) NOT NULL COMMENT '前 8 位，列表辨识用',
    `role_ids` varchar(500) DEFAULT NULL COMMENT '预选角色编码，逗号分隔；空=租户默认角色 user',
    `dept_id` varchar(50) DEFAULT NULL COMMENT '预选部门 id',
    `email` varchar(160) DEFAULT NULL COMMENT '限定邮箱（空=不限定）',
    `max_uses` int NOT NULL DEFAULT '1' COMMENT '可用次数（0=不限）',
    `used_count` int NOT NULL DEFAULT '0' COMMENT '已用次数',
    `expires_at` datetime NOT NULL COMMENT '到期时刻（默认 7 天，最长 30 天）',
    `status` varchar(16) NOT NULL DEFAULT 'active' COMMENT 'active=有效 revoked=已撤销 exhausted=已用尽 expired=已过期',
    `created_by` varchar(64) NOT NULL COMMENT '创建人 uid',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_invite_token` (`token_hash`),
    KEY `idx_invite_tenant_status` (`tenant_id`,`status`,`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='租户邀请';

CREATE TABLE IF NOT EXISTS `c_ai_agent_eval_suite` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `agent_id` varchar(50) NOT NULL COMMENT '智能体ID（一期一个智能体一个套件）',
    `name` varchar(100) DEFAULT NULL COMMENT '套件名（NULL=前端按「默认评测集」展示）',
    `threshold_rate` double DEFAULT '80' COMMENT '通过率门槛（百分比 0-100；默认 80）',
    `pass_score` double DEFAULT '60' COMMENT '单条通过综合分（0-100；默认 60）',
    `enabled` int DEFAULT '1' COMMENT '是否参与门禁：1=是 0=暂停',
    `created_by` varchar(64) DEFAULT NULL COMMENT '创建人 uid',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_suite_agent` (`agent_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='智能体评测套件';

CREATE TABLE IF NOT EXISTS `c_ai_agent_eval_case` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `suite_id` varchar(50) NOT NULL COMMENT '所属套件ID',
    `agent_id` varchar(50) NOT NULL COMMENT '智能体ID（冗余，按智能体删套件时连带清理）',
    `question` varchar(2000) NOT NULL COMMENT '问题（一题一轮）',
    `expected_knowledge_ids` text COMMENT '期望知识块ID（JSON数组字符串；NULL=无期望引用，不参与引用召回）',
    `expected_doc_ids` text COMMENT '期望文档ID（JSON数组字符串；与知识块任一命中即算召回命中）',
    `expected_tools` varchar(1000) DEFAULT NULL COMMENT '期望调用的工具名（JSON数组字符串；P2 参与评分，本期仅记录）',
    `judge_mode` varchar(8) DEFAULT NULL COMMENT '忠实度口径: strict=考知识库grounding open=考开放质量 NULL=自动（有期望引用→strict 无→open）',
    `note` varchar(500) DEFAULT NULL COMMENT '备注/考察点',
    `tags` varchar(500) DEFAULT NULL COMMENT '标签（JSON数组字符串）',
    `source` varchar(16) NOT NULL DEFAULT 'manual' COMMENT '用例来源: manual=手动新增 session=会话采样 import=批量导入',
    `review_status` varchar(16) NOT NULL DEFAULT 'approved' COMMENT '复核状态: pending=待复核（不参与运行/门禁） approved=已采纳',
    `origin` text COMMENT '采样原轮快照 JSON {sessionId,messageId,answer≤2000字}；手动用例 NULL',
    `enabled` int DEFAULT '1' COMMENT '是否启用：1=参与回归 0=停用',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_case_suite` (`suite_id`,`enabled`),
    KEY `idx_case_agent` (`agent_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='智能体评测用例';

CREATE TABLE IF NOT EXISTS `c_ai_agent_eval_run` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `suite_id` varchar(50) NOT NULL COMMENT '所属套件ID',
    `agent_id` varchar(50) NOT NULL COMMENT '智能体ID',
    `agent_version` int DEFAULT NULL COMMENT '运行时智能体版本号快照（versionCount；门禁「有变更未评测」= 当前版本号 > 本列的最近成功值）',
    `agent_revision` int DEFAULT NULL COMMENT '实际执行的智能体版本快照号（c_ai_agent_version.version；NULL=当前配置）',
    `override_fingerprint` varchar(255) DEFAULT NULL COMMENT '本轮 AgentTurnOverride 指纹（NULL=无覆盖）',
    `trigger_kind` varchar(16) NOT NULL DEFAULT 'manual' COMMENT '触发方式: manual=手动 gate=保存门禁 scheduled=定时(P2)。命名避开 MySQL 保留字 trigger（撞过：MP 生成的 SELECT 直接语法错）',
    `status` varchar(20) NOT NULL DEFAULT 'running' COMMENT 'running/succeeded/failed/cancelled（重启残留 running 由启动清理器置 failed）',
    `total` int DEFAULT '0' COMMENT '本轮用例数',
    `passed` int DEFAULT '0' COMMENT '通过条数',
    `pass_rate` double DEFAULT NULL COMMENT '通过率（百分比 0-100 = passed/total）',
    `avg_score` double DEFAULT NULL COMMENT '平均综合分',
    `avg_latency_ms` bigint DEFAULT NULL COMMENT '平均单题耗时（毫秒）',
    `total_tokens` bigint DEFAULT NULL COMMENT '本轮总 token（作答+评判）',
    `baseline_run_id` varchar(50) DEFAULT NULL COMMENT '对比基线运行ID（NULL=按上一次成功运行推断）',
    `judge_model` varchar(190) DEFAULT NULL COMMENT '评判模型引用快照（防止改配置后历史口径漂移；NULL=未启用评判）',
    `answer_model` varchar(190) DEFAULT NULL COMMENT '作答模型引用快照（NULL=跟随智能体/全局路由）',
    `threshold_rate` double DEFAULT NULL COMMENT '运行时门槛快照',
    `pass_score` double DEFAULT NULL COMMENT '运行时单条通过分快照',
    `error` varchar(1000) DEFAULT NULL COMMENT '失败原因（人话；单条用例失败不写这里，写在 result）',
    `started_at` datetime DEFAULT NULL COMMENT '开始时刻',
    `finished_at` datetime DEFAULT NULL COMMENT '结束时刻',
    `created_by` varchar(64) DEFAULT NULL COMMENT '触发人 uid',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_run_agent` (`agent_id`,`status`),
    KEY `idx_run_suite` (`suite_id`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='智能体评测运行';

CREATE TABLE IF NOT EXISTS `c_ai_agent_eval_result` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `run_id` varchar(50) NOT NULL COMMENT '所属运行ID',
    `case_id` varchar(50) DEFAULT NULL COMMENT '用例ID（用例可能在跑之前被删，NULL=用例已不存在）',
    `question` varchar(2000) DEFAULT NULL COMMENT '问题快照',
    `answer` mediumtext COMMENT '回答快照（≤8000 字截断）',
    `sources` text COMMENT '本轮引用来源快照（JSON数组，截断≤32KB）',
    `tool_calls` text COMMENT '工具调用摘要（JSON数组 [{name,status}]，截断≤8KB）',
    `recall` double DEFAULT NULL COMMENT '引用召回 0-1（期望命中数/期望条数；NULL=无期望引用不计此项）',
    `faithfulness` double DEFAULT NULL COMMENT '忠实度 0-100（评判模型打分；NULL=评判不可用）',
    `relevance` double DEFAULT NULL COMMENT '相关性 0-100（评判模型打分；NULL=评判不可用）',
    `judge_note` varchar(1000) DEFAULT NULL COMMENT '评判摘要/issue（一句话指出最主要的问题）',
    `judge_mode` varchar(8) DEFAULT NULL COMMENT '本次评判所用口径快照（strict/open；NULL=旧数据或评判不可用）',
    `score` double DEFAULT NULL COMMENT '综合分 0-100（引用召回×40%+忠实度×30%+相关性×30%；无期望引用按 0/50/50 归一）',
    `passed` int DEFAULT '0' COMMENT '是否通过：score≥pass_score 且有期望引用时召回命中≥1',
    `failure_reason` varchar(1000) DEFAULT NULL COMMENT '失败原因（人话，如「期望引用 2 条，命中 0 条」）',
    `latency_ms` bigint DEFAULT NULL COMMENT '单题耗时（毫秒）',
    `tokens` bigint DEFAULT NULL COMMENT '本题 token（作答+评判）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_result_run` (`run_id`),
    KEY `idx_result_case` (`case_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='智能体评测结果';

CREATE TABLE IF NOT EXISTS `c_ai_retrieval_eval_set` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `name` varchar(100) DEFAULT NULL COMMENT '评估集名称（NULL=默认评估集）',
    `version` int NOT NULL DEFAULT '1' COMMENT '版本号（同一范围递增）',
    `scope_kb_id` varchar(50) DEFAULT NULL COMMENT '知识库范围（NULL=全库；按库独立评估集）',
    `generated_at` datetime DEFAULT NULL COMMENT '评估集生成时刻（回放快照）',
    `source` varchar(16) NOT NULL DEFAULT 'generated' COMMENT '来源: generated=历史问答回放 import=文件导入 manual=手工',
    `stale_expected` int DEFAULT '0' COMMENT '生成时剔除的失效期望块数',
    `baseline_run_id` varchar(50) DEFAULT NULL COMMENT '基线运行ID（历史对比锚点）',
    `note` varchar(500) DEFAULT NULL COMMENT '备注',
    `created_by` varchar(64) DEFAULT NULL COMMENT '创建人 uid',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_rset_scope` (`scope_kb_id`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='检索评估集';

CREATE TABLE IF NOT EXISTS `c_ai_retrieval_eval_case` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `set_id` varchar(50) NOT NULL COMMENT '所属评估集ID',
    `question` varchar(2000) NOT NULL COMMENT '问题',
    `answerability` varchar(40) DEFAULT 'answerable_in_scope' COMMENT '题目类型: answerable_in_scope/unanswerable_in_scope/out_of_scope/permission_denied/false_premise',
    `expected_action` varchar(40) DEFAULT 'answer' COMMENT '期望行为: answer/abstain/route/deny/correct_premise',
    `expected_knowledge_ids` text COMMENT '期望知识块ID（JSON数组；NULL=无期望）',
    `expected_doc_ids` text COMMENT '期望文档ID（JSON数组；与知识块任一命中即算召回）',
    `gold_facts` text COMMENT '必须出现的事实点（JSON数组）',
    `qrels_json` text COMMENT '相关性判断（JSON数组：knowledgeId/relevance/role）',
    `viewer_policy` varchar(80) DEFAULT 'normal_user_non_admin' COMMENT '评估视角: normal_user_non_admin/admin_all/custom',
    `needs_review` int DEFAULT '1' COMMENT '1=待人工确认 0=已确认进入黄金集',
    `reviewed_by` varchar(64) DEFAULT NULL COMMENT '确认人 uid',
    `reviewed_at` datetime DEFAULT NULL COMMENT '确认时间',
    `note` varchar(500) DEFAULT NULL COMMENT '备注/考察点',
    `tags` varchar(500) DEFAULT NULL COMMENT '标签（JSON数组；分群指标用）',
    `source` varchar(16) NOT NULL DEFAULT 'manual' COMMENT '来源: session=历史引用 feedback=差评回流 manual=手工 import=导入',
    `human_verified` int DEFAULT '0' COMMENT '人工确认: 1=已确认 0=仅弱监督',
    `enabled` int DEFAULT '1' COMMENT '是否启用: 1=参与评估 0=停用',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_rcase_set` (`set_id`,`enabled`),
    KEY `idx_rcase_question` (`question`(191))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='检索评估用例';

CREATE TABLE IF NOT EXISTS `c_ai_retrieval_eval_run` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `set_id` varchar(50) NOT NULL COMMENT '评估集ID',
    `set_version` int DEFAULT NULL COMMENT '运行时评估集版本快照',
    `scope_kb_id` varchar(50) DEFAULT NULL COMMENT '本次运行绑定的知识库范围（NULL=全库探索，正式口径以评估集为准）',
    `trigger_kind` varchar(16) NOT NULL DEFAULT 'manual' COMMENT '触发方式: manual/scheduled',
    `status` varchar(20) NOT NULL DEFAULT 'running' COMMENT 'running/succeeded/partial/failed/cancelled',
    `total` int DEFAULT '0' COMMENT '计划执行条数（组数×用例数）',
    `done` int DEFAULT '0' COMMENT '已完成条数（进度兜底）',
    `k_list` varchar(100) DEFAULT NULL COMMENT 'K 值列表（JSON数组，如 [5,10,20]）',
    `params_id` varchar(64) DEFAULT NULL COMMENT '参数组指纹（SHA-256 前16位）',
    `groups_json` mediumtext COMMENT '参数组摘要（含各自指标/CI/分群）',
    `metrics_json` text COMMENT '基线组指标（列表/趋势用）',
    `segments_json` mediumtext COMMENT '分群指标（按标签/知识库）',
    `stale_expected` int DEFAULT '0' COMMENT '运行前剔除的失效期望块数',
    `timed_out_groups` varchar(500) DEFAULT NULL COMMENT '超时组名（JSON数组）',
    `warning` varchar(1000) DEFAULT NULL COMMENT '非致命提示（超时/失效/跳过）',
    `gate_status` varchar(20) DEFAULT NULL COMMENT '门禁状态: pass/warn/blocked/insufficient/exempted',
    `gate_json` text COMMENT '门禁判定快照（阈值、指标差、原因、基线运行）',
    `gate_exempt_by` varchar(64) DEFAULT NULL COMMENT '人工豁免人 uid',
    `gate_exempt_reason` varchar(500) DEFAULT NULL COMMENT '人工豁免原因',
    `gate_exempt_at` datetime DEFAULT NULL COMMENT '人工豁免时间',
    `error` varchar(1000) DEFAULT NULL COMMENT '失败原因',
    `baseline_run_id` varchar(50) DEFAULT NULL COMMENT '对比基线运行ID快照',
    `judge_model` varchar(190) DEFAULT NULL COMMENT '评判模型快照',
    `elapsed_ms` bigint DEFAULT NULL COMMENT '总耗时（毫秒）',
    `started_at` datetime DEFAULT NULL COMMENT '开始时刻',
    `finished_at` datetime DEFAULT NULL COMMENT '结束时刻',
    `created_by` varchar(64) DEFAULT NULL COMMENT '触发人 uid',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_rrun_set` (`set_id`,`status`,`create_time`),
    KEY `idx_rrun_created` (`created_by`,`create_time`),
    KEY `idx_rrun_scope` (`scope_kb_id`,`create_time`),
    KEY `idx_rrun_gate` (`gate_status`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='检索评估运行';

CREATE TABLE IF NOT EXISTS `c_ai_retrieval_eval_result` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `run_id` varchar(50) NOT NULL COMMENT '所属运行ID',
    `group_name` varchar(100) DEFAULT NULL COMMENT '参数组名',
    `group_mode` varchar(16) DEFAULT NULL COMMENT 'normal/multi',
    `case_id` varchar(50) DEFAULT NULL COMMENT '用例ID（用例删除后仍保留快照）',
    `question` varchar(2000) DEFAULT NULL COMMENT '问题快照',
    `answerability` varchar(40) DEFAULT NULL COMMENT '运行时题目标签快照',
    `expected_action` varchar(40) DEFAULT NULL COMMENT '运行时期望行为快照',
    `qrels_json` text COMMENT '运行时qrels快照',
    `expected_ids` text COMMENT '期望知识块ID快照（JSON数组）',
    `hits_json` text COMMENT '命中快照（JSON数组，含 knowledgeId/title/score）',
    `recall_json` varchar(500) DEFAULT NULL COMMENT 'recall@k 快照（JSON对象）',
    `mrr` double DEFAULT NULL COMMENT 'MRR（0-1）',
    `first_rank` int DEFAULT '0' COMMENT '首个期望块的排名（0=未命中）',
    `expected_count` int DEFAULT '0' COMMENT '期望块数',
    `hit_count` int DEFAULT '0' COMMENT '命中数',
    `judge_covered` int DEFAULT NULL COMMENT '充分性评判: 1=资料足以回答 0=不足 NULL=未评',
    `judge_note` varchar(500) DEFAULT NULL COMMENT '评判说明',
    `error` varchar(500) DEFAULT NULL COMMENT '单题失败原因',
    `latency_ms` bigint DEFAULT NULL COMMENT '单题耗时（毫秒）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_rresult_run` (`run_id`,`group_name`),
    KEY `idx_rresult_case` (`case_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='检索评估结果';

CREATE TABLE IF NOT EXISTS `c_ai_webhook_delivery` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `uid` varchar(64) NOT NULL COMMENT '投递归属人（智能体主人；耗尽通知收件人）',
    `agent_id` varchar(50) DEFAULT NULL COMMENT '智能体ID',
    `turn_id` varchar(64) DEFAULT NULL COMMENT '触发投递的轮 id（接收方幂等键之一）',
    `run_id` varchar(64) DEFAULT NULL COMMENT 'v1 runId（run.finished 幂等键；轮终回调为 NULL）',
    `session_id` varchar(50) DEFAULT NULL COMMENT '会话ID',
    `event` varchar(64) NOT NULL DEFAULT 'agent.turn.finished' COMMENT '事件名（X-Wenqu-Event 头同源）',
    `url` varchar(512) NOT NULL COMMENT '回调地址（保存期已过 scheme+SSRF 校验）',
    `payload` mediumtext COMMENT '出站 JSON 原文（重试原样重发，同一笔投递内容恒定）',
    `status` varchar(16) NOT NULL DEFAULT 'pending' COMMENT 'pending=待投递/待重试 success=已送达 exhausted=重试耗尽',
    `attempts` int DEFAULT '0' COMMENT '已尝试次数（含首发）',
    `next_retry_at` datetime DEFAULT NULL COMMENT '下次重试时刻（pending 行扫描判据）',
    `last_status` int DEFAULT NULL COMMENT '最近一次对端应答码（传输失败为 NULL）',
    `last_error` varchar(500) DEFAULT NULL COMMENT '最近一次失败原因',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `finish_time` datetime DEFAULT NULL COMMENT '终态时刻（success/exhausted）',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_wh_run_id` (`run_id`),
    KEY `idx_wh_status_retry` (`status`,`next_retry_at`),
    KEY `idx_wh_uid` (`uid`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Webhook 投递记录';

CREATE TABLE IF NOT EXISTS `c_ai_steer_item` (
    `id` varchar(64) NOT NULL COMMENT '队列项 ID',
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（多租户拦截器按行归属注入/过滤）',
    `session_id` varchar(50) NOT NULL COMMENT '所属会话',
    `user_id` varchar(64) NOT NULL COMMENT '发起人（只有本人能送出/删除）',
    `turn_id` varchar(64) DEFAULT NULL COMMENT '送达时那一刻的轮（goal:… 或用户轮 turnId）',
    `receipt_id` varchar(64) DEFAULT NULL COMMENT '框架 steer 收据号；inbox/applied 据此置 APPLIED',
    `text` text NOT NULL COMMENT '用户原话',
    `images` longtext COMMENT 'JSON 数组：原始 data URL（排队期间用于展示与重发；送达后由消息行存回显 URL）',
    `attachments` longtext COMMENT 'JSON 数组：[{name,mime,size,fileId}]：随这句话送出的文档附件（排队期间回显，送达时按 fileId 现读正文）',
    `status` varchar(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/STEERED/APPLIED/DROPPED',
    `attempts` int NOT NULL DEFAULT '0' COMMENT '送达尝试次数',
    `last_error` varchar(200) DEFAULT NULL COMMENT '最近一次送达失败原因（可见，不静默吞）',
    `created_at` datetime(3) DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    `updated_at` datetime(3) DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_session_status` (`session_id`,`status`,`created_at`),
    KEY `idx_receipt` (`receipt_id`),
    KEY `idx_session_user` (`session_id`,`user_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='插话待发队列';

CREATE TABLE IF NOT EXISTS `c_ai_open_run` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID',
    `run_id` varchar(64) NOT NULL COMMENT '对外 runId，等于 turnId',
    `session_id` varchar(50) NOT NULL COMMENT '承载本轮的会话',
    `uid` varchar(64) NOT NULL COMMENT '归属用户（API Key 恒为签发人本人）',
    `agent_id` varchar(50) DEFAULT NULL COMMENT '发起时指定的智能体',
    `api_key_id` varchar(50) DEFAULT NULL COMMENT '发起该 run 的 API Key',
    `idempotency_key` varchar(128) DEFAULT NULL COMMENT 'Idempotency-Key；NULL=未指定',
    `status` varchar(16) NOT NULL DEFAULT 'running' COMMENT 'running | succeeded | failed | stopped | interrupted',
    `error_code` varchar(64) DEFAULT NULL COMMENT '稳定错误码（不暴露堆栈）',
    `error_message` varchar(500) DEFAULT NULL COMMENT '可读错误原因',
    `answer` varchar(4000) DEFAULT NULL COMMENT '终态回答摘录（正文在结果会话里）',
    `idempotent_hit` tinyint NOT NULL DEFAULT '0' COMMENT '本次是否命中幂等重放',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `finish_time` datetime DEFAULT NULL COMMENT '结束时刻（NULL=仍在运行）',
    PRIMARY KEY (`run_id`),
    UNIQUE KEY `uk_open_run_idem` (`uid`,`idempotency_key`),
    KEY `idx_open_run_uid_time` (`uid`,`create_time`),
    KEY `idx_open_run_session` (`session_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='开放运行记录';

CREATE TABLE IF NOT EXISTS `c_ai_openapi_call_stat` (
    `stat_date` date NOT NULL COMMENT '统计日（应用服务器本地时区切天，与用量台账同口径）',
    `api_key_id` varchar(50) NOT NULL DEFAULT '' COMMENT 'API Key id；空串=未通过认证的调用（没带 Key / 无效 / 停用 / 过期）',
    `endpoint` varchar(160) NOT NULL DEFAULT '' COMMENT '端点：v1 已登记时写契约模板（如 GET /v1/runs/{runId}），未登记时写实际路径',
    `status` int NOT NULL DEFAULT '0' COMMENT 'HTTP 状态码',
    `reason` varchar(48) NOT NULL DEFAULT '' COMMENT '归因：ok / no_credential / key_invalid / key_disabled / key_expired / endpoint_not_registered / key_denied / scope_denied:<scope> / rate_limited / error_<status>',
    `calls` bigint NOT NULL DEFAULT '0' COMMENT '当日计数',
    PRIMARY KEY (`stat_date`,`api_key_id`,`endpoint`,`status`,`reason`),
    KEY `idx_date_reason` (`stat_date`,`reason`),
    KEY `idx_key_date` (`api_key_id`,`stat_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='开放 API 调用统计';

CREATE TABLE IF NOT EXISTS `c_ai_executor_audit` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID',
    `id` varchar(64) NOT NULL COMMENT '主键',
    `uid` varchar(64) NOT NULL COMMENT '归属用户',
    `executor_kind` varchar(16) NOT NULL DEFAULT 'ssh' COMMENT 'ssh / local',
    `executor_id` varchar(64) DEFAULT NULL COMMENT '执行器 id（ssh:<hostId> 或设备 id）',
    `host_id` varchar(64) DEFAULT NULL COMMENT 'SSH 主机 id',
    `workspace_id` varchar(64) DEFAULT NULL COMMENT '工作区 id',
    `session_id` varchar(64) DEFAULT NULL COMMENT '会话 id',
    `turn_id` varchar(64) DEFAULT NULL COMMENT '轮次 id',
    `op` varchar(32) NOT NULL COMMENT 'exec/read/write/edit/grep/find/list/stat/mkdir/move/remove/writeBytes/readBytes/terminal',
    `path` varchar(1024) DEFAULT NULL COMMENT '相对源文件夹路径（无法相对化时存绝对路径）',
    `ok` int NOT NULL DEFAULT '1' COMMENT '1=成功 0=失败',
    `error_code` varchar(64) DEFAULT NULL COMMENT '失败错误码',
    `duration_ms` int NOT NULL DEFAULT '0' COMMENT '耗时（毫秒）',
    `bytes_in` bigint NOT NULL DEFAULT '0' COMMENT '读入字节数（近似）',
    `bytes_out` bigint NOT NULL DEFAULT '0' COMMENT '写出字节数（近似）',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '记录时刻',
    PRIMARY KEY (`id`),
    KEY `idx_uid_time` (`uid`,`create_time`),
    KEY `idx_host_time` (`host_id`,`create_time`),
    KEY `idx_session_time` (`session_id`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='执行器审计';

CREATE TABLE IF NOT EXISTS `c_ai_team_task_event` (
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '事件ID（自增）',
    `tenant_id` varchar(64) NOT NULL DEFAULT 'default' COMMENT '租户（TenantContext 当前值）',
    `root_session_id` varchar(50) NOT NULL COMMENT '团队根会话 id（一棵树一个团队）',
    `task_id` varchar(64) NOT NULL COMMENT '框架任务 id',
    `kind` varchar(24) NOT NULL COMMENT 'created/assigned/claimed/unclaimed/completed/failed/depended',
    `detail` varchar(600) DEFAULT NULL COMMENT '事件摘要（标题 / 认领人 / 结果 / 依赖）',
    `created_at` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_team_task_event` (`tenant_id`,`root_session_id`,`task_id`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队任务事件';

CREATE TABLE IF NOT EXISTS `c_ai_team_store` (
    `namespace` varchar(255) NOT NULL COMMENT '命名空间路径：teams/{ns}/{team}[/tasks|members|messages]',
    `item_key` varchar(191) NOT NULL COMMENT '命名空间内键（任务id / 成员名 / 消息序号）',
    `seq` bigint NOT NULL AUTO_INCREMENT COMMENT '全局插入序，search 按它排序（消息/任务的时间顺序依赖它）',
    `version` bigint NOT NULL DEFAULT '1' COMMENT 'CAS 修订号，putIfVersion 的比较依据',
    `value_json` longtext NOT NULL COMMENT '值（JSON；TeamTask/TeamMemberInfo/TeamMessage 的 toMap 结果）',
    `updated_at` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (`namespace`,`item_key`),
    UNIQUE KEY `uk_team_store_seq` (`seq`),
    KEY `idx_team_store_ns` (`namespace`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队存储';

CREATE TABLE IF NOT EXISTS `c_ai_agent_binding` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `agent_id` varchar(50) NOT NULL COMMENT '智能体ID',
    `capability` varchar(32) NOT NULL COMMENT '能力标识：knowledge/skill/mcp/http/workflow/builtin/artifact/browser/websearch/deny',
    `flag` tinyint DEFAULT NULL COMMENT '三态开关：1=开 0=关 NULL=跟随全局',
    `selection` mediumtext COMMENT '具体项：逗号串或 JSON；NULL=未指定，空串=显式不用',
    `config` mediumtext COMMENT '能力私有配置（如知识库范围/标签/过滤条件的 JSON）',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_agent_capability` (`agent_id`,`capability`),
    KEY `idx_binding_agent` (`agent_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='智能体能力绑定';

CREATE TABLE IF NOT EXISTS `c_ai_user_model_think` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（Phase 4 多租户：本行归属的租户）',
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    `uid` varchar(64) NOT NULL COMMENT '归属用户（c_ai_user.uid）',
    `model_ref` varchar(190) NOT NULL COMMENT '模型引用 providerId/modelId（与 c_ai_message.model 同口径）',
    `think_level` varchar(16) NOT NULL COMMENT '思考档位：off=关闭思考 / on=开启思考但不指定强度（该模型未登记档位）/ low|medium|high|xhigh|max=具体强度',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间（最后一次选择该模型的档位）',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_uid_model_ref` (`uid`,`model_ref`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户模型思考档位';

CREATE TABLE IF NOT EXISTS `c_ai_retrieval_eval_governance` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `scope_kb_id` varchar(50) DEFAULT NULL COMMENT '扫描范围（NULL=全部评估集）',
    `status` varchar(20) NOT NULL DEFAULT 'done' COMMENT 'done/empty/error',
    `item_count` int DEFAULT '0' COMMENT '待处理项总数',
    `stale_count` int DEFAULT '0' COMMENT '失效 gold 数',
    `unverified_count` int DEFAULT '0' COMMENT '弱监督未确认数',
    `false_answer_count` int DEFAULT '0' COMMENT '无答案误答高频数',
    `report_json` mediumtext COMMENT '完整报告（按范围/评估集分组的清单）',
    `created_by` varchar(64) DEFAULT NULL COMMENT '触发人 uid',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_rgov_created` (`create_time`),
    KEY `idx_rgov_scope` (`scope_kb_id`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='检索评估标签治理报告';
