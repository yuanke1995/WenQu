<template>
  <div ref="sessionsEl" class="side-sessions">
        <!-- 折叠成 56px 图标条：分区标题没有横向空间，只保留会话圆点（切换入口不能丢） -->
        <template v-if="collapsed">
          <div v-for="s in sessionStore.list" :key="s.id" class="sess-item"
               :class="{ active: isActive('/chat') && route.query.sid === s.id, running: sessBusy(s) }"
               :title="sessTooltip(s)" @click="openSession(s.id)">
            <span class="sess-dot"></span>
          </div>
          <div v-if="!sessionStore.list.length" class="side-empty">暂无会话</div>
        </template>
        <a-spin v-else-if="sessionStore.loading && !sessionStore.spaces.length" size="small" style="display:block;margin:16px auto" />
        <template v-else>
          <section v-for="sec in sidebarSections" :key="sec.key" class="side-sec">
            <!-- single（只剩一个真实工作区）时分区头整行隐去：「工作区 (1)」与空间头是两行
                 几乎相同的信息。它承载的「新建工作区 / 这台电脑」并入空间头 ⋯ 菜单；
                 「一键展开/折叠全部」在 N=1 下没有意义，折叠开关由空间头自己的箭头承担。 -->
            <div v-if="!sec.single" :ref="el => setSecHeadEl(sec.key, el)" class="side-sec-head clickable" role="button"
                 :tabindex="0"
                 :class="{ dragging: sectionDragging.armed && sectionDragging.key === sec.key }"
                 :aria-expanded="String(!secHidden(sec))"
                 :title="(secHidden(sec) ? '展开：' : '收起：') + sec.title"
                 @pointerdown="onSecHeadPointerDown($event, sec)"
                 @click="onSecHeadClick(sec)"
                 @keydown.enter.self.prevent="toggleSection(sec)"
                 @keydown.space.self.prevent="toggleSection(sec)">
              <span class="side-sec-title" :title="sec.key === 'solo' ? '用「新建对话」创建、未放进工作区的会话' : sec.key === 'spaces' ? '你创建的工作区及其下的会话' : ''">{{ sec.title }}</span>
              <span class="side-sec-count">({{ sec.count }})</span>
              <!-- 整段折叠的常驻指示：与「已归档」同一个箭头口径（折起 = >，展开 = 转 90° 向下）。
                   它不能跟着 hover 才出现——这一行能不能点，靠的就是这个箭头告知。 -->
              <right-outlined class="group-caret sec-caret" :class="{ open: !secHidden(sec) }" />
              <span v-if="sec.spacesSection" class="side-sec-ops">
                <!-- 一键展开/折叠全部工作区：图标随当前态翻转（全展开时才给「折叠」，混合态一律给「展开」，
                     与逐个折叠头的常见口径一致）。整段已收起、或搜索态（store 强制全展开，见 spaceHidden）
                     都不给这个按钮——前者要的是「展开这一段」，后者点了只会在清空搜索后凭空冒出一排折叠的工作区。
                     .stop 必需：这一行现在整体可点，冒泡上去会顺手把整段折叠/展开，一次点击两件事。 -->
                <button v-if="foldableSpaces.length && !secHidden(sec) && !searchKw" class="side-sec-op"
                        :title="allSpacesExpanded ? '折叠全部工作区' : '展开全部工作区'"
                        @click.stop="foldAllSpaces(allSpacesExpanded)">
                  <shrink-outlined v-if="allSpacesExpanded" />
                  <arrows-alt-outlined v-else />
                </button>
                <!-- 这台电脑：侧栏只列这台执行器绑定的工作区，换电脑或重新授权后在这里改 -->
                <button class="side-sec-op" title="这台电脑" @click.stop="openLocalDevice"><setting-outlined /></button>
                <!-- 工作区块只有一个入口：选本机目录即建工作区（目录可多个，首个为主目录） -->
                <button class="side-sec-op" title="新建工作区" @click.stop="newWsOpen = true"><plus-outlined /></button>
              </span>
              <!-- 「会话」段同样给一个 +（不挂工作区的新对话）：两段表头的操作位对齐，
                   新建对话不必绕去顶栏。动作就是 newChat() 不带 workspaceId——与顶栏「新建对话」同一入口，
                   不再另设第二个说法。.stop 同上：表头整段可点，冒泡会顺手把整段折叠。 -->
              <span v-else-if="sec.key === 'solo'" class="side-sec-ops">
                <button class="side-sec-op" title="新建会话" @click.stop="newChat()"><plus-outlined /></button>
              </span>
            </div>

            <Transition name="fold" @enter="foldEnter" @leave="foldLeave" @after-enter="foldDone" @after-leave="foldDone">
            <div v-if="sec.single || !secHidden(sec)" class="side-sec-body">
            <template v-for="row in sec.rows" :key="row.key">
              <!-- 已归档的折叠头：插在活动工作区之后，展开时才拉这些工作区的会话 -->
              <button v-if="row.archivedHead" class="side-sec-sub" @click="toggleArchived">
                <span>已归档 ({{ sessionStore.archived.length }})</span>
                <right-outlined class="group-caret" :class="{ open: sessionStore.archivedOpen }" />
              </button>
              <div v-else class="space" :class="{ archived: row.status === 'archived' }">
                <div v-if="!sec.bare" class="space-head" :class="{ open: !spaceHidden(row) }" role="button" tabindex="0"
                     :aria-expanded="!spaceHidden(row)"
                     :title="(spaceHidden(row) ? '展开：' : '收起：') + row.name"
                     @contextmenu.prevent="onSpaceCtxMenu($event, row)"
                     @click="toggleSpace(row)"
                     @keydown.enter.self.prevent="toggleSpace(row)"
                     @keydown.space.self.prevent="toggleSpace(row)">
                  <span class="space-icon" :style="row.color ? { color: row.color } : null">
                    <component :is="workspaceIconOf(row.icon, !spaceHidden(row))" />
                  </span>
                  <!-- 重命名就地改：名字换成输入框，回车/失焦保存、Esc 取消（同 VS Code 侧栏口径）。
                       renameProjectId 必须非空再比对：虚拟分组（如接口不可用时的「全部会话」）id 为空，
                       与「未在重命名」的默认空串相等，否则这一行会永远停在可编辑输入框的样子。 -->
                  <input v-if="renameProjectId && renameProjectId === row.id" :ref="setRenameInputEl"
                         v-model="renameDraft" class="space-name-input" :maxlength="60"
                         placeholder="工作区名" @click.stop
                         @keydown.enter.prevent="commitProjectRename(row)"
                         @keydown.esc.prevent="cancelProjectRename"
                         @blur="commitProjectRename(row)" />
                  <span v-else class="space-name">{{ row.name }}<span v-if="sec.single" class="space-tag"> · 工作区</span></span>
                  <a-spin v-if="row.loading" class="space-spin" size="small" />
                  <!-- 展开/收起指示：与分区表头、已归档同一种读法（向右关、向下开），但换一枚更轻的箭头。
                       工作区的自定义图标没有「打开/关闭」两态（如咖啡），只靠图标变化无法表达折叠，
                       箭头负责把这一行能不能点、现在是开还是关统一说清。
                       用 down 一枚 + rotate(-90°) 而不是 right 转 90°：后者在 8~9px 下轮廓偏向「›」，
                       三个图标挤在一起时最容易读成装饰。尺寸/旋转/键位都收进 .space-caret。
                       不常驻：展开态与 ⋯/＋ 同档（平时隐身、hover 显形），折叠态才常显——
                       开着的工作区里折叠由图标底色 + 收起的会话表达，箭头只在它是唯一线索时才占位置。 -->
                  <down-outlined class="space-caret" :class="{ open: !spaceHidden(row) }" />
                  <a-dropdown v-if="row.selectable && renameProjectId !== row.id" trigger="['click']" placement="bottomRight">
                    <button class="space-op" title="工作区操作" @click.stop><more-outlined /></button>
                    <template #overlay>
                      <a-menu @click="({ key }) => spaceMenu(row, key)">
                        <a-menu-item key="open" :disabled="row.virtual"><folder-open-outlined /> 进入工作区</a-menu-item>
                        <a-menu-item key="folder" :disabled="row.virtual"><export-outlined /> 在电脑上打开</a-menu-item>
                        <a-menu-item key="rename" :disabled="row.virtual"><edit-outlined /> 重命名</a-menu-item>
                        <a-menu-divider />
                        <a-menu-item v-if="row.status === 'archived'" key="restore"><reload-outlined /> 恢复</a-menu-item>
                        <a-menu-item v-else key="archive"><inbox-outlined /> 归档</a-menu-item>
                        <a-menu-item v-if="!row.isConversation" key="delete" danger><delete-outlined /> 删除工作区</a-menu-item>
                        <!-- single 扁平态：分区头隐去后，它的两个全局入口借住这一栏的 ⋯ 菜单 -->
                        <template v-if="sec.single">
                          <a-menu-divider />
                          <a-menu-item key="new-ws"><plus-outlined /> 新建工作区</a-menu-item>
                          <a-menu-item key="device"><setting-outlined /> 这台电脑</a-menu-item>
                        </template>
                      </a-menu>
                    </template>
                  </a-dropdown>
                  <!-- 新建对话：直接落进这个工作区（归档工作区不提供） -->
                  <button v-if="row.selectable && row.status !== 'archived' && renameProjectId !== row.id"
                          class="space-add"
                          title="在此工作区新建对话" @click.stop="newChat(row.id)">
                    <plus-outlined />
                  </button>
                </div>

                <Transition name="fold" @enter="foldEnter" @leave="foldLeave" @after-enter="foldDone" @after-leave="foldDone">
                <div v-if="sec.bare || !spaceHidden(row)" class="space-body">
                  <div v-if="row.error" class="side-empty err">
                    加载失败
                    <button class="side-inline-btn" @click.stop="reloadSpace(row)">重试</button>
                  </div>
                  <div v-for="s in row.items" :key="s.id"
                       class="sess-item"
                       :class="{ active: !batchMode && isActive('/chat') && route.query.sid === s.id, picked: batchMode && batchSel.has(s.id), running: sessBusy(s) }"
                       :style="{ '--sess-i': sessRowOrdinal.get(s.id) ?? 0 }"
                       :title="sessTooltip(s)"
                       @contextmenu.prevent="onSessionCtxMenu($event, s)"
                       @click="batchMode ? toggleBatchSel(s.id) : openSession(s.id)">
                    <span v-if="batchMode" class="batch-check" :class="{ on: batchSel.has(s.id) }">
                      <check-outlined v-if="batchSel.has(s.id)" />
                    </span>
                    <!-- 这个会话背上有启用的定时任务：不用进工作区页才知道它到点会自己跑 -->
                    <a-tooltip v-if="jobsOfSession(s.id).length" :title="jobsTip(s.id)">
                      <clock-circle-outlined class="sess-clock-flag" />
                    </a-tooltip>
                    <!-- 分享中：只标 enabled=1（链接还开着）。已停止的不标，避免噪音 -->
                    <a-tooltip v-if="s.shared" title="这段对话正在对外分享（只读链接生效中）">
                      <share-alt-outlined class="sess-share-flag" @click.stop="openShareManage(s.id)" />
                    </a-tooltip>
                    <!-- 重命名就地改：名字换成多行输入框，回车/失焦保存、Esc 取消（与工作区同一套口径）。
                         用 textarea 而非 input：长标题在 232px 侧栏里一行放不下，横向滚动只能看到末尾，
                         撑成多行后整段都在视野里，想删哪个字直接点过去。 -->
                    <textarea v-if="renameSessionId === s.id" :ref="setRenameSessionInputEl"
                              v-model="renameSessionDraft" class="sess-name-input" rows="1" :maxlength="50"
                              placeholder="会话标题" @click.stop
                              @input="autoGrowRenameInput"
                              @keydown.enter.prevent="commitSessionRename(s)"
                              @keydown.esc.prevent="cancelSessionRename"
                              @blur="commitSessionRename(s)"></textarea>
                    <span v-else class="sess-title" :class="{ fav: s.isFavorite === 1 }">
                      <star-filled v-if="s.isFavorite === 1" class="sess-fav-flag" />{{ s.title || '新对话' }}
                    </span>
                    <template v-if="!batchMode && renameSessionId !== s.id">
                      <a-tooltip :title="s.isPinned === 1 ? '取消置顶' : '置顶'">
                        <button class="sess-op" :class="{ on: s.isPinned === 1 }" @click.stop="togglePin(s)"><pushpin-outlined /></button>
                      </a-tooltip>
                      <a-dropdown trigger="['click']" placement="bottomRight">
                        <button class="sess-op" @click.stop><more-outlined /></button>
                        <template #overlay>
                          <a-menu @click="({ key }) => sessionMenu(s, key)">
                            <a-menu-item key="rename"><edit-outlined /> 重命名</a-menu-item>
                            <a-menu-item key="favorite"><star-filled v-if="s.isFavorite === 1" /><star-outlined v-else /> {{ s.isFavorite === 1 ? '取消收藏' : '收藏' }}</a-menu-item>
                            <a-menu-item key="export"><download-outlined /> 导出 Markdown</a-menu-item>
                            <!-- 分享：常驻入口。分享动作本身在聊天页的分享弹窗里（那里才有「链接展示
                                 最新内容」的隐私提示与换新/停止），所以这里只发信号让聊天页打开弹窗。 -->
                            <a-menu-item key="share"><share-alt-outlined /> 分享</a-menu-item>
                            <a-menu-item v-if="s.shared" key="share-manage"><share-alt-outlined /> 分享管理</a-menu-item>
                            <a-menu-item key="move"><folder-open-outlined /> 移动到工作区…</a-menu-item>
                            <a-menu-item key="archive"><inbox-outlined /> 归档</a-menu-item>
                            <a-menu-item key="batch"><check-square-outlined /> 批量管理</a-menu-item>
                            <a-menu-divider />
                            <a-menu-item key="delete" danger><delete-outlined /> 删除</a-menu-item>
                          </a-menu>
                        </template>
                      </a-dropdown>
                    </template>
                  </div>
                  <div v-if="!row.error && !row.loading && !row.items.length" class="side-empty">
                    {{ searchKw ? '没有匹配的会话' : '暂无会话' }}
                  </div>
                  <!-- 工作区页脚：「查看更多 (N)」常驻；「收起」只在真的多铺过页时才给。
                       首次进入 expanded 恒为 false、hasMore=true，于是只挂一个「查看更多」——
                       用户没展开过却先看到「收起」，那是把首屏快照的默认态说成了用户的选择。
                       会话已铺完（hasMore=false 且未展开）：整行收掉，不占高度。 -->
                  <div v-if="!row.error && (row.hasMore || row.expanded)" class="space-foot">
                    <button v-if="row.hasMore" class="side-more-btn" :disabled="row.loadingMore" @click="loadSpaceMore(row)">
                      {{ row.loadingMore ? '加载中…' : `查看更多 (${Math.max(0, row.count - row.items.length)})` }}
                    </button>
                    <button v-if="row.expanded" class="side-more-btn muted" @click="collapseSpace(row)">收起</button>
                  </div>
                </div>
                </Transition>
              </div>
            </template>

            <!-- 整段收起时空态也不留：那一块位置此刻正被「分区标题 (N) >」这一行表达 -->
            <div v-if="sec.spacesSection && !sec.count && !sessionStore.loading" class="side-empty">
              {{ searchKw ? '没有匹配的会话' : '暂无工作区' }}
              <button v-if="!searchKw" class="side-inline-btn" @click="newWsOpen = true">新建工作区</button>
            </div>
            </div>
            </Transition>
          </section>
        </template>
  </div>
</template>

<script setup>
// 侧栏会话树（折叠态圆点 / 分区头 / 工作区头 / 会话行 / 空态）：从 AppLayout.vue 抽出。
// 状态与动作经 provide('sideTreeCtx') 交进来；本组件只负责这一棵树的渲染，
// 分组口径与折叠状态在 layout/useSidebarTree.js。
import { inject } from 'vue'
import {
  SearchOutlined, CloseOutlined, RightOutlined, DownOutlined, PlusOutlined, SettingOutlined,
  FolderOpenOutlined, ExportOutlined, EditOutlined, InboxOutlined, ReloadOutlined, DeleteOutlined,
  MoreOutlined, PushpinOutlined, StarFilled, StarOutlined, DownloadOutlined, ShareAltOutlined,
  CheckSquareOutlined, CheckOutlined, ClockCircleOutlined, ArrowsAltOutlined, ShrinkOutlined
} from '@ant-design/icons-vue'
import { sessionStore } from '../store'
import { useRoute } from 'vue-router'
import { workspaceIconOf } from '../../utils/workspaceIcons'

const route = useRoute()
const ctx = inject('sideTreeCtx')
const {
  collapsed, searchKw, sessionsEl, onSearchInput, clearSearch,
  sidebarSections, secHidden, setSecHeadEl, sectionDragging, onSecHeadPointerDown, onSecHeadClick,
  toggleSection, foldableSpaces, allSpacesExpanded, foldAllSpaces, openLocalDevice, newWsOpen,
  spaceHidden, toggleSpace, renameProjectId, setRenameInputEl, renameDraft, commitProjectRename,
  cancelProjectRename, spaceMenu, newChat, reloadSpace, loadSpaceMore, collapseSpace, toggleArchived,
  renameSessionId, setRenameSessionInputEl, renameSessionDraft, autoGrowRenameInput,
  commitSessionRename, cancelSessionRename, sessBusy, sessTooltip, jobsOfSession, jobsTip,
  sessRowOrdinal, batchMode, batchSel, toggleBatchSel, openSession, openShareManage,
  togglePin, sessionMenu, onSessionCtxMenu, onSpaceCtxMenu, isActive,
  foldEnter, foldLeave, foldDone
} = ctx
</script>

<style scoped src="./AppLayout.css"></style>
