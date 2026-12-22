<template>
  <a-modal :open="open" :title="isEdit ? '编辑知识库' : '新建知识库'"
           :width="640" :confirm-loading="saving"
           @update:open="v => emit('update:open', v)" @ok="save">
    <a-form :label-col="{ span: 5 }" :wrapper-col="{ span: 18 }">
      <!-- 官方内置库：仅检索/解析参数与向量模型可维护（后端白名单同口径），其余由版本同步维护 -->
      <div v-if="isBuiltin" class="kb-hint" style="margin:0 0 10px">
        官方内置库：文档内容随版本自动同步，名称 / 图标 / 描述不可修改；
        <b>仅向量模型与检索/解析参数可维护</b>（典型用途：绑定重排模型——不绑则没有精排，相关分门从重排门退化到融合分门，词面重叠的弱相关块更容易混进引用）。
      </div>
      <a-form-item label="名称" :required="!isBuiltin && !isDefaultKb">
        <a-input v-model:value="form.name" :disabled="isBuiltin || isDefaultKb" placeholder="如：操作手册库" />
        <div v-if="isDefaultKb" class="kb-hint" style="margin-top:4px">默认库名称固定，不可修改</div>
      </a-form-item>
      <a-form-item label="图标">
        <!-- 默认库恒为问渠品牌标（后端同样强制），直接不给改；官方内置库图标随版本同步固定 -->
        <div v-if="isDefaultKb" class="kb-icon-locked">
          <KbIcon :kb="{ icon: 'wenqu', isDefault: 1 }" :size="26" />
          <span class="kb-hint">「{{ props.kb.name || '默认知识库' }}」为默认库，固定使用问渠品牌标</span>
        </div>
        <div v-else-if="isBuiltin" class="kb-icon-locked">
          <KbIcon :kb="props.kb" :size="26" />
        </div>
        <template v-else>
          <div class="kb-icon-pick">
            <button v-for="opt in ICON_OPTIONS" :key="opt.value || 'default'" type="button"
                    class="kb-icon-opt" :class="{ on: (form.icon || '') === opt.value }"
                    :title="opt.label" :aria-pressed="(form.icon || '') === opt.value"
                    @click="form.icon = opt.value">
              <KbIcon :kb="{ icon: opt.value, isDefault: 0 }" :size="22" />
            </button>
          </div>
        </template>
      </a-form-item>
      <a-form-item label="描述">
        <a-input v-model:value="form.description" :disabled="isBuiltin || isDefaultKb" placeholder="这个库放什么资料" />
        <div v-if="isDefaultKb" class="kb-hint" style="margin-top:4px">默认库描述固定，不可修改</div>
      </a-form-item>
      <!-- 向量模型：官方内置库也**可改**（管理员级）。供应商额度耗尽时，
           管理员唯一能救内置库的动作就是换一个能用的向量模型。 -->
      <a-form-item label="向量模型" required data-fix="embeddingRef">
        <ModelSelect v-model="form.embeddingRef" type="embedding"
                     :width="320" :admin-tip-visible="true" />
        <div class="kb-hint">必选；不同模型的向量不可混用，换模型会自动重嵌入</div>
        <div v-if="isBuiltin" class="kb-hint">
          当前供应商额度不足时，在这里换成一个能用的向量模型即可救活本库；改完点「保存」会按库重嵌入已有文档。
        </div>
      </a-form-item>

      <!-- 高级参数：默认收起（小白不改就能用），每个字段的问号里有"这是什么/什么时候才需要调" -->
      <a-divider class="kb-divider" plain>高级参数（可选）</a-divider>
      <a-collapse v-model:active-key="advActive" ghost class="kb-adv">
        <a-collapse-panel key="q">
          <template #header>
            <span>检索参数</span>
            <a-tag v-if="customQ" color="blue" size="small" style="margin-left:8px">{{ customQ }} 项已自定义</a-tag>
            <span v-else-if="kb" class="kb-adv-sub">全部跟随默认</span>
          </template>
          <div class="kb-param-grid">
            <div class="kb-param-group">召回与融合</div>
            <a-form-item label="向量权重" :tooltip="tip('retrieval.vectorWeight')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.q.vectorWeight" :min="0" :max="1" :step="0.05" style="width:100%" :placeholder="numPh('retrieval', 'vectorWeight')" />
            </a-form-item>
            <a-form-item label="关键词权重" :tooltip="tip('retrieval.keywordWeight')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.q.keywordWeight" :min="0" :max="1" :step="0.05" style="width:100%" :placeholder="numPh('retrieval', 'keywordWeight')" />
            </a-form-item>
            <a-form-item label="向量阈值" :tooltip="tip('retrieval.vecThreshold')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.q.vecThreshold" :min="0" :max="1" :step="0.05" style="width:100%" :placeholder="numPh('retrieval', 'vecThreshold')" />
            </a-form-item>
            <a-form-item label="向量召回条数" :tooltip="tip('retrieval.vectorTopK')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.q.vectorTopK" :min="1" :max="100" :step="1" :precision="0" style="width:100%" :placeholder="numPh('retrieval', 'vectorTopK')" />
            </a-form-item>
            <a-form-item label="关键词召回上限" :tooltip="tip('retrieval.keywordLimit')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.q.keywordLimit" :min="1" :max="200" :step="1" :precision="0" style="width:100%" :placeholder="numPh('retrieval', 'keywordLimit')" />
            </a-form-item>

            <div class="kb-param-group">重排<span class="kb-param-group-sub">绑了重排模型才生效</span></div>
            <a-form-item label="重排模型" data-fix="rerankModel" :tooltip="tip('rerank.model')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <ModelSelect v-model="form.q.rerankModel" type="rerank" width="100%" inherit-label="不重排" placeholder="不选=本库不重排" />
            </a-form-item>
            <template v-if="rerankOn">
              <a-form-item label="重排触发下限" :tooltip="tip('rerank.minHits')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
                <a-input-number v-model:value="form.q.rerankMinHits" :min="2" :max="50" :step="1" :precision="0" style="width:100%" :placeholder="numPh('rerank', 'minHits')" />
              </a-form-item>
              <a-form-item label="重排窗口" :tooltip="tip('rerank.maxHits')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
                <a-input-number v-model:value="form.q.rerankMaxHits" :min="2" :max="100" :step="1" :precision="0" style="width:100%" :placeholder="numPh('rerank', 'maxHits')" />
              </a-form-item>
            </template>
            <div v-else class="kb-param-group-hint">
              未绑定重排模型（本库不重排）：重排触发下限 / 重排窗口与「最低相关分(重排)」已收起，选好模型后出现。
            </div>

            <div class="kb-param-group">相关度门与保底</div>
            <a-form-item v-if="rerankOn" label="最低相关分(重排)" :tooltip="tip('retrieval.minContextScore')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.q.minContextScore" :min="0" :max="1" :step="0.05" style="width:100%" :placeholder="numPh('retrieval', 'minContextScore')" />
            </a-form-item>
            <a-form-item label="最低相关分(融合)" :tooltip="tip('retrieval.minFusionScore')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.q.minFusionScore" :min="0" :max="1" :step="0.05" style="width:100%" :placeholder="numPh('retrieval', 'minFusionScore')" />
            </a-form-item>
            <a-form-item label="低分保底" :tooltip="tip('retrieval.lowConfidencePolicy')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-select v-model:value="form.q.lowConfidencePolicy" style="width:100%" :options="policyOptions" :placeholder="valPh('retrieval', 'lowConfidencePolicy')" allow-clear />
            </a-form-item>
            <a-form-item label="保底最低分" :tooltip="tip('retrieval.top1Floor')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.q.top1Floor" :min="0" :max="1" :step="0.01" style="width:100%" :placeholder="numPh('retrieval', 'top1Floor')" />
            </a-form-item>
          </div>
          <div class="kb-hint" style="margin:2px 0 0">
            阈值、两路权重、召回条数、相关度门、重排模型与重排窗口<b>按库生效</b>；绑了重排模型才重排、才出现重排三项。
            清空某项 = 跟随内置默认。
          </div>
        </a-collapse-panel>
        <a-collapse-panel key="p">
          <template #header>
            <span>解析参数</span>
            <a-tag v-if="customP" color="blue" size="small" style="margin-left:8px">{{ customP }} 项已自定义</a-tag>
            <span v-else-if="kb" class="kb-adv-sub">全部跟随默认</span>
          </template>
          <div class="kb-param-grid">
            <div class="kb-param-group">分块</div>
            <a-form-item label="分块最大字符" :tooltip="tip('chunk.maxSize')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.p.maxSize" :min="200" :step="100" style="width:100%" :placeholder="numPh('chunk', 'maxSize')" />
            </a-form-item>
            <a-form-item label="分块重叠字符" :tooltip="tip('chunk.overlap')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.p.overlap" :min="0" :step="20" style="width:100%" :placeholder="numPh('chunk', 'overlap')" />
            </a-form-item>
            <a-form-item label="最大知识块数" :tooltip="tip('chunk.maxChunks')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.p.maxChunks" :min="0" :step="100" style="width:100%" :placeholder="numPh('chunk', 'maxChunks')" />
            </a-form-item>
            <a-form-item label="标题识别层级" :tooltip="tip('chunk.headingDepth')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.p.headingDepth" :min="1" :max="6" style="width:100%" :placeholder="numPh('chunk', 'headingDepth')" />
            </a-form-item>
            <a-form-item label="结构感知切分" :tooltip="tip('chunk.structural')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-select v-model:value="form.p.structural" style="width:100%" :options="triOptions" :placeholder="triPh('chunk', 'structural')" allow-clear />
            </a-form-item>
            <a-form-item v-if="!structuralOff" label="边界阈值比例" :tooltip="tip('chunk.structuralRatio')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.p.structuralRatio" :min="0.5" :max="1" :step="0.05" style="width:100%" :placeholder="numPh('chunk', 'structuralRatio')" />
            </a-form-item>

            <div class="kb-param-group">图片与 OCR</div>
            <a-form-item label="最多提取图片" :tooltip="tip('chunk.maxImages')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.p.maxImages" :min="0" :step="10" style="width:100%" :placeholder="numPh('chunk', 'maxImages')" />
            </a-form-item>
            <a-form-item label="图片描述模型" data-fix="visionRef" :tooltip="tip('parse.visionRef')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <ModelSelect v-model="form.p.visionRef" type="vision,ocr" width="100%" inherit-label="不描述图片" />
            </a-form-item>
            <a-form-item label="解析方式" :tooltip="tip('parse.ocrEngine')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-select :value="parseMode" style="width:100%" :options="parseModeOptions" @change="setParseMode" />
            </a-form-item>
            <a-form-item label="扫描件 OCR 模型" data-fix="ocrRef" :tooltip="tip('parse.ocrRef')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <ModelSelect v-model="form.p.ocrRef" type="ocr" width="100%" inherit-label="跟随图片描述模型" />
            </a-form-item>
            <!-- 版面引擎是二级选择：主选项只表达策略，厂商名与可用性放这里（未部署的置灰，不让用户选了才失败） -->
            <div v-if="layoutParse" class="kb-engine-block">
              <div class="kb-engine-block-head">
                <span>版面引擎</span>
                <span v-if="ocrEnginesLoading" class="kb-engine-checking">检测中…</span>
                <a v-else @click="loadOcrEngines(true)">重新检测</a>
              </div>
              <a-radio-group v-model:value="form.p.ocrEngine" class="kb-engine-radios">
                <a-radio v-for="e in layoutEngineList" :key="e.id" :value="e.id"
                         :disabled="e.status === 'unconfigured'" class="kb-engine-radio">
                  <span class="kb-engine-body">
                    <span class="kb-engine-line">
                      <span class="kb-engine-name">{{ e.label }}</span>
                      <span class="kb-engine-badge" :class="'is-' + engineBadgeState(e)">{{ engineBadgeText(e) }}</span>
                    </span>
                    <span class="kb-engine-reason" :class="{ bad: e.status === 'unconfigured' || e.status === 'unreachable' }">
                      {{ engineReason(e) }}
                    </span>
                  </span>
                </a-radio>
              </a-radio-group>
              <div v-if="ocrEnginesError" class="kb-engine-error">状态检测失败，可点「重新检测」重试；不影响保存与解析。</div>
            </div>
            <!-- 扫描件阈值只在纯文本层兜底路径读；渲染 DPI 只在视觉 OCR 时读——版面引擎整份还原，两者都不读 -->
            <a-form-item v-if="textLayerParse" label="扫描件阈值(字符)" :tooltip="tip('parse.ocrMinText')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.p.ocrMinText" :min="0" :step="5" style="width:100%" :placeholder="numPh('parse', 'ocrMinText')" />
            </a-form-item>
            <a-form-item v-if="renderDpiParse" label="OCR 渲染 DPI" :tooltip="tip('parse.ocrDpi')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.p.ocrDpi" :min="72" :max="400" :step="8" style="width:100%" :placeholder="numPh('parse', 'ocrDpi')" />
            </a-form-item>
            <div v-if="layoutParse" class="kb-param-group-hint">
              「扫描件阈值 / OCR 渲染 DPI」两项对版面引擎不生效，已收起；扫描件识别仍按「扫描件 OCR 模型」。
            </div>

            <div class="kb-param-group">增强</div>
            <a-form-item label="问答对增强" :tooltip="tip('parse.qaEnabled')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-select v-model:value="form.p.qaEnabled" style="width:100%" :options="triOptions" :placeholder="triPh('parse', 'qaEnabled')" allow-clear />
            </a-form-item>
            <a-form-item v-if="!qaOff" label="每块问答对数" :tooltip="tip('parse.qaPerChunk')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.p.qaPerChunk" :min="1" :max="5" :step="1" style="width:100%" :placeholder="numPh('parse', 'qaPerChunk')" />
            </a-form-item>
            <a-form-item label="父子分块" :tooltip="tip('parse.childEnabled')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-select v-model:value="form.p.childEnabled" style="width:100%" :options="triOptions" :placeholder="triPh('parse', 'childEnabled')" allow-clear />
            </a-form-item>
            <a-form-item v-if="!childOff" label="子块尺寸(字符)" :tooltip="tip('parse.childSize')" :label-col="{ span: 10 }" :wrapper-col="{ span: 13 }">
              <a-input-number v-model:value="form.p.childSize" :min="100" :max="2000" :step="100" style="width:100%" :placeholder="numPh('parse', 'childSize')" />
            </a-form-item>
          </div>
          <div class="kb-hint" style="margin:6px 0 0">
            改解析方式需重新解析文档才生效。
            <template v-if="parseMode === 'smart'">智能解析优先读文本层，扫描件自动用「扫描件 OCR 模型」识别。</template>
            <template v-else-if="parseMode === 'vision'">整份逐页交给视觉模型，不走文本层。</template>
            <template v-else>整份重排，保留标题层级与表格；适合复杂版式。</template>
            <template v-if="parseMode !== 'layout' && !hasVisionModel">
              <span class="kb-warn">当前未绑定「扫描件 OCR 模型」或「图片描述模型」，扫描件会解析失败。</span>
            </template>
          </div>
        </a-collapse-panel>
      </a-collapse>

      <!-- 无「设为默认库」开关：默认库是「未指定归属文档」的兜底（每人一个、系统懒创建、不可删）；
           后端 isDefault 不可写（无晋升路径），UI 上传也全部显式带库，不提供换默认库入口 -->

      <!-- GraphRAG 库级开关（默认关）：开启后解析完成自动抽三元组，检索一跳图扩展；
           官方内置库不显示——后端 builtin 白名单只收检索/解析参数与向量模型，提交会被整单拒绝。
           开关与两个参数收在同一小节里：关 = 参数整组收起，开关不单独占一行、说明不通栏甩到最左边 -->
      <div v-if="!isBuiltin" class="kb-graph">
        <div class="kb-graph-head">
          <span class="kb-graph-name">知识图谱</span>
          <a-switch v-model:checked="form.graphEnabled" class="kb-graph-switch" />
        </div>
        <div class="kb-hint">新文档自动抽三元组，检索时做一跳图扩展；旧文档可在列表点「构建图谱」补建。</div>
        <template v-if="form.graphEnabled">
          <div class="kb-graph-row" data-fix="graphModelRef">
            <div class="kb-graph-label">
              图谱抽取模型
              <a-tooltip :title="tip('graphrag.modelRef')">
                <QuestionCircleOutlined class="kb-graph-q" />
              </a-tooltip>
            </div>
            <div class="kb-graph-cell">
              <!-- 「跟随库主默认」点名到具体模型：可管库的只有创建者本人（谁建归谁），
                   库主默认即当前登录用户的个人默认聊天模型，留空时直接把模型名写在触发器上 -->
              <ModelSelect v-model="form.graphModelRef" type="chat" width="320"
                           inherit-label="库主默认" inherit-resolve="personalDefault" />
              <div class="kb-hint">留空 = 用库主的默认聊天模型；库主没设则不抽取。</div>
            </div>
          </div>
          <!-- 图扩展上限（库级，2026-11-14 自平台层下放）：留空=内置默认 5；多库轮取参与库最大值 -->
          <div class="kb-graph-row">
            <div class="kb-graph-label">
              图扩展上限
              <a-tooltip :title="tip('graphrag.expandTopK')">
                <QuestionCircleOutlined class="kb-graph-q" />
              </a-tooltip>
            </div>
            <div class="kb-graph-cell">
              <a-input-number v-model:value="form.q.graphExpandTopK" :min="0" :max="20" :step="1" :precision="0"
                              style="width:176px" :placeholder="numPh('graphrag', 'expandTopK')" />
              <div class="kb-hint">检索时最多并入几块；0 = 不扩展。</div>
            </div>
          </div>
        </template>
      </div>
    </a-form>
  </a-modal>
</template>

<script setup>
import { ref, computed, watch } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { QuestionCircleOutlined } from '@ant-design/icons-vue'
import { createKnowledgeBase, updateKnowledgeBase, getKbParamDefaults, getKbParamTips, getKbParseEngines, runEvalAutoCheck } from '../api'
import ModelSelect from './ModelSelect.vue'
import KbIcon from './KbIcon.vue'
import { locateField } from '../utils/fieldLocate'
import { retrievalChanged } from './kbRetrievalChange'

// 定位键 → 所属高级参数折叠组（'q'=检索参数，'p'=解析参数）；
// 向量模型与图谱抽取模型在折叠区之外，不需要展开
const FIX_FOLD = { rerankModel: 'q', visionRef: 'p', ocrRef: 'p' }

// 图标可选集（emoji 口径与智能体一致）：''=默认库图标；其余 emoji 原样存库、原样渲染。
// 「问渠品牌标」不进选择集——它是默认库专属（编辑默认库时锁定态单独展示，见 isDefaultKb）
const ICON_OPTIONS = [
  { value: '', label: '默认图标' },
  { value: '📚', label: '资料' },
  { value: '🧠', label: '知识大脑' },
  { value: '⚖️', label: '法律' },
  { value: '📊', label: '报表' },
  { value: '🔍', label: '检索' },
  { value: '📁', label: '档案' },
  { value: '🛠️', label: '工具' },
  { value: '🌐', label: '全网' },
  { value: '💡', label: '点子' },
  { value: '📝', label: '笔记' }
]

// kb 为 null = 新建模式（表单以当前全局值为模板预填）；传对象 = 编辑该库
const props = defineProps({
  open: { type: Boolean, default: false },
  kb: { type: Object, default: null },
  /** 深链定位键（embeddingRef/rerankModel/visionRef/ocrRef/graphModelRef）：
   *  模型供应商的「查看引用」点「去修改」时带进来，打开即展开对应分组并亮那一项 */
  fix: { type: String, default: '' }
})
const emit = defineEmits(['update:open', 'saved'])

const isEdit = computed(() => !!props.kb)
const saving = ref(false)

function blank () {
  return {
    name: '', description: '', icon: '', embeddingRef: '', graphEnabled: false, graphModelRef: '',
    q: { vectorWeight: null, keywordWeight: null, vecThreshold: null, rerankModel: '', rerankMinHits: null, rerankMaxHits: null, vectorTopK: null, keywordLimit: null, minContextScore: null, minFusionScore: null, lowConfidencePolicy: null, top1Floor: null, graphExpandTopK: null },
    p: { maxSize: null, overlap: null, maxChunks: null, maxImages: null, structural: null, structuralRatio: null, headingDepth: null, qaEnabled: null, qaPerChunk: null, childEnabled: null, childSize: null, ocrEngine: null, ocrMinText: null, ocrDpi: null, visionRef: '', ocrRef: '' }
  }
}

/**
 * 库级检索参数 ↔ 表单：库拥有的“召回池”键（阈值 / 两路权重 / 召回量 / 相关度门 / 重排模型与重排窗口），
 * 空值=跟随内置默认不写入。重排开关（rerank.enabled）只剩智能体级「强制关」：
 * 重排 = 库绑了模型才重排（见后端 KbParamCodec / ChatService.AGENT_QUERY_PARAM_KEYS）。
 */
const QUERY_KEYS = {
  vectorWeight: 'retrieval.vectorWeight', keywordWeight: 'retrieval.keywordWeight',
  vecThreshold: 'retrieval.vecThreshold', rerankModel: 'rerank.model',
  rerankMinHits: 'rerank.minHits', rerankMaxHits: 'rerank.maxHits',
  vectorTopK: 'retrieval.vectorTopK', keywordLimit: 'retrieval.keywordLimit',
  minContextScore: 'retrieval.minContextScore', minFusionScore: 'retrieval.minFusionScore',
  lowConfidencePolicy: 'retrieval.lowConfidencePolicy', top1Floor: 'retrieval.top1Floor',
  // 图扩展上限跟 queryParams 走（键面同在 KbParamCodec.KEYS），但展示在「知识图谱」区块不进检索参数折叠组
  graphExpandTopK: 'graphrag.expandTopK'
}
const PARSE_KEYS = {
  maxSize: 'chunk.maxSize', overlap: 'chunk.overlap', maxChunks: 'chunk.maxChunks',
  maxImages: 'chunk.maxImages', structural: 'chunk.structural',
  structuralRatio: 'chunk.structuralRatio', headingDepth: 'chunk.headingDepth',
  qaEnabled: 'parse.qaEnabled', qaPerChunk: 'parse.qaPerChunk',
  childEnabled: 'parse.childEnabled', childSize: 'parse.childSize',
  ocrEngine: 'parse.ocrEngine', ocrMinText: 'parse.ocrMinText', ocrDpi: 'parse.ocrDpi'
}

const QUERY_STRING_FIELDS = new Set(['rerankModel', 'lowConfidencePolicy'])
const PARSE_STRING_FIELDS = new Set(['structural', 'qaEnabled', 'childEnabled', 'ocrEngine'])

function parseJsonObject (raw) {
  if (!raw) return {}
  try { return JSON.parse(raw) } catch { return {} }
}

function hydrateParamGroup (target, source, keyMap, stringFields) {
  for (const [field, key] of Object.entries(keyMap)) {
    const v = source[key]
    if (v === undefined || v === '') continue
    // 重排模型（可解析引用串）、低分保底策略（top1/off）与开关/枚举是字符串，不能走 Number（会得 NaN）
    target[field] = stringFields.has(field) ? String(v) : Number(v)
  }
}

function hydrateForm (row) {
  const f = blank()
  f.name = row?.name || ''
  f.description = row?.description || ''
  // 图标：未配时默认库按问渠品牌标预选（口径同智能体：内置默认 wenqu）
  f.icon = row?.icon || (row?.isDefault === 1 ? 'wenqu' : '')
  f.embeddingRef = row?.embeddingRef || ''
  f.graphEnabled = row?.graphEnabled === 1
  f.graphModelRef = row?.graphModelRef || ''
  const q = parseJsonObject(row?.queryParams)
  const p = parseJsonObject(row?.parseParams)
  hydrateParamGroup(f.q, q, QUERY_KEYS, QUERY_STRING_FIELDS)
  hydrateParamGroup(f.p, p, PARSE_KEYS, PARSE_STRING_FIELDS)
  if (p.visionRef) f.p.visionRef = p.visionRef
  if (p.ocrRef) f.p.ocrRef = p.ocrRef
  return f
}

function serialize (f) {
  const q = {}
  for (const [field, key] of Object.entries(QUERY_KEYS)) {
    const v = f.q[field]
    if (v === null || v === undefined || v === '') continue
    q[key] = String(v)
  }
  const p = {}
  for (const [field, key] of Object.entries(PARSE_KEYS)) {
    const v = f.p[field]
    if (v === null || v === undefined || v === '') continue
    p[key] = String(v)
  }
  if (f.p.visionRef) p.visionRef = f.p.visionRef
  if (f.p.ocrRef) p.ocrRef = f.p.ocrRef
  return {
    queryParams: Object.keys(q).length ? JSON.stringify(q) : null,
    parseParams: Object.keys(p).length ? JSON.stringify(p) : null
  }
}

const form = ref(blank())

// 官方内置库（builtin=1）：文档内容随版本自动同步，名称/图标/描述不接受编辑；
// 但检索/解析参数与**向量模型可改**（后端 KnowledgeBaseService.update 对内置库是这三个字段的白名单，
// 前后端必须严格一致——多提交一个字段会被后端整单 fail-loud 拒绝）
const isBuiltin = computed(() => props.kb?.builtin === 1)
// 默认库（问渠，每人一个、系统懒创建）：图标恒为问渠品牌标、名称固定，表单只读展示（后端同样强制）
const isDefaultKb = computed(() => props.kb?.isDefault === 1)
const triOptions = [
  { value: 'true', label: '开' },
  { value: 'false', label: '关' }
]

/** 低分全灭保底策略（清空=跟随内置默认 top1） */
const policyOptions = [
  { value: 'top1', label: '保留最相关的 1 条' },
  { value: 'off', label: '不保底' }
]

/** 解析方式主选项（清空=智能解析；落库仍写存量枚举值 none/vision/mineru/pp_structure_v3） */
const parseModeOptions = [
  { value: 'smart', label: '智能解析（推荐）' },
  { value: 'vision', label: '全页视觉 OCR' },
  { value: 'layout', label: '版面还原' }
]
/** 版面引擎展示顺序与静态说明；可用性状态由 /kb/parse-engines 覆盖 */
const LAYOUT_ENGINE_META = [
  { id: 'mineru', label: 'MinerU', hint: '标题层级 + 表格还原，CPU 约 10s/页' },
  { id: 'pp_structure_v3', label: 'PP-StructureV3', hint: 'PaddleX 版面还原，整份提交' }
]

// 参数内置默认值缓存（扁平的「后端键 → 值」）：占位符展示"内置默认值" + 新建库模板预填。
// 走 /kb/param-defaults（普通用户可读）而不是管理端点 /config；全局默认值层已退役，
// 端点返回的就是内置默认常量，默认值的唯一可调面是知识库本级。
const flatCfg = ref({})
const loadParamDefaults = async () => {
  if (Object.keys(flatCfg.value).length) return
  const r = await getKbParamDefaults()
  flatCfg.value = (r && r.data) || {}
}

// 参数问号文案（/kb/param-tips，普通用户可读；与系统设置页字段说明同一份定义源）：
// 表单专属字段（两个模型槽位）没有配置键，用静态文案补。
const STATIC_TIPS = {
  'parse.visionRef': '图片描述模型：把文档里的插图、截图转成文字一起参与检索。留空=解析时不描述图片。',
  'parse.ocrRef': '扫描件 OCR 模型：识别扫描页和图片型 PDF。留空就用「图片描述模型」；两者都空时扫描件会解析失败。',
  'graphrag.modelRef': '图谱抽取模型：只在新文档解析后读正文抽关系，不参与回答。留空=用库主的默认聊天模型；没有则不抽。'
}
const paramTips = ref({})
const loadParamTips = async () => {
  if (Object.keys(paramTips.value).length) return
  const r = await getKbParamTips()
  paramTips.value = (r && r.data) || {}
}
const tip = key => paramTips.value[key] || STATIC_TIPS[key] || ''

// 高级参数折叠区（默认收起：小白不改就能用）。编辑有自定义值的库时，组标题标出数量，
// 避免"被折叠藏起来"变成另一种不透明。
const advActive = ref([])
const customCount = obj => Object.values(obj).filter(v => v !== null && v !== undefined && v !== '').length
// 图扩展上限展示在「知识图谱」区块（不在检索参数折叠组里），不计进折叠组标题的自定义数
const customQ = computed(() => (props.kb ? customCount({ ...form.value.q, graphExpandTopK: null }) : 0))
const customP = computed(() => (props.kb ? customCount(form.value.p) : 0))

// 联动：只露出当前配置下真正生效的项——「选了才有意义」的参数不再和常规项挤在一张长表里。
// 留空一律按内置默认判断（qaEnabled/childEnabled/structural 默认开，ocrEngine 默认 none），
// 所以只认显式 'false' / 显式引擎值，清空即回落默认、项照常出现。
const rerankOn = computed(() => !!String(form.value.q.rerankModel || '').trim())
const structuralOff = computed(() => String(form.value.p.structural ?? '') === 'false')
const qaOff = computed(() => String(form.value.p.qaEnabled ?? '') === 'false')
const childOff = computed(() => String(form.value.p.childEnabled ?? '') === 'false')
// 解析引擎读点：扫描件阈值只在纯文本层兜底路径读（PdfParser），渲染 DPI 只在逐页视觉 OCR 时读
const parseEngine = computed(() => String(form.value.p.ocrEngine || '').trim() || 'none')
const textLayerParse = computed(() => parseEngine.value === 'none')
const renderDpiParse = computed(() => parseEngine.value === 'none' || parseEngine.value === 'vision')
const layoutParse = computed(() => parseEngine.value === 'pp_structure_v3' || parseEngine.value === 'mineru')

// 主选项只表达「策略」，不暴露厂商：none=智能解析（文本层优先、扫描件视觉兜底），
// vision=整份视觉 OCR，mineru/pp_structure_v3=版面还原（二级再选引擎）
const parseMode = computed(() => {
  const v = String(form.value.p.ocrEngine || '').trim()
  if (v === 'vision') return 'vision'
  return LAYOUT_ENGINE_META.some(e => e.id === v) ? 'layout' : 'smart'
})
const setParseMode = mode => {
  if (mode === 'vision') form.value.p.ocrEngine = 'vision'
  else if (mode === 'layout') {
    // 切到版面还原时优先落到已探活可用的引擎，都不可用就保留首个（徽标会标出未配置/不可达）
    form.value.p.ocrEngine = layoutEngineList.value.find(e => e.status === 'available')?.id || LAYOUT_ENGINE_META[0].id
  } else form.value.p.ocrEngine = null
}

// 版面引擎可用性：展开「解析参数」时才拉（探活有秒级耗时）；后端缓存 60s，可手动重探
const ocrEngines = ref([])
const ocrEnginesLoading = ref(false)
const ocrEnginesLoaded = ref(false)
const ocrEnginesError = ref(false)
const loadOcrEngines = async (refresh = false) => {
  if (ocrEnginesLoading.value || (!refresh && ocrEnginesLoaded.value)) return
  ocrEnginesLoading.value = true
  ocrEnginesError.value = false
  try {
    const r = await getKbParseEngines(refresh)
    ocrEngines.value = (r && r.data && r.data.engines) || []
    ocrEnginesLoaded.value = true
  } catch (e) {
    // 只影响状态徽标：选项仍可保存，解析时后端照常按 fail-loud 报具体原因
    ocrEngines.value = []
    ocrEnginesError.value = true
  } finally {
    ocrEnginesLoading.value = false
  }
}
const layoutEngineList = computed(() => LAYOUT_ENGINE_META.map(meta => ({
  ...meta,
  ...(ocrEngines.value.find(e => e.id === meta.id) || {})
})))
const engineBadgeState = e => (ocrEnginesLoading.value ? 'loading' : (e.status || 'unknown'))
const engineBadgeText = e => ({
  available: '可用',
  unconfigured: '未配置',
  unreachable: '不可达',
  timeout: '状态未知',
  loading: '检测中',
  unknown: '状态未知'
}[engineBadgeState(e)] || '状态未知')
/** 可用时显示引擎特点，其余显示探活原因（未配置/不可达的就地修复指引） */
const engineReason = e => (engineBadgeState(e) === 'available' ? e.hint : (e.reason || e.hint))
// 扫描件是否有人可识别：OCR 槽位留空时回落图片描述槽位（VisionService 同口径）
const hasVisionModel = computed(() => !!String(form.value.p.ocrRef || '').trim() || !!String(form.value.p.visionRef || '').trim())
watch(advActive, keys => {
  if (keys.includes('p')) loadOcrEngines()
})
const flatVal = key => String(flatCfg.value[key] ?? '').trim()
const gval = (group, key) => flatVal(group + '.' + key)
/** 数字类占位符：显示内置默认值（留空=跟随它） */
const numPh = (group, key) => {
  const v = gval(group, key)
  return v === '' ? '继承' : `默认 ${v}`
}
/** 开关类占位符：显示内置默认状态（开/关） */
const triPh = (group, key) => {
  const v = gval(group, key)
  return v === '' ? '继承' : `默认（${v === 'true' ? '开' : '关'}）`
}
/** 枚举类占位符：显示内置默认值（如 ocrEngine） */
const valPh = (group, key) => {
  const v = gval(group, key)
  return v === '' ? '跟随默认' : `跟随默认（${v}）`
}

// 重排模型槽位（2026-11-14 起无平台/个人默认层）：库绑了模型才重排，不选=本库不重排，
// 占位符即语义本身，不再点名「默认用的哪个模型」。

/**
 * 新建：以当前**生效默认值**为模板预填解析与检索参数（保存即固化到本库；
 * 之后改默认设置不会回溯影响已建库——要跟随就清空对应项后保存，空值即"不写覆盖"）。
 * 任一字段留空 = 该库该项跟随内置默认（重排模型不选 = 本库不重排）。
 */
const prefillFromGlobal = async () => {
  await loadParamDefaults()
  const num = v => (v === undefined || v === null || v === '' ? null : Number(v))
  const q = form.value.q
  const p = form.value.p
  // 解析参数（模板）
  p.maxSize = num(flatVal('chunk.maxSize'))
  p.overlap = num(flatVal('chunk.overlap'))
  p.maxChunks = num(flatVal('chunk.maxChunks'))
  p.maxImages = num(flatVal('chunk.maxImages'))
  const structural = flatVal('chunk.structural')
  p.structural = structural === '' ? null : structural
  p.structuralRatio = num(flatVal('chunk.structuralRatio'))
  p.headingDepth = num(flatVal('chunk.headingDepth'))
  const qaEnabled = flatVal('parse.qaEnabled')
  p.qaEnabled = qaEnabled === '' ? null : qaEnabled
  p.qaPerChunk = num(flatVal('parse.qaPerChunk'))
  const childEnabled = flatVal('parse.childEnabled')
  p.childEnabled = childEnabled === '' ? null : childEnabled
  p.childSize = num(flatVal('parse.childSize'))
  const ocrEngine = flatVal('parse.ocrEngine')
  p.ocrEngine = ocrEngine === '' ? null : ocrEngine
  p.ocrMinText = num(flatVal('parse.ocrMinText'))
  p.ocrDpi = num(flatVal('parse.ocrDpi'))
  // 检索参数（模板）：预填库拥有的各项（阈值/两路权重/召回量/相关度门/重排窗口）。
  // 重排模型不预填（库级绑定，选了才重排）
  q.vectorWeight = num(flatVal('retrieval.vectorWeight'))
  q.keywordWeight = num(flatVal('retrieval.keywordWeight'))
  q.vecThreshold = num(flatVal('retrieval.vecThreshold'))
  q.rerankMinHits = num(flatVal('rerank.minHits'))
  q.rerankMaxHits = num(flatVal('rerank.maxHits'))
  q.vectorTopK = num(flatVal('retrieval.vectorTopK'))
  q.keywordLimit = num(flatVal('retrieval.keywordLimit'))
  q.minContextScore = num(flatVal('retrieval.minContextScore'))
  q.minFusionScore = num(flatVal('retrieval.minFusionScore'))
  const policy = flatVal('retrieval.lowConfidencePolicy')
  q.lowConfidencePolicy = policy === '' ? null : policy
  q.top1Floor = num(flatVal('retrieval.top1Floor'))
  q.rerankModel = ''
}

// 打开时装载：编辑库→回填该库覆盖值；新建→先清空模板再按全局值预填
watch(() => props.open, open => {
  if (!open) return
  form.value = props.kb ? hydrateForm(props.kb) : blank()
  // 每次打开高级参数都收起（默认跟随内置默认，不需要看）；官方内置库例外——它进来就是为了调检索参数
  advActive.value = isBuiltin.value ? ['q'] : []
  // 深链带进来的定位键：先把那一组展开（收起状态下目标根本不在 DOM 里），再交给统一的定位器
  const fold = FIX_FOLD[props.fix]
  if (fold && !advActive.value.includes(fold)) advActive.value = [...advActive.value, fold]
  if (props.fix) locateField(props.fix).catch(() => {})
  loadParamTips().catch(() => {})   // 问号文案加载失败不阻塞（只是少个问号）
  if (props.kb) {
    loadParamDefaults().catch(e => message.error('知识库参数默认值加载失败：' + (e.message || '请刷新重试')))
  } else {
    prefillFromGlobal().catch(e => message.error('知识库参数默认值加载失败：' + (e.message || '请刷新重试')))
  }
})

const save = async () => {
  // 官方内置库：名称/描述/图标不接受编辑（后端白名单会拒），但**向量模型可改**——
  // 供应商额度耗尽时，换一个能用的向量模型是管理员唯一能救这个库的动作。
  // 提交字段必须与后端白名单严格一致，多一个字段都会被 fail-loud 整单拒绝。
  if (!isBuiltin.value) {
    if (!form.value.name || !form.value.name.trim()) {
      message.warning('请填写知识库名称')
      return
    }
  }
  if (!form.value.embeddingRef) {
    message.warning('请选择向量模型（必选：向量空间与库一一对应）')
    return
  }
  const { queryParams, parseParams } = serialize(form.value)
  const payload = isBuiltin.value
    ? { queryParams, parseParams, embeddingRef: form.value.embeddingRef }
    : {
        name: form.value.name.trim(),
        description: form.value.description || null,
        // 图标：空串 → 后端归一为 null（默认展示）；'wenqu'=问渠品牌标；emoji 原样存（默认库后端强制 wenqu）
        icon: form.value.icon || '',
        embeddingRef: form.value.embeddingRef,
        queryParams,
        parseParams,
        graphEnabled: form.value.graphEnabled ? 1 : 0,
        graphModelRef: form.value.graphModelRef || ''
      }
  if (!props.kb || !retrievalChanged(props.kb, payload)) return persist(payload)
  Modal.confirm({
    title: '检索参数有变更',
    content: '建议先用当前配置跑一轮基线（约 10–30 秒），保存后到「检索评估 · 今日概览」点「预跑并对比」。直接保存则只能和更早的历史运行比较。',
    okText: '先跑基线再保存',
    cancelText: '直接保存',
    closable: false,
    maskClosable: false,
    keyboard: false,
    onOk: async () => {
      await runBaseline()
      await persist(payload)
    },
    onCancel: () => persist(payload)
  })
}

const persist = async body => {
  saving.value = true
  try {
    const saved = props.kb
      ? await updateKnowledgeBase(props.kb.id, body)
      : await createKnowledgeBase(body)
    if (saved && saved.success === false) {
      message.error(saved.msg || '保存失败')
      return
    }
    message.success(props.kb ? '已保存' : '已创建')
    emit('update:open', false)
    emit('saved', props.kb ? props.kb.id : (saved?.data?.id ?? null))
  } catch (e) {
    message.error(e.message || '保存失败')
  } finally {
    saving.value = false
  }
}

/** 保存前基线：用当前（未保存）配置跑一轮，随后 persist 写入新配置，形成可比的前后两轮。 */
async function runBaseline() {
  try {
    const r = await runEvalAutoCheck()
    if (!r.success) {
      message.warning(r.msg || '基线运行失败，仍继续保存')
      return
    }
    if (r.data?.status === 'empty') message.warning('评估集为空，未生成基线；保存后可先补用例')
    else message.success('基线已生成，保存后到「检索评估 · 今日概览」点「预跑并对比」')
  } catch (e) {
    message.warning('基线运行失败，仍继续保存：' + (e.message || '未知错误'))
  }
}
</script>

<style scoped>
.kb-hint { font-size: 12px; color: var(--app-text3); line-height: 1.6; margin-top: 4px; }
/* 图标选择器（口径同智能体页 ap-icon-pick） */
.kb-icon-pick { display: flex; flex-wrap: wrap; gap: 6px; }
.kb-icon-opt {
  width: 34px; height: 34px; border-radius: 9px; padding: 0;
  border: 1px solid var(--app-border); background: var(--app-panel); cursor: pointer;
  display: inline-flex; align-items: center; justify-content: center;
  transition: border-color .15s, box-shadow .15s;
}
.kb-icon-opt:hover { border-color: var(--app-accent-border); }
.kb-icon-opt.on { border-color: var(--app-accent); box-shadow: 0 0 0 2px var(--app-accent-weak); }
.kb-icon-locked { display: flex; align-items: center; gap: 8px; }
.kb-divider { margin: 16px 0 4px; font-size: 12px; color: var(--app-text2); }
.kb-param-grid { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); column-gap: 8px; }
/* 组内小节：整行标题 + 细虚线分隔，一节只装一件事，扫读不用逐项辨认 */
.kb-param-group {
  grid-column: 1 / -1; display: flex; align-items: baseline; gap: 6px;
  margin-bottom: 6px; font-size: 12px; font-weight: 600; color: var(--app-text2);
}
.kb-param-group:not(:first-child) {
  margin-top: 4px; padding-top: 8px; border-top: 1px dashed var(--app-border);
}
.kb-param-group-sub { font-size: 11px; font-weight: 400; color: var(--app-text3); }
/* 联动收起时的解释行：参数消失不能变成「不知道去哪了」 */
.kb-param-group-hint {
  grid-column: 1 / -1; margin-bottom: 8px;
  font-size: 12px; color: var(--app-text3); line-height: 1.6;
}
/* 高级参数折叠区：默认收起，展开内容与卡片贴平（ghost 样式去掉默认边框底色） */
.kb-adv :deep(.ant-collapse-header) { padding: 6px 0 !important; font-size: 13px; color: var(--app-text2); }
.kb-adv :deep(.ant-collapse-content-box) { padding: 4px 0 0 !important; }
.kb-adv-sub { margin-left: 8px; font-size: 11px; color: var(--app-text3); }
/* min-width:0：长内容（如列表外模型的原始引用串）只省略号，不把轨道撑出弹窗 */
.kb-param-grid :deep(.ant-form-item) { margin-bottom: 8px; min-width: 0; }
.kb-warn { color: var(--app-danger); }
/* 知识图谱：与上面分组同一套小节语法（虚线分节 + 标题行开关），关=两个参数整组收起 */
.kb-graph { margin-top: 14px; padding-top: 12px; border-top: 1px dashed var(--app-border); }
.kb-graph-head { display: flex; align-items: center; gap: 8px; }
/* 名称占满标签列（与下方 .kb-graph-label 同宽），开关自然落在值列起点（中间红框），不再靠右悬挂 */
.kb-graph-name { flex: 0 0 21%; font-size: 13px; font-weight: 600; color: var(--app-text); }
.kb-graph-row { display: flex; align-items: flex-start; gap: 8px; margin-top: 10px; }
/* 标签列与高级参数左列标签同一条右对齐线（左列标签占 41.67% 的半个弹窗 ≈ 21% 全宽） */
.kb-graph-label {
  flex: 0 0 21%; display: flex; align-items: center; justify-content: flex-end; gap: 4px;
  padding-top: 6px; font-size: 14px; line-height: 1.4; color: var(--app-text); text-align: right;
}
.kb-graph-cell { flex: 1; min-width: 0; }
.kb-graph-q { font-size: 13px; color: var(--app-text3); cursor: help; }
.kb-graph .kb-hint { margin-top: 5px; }
/* 版面引擎二级选择：卡片式单选项；未配置就地置灰并写修复指引，不让人选了才失败 */
.kb-engine-block { grid-column: 1 / -1; margin: 0 0 8px; }
.kb-engine-block-head {
  display: flex; align-items: baseline; gap: 8px;
  margin: 0 0 6px; font-size: 12px; font-weight: 600; color: var(--app-text2);
}
.kb-engine-block-head a { font-weight: 400; font-size: 12px; }
.kb-engine-checking { font-weight: 400; font-size: 12px; color: var(--app-text3); }
.kb-engine-radios { display: flex; flex-direction: column; gap: 6px; width: 100%; }
.kb-engine-radio {
  display: flex !important; align-items: flex-start; margin: 0; padding: 8px 10px;
  border: 1px solid var(--app-border); border-radius: 8px; background: var(--app-panel);
}
.kb-engine-radio :deep(.ant-radio) { margin-top: 2px; }
.kb-engine-body { display: flex; flex-direction: column; gap: 2px; line-height: 1.5; }
.kb-engine-line { display: flex; align-items: center; gap: 7px; }
.kb-engine-name { font-size: 13px; }
.kb-engine-badge { font-size: 11px; padding: 0 6px; border-radius: 9px; background: var(--app-panel); color: var(--app-text3); }
.kb-engine-badge.is-available { background: var(--app-ok-weak); color: var(--app-ok); }
.kb-engine-badge.is-unconfigured, .kb-engine-badge.is-unreachable { background: var(--app-danger-weak); color: var(--app-danger); }
.kb-engine-badge.is-timeout, .kb-engine-badge.is-unknown { background: var(--app-warn-weak); color: var(--app-warn-text); }
.kb-engine-reason { font-size: 11.5px; color: var(--app-text3); }
.kb-engine-reason.bad { color: var(--app-danger); }
.kb-engine-error { margin-top: 4px; font-size: 11.5px; color: var(--app-text3); }
</style>
