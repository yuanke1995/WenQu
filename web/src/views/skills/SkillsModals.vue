<template>
<!-- 新建：模板画廊 + SKILL.md 实时预览（效果图 SCENE 3） -->
<a-modal v-model:open="createOpen" title="新建技能" :footer="null" :width="1080"
         :style="{ maxWidth: 'calc(100vw - 32px)' }"
         :mask-closable="false" :body-style="{ padding: '0' }" destroy-on-close>
  <div class="mk">
    <div class="mk-rail">
      <div class="mk-rt">创建方式</div>
      <div class="mk-rail-item" :class="{ on: createMode === 'template' }" @click="createMode = 'template'">
        <appstore-outlined /> <span>从模板创建</span><span class="mk-badge">推荐</span>
      </div>
      <div class="mk-rail-item" :class="{ on: createMode === 'blank' }" @click="pickBlank">
        <file-outlined /> <span>空白 SKILL.md</span>
      </div>
      <div class="mk-rail-item" @click="goImportZip">
        <upload-outlined /> <span>导入 zip<small>去页头上传技能包</small></span>
      </div>
    </div>
    <div class="mk-mid">
      <template v-if="createMode === 'template'">
        <div class="mk-mt">选一个模板</div>
        <div class="mk-md">模板已预写步骤骨架与输出格式，创建后可直接改</div>
        <div class="mk-tpls">
          <div v-for="t in TEMPLATES" :key="t.key" class="mk-tpl" :class="{ sel: tplKey === t.key }"
               @click="pickTemplate(t)">
            <span v-if="tplKey === t.key" class="mk-chk"><check-outlined /></span>
            <span class="cat-ic" :class="'cat-' + t.icon"><component :is="CAT_ICONS[t.icon]" /></span>
            <div class="n">{{ t.label }}</div>
            <div class="d">{{ t.desc }}</div>
            <div class="m">{{ t.meta }}</div>
          </div>
        </div>
      </template>
      <template v-else>
        <div class="mk-mt">空白 SKILL.md</div>
        <div class="mk-md">从零写正文：右侧展开「编辑正文」直接输入；步骤、输出格式、禁忌三段最实用。</div>
        <div class="mk-md">想要现成骨架？回左侧选一个模板，改两行就能用。</div>
      </template>
    </div>
    <div class="mk-prev">
      <div class="mk-prev-t">
        <file-text-outlined /> SKILL.md 实时预览
        <button class="app-link-btn mk-edit-body" @click="editBody = !editBody">{{ editBody ? '收起编辑' : '编辑正文' }}</button>
      </div>
      <pre v-if="!editBody" class="mk-code">{{ previewMd }}</pre>
      <a-textarea v-else v-model:value="createForm.content" :rows="12" class="key-code-area" />
      <div class="mk-fields">
        <div class="mk-field">
          <label>技能名（创建后不可改，请核对）</label>
          <a-input v-model:value="createForm.name" size="small" :maxlength="64"
                   placeholder="如：report-helper（中英文/数字/下划线/连字符，1~64 字符）" />
        </div>
        <div class="mk-field">
          <label>描述 —— 模型靠这句判断何时读取</label>
          <a-input v-model:value="createForm.description" size="small" :maxlength="1000"
                   placeholder="什么场景、出现哪些词时该用它，如「子表（一行对多条）的表单与大表分轮建规则」" />
          <div class="mk-hint" :class="descHint.cls">{{ descHint.text }}</div>
        </div>
        <div class="mk-field">
          <label>分类与图标</label>
          <div class="mk-icon-row">
            <span v-for="c in CAT_PICKS" :key="c.category" class="mk-icon-sel"
                  :class="['cat-' + c.key, { on: createForm.category === c.category }]"
                  :title="c.category" @click="createForm.category = c.category">
              <component :is="CAT_ICONS[c.key]" />
            </span>
            <a-select v-model:value="createForm.category" size="small" class="mk-cat-sel" :options="CATEGORY_OPTIONS" />
          </div>
        </div>
      </div>
    </div>
  </div>
  <div class="key-modal-foot mk-foot">
    <button class="app-btn ghost" @click="createOpen = false">取消</button>
    <button class="app-btn" :disabled="creating" @click="submitCreate">{{ creating ? '创建中…' : '创建并生效' }}</button>
  </div>
</a-modal>

<!-- 安装：zip / URL -->
<a-modal v-model:open="installOpen" title="安装技能" :footer="null" :width="720" :mask-closable="false" destroy-on-close>
  <a-tabs v-model:active-key="installTab">
    <a-tab-pane key="zip" tab="上传 zip">
      <a-upload-dragger class="skill-drop" :before-upload="pickZip" :show-upload-list="false" accept=".zip" :disabled="installing">
        <p class="ant-upload-drag-icon"><inbox-outlined /></p>
        <p class="ant-upload-text">点击或拖拽 zip 到这里</p>
        <p class="ant-upload-hint">
          压缩包根目录或唯一外层目录里要有 SKILL.md；可带 references/、scripts/。
          上限 {{ limits.zipMB || 24 }}MB / {{ limits.files || 120 }} 个文件。
        </p>
      </a-upload-dragger>
      <div v-if="zipFile" class="skill-zip-picked">
        已选择：<b>{{ zipFile.name }}</b>（{{ fmtSize(zipFile.size) }}）
        <button class="app-link-btn" @click="zipFile = null">移除</button>
      </div>
      <a-form layout="vertical" style="margin-top:12px">
        <a-form-item label="技能名（可选）">
          <a-input v-model:value="installForm.name" placeholder="留空则取 SKILL.md frontmatter 里的 name" :maxlength="64" />
        </a-form-item>
        <a-checkbox v-model:checked="installForm.overwrite">同名覆盖（整包替换，旧包里的 references/scripts 会丢失）</a-checkbox>
      </a-form>
      <div class="key-modal-foot">
        <span v-if="uploadPct > 0 && uploadPct < 100" class="skill-upload-pct">上传中 {{ uploadPct }}%</span>
        <button class="app-btn ghost" @click="installOpen = false">取消</button>
        <button class="app-btn" :disabled="installing || !zipFile" @click="submitZip">
          {{ installing ? '安装中…' : '安装' }}
        </button>
      </div>
    </a-tab-pane>

    <a-tab-pane key="url" tab="从 URL 安装">
      <a-alert type="info" show-icon style="margin-bottom:12px"
               message="地址必须指向 SKILL.md 原文（GitHub 页面链接请换成 raw 链接），内容须含 name / description 的 frontmatter。"
               description="服务端会逐跳校验公网地址并限制体积；内容只当文本保存，不会自动执行。" />
      <a-form layout="vertical">
        <a-form-item label="SKILL.md 地址" required>
          <a-input v-model:value="installForm.url" placeholder="https://raw.githubusercontent.com/org/repo/main/skills/demo/SKILL.md" />
        </a-form-item>
        <a-form-item label="技能名（可选）">
          <a-input v-model:value="installForm.name" placeholder="留空则取文件里 frontmatter 的 name" :maxlength="64" />
        </a-form-item>
        <a-checkbox v-model:checked="installForm.overwrite">同名覆盖</a-checkbox>
      </a-form>
      <div class="key-modal-foot">
        <button class="app-btn ghost" @click="installOpen = false">取消</button>
        <button class="app-btn" :disabled="installing" @click="submitUrl">
          {{ installing ? '安装中…' : '安装' }}
        </button>
      </div>
    </a-tab-pane>
  </a-tabs>
</a-modal>

<!-- 编辑 -->
<a-modal :open="editOpen" :title="'编辑技能：' + editForm.name" :footer="null" :width="920"
         :mask-closable="false" destroy-on-close @cancel="tryCloseEdit">
  <a-form layout="vertical">
    <a-form-item label="描述" required>
      <a-input v-model:value="editForm.description" :maxlength="1000" show-count
               placeholder="一句话说明什么场景用它——模型靠这句判断要不要读取" />
    </a-form-item>
    <a-form-item label="分类">
      <a-select v-model:value="editForm.category" :options="CATEGORY_OPTIONS" style="width:220px" />
    </a-form-item>
    <a-form-item label="SKILL.md 原文">
      <MdEditor v-model="editForm.content" editor-id="sk-edit-md" language="zh-CN"
               :theme="mdTheme" :toolbars="MD_TOOLBARS" :no-prettier="true" :footers="[]"
               class="sk-md-editor" @on-save="submitEdit" />
    </a-form-item>
  </a-form>
  <p class="skill-form-hint">正文、描述与分类可改；<b>技能名必须保持「{{ editForm.name }}」</b>，改名会打断引用。保存前旧版自动留快照，可在详情抽屉「版本」里回滚。{{ saveKeyLabel() }} 直接保存。</p>
  <div class="key-modal-foot">
    <button class="app-btn ghost" @click="tryCloseEdit">取消</button>
    <button class="app-btn" :disabled="saving" @click="submitEdit">{{ saving ? '保存中…' : '保存' }}</button>
  </div>
</a-modal>

<!-- 详情抽屉（效果图 SCENE 2） -->
<SkillDrawer v-model:open="drawerOpen" :skill="drawerSkill" :initial-tab="drawerTab"
             @changed="load" @edit="openEdit" @copy="openCopy" @publish="openPublish"
             @download="download" @remove="confirmDelete" />

<!-- 上架到市场（与市场页共用弹窗） -->
<MarketPublishModal v-model:open="publishOpen" :preset-name="publishName" />
</template>

<script setup>
import { inject } from 'vue'
import {
  AppstoreOutlined, CheckOutlined, FileOutlined, FileTextOutlined, InboxOutlined, UploadOutlined
} from '@ant-design/icons-vue'
import { MdEditor } from 'md-editor-v3'
import 'md-editor-v3/lib/style.css'
import SkillDrawer from '../../components/SkillDrawer.vue'
import MarketPublishModal from '../../components/MarketPublishModal.vue'
import { TEMPLATES, CAT_ICONS, CAT_PICKS, CATEGORY_OPTIONS } from './skillsFormat'
import { saveKeyLabel } from '../../utils/shortcuts'
// 新建 / 安装 / 编辑三个弹窗 + 详情抽屉 + 上架弹窗（从 SkillsPage.vue 抽出）。
// 只做渲染；新建与安装逻辑在 useSkillsEditor。
const {
  createOpen, createMode, pickBlank, goImportZip,
  tplKey, pickTemplate, editBody, previewMd,
  createForm, descHint, creating,
  submitCreate, installOpen, installTab, pickZip, installing,
  limits, zipFile, fmtSize, installForm, uploadPct,
  submitZip, submitUrl, editOpen, tryCloseEdit, editForm,
  mdTheme, MD_TOOLBARS, submitEdit,
  saving, drawerOpen, drawerSkill, drawerTab, load,
  openEdit, openCopy, openPublish, download, confirmDelete,
  publishOpen, publishName
} = inject('skCtx')
</script>

<style scoped src="./SkillsPage.css"></style>
