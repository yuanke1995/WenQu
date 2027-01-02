<template>
  <div class="app-root" :class="{ 'is-narrow': isNarrow }">
    <!-- 左侧边栏：logo / 导航 / 最近会话 / 底部用户区（可折叠为图标条）
         窄屏下由 CSS 整体变为左侧抽屉（position:fixed + translateX），**不改 DOM 结构**——
         会话搜索防抖、分组折叠、批量模式、游标分页、置顶/重命名/删除约 200 行逻辑若另建
         抽屉组件就得复制或抽 composable，两份实现必然漂移。
         collapsed 是 PC 的持久化偏好（用户在桌面折叠过侧栏后窄屏会全是小圆点），窄屏用
         `collapsed && !isNarrow` 挡掉。
         mobileShell（触屏 H5 外壳）下整个退场：菜单/会话列表由 MobileSessionSheet 承担，
         那里的会话行与操作与抽屉同源 store、同一组接口，但形态是移动的——不让 PC 抽屉
         出现在 H5 里（横屏时它还会以常驻栏形态直接摊在左侧）。 -->
    <aside v-if="!mobileShell" class="side" :class="{ collapsed: collapsed && !isNarrow, open: sideOpen }">
      <!-- 图标轨：品牌 + 对话入口 + 主导航（图标）+ 收起。常驻不收起；面板收起后它仍在 -->
      <div class="rail">
        <a-tooltip title="问渠" placement="right"><BrandMark :size="26" class="rail-logo" data-brand-anchor /></a-tooltip>
        <a-tooltip title="问答" placement="right">
          <button class="rail-btn" :class="{ active: route.path === '/chat' }" aria-label="问答" @click="openChatFromRail">
            <message-outlined />
          </button>
        </a-tooltip>
        <!-- 折叠态补回面板里被隐藏的三个入口：新建对话、搜索会话、配置引导 -->
        <a-tooltip v-if="collapsed" title="新建对话" placement="right">
          <button class="rail-btn" aria-label="新建对话" @click="newChat()"><plus-outlined /></button>
        </a-tooltip>
        <a-tooltip v-if="collapsed" :title="'搜索会话（' + shortcutLabel() + '）'" placement="right">
          <button class="rail-btn" :aria-label="'搜索会话（' + shortcutLabel() + '）'" @click="openPalette"><search-outlined /></button>
        </a-tooltip>
        <a-tooltip v-if="collapsed && guideVisible" :title="guideEntryTitle" placement="right">
          <button class="rail-btn" :aria-label="guideEntryTitle" @click="guideOpen = true">
            <compass-outlined />
            <i v-if="pendingCount > 0" class="rail-dot"></i>
          </button>
        </a-tooltip>
        <a-tooltip v-for="m in railMenus" :key="m.id" :title="menuTitle(m)" placement="right">
          <button class="rail-btn" :class="{ active: isActive(m.path) }" :aria-label="menuTitle(m)"
                  @click="router.push(m.path)">
            <component :is="iconOf(m.icon)" />
            <i v-if="menuPending(m) || menuMuted(m)" class="rail-dot"></i>
            <span v-if="railBadge(m)" class="rail-badge">{{ railBadge(m) }}</span>
          </button>
        </a-tooltip>
        <div class="rail-sp"></div>
        <a-tooltip v-if="collapsed" :title="themeState === 'dark' ? '切换到亮色主题' : '切换到暗色主题'" placement="right">
          <button class="rail-btn" :aria-label="themeState === 'dark' ? '切换到亮色主题' : '切换到暗色主题'" @click="toggleTheme">
            <svg v-if="themeState === 'dark'" class="theme-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <circle cx="12" cy="12" r="4" />
              <path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41-1.41M2 12h2M20 12h2M4.93 19.07l1.41-1.41M17.66 6.34l1.41-1.41" />
            </svg>
            <svg v-else class="theme-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z" />
            </svg>
          </button>
        </a-tooltip>
        <!-- 折叠按钮与头像之间留一段空白 + 分隔线，避免点折叠时误点个人设置；
             动画的 180ms 内禁用折叠按钮，防止宽度过渡期间热区漂移导致误触 -->
        <div v-if="collapsed" class="rail-sep" aria-hidden="true"></div>
        <a-tooltip :title="collapsed ? '展开导航' : '收起导航'" placement="right">
          <button class="rail-btn rail-fold" :class="{ busy: foldBusy }" :disabled="foldBusy"
                  :aria-label="collapsed ? '展开导航' : '收起导航'" @click="toggleFold">
            <right-outlined v-if="collapsed" />
            <left-outlined v-else />
          </button>
        </a-tooltip>
        <a-tooltip v-if="collapsed" title="个人设置" placement="right">
          <button class="rail-av" aria-label="个人设置" @click="goProfile">
            <UserAvatar :avatar="userAvatar" :name="userName" :size="26" />
          </button>
        </a-tooltip>
      </div>

      <!-- 导航面板：工作区 / 新建对话 / 会话搜索 / 会话树 / 侧栏编辑。收起时整块隐藏（rail 仍在） -->
      <div class="side-panel">
      <div class="side-logo">
        <span v-if="!collapsed" class="logo-name">导航</span>
        <!-- 侧栏的「形态操作」组：编辑 + 折叠，用容器整体靠右（.side-logo-ops margin-left:auto）。
             必须成组包起来，而不是各自 margin-left:auto —— 后者只推走了折叠按钮，
             编辑按钮留在「问渠」旁、像品牌名的后缀。成组后两者真正相邻且不与品牌名抢位。
             编辑放这里而非底部那排（通知/主题/退出）：那是全局动作区；
             「改这列菜单」是侧栏自身的形态操作，与折叠同属一类。
             也曾试过放导航组末尾：混在菜单列表里像第 11 个功能入口，用户会预期点了跳页
             （实际是切换形态），且紧贴「搜索会话」视觉上像搜索框的附属按钮。
             展开态下这组默认**隐身**、鼠标移到 logo 行才浮现（无边框裸图标，样式见 .side-logo-ops）：
             logo 行平时只留品牌名。隐身不等于丢入口——长按菜单区同样进编辑态
             （见 onNavPressStart），纯触屏则恒显（没有 hover 就没有第二次机会）。
             编辑按钮折叠态不渲染：56px 图标条里既无文字可排也无开关可拨；
             折叠按钮则必须在（折叠态它的图标就是品牌标，是唯一的展开入口），
             但**编辑态里隐身**（.slot-hidden，见样式）：折叠本来就会结束编辑（toggleFold 里
             exitNavEdit），点它等于「取消编辑」，留着只会误点。
             注意是「隐身留位」而不是 v-if 摘掉：摘掉后整组靠右对齐，✓ 会右移 28px
             正好补进折叠图标原来的格子，用户「点别处」一按就退出编辑态，
             看着就像图标自己消失了。留位后进/出编辑态图标都不挪位。
             navEditing 时整组常显（pinned）——正用着的工具条不能因为鼠标移开就消失。 -->
        <div class="side-logo-ops" :class="{ pinned: navEditing }">
          <button v-if="!collapsed" class="app-icon-btn" :class="{ on: navEditing }"
                  :disabled="navEditLoading"
                  :title="navEditing ? '完成侧栏编辑' : '编辑侧栏（调整顺序与显示）'"
                  @click="toggleNavEdit">
            <a-spin v-if="navEditLoading" :spinning="true" size="small" />
            <check-outlined v-else-if="navEditing" />
            <unordered-list-outlined v-else />
          </button>
        </div>
      </div>

      <!-- 长按菜单区 0.5s = 直接进编辑态（入口平时隐身，触屏更没有 hover，手势是常驻通道）。
           pointerdown 挂在 nav 这一层而不是逐项绑：菜单项/分组标题/引导入口全覆盖，
           将来加菜单也不用记得补。click.capture 是给长按后那次抬手点击兜底的（必须吞掉）。 -->
      <nav ref="navEl" class="side-nav" @transitionend="onFlipEnd"
           @pointerdown="onNavPressStart" @contextmenu="onNavContextMenu"
           @click.capture="onNavClickCapture">
        <button class="nav-item" :class="{ active: isActive('/chat') && !route.query.sid }" title="新建对话" @click="navEditing ? null : newChat()">
          <plus-outlined />
          <span v-if="!collapsed">新建对话</span>
        </button>
        <!-- 常规导航入口在左侧图标轨（.rail）里；面板内只剩编辑态行
             （编辑态取 navEditRows——全集含被隐藏项，否则隐藏项再也打不回来）。
             renderAs：sidebar=可点入口；group=分组标题；tab=页内 Tab；hidden=纯权限容器。 -->
        <template v-if="showNavEditor">
        <template v-for="m in navEditRows" :key="m.id">
          <!-- 编辑态：整行是编辑控件（拖拽把手 + 显隐开关），不再是导航按钮。
               data-id 是 FLIP 量位置与落点判定的唯一依据，必须挂在行根元素上。 -->
          <div class="nav-edit-row"
               :data-id="m.id"
               :class="{ off: m.hidden, dragging: editDragId === m.id }"
               @pointerdown="onEditPointerDown(m.id, $event)">
            <span class="nav-edit-grip" aria-hidden="true">⋮⋮</span>
            <component :is="iconOf(m.icon)" class="nav-edit-ic" />
            <span class="nav-edit-name">{{ m.name }}</span>
            <a-switch size="small" :checked="!m.hidden"
                      @pointerdown.stop @click.stop @change="toggleHidden(m.id, $event)" />
          </div>
        </template>
        </template>

        <!-- 配置引导入口（导航组末尾——辅助层功能不占 logo 下的黄金位，必配的醒目性
             由菜单「待配置」tag 与对话页欢迎卡承担）：
             只统计聊天必需的两步（进度 N / 2）；知识库属于可选增强，只在其菜单上提示，
             不进入这条计数，避免只聊天的用户永远看到一条消不掉的待办。
             聊天就绪即消失，对已配好的存量用户零打扰 -->
        <button v-if="guideVisible" class="nav-item guide-entry"
                :title="guideEntryTitle" @click="guideOpen = true">
          <compass-outlined />
          <span v-if="!collapsed" class="guide-entry-text">配置引导</span>
          <span v-if="!collapsed" class="guide-count">{{ chatDoneCount }} / 2</span>
          <i v-if="pendingCount > 0" class="nav-dot"></i>
        </button>

        <!-- 编辑态操作条：只在编辑态出现（入口在 logo 行，见 .side-logo-ops）。
             单行按钮、不额外占高度；提示语从常驻文案降为 title ——
             两行式版本会把侧栏顶高 43px、连带下方会话列表整体下移，
             而行内的拖拽把手与开关本身已自解释，不必常驻。 -->
        <div v-if="showNavEditor" class="nav-edit-bar" title="拖动行可调整顺序，开关控制显隐">
          <div class="nav-edit-ops">
            <a-popconfirm title="恢复到系统默认顺序，并把隐藏项全部显示出来，确定？"
                          ok-text="恢复" cancel-text="取消" @confirm="resetNavDefault">
              <button class="nav-edit-btn ghost" :disabled="navEditSaving">恢复默认</button>
            </a-popconfirm>
            <!-- 主操作给实心：未改动时是禁用态，一眼能看出「现在按了没反应」是有意的 -->
            <button class="nav-edit-btn primary"
                    :disabled="navEditSaving || !navEditDirty" @click="saveNavLayout">
              {{ navEditSaving ? '保存中' : '保存' }}
            </button>
          </div>
        </div>
      </nav>

      <!-- 会话搜索（防抖走后端 keyword 检索：标题/消息内容模糊匹配）。
           搜索框在「任务 / 工作区」两个分区之上：它过滤的是整棵会话树，不是某一个工作区。 -->
      <div v-if="!collapsed" class="sess-search-wrap">
        <search-outlined class="sess-search-ic" />
        <input ref="searchInputRef" v-model="searchKw" class="sess-search" :placeholder="'搜索会话… ' + shortcutLabel()"
               @input="onSearchInput" />
        <button class="sess-search-pal" type="button" :title="'打开命令面板（' + shortcutLabel() + '）'"
                :aria-label="'打开命令面板（' + shortcutLabel() + '）'" @click="openPalette">
          <search-outlined />
        </button>
        <button v-if="searchKw" class="sess-search-clear" title="清除搜索" @click="clearSearch"><close-outlined /></button>
      </div>

      <!-- 移动到工作区：会话菜单进入；产物随会话一起走，文件留在旧工作区（note 说清） -->
      <MoveToWorkspaceModal v-model:open="moveOpen"
                            :projects="moveProjects"
                            :current-id="moveTarget ? (moveTarget.workspaceId || '') : ''"
                            title="移动对话到工作区"
                            :note="MOVE_SESSION_NOTE"
                            :saving="moveSaving"
                            @moved="doMoveSession" />

      <!-- 新建工作区：选本机目录（可多个），首个为主目录 -->
      <NewWorkspaceDialog v-model:open="newWsOpen" @created="onLocalWsCreated" @pick-device="openLocalDevice" />

      <!-- 这台电脑：设备一旦认出来就锁定，界面不提供改成别的电脑的入口。
           只有从未识别、或本机设备被撤销后，才需要一次性选择 -->
      <a-modal v-model:open="localDeviceOpen" title="这台电脑" :footer="null">
        <div style="color:var(--app-text2);font-size:12px;line-height:1.7;margin-bottom:10px">
          侧栏只显示这台电脑绑定的工作区。别的电脑上的工作区仍保留，不会删除；换到那台电脑登录即可看到。
        </div>
        <template v-if="!needPick">
          <div style="font-size:13px;padding:8px 0">
            当前这台电脑：<strong>{{ currentDeviceName }}</strong>
            <span style="color:var(--app-text3);font-size:12px"> · {{ currentDeviceOnline ? '在线' : '离线' }}</span>
          </div>
          <div style="display:flex;justify-content:flex-end;margin-top:16px">
            <a-button @click="localDeviceOpen = false">关闭</a-button>
          </div>
        </template>
        <template v-else>
          <div style="color:var(--app-text2);font-size:12px;margin-bottom:8px">
            还没认出这台电脑（或原来的执行器已被撤销）：选一台在线设备。
          </div>
          <!-- 候选只列当前账号名下且在线的那批。一台电脑可以绑多个账号，但这个账号没配过就会是空的 -->
          <div v-if="!localDevices.length" style="color:var(--app-text2);font-size:12px;line-height:1.7;margin-bottom:8px">
            这台电脑上的执行器还没连当前账号。在终端跑一次配对（web 目录下 <code>npm run agent:pair</code>，
            连线上用 <code>npm run agent:pair:prod</code>），用当前账号确认后几秒内生效；
            同一台电脑已配过别的账号也不影响。
          </div>
          <a-select v-model:value="localDevicePicked" style="width:100%" :options="localDeviceOptions"
                    placeholder="选择一台在线设备"
                    not-found-content="当前账号在这台电脑上还没有在线的执行器" />
          <div style="display:flex;justify-content:flex-end;gap:8px;margin-top:16px">
            <a-button @click="localDeviceOpen = false">取消</a-button>
            <a-button type="primary" :loading="localDeviceSaving" @click="saveLocalDevice">保存</a-button>
          </div>
        </template>
      </a-modal>

      <!-- 删除工作区：只摘归属，本机文件不动 -->
      <DeleteProjectModal v-model:open="delOpen"
                          :project-name="delTarget ? (delTarget.name || '未命名工作区') : ''"
                          :saving="delSaving"
                          @confirm="doDeleteProject" />

      <!-- 批量操作条：进入批量模式才出现，紧贴列表上方，作用于已加载的会话 -->
      <div v-if="!collapsed && batchMode" class="sess-batch-bar">
        <span class="batch-count">已选 {{ batchSel.size }}</span>
        <span class="batch-actions">
          <button class="batch-btn" @click="toggleSelectAll">{{ allSelected ? '取消全选' : (sessionStore.hasMore ? '全选(已加载)' : '全选') }}</button>
          <button class="batch-btn danger" :disabled="!batchSel.size" @click="confirmBatchDelete">删除</button>
          <button class="batch-btn" @click="exitBatchMode">取消</button>
        </span>
      </div>

      <!-- 会话树（折叠态圆点 / 分区头 / 工作区头 / 会话行 / 空态）：见 ./layout/SidebarTree.vue -->
      <SidebarTree />

      <!-- 右键菜单：会话行与工作区头共用一份浮层，锚点跟着光标走。
           直接自绘 fixed 容器 + a-menu：antd 的 a-dropdown 必须有真实触发器，
           0×0 受控锚点实测点不出来；Teleport 到 body 也避开侧栏 overflow/transform 的影响。
           动作仍交给 sessionMenu / spaceMenu，避免右键与 ⋯ 两套文案漂移。 -->
      <Teleport to="body">
        <div v-if="ctxMenu.open" ref="ctxMenuEl" class="ctx-menu"
             :style="{ left: ctxMenu.x + 'px', top: ctxMenu.y + 'px' }"
             @contextmenu.prevent>
          <a-menu v-if="ctxMenu.kind === 'session'" @click="onCtxSessionMenu">
            <a-menu-item key="rename"><edit-outlined /> 重命名</a-menu-item>
            <a-menu-item key="favorite">
              <star-filled v-if="ctxMenu.target && ctxMenu.target.isFavorite === 1" /><star-outlined v-else />
              {{ ctxMenu.target && ctxMenu.target.isFavorite === 1 ? '取消收藏' : '收藏' }}
            </a-menu-item>
            <a-menu-item key="export"><download-outlined /> 导出 Markdown</a-menu-item>
            <a-menu-item key="share"><share-alt-outlined /> 分享</a-menu-item>
            <a-menu-item v-if="ctxMenu.target && ctxMenu.target.shared" key="share-manage"><share-alt-outlined /> 分享管理</a-menu-item>
            <a-menu-item key="move"><folder-open-outlined /> 移动到工作区…</a-menu-item>
            <a-menu-item key="archive"><inbox-outlined /> 归档</a-menu-item>
            <a-menu-item key="batch"><check-square-outlined /> 批量管理</a-menu-item>
            <a-menu-divider />
            <a-menu-item key="delete" danger><delete-outlined /> 删除</a-menu-item>
          </a-menu>
          <a-menu v-else @click="onCtxSpaceMenu">
            <a-menu-item key="open" :disabled="ctxMenu.target && ctxMenu.target.virtual"><folder-open-outlined /> 进入工作区</a-menu-item>
            <a-menu-item key="folder" :disabled="ctxMenu.target && ctxMenu.target.virtual"><export-outlined /> 在电脑上打开</a-menu-item>
            <a-menu-item key="rename" :disabled="ctxMenu.target && ctxMenu.target.virtual"><edit-outlined /> 重命名</a-menu-item>
            <a-menu-divider />
            <a-menu-item v-if="ctxMenu.target && ctxMenu.target.status === 'archived'" key="restore"><reload-outlined /> 恢复</a-menu-item>
            <a-menu-item v-else key="archive"><inbox-outlined /> 归档</a-menu-item>
            <a-menu-item v-if="ctxMenu.target && !ctxMenu.target.isConversation" key="delete" danger><delete-outlined /> 删除工作区</a-menu-item>
          </a-menu>
        </div>
      </Teleport>

      <!-- 侧栏底部（个人入口 / 通知铃铛 / 主题 / 退出）：见 ./layout/SidebarFoot.vue -->
      <SidebarFoot @profile="goProfile" @logout="doLogout" @notif-center="goNotifCenter" @notif-settings="goNotifSettings" />
      </div><!-- /side-panel -->
    </aside>

    <!-- 配置引导抽屉：常驻入口点开，清单含向量模型项（scope=all）；跳转前由组件 emit close 关闭 -->
    <a-drawer v-model:open="guideOpen" placement="left" :width="400" title="配置引导"
              :body-style="{ padding: '12px 18px 14px' }">
      <SetupGuide scope="all" variant="plain" @close="guideOpen = false" />
    </a-drawer>

    <!-- 拖拽幽灵行：fixed 定位贴指针，走 transform 合成层。放 body 上是因为
         .side 有 overflow:hidden（折叠/窄屏抽屉态要裁），留在侧栏内幽灵会被切掉一角。
         editDragId 复位即销毁，与占位行的区别是它半透明浮着、原行留虚线框占位。 -->
    <teleport to="body">
      <div v-if="dragRow && ghostBox"
           class="nav-edit-ghost"
           :style="{ left: ghostBox.left + 'px', width: ghostBox.width + 'px', transform: `translateY(${ghostTop}px)` }">
        <span class="nav-edit-grip" aria-hidden="true">⋮⋮</span>
        <component :is="iconOf(dragRow.icon)" class="nav-edit-ic" />
        <span class="nav-edit-name">{{ dragRow.name }}</span>
      </div>
    </teleport>

    <!-- 抽屉遮罩：窄屏点它关闭侧栏。放在 aside 之后（z-index 更低），保证点击穿透到遮罩而非抽屉 -->
    <div v-if="!mobileShell && isNarrow && sideOpen" class="side-mask" @click="sideOpen = false"></div>

    <!-- 主内容区：窄屏/H5 外壳顶部插入移动顶栏（菜单 / 会话标题 / 搜索 / 新建 / 帮助[ / 通知]）
         mobileShell 单独判：手机横屏（约 900px）不是「窄屏」但仍是 H5，顶栏与 H5 菜单必须还在 -->
    <div class="main">
      <MobileTopBar v-if="isNarrow || mobileShell" :notif="mobileShell" :unread="unreadCount"
                    @toggle-side="onMenuEntry" @search="openSideSearch" @new-chat="newChat"
                    @notif="notifSheetOpen = true" />
      <!-- 连通性：本机断网与服务器不通分开说一行。放在内容区之上而不是各处 toast——
           「现在问不了」是持续状态，闪一条就没了会让人反复试 -->
      <NetBanner />
      <!-- 平台公告横幅（按租户发布，danger 级别常驻不可关）：与断网横幅同一层级——「平台要停机」是持续状态 -->
      <AnnouncementsBar />
      <!-- 新租户首登引导：只在 /chat、只对非 default 租户的管理员、五项全按真实数据判定 -->
      <TenantOnboardingCard />
      <div class="main-body">
        <!-- 统一命令面板（⌘K / Ctrl+K）：入口复用侧栏搜索与 navMenus 真源，不另建菜单表 -->
        <teleport to="body">
          <div v-if="paletteOpen" class="cmd-pal" @keydown="onPaletteKeydown">
            <div class="cmd-backdrop" @click="paletteOpen = false"></div>
            <div class="cmd-box" role="dialog" aria-modal="true" aria-label="快速查找与操作">
              <div class="cmd-input-row">
                <search-outlined class="cmd-ic" />
                <input ref="paletteInputRef" v-model="paletteQuery" class="cmd-input"
                       placeholder="搜索会话、页面，或执行操作…" aria-label="搜索会话、页面或操作" />
                <kbd>Esc</kbd>
              </div>
              <div ref="paletteListRef" class="cmd-list">
                <template v-for="g in paletteGroups" :key="g.key">
                  <div v-if="g.rows.length" class="cmd-group">{{ g.label }}</div>
                  <button v-for="r in g.rows" :key="r.key" type="button" class="cmd-row"
                          :class="{ hi: paletteRowHi(r.key) }"
                          @mousemove="paletteHi = paletteIndexOf(r.key)"
                          @click="runPaletteRow(r)">
                    <component :is="r.icon" class="cmd-row-ic" />
                    <span class="cmd-row-t">{{ r.name }}</span>
                    <span v-if="r.sub" class="cmd-row-s">{{ r.sub }}</span>
                    <kbd v-if="r.kbd" class="cmd-kbd">{{ r.kbd }}</kbd>
                  </button>
                </template>
                <div v-if="!paletteFlat.length" class="cmd-empty">没有匹配的会话或操作</div>
              </div>
              <div class="cmd-foot"><span>↑↓ 选择</span><span>Enter 打开</span><span>Esc 关闭</span></div>
            </div>
          </div>
        </teleport>
        <DesktopOnlyGuard v-if="isNarrow || mobileShell" :path="route.path">
          <router-view />
        </DesktopOnlyGuard>
        <router-view v-else />
      </div>
    </div>

    <!-- 全局帮助入口：右下角悬浮「?」，任意页面就抽屉读手册（帮助中心整页 /help 上不重复出现） -->
    <HelpFab />

    <!-- ==================== H5 外壳（触屏）的菜单 ====================
         就是 /m/chat 左上角那个会话 sheet：会话列表（含置顶/重命名/删除/导出）+ 壳外入口
         （个人设置/帮助中心/我的产物/知识库/主题/退出）。非对话页点菜单按钮或「搜索会话」
         都开它——H5 里「左上角菜单」只有这一种形态，PC 抽屉不再出现。
         桌面与「鼠标用户拖窄窗口」mobileShell 恒 false，DOM 与行为零改动。 -->
    <MobileSessionSheet v-if="mobileShell" ref="shellSheetRef" :open="sessionsOpen"
                        :current-id="route.query.sid || ''"
                        @close="sessionsOpen = false"
                        @select="onSheetSelect" @new-chat="onSheetNewChat"
                        @profile="goShellPage('/profile')" @help="goShellPage('/help')"
                        @artifacts="goShellPage('/artifacts')" @knowledge="goShellPage('/knowledge')" />
    <!-- 通知 sheet：与侧栏铃铛 popover 同一份取数实例（provide 在 script 里） -->
    <MobileNotifSheet v-if="mobileShell" :open="notifSheetOpen" @close="notifSheetOpen = false" />
  </div>
</template>

<script setup>
import { STORAGE_KEYS } from '../utils/storageKeys.js'
import { EVENTS } from '../utils/events.js'
import { computed, nextTick, onMounted, onUnmounted, provide, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import { PlusOutlined, MessageOutlined, RobotOutlined, FolderOutlined, BarChartOutlined, SettingOutlined, ExperimentOutlined, DashboardOutlined,
         TeamOutlined, CompassOutlined, LeftOutlined,
         LogoutOutlined, UserOutlined, DatabaseOutlined, SafetyOutlined, AppstoreOutlined, FileOutlined,
         FileTextOutlined, SearchOutlined, CloseOutlined, PushpinOutlined, MoreOutlined, EditOutlined, StarFilled, StarOutlined,
         CheckOutlined, CheckSquareOutlined, QuestionCircleOutlined, PieChartOutlined, ShareAltOutlined,
         RightOutlined, DownOutlined, BellOutlined, UnorderedListOutlined,
         ClockCircleOutlined, DeleteOutlined, DownloadOutlined, FolderOpenOutlined, InboxOutlined, ReloadOutlined,
         ArrowsAltOutlined, ShrinkOutlined, SafetyCertificateOutlined, ApartmentOutlined,
         ExportOutlined } from '@ant-design/icons-vue'
import { logoutApi, listProjects, getTenantPendingCount } from '../api'
import { themeState, toggleTheme } from '../utils/theme'
import { authUser, ensureAuth, isAdminSync, isSuperadminSync, clearAuth, tenantStateSync, profileSync } from '../utils/auth'
import { marketUpdateCount, refreshMarketUpdates } from '../utils/marketUpdates'
import { chatDone, chatDoneCount, chatReady, defaultReady, embeddingReady, pendingCount,
         refreshSetupGuide, setupGuide } from '../utils/setupGuide'
import { sessionStore, loadSessions, loadTasks, loadSpaceMore, collapseSpace, reloadSpace, toggleArchived,
         chatStreams, procSessions, startProcBadgePoll, stopProcBadgePoll, startSessionTabSync, stopSessionTabSync, resetSessionStore } from './store'
import { isNarrow, mobileShell } from '../h5/mobile'
import BrandMark from '../components/BrandMark.vue'
import UserAvatar from '../components/UserAvatar.vue'
import HelpFab from '../components/HelpFab.vue'
import MobileTopBar from '../h5/MobileTopBar.vue'
import NetBanner from '../components/NetBanner.vue'
import AnnouncementsBar from '../components/AnnouncementsBar.vue'
import TenantOnboardingCard from '../components/TenantOnboardingCard.vue'
import MobileSessionSheet from '../h5/MobileSessionSheet.vue'
import MobileNotifSheet from '../h5/MobileNotifSheet.vue'
import DesktopOnlyGuard from '../h5/DesktopOnlyGuard.vue'
import SetupGuide from '../components/SetupGuide.vue'
import MoveToWorkspaceModal from '../components/MoveToWorkspaceModal.vue'
import NewWorkspaceDialog from '../components/NewWorkspaceDialog.vue'
import DeleteProjectModal from '../components/DeleteProjectModal.vue'
import SidebarTree from './layout/SidebarTree.vue'
import SidebarFoot from './layout/SidebarFoot.vue'
import { useNavEdit } from './layout/useNavEdit'
import { useSidebarTree, foldEnter, foldLeave, foldDone } from './layout/useSidebarTree'
import { useSidebarActions, useProjectActions, useContextMenu, MOVE_SESSION_NOTE } from './layout/useSidebarActions'
import { useSidebarNotif } from './layout/useSidebarNotif'
import './app.css'

const route = useRoute()
const router = useRouter()

const isAdmin = ref(isAdminSync())
// 侧栏显示名：读 auth.js 的响应式镜像——个人设置改完昵称 ensureAuth(true) 后这里立即跟着变，无需刷新
const userName = computed(() => {
  const i = authUser.value
  return ((i && (i.username || i.user)) || '')
})
// 头像同理做空安全：身份就绪前 authUser 可能为 null（守卫时序已被 router.js 收口，
// 此处防御模板直读 .avatar 抛 Cannot read properties of null）
const userAvatar = computed(() => {
  const i = authUser.value
  return (i && i.avatar) || ''
})
/**
 * 底部身份副行：租户 + 角色。单租户部署且非管理员时不显示，避免给存量部署加噪音。
 * 平台管理员恒显示（default 时「平台管理员」，非 default 时「租户名 · 平台管理员」），
 * 否则自己身处哪个租户这件事在界面上完全不可见。
 */
const footMeta = computed(() => {
  const t = tenantStateSync()
  if (!t) return ''
  const role = t.superadmin ? '平台管理员' : (isAdmin.value ? '管理员' : '')
  if (t.isDefault) return role
  return role ? `${t.name} · ${role}` : t.name
})
const tenantTitle = computed(() => {
  const t = tenantStateSync()
  if (!t) return ''
  return t.superadmin
    ? `当前租户：${t.name}（平台管理员，跨租户视图）`
    : `当前租户：${t.name}`
})

// 侧边栏菜单：/auth/me 下发的菜单树（顶级渲染为导航项；子级预留，当前侧边栏一层平铺）
const ICONS = {
  MessageOutlined, RobotOutlined, DatabaseOutlined, TeamOutlined, BarChartOutlined,
  ExperimentOutlined, SafetyOutlined, SettingOutlined, AppstoreOutlined, PlusOutlined,
  FolderOutlined, UserOutlined, FileOutlined, FileTextOutlined, QuestionCircleOutlined,
  PieChartOutlined, SafetyCertificateOutlined, ApartmentOutlined, DashboardOutlined
}
const iconOf = name => ICONS[name] || FileOutlined
// ensureAuth 填充的是模块级缓存（非响应式），故挂载后显式赋值
const navMenus = ref([])
// 图标轨：只渲染可点的 sidebar 菜单（group 是无入口的分组标题，不进轨）
const railMenus = computed(() => (navMenus.value || []).filter(m => m && m.renderAs !== 'group' && m.path))
// 轨道上的计数角标沿用原侧栏口径（租户待开通 / 市场可更新），避免状态在折叠后消失
const railBadge = m => {
  if (m.path === '/tenants') return tenantPending.value || 0
  if (m.path === '/market') return marketUpdateCount.value || 0
  return 0
}

/**
 * 菜单树 → 侧栏可见项。挂载首拉与保存后重拉共用这一份，避免两处 filter 各写一遍。
 * 某一项占不占侧栏位是菜单表的数据：visible=0 的行服务端不下发，tab/hidden 型在此处不渲染。
 * 刻意不为某个路径开前端例外 —— 那样管理员在「权限管理」里把菜单改回显示也没用，只能改代码。
 */
const ENTERPRISE_NAV_PATHS = new Set(['/tenants'])

const sidebarMenusOf = menus => (menus || [])
  .filter(m => m && (m.renderAs === 'group' || (m.renderAs !== 'tab' && m.renderAs !== 'hidden' && m.path)))
  // 标准档把企业面整体收掉：侧栏不出现，直链由路由守卫拦回对话页。
  .filter(m => profileSync() !== 'standard' || !ENTERPRISE_NAV_PATHS.has(m.path))

async function reloadMenus () {
  const info = await ensureAuth(true)
  // 侧栏只渲染 sidebar + group；tab 由宿主页（AgentsHubPage 等）按 parentId 取用，hidden 纯权限容器
  // group 无 path 也保留（title 渲染用 name）；menuPending/menuTitle 对无 path 菜单天然安全
  navMenus.value = sidebarMenusOf(info && info.menus)
}

// ==================== 侧栏折叠（持久化） ====================
// 读写在 try 里：存储被禁（cookie 全禁/安全策略）时 setup 顶层裸奔会当场抛错整壳白屏，
// 兜底成默认态只是丢了记忆，页面照用
const collapsed = ref((() => { try { return localStorage.getItem(STORAGE_KEYS.SIDEBAR_COLLAPSED) === '1' } catch (e) { return false } })())

// ==================== 会话搜索（300ms 防抖走后端 keyword 检索） ====================
const searchKw = ref('')
let searchTimer = null
// 会话区滚动容器：换搜索词（或清空）后回到顶部，否则用户停在上一屏的位置，
// 看到的是「搜索结果之外」的旧区域，像是搜索没生效
const sessionsEl = ref(/** @type {any} */ (null))
const scrollSessionsTop = () => { if (sessionsEl.value) sessionsEl.value.scrollTop = 0 }
const onSearchInput = () => {
  clearTimeout(searchTimer)
  searchTimer = setTimeout(async () => {
    await loadSessions(searchKw.value.trim())
    scrollSessionsTop()
  }, 300)
}
const clearSearch = () => {
  searchKw.value = ''
  clearTimeout(searchTimer)
  loadSessions('')
  scrollSessionsTop()
}
onUnmounted(() => {
  clearTimeout(searchTimer)
  clearTimeout(foldTimer)
  stopSessionTabSync()
  stopProcBadgePoll()
})

// ==================== 域模块 ====================
const navEdit = useNavEdit({ message, collapsed, toggleFold: () => toggleFold(), navMenus, reloadMenus })
const tree = useSidebarTree({ searchKw })

// 侧栏折叠：收起时顺带结束侧栏编辑（折叠是用户明确表示「收起这列」，编辑态跟着一起结束）。
// 不这么做的话，编辑行/操作条只判 navEditing 不判 collapsed，会挤进 56px 图标条——
// 带文字和开关的行在图标条里必然溢出。未保存的草稿直接丢弃，语义同「点编辑按钮退出」。
// 宽度过渡 180ms 内锁住折叠按钮：动画期间头像/折叠热区都在移动，连点或抬手偏移极易误点个人设置
const foldBusy = ref(false)
let foldTimer = null
function setCollapsed (value) {
  collapsed.value = value
  try { localStorage.setItem(STORAGE_KEYS.SIDEBAR_COLLAPSED, value ? '1' : '0') } catch (e) { /* 忽略：本次会话内仍然可用 */ }
  if (value) navEdit.exitNavEdit()
}
function toggleFold () {
  if (foldBusy.value) return
  foldBusy.value = true
  clearTimeout(foldTimer)
  foldTimer = setTimeout(() => { foldBusy.value = false }, 200)
  setCollapsed(!collapsed.value)
}
// 「问答」入口：进问答页的同时把收起的导航栏展开——点它图的是看会话列表，
// 折叠态下只跳路由不展开会让人再点一次折叠按钮
function openChatFromRail () {
  if (collapsed.value) setCollapsed(false)
  router.push('/chat')
}

const isActive = p => route.path === p
// 窄屏抽屉开合。不落 localStorage：抽屉是「当前这一秒的临时状态」，
// 刷新后默认关着才是符合预期的（记住它会让下次进来莫名其妙开着一个遮罩）
const sideOpen = ref(false)

// ==================== H5 外壳（触屏）的菜单 ====================
// 就是 /m/chat 那个会话 sheet（会话列表 + 壳外入口）。AppLayout 没有 chat 引擎，
// sheet 内部对「删除会话」做了回退（直接调接口），落点差异见 MobileSessionSheet 注释
const sessionsOpen = ref(false)
const notifSheetOpen = ref(false)
const shellSheetRef = ref(/** @type {any} */ (null))
// 顶栏菜单按钮：触屏开 H5 sheet，桌面窄窗口仍开抽屉
const onMenuEntry = () => {
  if (mobileShell.value) sessionsOpen.value = true
  else sideOpen.value = !sideOpen.value
}
// 选会话 / 新建 / 壳外页面：落点与移动壳一致——/chat 由路由守卫改写成 /m/chat（sid 随 query 透传）
const onSheetSelect = sid => {
  sessionsOpen.value = false
  router.push({ path: '/chat', query: { sid } }).catch(() => {})
}
const onSheetNewChat = () => { sessionsOpen.value = false; newChat() }
const goShellPage = path => { sessionsOpen.value = false; router.push(path).catch(() => {}) }

// 路由变化即关抽屉/关 sheet：窄屏下选完会话就该看到对话内容，而不是隔着一层遮罩。
// 转宽屏也必须关——遮罩是 fixed 的，留着会把整个宽屏盖住
watch(() => route.fullPath, () => {
  if (isNarrow.value) sideOpen.value = false
  sessionsOpen.value = false
  notifSheetOpen.value = false
})
watch(isNarrow, v => { if (!v) sideOpen.value = false })

// 顶栏「搜索」按钮：打开菜单并把光标送进搜索框。只打开的话用户的意图（找会话）没有一步到位，
// 还得再点一次输入框。抽屉是 transform 动画，等它到位再聚焦，否则聚焦动作发生在
// 元素还在屏外时会被浏览器忽略（H5 sheet 的聚焦节拍由 sheet 自己等，见其 focusSearch）
const searchInputRef = ref(/** @type {any} */ (null))
const openSideSearch = () => {
  if (mobileShell.value) {
    sessionsOpen.value = true
    if (shellSheetRef.value) shellSheetRef.value.focusSearch()
    return
  }
  sideOpen.value = true
  setTimeout(() => searchInputRef.value && searchInputRef.value.focus(), 260)
}

// ==================== 统一命令面板（⌘K / Ctrl+K） ====================
// 候选取自现有真源：会话树 = sessionStore.list（与侧栏一致），页面 = navMenus，操作 = 已有动作。
// 不另抄一份菜单表、不另造一套筛选语义；输入框的 /、# 候选面板仍归 useCommandPanels，两者不冲突。
const paletteOpen = ref(false)
const paletteQuery = ref('')
const paletteHi = ref(0)
const paletteInputRef = ref(/** @type {any} */ (null))
const paletteListRef = ref(/** @type {any} */ (null))
const isMacLike = () => typeof navigator !== 'undefined' && /Mac|iPhone|iPad/i.test(navigator.platform || '')
const shortcutLabel = () => isMacLike() ? '⌘ K' : 'Ctrl K'

const paletteActions = computed(() => [
  { key: 'act-new', group: '操作', name: '新建对话', sub: '开一段空白会话', icon: PlusOutlined, kbd: '',
    run: () => newChat() },
  { key: 'act-search', group: '操作', name: '搜索会话', sub: '按标题或内容找', icon: SearchOutlined, kbd: '',
    run: () => openSideSearch() },
  { key: 'act-theme', group: '操作', name: themeState.value === 'dark' ? '切换到亮色主题' : '切换到暗色主题',
    sub: '', icon: SettingOutlined, kbd: '', run: () => toggleTheme() },
  { key: 'act-profile', group: '操作', name: '个人设置', sub: '', icon: UserOutlined, kbd: '',
    run: () => goProfile() },
  ...(railMenus.value || []).map(m => ({
    key: 'nav-' + m.id, group: '页面', name: m.name, sub: '', icon: iconOf(m.icon), kbd: '',
    run: () => router.push(m.path)
  })),
  ...(() => {
    const seen = new Set()
    return (tree.allVisibleSessions.value || []).filter(s => {
      if (!s || !s.id || seen.has(s.id)) return false
      seen.add(s.id)
      return true
    }).slice(0, 80).map(s => ({
      key: 'sess-' + s.id, group: '会话', name: s.title || '新对话', sub: '',
      icon: MessageOutlined, kbd: '', run: () => openSession(s.id)
    }))
  })()
])
const paletteFiltered = computed(() => {
  const q = paletteQuery.value.trim().toLowerCase()
  const rows = q ? paletteActions.value.filter(r =>
    (r.name || '').toLowerCase().includes(q) || (r.sub || '').toLowerCase().includes(q)) : paletteActions.value
  // 操作与页面排在会话前面：空查询时先看到能做什么，会话按最近顺序接在后面
  return [...rows.filter(r => r.group === '操作'), ...rows.filter(r => r.group === '页面'),
    ...rows.filter(r => r.group === '会话').slice(0, 12)]
})
const paletteFlat = computed(() => paletteFiltered.value)
const paletteIndexOf = key => paletteFlat.value.findIndex(r => r.key === key)
const paletteGroups = computed(() => ['操作', '页面', '会话'].map(label => ({
  key: label, label, rows: paletteFlat.value.filter(r => r.group === label)
})))
const paletteRowHi = key => paletteFlat.value[paletteHi.value]?.key === key
const openPalette = () => {
  if (paletteOpen.value) return
  paletteOpen.value = true
  paletteQuery.value = ''
  paletteHi.value = 0
  nextTick(() => paletteInputRef.value?.focus?.())
}
const closePalette = () => { paletteOpen.value = false }
const runPaletteRow = r => {
  closePalette()
  r?.run?.()
}
const onPaletteKeydown = e => {
  const n = paletteFlat.value.length
  if (e.key === 'Escape') { e.preventDefault(); closePalette(); return }
  if (e.key === 'ArrowDown' && n) { e.preventDefault(); paletteHi.value = (paletteHi.value + 1) % n; return }
  if (e.key === 'ArrowUp' && n) { e.preventDefault(); paletteHi.value = (paletteHi.value - 1 + n) % n; return }
  if (e.key === 'Enter') {
    const r = paletteFlat.value[paletteHi.value]
    if (r) { e.preventDefault(); runPaletteRow(r) }
  }
}
const onPaletteHotkey = e => {
  if (!(e.metaKey || e.ctrlKey) || e.altKey || (e.key !== 'k' && e.key !== 'K')) return
  e.preventDefault()
  if (paletteOpen.value) closePalette()
  else openPalette()
}
onMounted(() => window.addEventListener('keydown', onPaletteHotkey))
onUnmounted(() => window.removeEventListener('keydown', onPaletteHotkey))
watch(paletteQuery, () => {
  paletteHi.value = 0
  nextTick(() => { if (paletteListRef.value) paletteListRef.value.scrollTop = 0 })
})

// 导航跳转。**仅窄屏**在 /chat 内切换会话时用 replace：
// 手机返回键是主导航，若每次切换会话都 push，A→B→C 连点三次后要按 3 次返回才能离开对话页。
// 宽屏保持 push —— 桌面有侧栏点选，用户几乎不用返回键，且 push 保留了「从别的页进对话」
// 与「对话内换会话」在历史里的可区分性，改了反而是行为变更。
const goChat = to => {
  const done = (isNarrow.value && route.path === '/chat') ? router.replace(to) : router.push(to)
  done.catch(() => {})
}
/**
 * 新建对话。workspaceId 可选：工作区右侧的 + 传该工作区 id；顶栏「新建对话」不传 = 快速对话。
 * 意图（目标工作区 + 预选智能体）是一次性的，交给聊天页消费。
 */
const newChat = (workspaceId = '') => {
  sessionStore.newChatIntent = { workspaceId: workspaceId || null, agentId: null }
  sessionStore.newChatTick++
  goChat('/chat')
}
const openSession = sid => goChat({ path: '/chat', query: { sid } })

// 菜单「分享」：切到该会话并让聊天页弹出分享面板。
// 信号必须**在路由切换之后**再发：聊天页是拿到路由才 loadHistory，弹窗的前置条件是
// messages 非空（同页 openShare 的守卫），先发信号会在历史到达前就被挡掉。
// 目标就是当前会话时 router.push 是 no-op（不产生新历史记录），行为与切会话一致。
const requestShareOpen = s => {
  if (!s || !s.id) return
  goChat({ path: '/chat', query: { ...route.query, sid: s.id } })
  sessionStore.shareOpenTick++
}

// 个人设置：独立页（默认模型三类 + 修改密码）
const goProfile = () => router.push('/profile')

// 分享管理（个人设置内的面板）：链接发出去后散在各处，这里是统一的回看/停用入口。
// 带 sid 定位到具体那一条，便于从侧栏分享标记直接跳到"就是这条"。
const openShareManage = sid =>
  router.push({ path: '/profile', query: sid ? { panel: 'shares', sid } : { panel: 'shares' } })

const actions = useSidebarActions({
  route, router, message, Modal, searchKw, allVisibleSessions: tree.allVisibleSessions,
  requestShareOpen, openShareManage
})
const projects = useProjectActions({ router, message })
const ctxMenuApi = useContextMenu({
  batchMode: actions.batchMode, sessionMenu: actions.sessionMenu, spaceMenu: projects.spaceMenu
})

// 工作区新建后的落点
const onLocalWsCreated = async id => {
  await loadSessions(undefined, { refreshProjects: true })
  if (id) router.push('/project/' + id)
}

const notifApi = useSidebarNotif({ router, goChat })
provide('wqNotif', notifApi.notif)

// ==================== 新手配置引导（侧栏入口 + 菜单 tag + 抽屉） ====================
// 状态口径见 utils/setupGuide.js：pendingCount 只统计聊天必需的两步；向量模型属于可选增强，
// 只在知识库菜单上以中性「未启用」提示，不进侧栏计数（否则只用对话的用户永远差一项）。
// loaded=false（首次对账未成功）一律不显示，避免给存量用户误报。
const guideOpen = ref(false)
const guideVisible = computed(() => setupGuide.loaded && pendingCount.value > 0)
// 聊天侧缺失项文案（tooltip / 入口标题用）
const chatPendingText = computed(() => {
  const parts = []
  if (!chatReady.value) parts.push('添加聊天模型')
  if (!defaultReady.value) parts.push('设置默认聊天模型')
  return parts.join('、')
})
const guideEntryTitle = computed(() => `配置引导 — 还差：${chatPendingText.value}`)
// 未完成对账（loaded=false）时一律按「不显示」处理：模块级状态刷新后初始为空，
// 此时 chatModels/embeddingCount 全空会被误读成「真的没配」，导致 tag 闪一下。
// 对话菜单的琥珀「待配置」只表示聊天阻塞；知识库用中性「未启用」，不制造待办压力。
const menuPending = m => !setupGuide.loaded ? false
  : (m.path === '/chat' && !chatDone.value)
const menuMuted = m => !setupGuide.loaded ? false
  : (m.path === '/knowledge' && !embeddingReady.value)
const menuTitle = m => {
  if (!setupGuide.loaded) return m.name
  if (m.path === '/chat' && !chatDone.value) return `${m.name} — 还差：${chatPendingText.value}`
  if (m.path === '/knowledge' && !embeddingReady.value) return `${m.name} — 未启用：添加向量模型后可用`
  return m.name
}
// 导航回来 TTL 对账（15s 内不重复请求；配置动作后的 force 对账在 Providers/Profile 页内做）
watch(() => route.path, () => { refreshSetupGuide() })

// 退出登录：令牌无状态，清本地令牌并回登录页；模块级会话/工作区状态一并复位
// （SPA 内换号不整页刷新，不复位会把本用户的侧栏数据带给下一个登录的人）
const doLogout = async () => {
  try { await logoutApi() } catch (e) { /* 忽略：服务端不维护会话 */ }
  clearAuth()
  resetSessionStore()
  router.replace('/login')
}

// 侧栏「租户与开通」待审角标：只对平台级拉取；聚焦/回前台/路由变化时纠正，不再定时轮询
const tenantPending = ref(0)
async function refreshTenantPending () {
  // 标准档没有租户面：企业端点直接 404，轮询只会每页刷一条 console 错误
  if (!isSuperadminSync() || profileSync() === 'standard') return
  try {
    const r = await getTenantPendingCount()
    if (r && r.success) tenantPending.value = (r.data && r.data.count) || 0
  } catch (e) { /* 角标失败不影响导航 */ }
}
const onTenantVisible = () => { if (document.visibilityState === 'visible') refreshTenantPending() }
onMounted(() => {
  window.addEventListener('focus', refreshTenantPending)
  document.addEventListener('visibilitychange', onTenantVisible)
})
onUnmounted(() => {
  window.removeEventListener('focus', refreshTenantPending)
  document.removeEventListener('visibilitychange', onTenantVisible)
})

// ==================== 子树上下文（模板已拆成 SidebarTree / SidebarFoot） ====================
provide('sideTreeCtx', {
  collapsed, searchKw, sessionsEl, onSearchInput, clearSearch,
  sidebarSections: tree.sidebarSections, secHidden: tree.secHidden, setSecHeadEl: tree.setSecHeadEl,
  sectionDragging: tree.sectionDragging, onSecHeadPointerDown: tree.onSecHeadPointerDown,
  onSecHeadClick: tree.onSecHeadClick, toggleSection: tree.toggleSection,
  foldableSpaces: tree.foldableSpaces, allSpacesExpanded: tree.allSpacesExpanded, foldAllSpaces: tree.foldAllSpaces,
  openLocalDevice: projects.openLocalDevice, newWsOpen: projects.newWsOpen,
  spaceHidden: tree.spaceHidden, toggleSpace: tree.toggleSpace,
  renameProjectId: projects.renameProjectId, setRenameInputEl: projects.setRenameInputEl,
  renameDraft: projects.renameDraft, commitProjectRename: projects.commitProjectRename,
  cancelProjectRename: projects.cancelProjectRename, spaceMenu: projects.spaceMenu,
  newChat, reloadSpace, loadSpaceMore, collapseSpace, toggleArchived,
  renameSessionId: actions.renameSessionId, setRenameSessionInputEl: actions.setRenameSessionInputEl,
  renameSessionDraft: actions.renameSessionDraft, autoGrowRenameInput: actions.autoGrowRenameInput,
  commitSessionRename: actions.commitSessionRename, cancelSessionRename: actions.cancelSessionRename,
  sessBusy: tree.sessBusy, sessTooltip: tree.sessTooltip, jobsOfSession: tree.jobsOfSession, jobsTip: tree.jobsTip,
  sessRowOrdinal: tree.sessRowOrdinal, batchMode: actions.batchMode, batchSel: actions.batchSel,
  toggleBatchSel: actions.toggleBatchSel, openSession, openShareManage,
  togglePin: actions.togglePin, sessionMenu: actions.sessionMenu,
  onSessionCtxMenu: ctxMenuApi.onSessionCtxMenu, onSpaceCtxMenu: ctxMenuApi.onSpaceCtxMenu,
  isActive, foldEnter, foldLeave, foldDone
})
provide('sideFootCtx', {
  collapsed, userName, userAvatar, footMeta, tenantTitle,
  notifOpen: notifApi.notifOpen, notifTab: notifApi.notifTab, notifItems: notifApi.notifItems,
  notifLoading: notifApi.notifLoading, notifError: notifApi.notifError, unreadCount: notifApi.unreadCount,
  notifActionCount: notifApi.notifActionCount, notifVisibleItems: notifApi.notifVisibleItems,
  onNotifOpen: notifApi.onNotifOpen, markAllRead: notifApi.markAllRead,
  markNotifUnread: notifApi.markNotifUnread, deleteNotif: notifApi.deleteNotif, openNotif: notifApi.openNotif
})

// 模板里用到的解构（侧栏头部与右键菜单仍在页面内）
const {
  navEditing, navEditRows, navEditSaving, navEditLoading, navEl, navEditDirty, showNavEditor,
  toggleNavEdit, toggleHidden, saveNavLayout, resetNavDefault,
  onNavPressStart, onNavClickCapture, onNavContextMenu,
  editDragId, ghostTop, ghostBox, dragRow, onEditPointerDown, onEditPointerUp, onFlipEnd
} = navEdit
const { ctxMenu, ctxMenuEl, onCtxSessionMenu, onCtxSpaceMenu } = ctxMenuApi
const { batchMode, batchSel, allSelected, toggleSelectAll, confirmBatchDelete, exitBatchMode } = actions
const { moveOpen, moveTarget, moveProjects, moveSaving, doMoveSession } = actions
const {
  localDeviceOpen, localDevicePicked, localDevices, localDeviceSaving, needPick,
  currentDeviceName, currentDeviceOnline, localDeviceOptions, openLocalDevice, saveLocalDevice,
  newWsOpen, delOpen, delTarget, delSaving, doDeleteProject
} = projects
const {
  notifOpen, notifTab, notifItems, notifLoading, notifError, unreadCount,
  notifActionCount, notifVisibleItems, onNotifOpen, markAllRead, markNotifUnread, deleteNotif,
  openNotif, goNotifCenter, goNotifSettings
} = notifApi

onMounted(async () => {
  // 先挂跨页签订阅再拉列表：拉取在途的那几百毫秒里，别的页签改了一次列表不该就这次刷新丢掉
  startSessionTabSync()
  const info = await ensureAuth(true)
  isAdmin.value = Boolean(info && info.admin)
  // 侧栏只渲染 sidebar + group；tab 由宿主页（AgentsHubPage 等）按 parentId 取用，hidden 纯权限容器
  navMenus.value = sidebarMenusOf(info && info.menus)
  refreshTenantPending()
  refreshMarketUpdates()
  loadSessions()
  loadTasks(true)  // 「任务」分区 + 会话行时钟标记（与工作区取数并行，不互相阻塞）
  startProcBadgePoll()  // 会话行的「还背着沙盒进程」标记：60s 一轮，没有活容器时后端一次网络都不发
  refreshSetupGuide(true)  // 登录即可见的配置引导首拉（此时菜单树已就绪，tag/入口立即可判）
  // 通知未读由 focus/visibility 与推送事件刷新（useNotifications 自持，无定时轮询）
})
// 从智能体工作台（定时任务）回来时任务区要跟着变。节流 5s：切会话、切页不重复打这个接口，
// 但在定时任务页新建/停用后回到对话页，回来这一次一定是新的。
let tasksRefreshedAt = Date.now()
watch(() => route.fullPath, () => {
  if (Date.now() - tasksRefreshedAt < 5000) return
  tasksRefreshedAt = Date.now()
  loadTasks(true)
  refreshTenantPending()
})
</script>

<style scoped src="./layout/AppLayout.css"></style>
<style src="./layout/AppLayout.global.css"></style>
