# 已知雷区清单（真实回归史提炼）

> 全部条目来自本仓及兄弟仓的真实踩雷/回归史，不是理论风险。**修过 ≠ 模式绝迹**——同型坑反复踩过的不止一处（如 GLOBAL_TABLES 三踩）。
> 用法：改到对应域的代码前，先扫一遍对应节；命中条目就把「回归验证」加进完工清单。

## 后端（wenqu）

1. **租户行级过滤**：新全局表不进 `WenquTenantLineHandler.GLOBAL_TABLES`（src/main/java/com/wenqu/ai/config/WenquTenantLineHandler.java）就会被拼 tenant 条件查出空/错数据——已三踩。新表落库前必查。
2. **actable 与 MyBatis-Plus 是两套命名**：actable `@Column` 与 MP 驼峰映射不一致时**运行时才炸列名**（c_sys_* 建表踩过）。建表后跑一次真实查询再交付。
3. **mapper XML 只扫 `resources/mapper/**`**——放别处静默失效，启动不报错。
4. **fastjson 序列化 Map 里的 Date 走时间戳**，不走全局日期格式——接口出参别用 Map 裸装日期。
5. **集合字段校验 + 字段可缺失**：必须 LinkedHashSet 或 null 守卫（saveModels NPE 教训）。
6. **线程池拒投**：`execute` 返回 false 被忽略 = 任务静默丢失（dispatch 队列满踩过）；「拒投后仍持锁等待」是死锁族（2026-11-04 四连）。拒投必须有显式出路。
7. **思考模型的辅助调用**（压缩/摘要/判定）：走 reasoningOffBody 模式（关思考字段 + 关不掉就放宽 maxTokens），否则思考吃光 max_tokens、正文本空。
8. **事务内改缓存/外部调用**注意时序击穿（RBAC 3630397f：事务内做失效，把「即时生效」弄失效）。
9. **删迁移类**：开发阶段迁移用完即删是拍板政策，但删 SchemaMigrator 类的东西后，存量库的列差要手工 ALTER（新装库走 schema.sql 不受影响）。

## 前端（web/，antdv + vite）

1. **antdv 已知版本坑**：`#optionLabel` 对未知值插槽收到 undefined 直接崩（4.2.6，须容错）；1.7.8 无 a-image（灯箱须命令式挂 body）；checkbox-group 会被注入 `align-self:center`。
2. **tooltip + disabled + button-group 同用必炸**。
3. **模板内 `fixed` 浮层会被祖先 z-index/transform 上下文圈住**（页头 z-index:198 圈住灯箱案例）；全屏浮层 teleport 到 body，别赌模板内 z-index。
4. **计算属性直读 DOM 须先读 reactive 缓存**，否则 ResizeObserver 重算死循环；遮挡/内置浏览器场景 rAF/RO 全饿死。
5. **`el.__vue__` 是最内层 vm，比业务组件差一代**——找目标 vm 要向上回溯；`element.__vue__` 同理。
6. **iframe 里的 history.go(-1) 会穿透联合会话历史回退宿主**（SuccessResult 1 秒倒计时跳转踩过）——弹窗内跳转用显式路由。
7. **hadToken 类判定须快照发出时刻**：刷新掉登录 = 早于守卫恢复的裸请求 401 被误判「会话过期」。
8. **控制台报错行号/文件名与磁盘对不上** = 旧标签页化石代码，硬刷新再排查，别顺着错栈修。
9. **拆装配层必查两件事**（2026-12-08 连续踩中：数据看板白屏、个人设置分享管理报错）：①`provide('xxxCtx', buildXxxCtx({...}))` 在 setup 里立即求值，字面量引用的裸标识符必须全部声明在该行之前，否则 TDZ（`Cannot access 'x' before initialization`）整页白屏；②子组件模板用到的每个名字必须在它的 `xxxCtx` 解构（或本地声明/import）里，漏一个就静默不渲染、控制台只有 `_ctx.X is not a function`（Overview 的 `fmtInt/fmtTime/fmtAgo`、SharesPane 的 `shareUrlOf/restartShare`）。lint / vite build / 零件单测都抓不到。守卫：`test/chatCtxTdz.test.mjs`、`test/dashCtxTdz.test.mjs`（TDZ 时序）、`test/templateBindings.test.mjs`（**全仓** script-setup SFC 的 `_ctx.X` 扫描，白名单原 21 个拆分遗留文件已于 2026-12-08 全量清零；同一文件还查「模板标签没有对应 import/注册」——kebab（`<download-outlined/>`）与 Pascal（`<EyeOutlined/>`）两种写法都扫，漏了运行时只打 `Failed to resolve component` 并渲染成空占位）、`e2e/dashboard-smoke.spec.js`；新拆装配层照抄一份。顺带一条：接口/后端字段是数字 0/1 时别直绑布尔 prop（`:disabled="form.builtin"`），antd 会打 `type check failed: Expected Boolean, got Number`，绑定时用 `!!` 收口。
10. **拆出子组件时样式块必须跟着搬**：`<style scoped src="./XxxPage.css">` 的 `data-v-xxx` 只打到父组件元素和子组件根节点，**子组件内部模板一个属性都拿不到**，整张页面样式表对它是死的——卡片墙退化成整宽单列、状态圆点消失、`-webkit-text-security` 掩码失效，而 lint / build / 零件单测全绿（2026-12-07 ProvidersPage 拆分六个子组件全漏，2026-12-08 用户报「两个视图都不对」）。每个用到该样式表类名的子组件都要带一份 `<style scoped src="./XxxPage.css"></style>`（见 agents/、eval/、members/ 写法）；`test/splitChildStyles.test.mjs` 静态守卫。2026-12-08 dashboard 四个页签同病（用户报「所有 tab 切换都有问题」＝四页签全散架）已补引用并清空白名单。同类还有**父页骨架层丢失**：拆 MCP 页时把 `.app-page-body`（`flex:1; overflow-y:auto; padding:16px 20px`）一起拆没了，卡片贴页头、整页跟滚，用户报「列表间距跟之前不一样」——子视图只替内容层，页头/滚动内容区这层必须留在父页。
11. **`useBatchSelect` 的 keyOf 默认口径与入参不一致**：默认 `item => item?.id` 只对「传整对象」的页面成立；供应商 / 智能体 / MCP / 定时任务四个页面传的是 **id 数组**，于是全选后 `selected` 里塞的是 undefined——卡片一个都不打勾（「全选」自己却勾上了、批量按钮也亮了），批量请求发出去的是空 id。2026-12-08 真机点供应商页抓出来，静态审计与单测都没覆盖（原单测只构造对象数组）。默认键已改为「对象取 `.id`、键直用」，`test/useBatchSelect.test.mjs` 两种入参都锁住；新页接入照「传 id 数组」写。
12. **子页内改路由 query 必须带宿主参数（整包覆盖）**：页面被并入宿主 Tab（如数据看板并入 `/quality?view=dashboard`）后，`router.replace({ query: { tab } })` 会把 `view` 冲掉，宿主的 watch 立刻回落到首 Tab——表现为「页内 Tab 切不动 / 整页消失」。所有改写写 `{ ...route.query, tab }`；「复制链接」同样要显式带上宿主定位参数，否则分享出去落在别的页。2026-12-08 看板后三个 Tab 踩中，drill/clearDrill/复制链接三处均有。
13. **子组件里的模板 `ref="xxx"` 要么本地声明、要么由父页经 ctx 交下来，且必须在那份键清单里**：`buildDashCtx` 这类「按白名单挑键」的装配层会把没登记的键**静默丢掉**，子组件 `ref="trendEl"` 于是解析不到任何变量、父页 `ref` 永远 null，`renderTrend` 首行 `if (!el) return` 直接吞掉——图表整块空白但零报错、零失败请求。2026-12-08 实机查数据看板发现（总览趋势/命中构成两图空白；执行记录/费用三图正常，差别只在键清单里有没有那条 ref）。守卫：`test/dashboardChartRefs.test.mjs`（模板 ref ∈ 本地声明 ∪ dashCtx 键清单；图表容器必须在键清单里）。
14. **两个域共用一份 ref 时别「占位 ref 再回填另一个 ref」**：`const holder = { models: ref([]) }; holder.models.value = modelsApi.models` 这类写法在 Vue 3 里**不会自动解包**——`ref` 的 setter 把内层 ref 包成 reactive 代理，读出来既不是数组也没有 `.find/.push`。ProvidersPage 拆分时用它交接「待保存模型列表」，编辑模型点「确定」直接 `models.find is not a function`（页面只弹「页面出现异常，请刷新重试」），而打开弹窗、e2e 冒烟全绿——只有真正点确定才炸。正确做法：父页建**一份** ref（如 `stagingModels`）同时传给两个域，不要中间再加一层。守卫：`test/providersModelWiring.test.mjs`（静态对账两份调用收到同一个 ref）+ providers e2e 补「点确定写回」步骤。

## 三仓家族（dynamic-form / dynamic-form-vue / wenqu 联动面）

1. **设计器撤销机制**：撤销两帧重灌、属性直改不走 mutation、基线两拍归一化、设置类开关不进撤销栈、渐进挂载循环提前终止——改编辑器相关代码前先读懂这套约定再动手。
2. **组件上屏前 id 必须换 uuid**：c_table/c_table_column 用组件 id 当物理主键，撞了炸保存。
3. **子表 prop = 物理表名全库唯一**；克隆挂靠要递归迁移孙表行（copyNestChildRows），脏列/NPE 三层雷都在这条链上。
4. **列宽双单位（px 固定 / % 自适应）**：「老表单 px 行为零变化」是拍板口径——动渲染端（renderColPx 家族）必须跑存量表单回归。
5. **AI 契约三处同步**：提示词源（extract-component-spec.mjs）+ 前端校验器 + 自测；extract 必须放行信封（首版漏判把真补丁冤杀三连）。
6. **集成边界必须真实数据验**：仿真绕过 extract 时单测全绿、真机照炸（原话教训）。大表 schema 在 ~2 万字处的模型输出腐损属于此类边界。

## 假绿 / 假故障（验证反模式）

1. **iab 截图可能是过期合成帧**；弹层开闭以 DOM 为准；验 DOM 组件必须连宿主非 scoped 块的 CSS 一起搬；遮挡页签计时器 1s 节流 + rAF 饿死（截图强制出帧）。
2. **验证栈会遭并行会话干扰**（配置被改回、进程被杀、git 被外部暂存）——验证要验提交态（git worktree HEAD + node_modules 软链）。
3. **顺手修别杀邻居**：关面板时顺手 closeLightbox 杀掉浮窗预览的案例——收尾阶段自查「这次改动是否波及无关路径」。
4. **「被删/没生效」先查配置语义**（isHiddenHelp 勾选案例），别急着当回归修。
5. **登录/会话类「bug」先核对账号口径**：登录只认 uid=登录账号，username=昵称仅展示。
6. **document 级冒相点击委托会被中途 @click.stop 掐死**（2026-11-08 产物页预览按钮案例）：`.art-acts` 容器加 `@click.stop` 防误选后，previewStage 的冒相委托收不到点击，锚点退化成裸新标签跳转、焦点留在锚点上把 hover 态按钮钉成常驻。全局委托一律挂捕获相（`addEventListener('click', fn, true)`），页面侧 `@click.stop` 语义才能共存。

## 流程雷

1. **并行会话共用暂存区**：`git add` 会把别人的 hunk 卷进你的提交（ManualSeedService rename 实际卷入过 14380d7、靠事后剥离才干净）。只提自己的 hunk：`git hash-object -w <file>` + `git update-index --cacheinfo`。
2. **提交后 `git show --stat` 是必须步骤**，不是仪式——发现卷入，`git reset HEAD~1 -- <path>` + `--amend` 剥离。
3. **验证产物通道的假象**：iab 里截图/动效可能是合成帧；「产品通道没有 X 格式」先确认产物通道真实支持面（gif/mp4 案例）。
