# 侧栏会话区空间优化：导航分组折叠 + 会话区默认展开

## Context

用户反馈「会话选择/切换区域太小」：12 个导航菜单项约 430px 固定高度（`.side-nav` 无滚动），把会话/工作区树挤到侧栏最底部只剩两行名字。已出 1:1 效果图并确认按方案 A 执行：

- 导航分「工作台」「管理」两组，组头由后端菜单数据下发（`renderAs=group`，项目原则：数据驱动、不在前端硬编码）
- 「管理」组头可点击折叠，默认收起，状态持久化
- 会话区首次按「最近活动」决定默认展开段/工作区，其余收起

**已定产品决策**：「使用统计」(menu-stats) 归入工作台组而非管理组——个人属性数据；且普通用户（只绑 USER_MENUS）将因空组防御完全看不到「管理」组头。

## 改动 1：后端菜单组行（src/main/java/com/wenqu/ai/startup/RbacSeedRunner.java）

1. 新增 `BUILTIN_GROUP_MENUS`（结构 {id, name, sort}），仿 BUILTIN_TAB_MENUS 循环「只插缺失行」：
   - `menu-group-workspace` 工作台 sort **18**（夹在 menu-chat=10 与 menu-agents=20 之间）
   - `menu-group-admin` 管理 sort **39**（夹在 menu-stats=38 与 menu-members=40 之间）
   - 属性：`renderAs=group`、`path=null`（MenuService 校验 group 必须无 path）、`icon=null`、`parentId=null`、`visible=1`、`builtin=1`
   - 存量行 sortOrder 一律不动
2. 角色绑定回填（group 行未绑角色会被 MenuService.buildBranch 剪掉）：菜单插入后跑一次 JdbcTemplate SQL，绕租户拦截器：
   `INSERT IGNORE INTO c_ai_role_menu (tenant_id, role_code, menu_id) SELECT DISTINCT rm.tenant_id, rm.role_code, '<组头id>' FROM c_ai_role_menu rm WHERE rm.menu_id IN (<组成员>)`
   - 工作组成员 = menu-agents / menu-market / menu-knowledge / menu-artifacts / menu-stats
   - 管理组成员 = menu-members / menu-tenants / menu-security / menu-dashboard / menu-evaluation / menu-permissions / menu-settings
   - 每次启动都跑（幂等，覆盖新租户/新建角色迟到场景）；admin/superadmin 靠 admin_flag 直通，多绑无害
3. **修存量 bug**（与本方案强相关）：BUILTIN_MENUS 插入循环漏了 `existingMenuIds.add(d[0])`（tab 循环有），导致全新库首启时受限角色拿不到侧栏菜单绑定、组头回填也查不到成员。补一行。
4. MenuService / ChatController / schema 零改动（`adjustableSidebarMenus` 本就下发 sidebar+group，`toNode` 已带 sortOrder）。

## 改动 2：前端导航分组折叠（web/src/views/AppLayout.vue）

1. 状态：新 key `app_side_nav_group_folded`（命名对齐现有 `app_side_section_folded`）。localStorage 为 null = 从未操作 → 有效折叠集 = 「除第一个可见组头外的全部组头」（工作台展开、管理收起；ops-admin 只有一个组头时不折叠唯一内容）。首次点击组头时物化写入，之后全听用户。
2. 新 computed `navRenderRows` 替换模板 L68 循环数据源（仅非编辑态）：
   - **按 sortOrder 区间归属成员**，不靠数组相邻——个人偏好重排会把新 id 追加到列表末尾（MenuService.applyPref），相邻判定会让组头掉尾产生空组
   - 空组防御：组内 0 个可见项则丢弃组头
   - 折叠组的成员不进入行序列
   - `collapsed`（56px 图标条）时不应用折叠：全项渲染、组头退回现有分隔线样式（`.side.collapsed .nav-group`）
3. 模板 L82：`.nav-group` 从不可点标题改为可点行（role=button、aria-expanded、复用 `.group-caret` 箭头、toggleNavGroup）。
4. 提醒上浮：折叠的管理组内含 `menuPending` 或 `tenantPending>0` 时，组头行尾渲染 `.nav-dot` / `.nav-pending-badge`——否则超管漏审租户。
5. 编辑态（navEditRows 全集拖拽）不折叠、不隐藏空组，零改动；长按 0.5s 进编辑与组头 click 的互斥需在浏览器验证一次（现有 click.capture 兜底应覆盖）。
6. 窄屏抽屉共用同一 DOM，自动生效；h5（MobileSessionSheet）不受影响（已核实无相关 key 引用）。

## 改动 3：会话区默认展开策略（AppLayout.vue + web/src/views/store.js）

1. store.js：export 现有 `timeOf`（updateTime 序列化形态多样，必须复用它）。
2. AppLayout `onMounted` 首次 `await loadSessions()` 后调用一次性 `applySessionFoldDefaultsOnce()`（模块级标志防工作区 CRUD 后 14 处重调反复重置）：
   - 触发条件：`app_side_section_folded` 与 `app_space_collapsed` 两把钥匙**均无记录**才介入；计算成功后物化写入（哪怕写 `[]`），防止会话进行中默认状态在用户眼前自己跳
   - 分区级：比较快速对话段与各工作区 items 的 max(timeOf)，最近活动所在段展开、另一段加入 foldedSections
   - 工作区级：展开「全局最近会话所在空间」+ 当前路由 `sid` 所属空间（深链不把目标藏进折叠空间），其余加入 collapsedSpaces；归档区不参与
   - 例外：`sec.single` 扁平态下 spaces 段体恒渲染，只算 solo 一侧；一条会话都没有则不写 key 不折叠
3. 与搜索态无冲突（secHidden/spaceHidden 已强制搜索态展开）。

## 风险与已知限制

- 权限页保存角色菜单是全量替换绑定，管理员漏勾组头 → 该角色组头消失到下次重启（回填兜底）。本期不做「组头跟随成员自动勾」，记录为已知限制。
- 自定义菜单恰好用 sort 18/39 时组归属不定（概率低，验证时留意）。
- 用户曾保存过自定义侧栏顺序的账号：区间归属保证组头位置稳定（见改动 2.2）。

## 验证

**后端**：`mvn -q compile`；`SPRING_PROFILES_ACTIVE=local mvn spring-boot:run` 连续重启两次——第二次无「已补齐内置菜单」日志、`SELECT COUNT(*) FROM c_ai_menu WHERE render_as='group'` 恒为 2、`menu_id LIKE 'menu-group%'` 绑定行数不变；`/auth/me` 的 menus 含两个 group 项（sortOrder 18/39）。
**前端**：`cd web && npm run build && npm test`；`npm run dev`（localhost:5800）浏览器验证：
1. superadmin：出现两组成头、管理默认收起；展开→刷新保持；收起时租户待审角标上浮到组头；编辑态全行可拖；56px 折叠态组头退分隔线；窄窗抽屉正常；长按不误触折叠
2. 普通用户账号：只见工作台组头（空组防御）
3. 会话区：无痕窗口（清 localStorage）登录「最近会话在工作区 A」账号——快速对话收起、A 展开直出会话、其余空间收起；手动操作后刷新保持；深链 `/chat?sid=X` 的 X 所在空间不被折叠

## 实施顺序（三刀各自可独立验证，各一个 commit）

1. 后端 seed 刀（改动 1，含 existingMenuIds 修复）——合入后侧栏即出现静态分组，RBAC/幂等风险全部在此消化
2. 前端折叠刀（改动 2）——依赖刀 1 的组头数据
3. 会话区默认展开刀（改动 3）——与刀 2 无耦合，可并行
