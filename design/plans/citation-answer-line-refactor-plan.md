# 引用回答线系统性重构方案（已执行，含执行记录）

> 状态：**层 0/3/1/4 已实施并通过自动回归**（2026-11-11，后端 259 测试 0 失败 0 错误、前端 20/20、vite build 通过；方案获批后执行）。
> 本轮范围：核心层（层 0 + 层 3 + 层 1）+ 前端单轨（层 4）。层 2（轻版类型化）不做，留档备选。
> 提出背景：引用一族 bug（流式有图答完没图、答完秒表回跳、角标与来源面板错位、时间线失效）反复出现；先行的三处止血（judge 关思考、15s 超时、计时绝对起表点）与本重构同批落地。

---

## 执行记录（与方案的偏差，如实留痕）

1. **层 1 未新建 `TurnFinalizer` 类**：定稿快照以 `finish()` 内一次组装的局部量实现（`bodyRewritten/snapSources/snapDegrades/snapSignedImages/snapWarn/…`，见 `AgentscopeChatEngine.finish()` 快照段注释），没有独立成类。结构不变量（一次组装、一次落库、下游只读快照、不再触池）已全部达成；「拆薄 finish 到 60 行」未做——finish 还持有帧下发/台账/webhook 的编排职责，把数据组装与动作编排分两个类是下一步可选的包装工程，不影响本轮治本效果。
2. **schema 无需动**：warn/degradations/changes/variantGroup 四列本就存在（原四条补写 UPDATE 的目标列），`MessageWrite` 扩字段 + `appendToMysql` 直接映射，零迁移。
3. **`setMessageChanges`/`saveMessageWarn` 已删**（无其他调用方）；`setMessageVariant`/`persistDegradations` 保留给编辑重发用户消息行与工作流路径。
4. **streamMerge.test.mjs 在层 4 建**（层 0 时前端合并函数尚未抽出，测试无处安放）。
5. **接流快照 `snapshotFields` 未改**：它是运行中快照（定稿前），读不到最终事实属正确语义；接流端在 done 到达时吃 `bodyRewritten` 校正，无需第四处对账。
6. **分享页 image 帧语义顺带修正**：原「非法帧清空」收敛为主页面早已改用的「不动状态」——这是层 4 单源的直接收益，属行为收敛而非新增行为。

## 手工验证清单（需起服务，留给用户勾）

- [ ] 普通引用轮：答完秒表数字不回跳；刷新后用时与当场一致
- [ ] 自检剔除轮（来源 ≥3）：`[CITE-CHECK] 自检完成 … 耗时 … ms` 应在秒级；剔除后面板与角标对齐
- [ ] 停止轮/无来源轮：落库行、done 帧、刷新历史三者一致（warn/degradations 不再依赖补写）
- [ ] 分享页打开改写轮：角标、来源面板与主页面一致；非法 image 帧不清空配图
- [ ] MCP 来源轮：模型回报文本尾注含句级归属规则（层 3 生效）
- [ ] 旧载荷兼容：手工构造无 `bodyRewritten` 键的 done，前端回退比对仍工作

---

## 一、根因（已实地验证，非推测）

答案存在「两个版本」：流式累积版（用户已看到）与定稿改写版（自检改正文/重编 sources）。**「正文被改写」这一事实没有单一权威表达**，每个消费方各自用不同判据现场推导：

| 对账判据 | 位置 | 形状 |
|---|---|---|
| 后端判据一 | `AgentscopeChatEngine.Recording.timelineJson`（约 L2352-2364） | `body.startsWith(answerText)`，不成立即丢 text 段时间线 |
| 后端判据二 | `agentx/turn/TurnTranscriptRecorder.reconcileBody`（L178-201） | 「拼接全等 → 同前缀补尾 → 整体替换」，与判据一边界不同 |
| 前端判据三 | `web/src/chat/useChatEngine.js`（约 L3746-3767） | `p.finalContent !== msg.content` 现场比对 |
| 前端判据四 | `web/src/views/ShareChatPage.vue`（约 L636-712） | 主引擎 done 处理的裁剪复制版，少 timeline/toolCalls/plan 支路 |

定稿流程本身是散文式的（`finish()` 约 265 行）：

1. **四次串行改写正文**：related 并回（L4580 前后）→ 中断尾标（L4607 前后）→ 引用自检重编（L4632-4644）→ 暗截断后缀（L4688 前后，发生在自检之后）。
2. **落库后四条独立补写**：`appendMessage` 单条 INSERT 之后，`setMessageVariant` / `setMessageChanges` / `saveMessageWarn` / `persistDegradations` 四条 UPDATE 继续改消息行（`SessionService` L1577/1594/1618/1645）。
3. **done/台账/webhook 分头重读活引用**：`pool.sources()`、`pool.degradations()`（活引用）、`pool.sign(finalImages)` 在落库之后各取一遍；「落库=done」目前靠时序巧合成立，是约定不是结构。

任何一处判据边界不一致或漏改同步点，就长出一个新 bug。昨晚修图片、今天修计时，都是这一族的实例。

---

## 二、分层方案与改动清单

### 层 0：先把不变量钉成测试（前置，先行合入）

**目的**：后面每一层的回归基准。纯新增，不改行为。

| 改动 | 文件 |
|---|---|
| 新增 `FinishRewriteConsistencyTest`：把 timelineJson 与 reconcileBody 两套判据抽成可测函数，断言对「无改写 / 仅追加 / 自检重编 / related 并回 / 中断尾标」五组样本结论一致 | `src/test/java/com/wenqu/ai/agentx/turn/`（新） |
| 扩展既有 `TurnDonePayloadTest`：锁 done 键集 + 「sources/finalImages 取自入参快照」 | 已有测试文件 |
| 新增前端 `streamMerge.test.mjs`（`node --test`，框架已在 `web/package.json`）：done 合并对「改写 / 未改写 / 无 blocks」三态行为表 | `web/test/`（新） |

**依赖的既有测试**：`CitationIntegrityImageInvariantTest`（图片清单不变量）、`RunEventContractTest`（SSE 事件名三腿契约）、`RetrievalGateTest`、`ModelOutputParserTest`。

### 层 3：引用约定单源（小、独立、立即修复已发生的分叉）

**发现**：给模型的编号约定文案实际是**三处**，且 MCP 那份没加句级归属规则（与知识库/联网两份已分叉——源头预防 E 的效果在 MCP 来源上已经漏了）。

| 改动 | 文件 |
|---|---|
| 新建 `CitationConvention`：① 语法常量收编（`CITE_PATTERN` 自 CitationIntegrityService L72、`IMG_NUMBER_PATTERN` 自 TurnSourceRegistry L64 移入，原处改引用）；② 文案构建器 `coreRule()`（全局编号 + 句级归属 + 未列编号不输出）+ 通道附加语（库内附截图条款、联网附同等对待条款、MCP 附来源清单条款） | `src/main/java/com/wenqu/ai/agent/chat/CitationConvention.java`（新） |
| 三个调用点替换为构建器 | `KnowledgeRetrievalTool.java`（L321-333）、`WebSearchTools.java`（L311-315）、`TurnSourceRegistry.java`（L484-485） |
| 新增前后端语法契约测试：同一组样本下 `markdown.js` 的角标/图片正则与后端两个 Pattern 判定一致 | `src/test/java/...`（新）+ 引用 `web/src/utils/markdown.js` L412/L465 |

**效果**：MCP 文案当场获得句级归属规则；今后改约定只改一处。

### 层 1：定稿事务化（治本核心）

**结构**：新建 `agentx/turn/TurnFinalizer.java` + `record FinalTurnSnapshot`。`finish()` 拆薄为约 60 行的调用。

**改动一：改写链收敛为显式管线**
- 四个改写段收进有序 `List<BodyPostProcessor>`（related 并回 → 中断尾标 → 暗截断 → **引用自检固定为最后一个能改正文的段**；暗截断改为只登记降级、由快照组装时统一拼接）。
- 管线产出一等事实 `rewritePrefixLen`（流式全文与定稿正文的最长公共前缀；等于流式长度即「未改写」）。

**改动二：三套判据归一**
- `Recording.timelineJson` 与 `TurnTranscriptRecorder.toJson` 改收 `rewritePrefixLen`/`bodyRewritten`，删掉各自的 `startsWith` 现场推导。
- done 帧增发 `bodyRewritten` 布尔；前端判据改吃它（过渡期双轨：有标志用标志，无标志回退现有比对，兼容旧后端）。

**改动三：一次落库**
- `MessageWrite` 扩 `warn / degradationsJson / changesJson / variantGroup` 四字段，`appendMessage` 单条 INSERT 带上；finish 里四条补写调用退役（`SessionService` 的四个公开方法若无其他调用方则删，有则保留给别处）。
- `persist=false`（等待/失败轮）分支语义原样保持。

**改动四：一次下发、全读快照**
- `FinalTurnSnapshot` 组装后**池不再被读**：`TurnDonePayload`、`qaLog`、`agentWebhookService` 全部改读快照字段，不再触 `pool.sources()/degradations()/sign()`。
- 接流快照 `snapshotFields`（引擎 L2681-2706，第四套正文推导）同步改吃快照事实。

| 改动文件 |
|---|
| `AgentscopeChatEngine.java`（finish 拆薄；timelineJson；snapshotFields） |
| `agentx/turn/TurnFinalizer.java`（新）+ `FinalTurnSnapshot` |
| `agentx/turn/TurnTranscriptRecorder.java`（toJson/reconcileBody 签名） |
| `agentx/WenquSourcePool.java`（applyCitationOutcome 移至 finalizer 调用点） |
| `service/SessionService.java` + 消息表 schema（启动 auto-create，需同步 sql；schema.sql 幂等加列） |
| `TurnDonePayload.java`（加 bodyRewritten） |
| 前端 `useChatEngine.js` / `ShareChatPage.vue` 各一处判据 |

**风险与守则**：
- schema 加列是唯一动到存储的点——只加列不改既有列语义，历史行读 null 走现行为。
- awaiting/stopped/半程轮跳过语义必须逐分支保持（用层 0 测试先锁行为再动）。
- 不在本层夹带任何行为变更（judge 阈值、文案措辞各自单独提）。

**回归**：层 0 全部测试 + `mvn test` 相关族 + 手工三类轮次 SSE 抓包对比（改写轮 / 停止轮 / 无来源轮），核对「落库行 = done 帧 = 刷新历史」三者逐字段一致。

### 层 4：前端流消费单轨（在层 1 之后做，done 形状稳定才有收敛基准）

| 改动 | 文件 |
|---|---|
| 抽共享合并函数：`applyTurnStart(msg, p)`（服务端起表锚定）、`applyImage(msg, payload)`、`applyDone(msg, p, opts)`（finalContent/finalImages/sources/degradations/tokens/timeline/blocks 合并；`opts` 控制分享页不消费的支路） | `web/src/chat/streamMerge.js`（新） |
| 主引擎与分享页的 onDone/onTurnStart/onImage 改为调用共享函数；页面特有逻辑（计划卡、插话结算、评价、游客过滤）留在各自文件 | `useChatEngine.js`（L3077-3085、L3664-3810）、`ShareChatPage.vue`（L636-712） |

**明确不合并整页组件**——两页产品语义差异大，只收敛「done 合并语义」这一层。
**回归**：层 0 的 `streamMerge.test.mjs` 行为表 + 分享页手工冒烟（改写轮在分享页的表现）。

---

## 三、本轮不做（留档理由）

1. **sources 全 record 化**：三种来源键集不同、落库 JSON 与 done 载荷按 LinkedHashMap 键序序列化（键序是下游契约），record 会把缺键变显式 null 键，wire 形状变化波及 webhook 出站/SDK/前端投影——兼容成本大于收益，且当前 bug 族没有一个是键拼错引起。备选轻版（键名常量 + 静态读取器，约 200 行）随时可做。
2. **消灭定稿改写**（校验前移流式逐句 / 只删标记不重编）：判据失去全文语境、角标在用户眼前跳动，是体验倒退；要消灭的不是改写，而是「改写事实无人权威宣告」——层 1 已治。
3. 不把 SSE 改成事件溯源框架；不重写 `markdown.js`/`answerViewer.js`（渲染单源现状健康）；不动 `ChatflowBridge`（工作流路径 sources 恒空，不在本线）。

---

## 四、实施顺序与交付节奏

| 步 | 内容 | 交付 | 量级 |
|---|---|---|---|
| 1 | 层 0 不变量测试 | 独立 PR，先合 | 小 |
| 2 | 层 3 约定单源 | 独立 PR（含 MCP 分叉修复） | ~150 行 |
| 3 | 层 1 定稿事务化 | 独立 PR（后端为主，含 schema 加列与前端判据 40 行） | 移动 ~600-800 行 + 新 ~300 行 |
| 4 | 层 4 前端单轨 | 独立 PR | ~300 行移动 |

每步合入标准：对应回归全绿 + 手工冒烟（提问→引用角标点开→刷新→分享页打开同一轮）。

## 五、验证清单（执行阶段逐项勾）

- [ ] `mvn test`：FinishRewriteConsistencyTest / TurnDonePayloadTest / CitationIntegrityImageInvariantTest / RunEventContractTest / RetrievalGateTest 全绿
- [ ] `cd web && npm test`：streamMerge.test.mjs 全绿
- [ ] 三类轮次抓包：普通引用轮 / 自检剔除轮（多来源 ≥3）/ 停止轮——落库行、done 帧、刷新历史三者逐字段一致
- [ ] 分享页打开改写轮：角标、来源面板、时间线与主页面一致
- [ ] MCP 来源轮：模型回报文本带句级归属约定（层 3 生效）
- [ ] 旧前端兼容：无 `bodyRewritten` 标志时回退比对仍工作
