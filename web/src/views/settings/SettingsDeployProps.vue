<template>
  <!-- 部署属性只读区：这几个键决定数据落在哪个目录/哪个 Redis 前缀下，改一次等于换一批数据
       （目录不迁移 → 看上去像"数据消失"），所以不给输入框，只把当前生效值摊开给排障看。
       值来自后端 snapshot 的原始载荷，与字段定义无关：这些键只读展示，设置页不提供编辑入口。 -->
  <div v-if="deployRows.length" class="deploy-props">
    <div class="deploy-props-title">部署属性（只读）</div>
    <div class="deploy-props-hint key-dim">
      请用环境变量或配置表调整。这里改一次不会跟着迁移存量，会话与归档会看起来像"清空"了。
    </div>
    <div v-for="r in deployRows" :key="r.key" class="deploy-row">
      <span class="key-name">{{ r.label }}</span>
      <code>{{ r.value || '（空）' }}</code>
      <span v-if="r.isDefault" class="deploy-tag">出厂默认</span>
      <code class="deploy-key key-dim">{{ r.key }}</code>
    </div>
  </div>
</template>

<script setup>
import { inject } from 'vue'

// 部署属性只读区（从 SettingsPage.vue 抽出）：目录与前缀类键改一次不会迁移存量，只展示。
const {
  deployRows
} = inject('setPageCtx')
</script>

<style scoped src="./SettingsPage.css"></style>
