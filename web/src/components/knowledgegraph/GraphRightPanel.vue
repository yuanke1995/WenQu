<template>
<!-- 右栏：实体详情（常驻） -->
<aside class="gx-right">
  <template v-if="selectedDetail">
    <div class="gx-detail-head">
      <span class="gx-detail-avatar">{{ (selectedDetail.entity.name || '?').slice(0, 1) }}</span>
      <div class="gx-detail-title">
        <div class="nm">{{ selectedDetail.entity.name }}</div>
        <div class="sub">
          <span class="gx-type-badge"
                :style="{ background: typeColor(selectedDetail.entity.type || '其他') + '22',
                          color: typeColor(selectedDetail.entity.type || '其他') }">
            {{ selectedDetail.entity.type || '其他' }}
          </span>
          {{ selectedDetail.degree }} 条关系<template v-if="detailDocCount"> · 出现于 {{ detailDocCount }} 个文档</template><template v-if="aliasText(selectedDetail)"> · 又名 {{ aliasText(selectedDetail) }}</template>
        </div>
      </div>
      <button class="app-link-btn" @click="closeEntityPanel">收起</button>
    </div>
    <!-- 视图切换：按关系类型 / 按来源文档 聚合，全部=原平铺（零行为变化） -->
    <div class="gp-views" role="tablist">
      <button v-for="v in DETAIL_VIEWS" :key="v.key" type="button" role="tab"
              class="gp-view" :class="{ on: detailView === v.key }"
              :aria-selected="detailView === v.key" @click="detailView = v.key">{{ v.label }}</button>
    </div>
    <a-spin :spinning="entityLoading" size="small">
      <!-- 按关系类型 -->
      <div v-if="detailView === 'predicate'" class="gp-groups">
        <div v-for="(g, gi) in selectedDetail.groupedByPredicate || []" :key="g.predicate"
             class="gp-grp" :class="{ open: isGroupOpen('p:' + g.predicate, gi) }">
          <button type="button" class="gp-grp-head" @click="toggleGroup('p:' + g.predicate, gi)">
            <span class="gp-caret">▶</span>
            <span class="gp-pred">{{ g.predicate }}</span>
            <span class="gp-grp-count">{{ g.count }} 条</span>
          </button>
          <div v-show="isGroupOpen('p:' + g.predicate, gi)" class="gp-grp-body">
            <div v-for="(f, fi) in g.facts" :key="fi" class="gp-fact">
              <b class="gp-fact-name">{{ f.other }}</b>
              <span class="gp-doc" :title="f.doc">{{ f.doc || '来源文档不可用' }}</span>
              <button v-if="f.chunkId" class="app-link-btn" @click="openChunk(f)">源块</button>
            </div>
          </div>
        </div>
        <div v-if="!(selectedDetail.groupedByPredicate || []).length" class="graph-note">该实体暂无关系</div>
      </div>
      <!-- 按来源文档 -->
      <div v-else-if="detailView === 'doc'" class="gp-groups">
        <div v-for="(g, gi) in selectedDetail.groupedByDoc || []" :key="g.doc"
             class="gp-grp" :class="{ open: isGroupOpen('d:' + g.doc, gi) }">
          <button type="button" class="gp-grp-head" @click="toggleGroup('d:' + g.doc, gi)">
            <span class="gp-caret">▶</span>
            <span class="gp-grp-doc" :title="g.doc">{{ g.doc }}</span>
            <span class="gp-grp-count">{{ g.count }} 条</span>
          </button>
          <div v-show="isGroupOpen('d:' + g.doc, gi)" class="gp-grp-body">
            <div v-for="(f, fi) in g.facts" :key="fi" class="gp-fact">
              <span class="gp-pred">{{ f.predicate || '其他' }}</span>
              <b class="gp-fact-name">{{ f.other }}</b>
              <button v-if="f.chunkId" class="app-link-btn" @click="openChunk(f)">源块</button>
            </div>
          </div>
        </div>
        <div v-if="!(selectedDetail.groupedByDoc || []).length" class="graph-note">该实体暂无关系</div>
      </div>
      <!-- 全部（原平铺卡，保持原样） -->
      <div v-else class="gp-cards">
        <div v-for="r in selectedDetail.triples" :key="r.id" class="gp-card">
          <div class="gp-triple">
            <template v-if="r.subject === selectedDetail.entity.name">
              <span class="gp-pred">{{ r.predicate }}</span>
              <b>{{ r.object }}</b>
            </template>
            <template v-else-if="r.object === selectedDetail.entity.name">
              <b>{{ r.subject }}</b>
              <span class="gp-pred">{{ r.predicate }}</span>
            </template>
            <template v-else>
              <b>{{ r.subject }}</b>
              <span class="gp-pred">{{ r.predicate }}</span>
              <b>{{ r.object }}</b>
            </template>
          </div>
          <div class="gp-card-foot">
            <span class="gp-doc" :title="r.doc">{{ r.doc || '来源文档不可用' }}</span>
            <button v-if="r.chunkId" class="app-link-btn" @click="openChunk(r)">源块 →</button>
          </div>
        </div>
        <div v-if="!selectedDetail.triples.length" class="graph-note">该实体暂无关系</div>
      </div>
    </a-spin>
  </template>
  <template v-else>
    <div class="gx-right-empty">
      <apartment-outlined class="gx-right-ic" />
      <div class="gx-right-title">选择实体查看关系</div>
      <div class="gx-right-sub">点击左侧实体或图中节点，右侧展示完整三元组与源块。</div>
    </div>
    <div class="gx-right-stats">
      <div><b>{{ graphInfo.entities || 0 }}</b><span>实体</span></div>
      <div><b>{{ graphInfo.triples || 0 }}</b><span>三元组</span></div>
    </div>
    <div class="gx-right-note">
      {{ truncated
        ? `图谱较大，展示关联度最高的前 ${viewLimit} 个实体；其余用左侧搜索定位。`
        : '拖动节点/空白平移，滚轮缩放；点节点聚焦整条关系链。' }}
    </div>
  </template>
  <div v-if="graphInfo.failed" class="gx-right-fail">
    <span>抽取失败 {{ graphInfo.failed }} 个文档，可重新构建补齐</span>
    <button class="app-link-btn" :disabled="graphBuilding || graphInfo.building" @click="doBuild(false)">重试</button>
  </div>
</aside>
</template>

<script setup>
import { inject } from 'vue'
import { ApartmentOutlined } from '@ant-design/icons-vue'
import { DETAIL_VIEWS } from './graphFormat'
// 右栏（从 KnowledgeGraphModal.vue 抽出）：实体详情三视图（按来源文档/按关系类型/全部）。
// 只做渲染；分组展开态在页面侧（切实体要重置）。
const {
  selectedDetail, typeColor, aliasText, detailDocCount,
  detailView, entityLoading, isGroupOpen, toggleGroup, openChunk,
  closeEntityPanel, graphInfo, truncated, viewLimit, graphBuilding,
  doBuild
} = inject('kgCtx')
</script>

<style scoped src="./KnowledgeGraphModal.css"></style>
