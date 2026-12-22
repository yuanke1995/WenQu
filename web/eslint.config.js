// 问渠（WenQu）前端编码约束
// ==========================================================================
// 和后端 config/checkstyle/checkstyle.xml 同一套思路：只挑「AI 生成代码最容易退化、
// 且能被机器判定」的规则，尤其是文件规模与函数规模——它们直接对应「没解耦」。
//
// 存量白名单已于 2026-12-22 全部清零（GRANDFATHERED 槽位删除），即日起全量文件按同一套规则执行，
// 新增代码必须一次合规（棘轮策略：只许变好，不许变坏）。
//
// 跑法：cd web && npm run lint        只看错误
//       cd web && npm run lint:report 输出每个文件的行数超标清单
import js from '@eslint/js'
import globals from 'globals'
import pluginVue from 'eslint-plugin-vue'

export default [
  // 构建产物与依赖不参与检查
  {
    ignores: ['dist/**', 'node_modules/**', 'public/**'],
  },

  js.configs.recommended,
  ...pluginVue.configs['flat/recommended'],

  {
    languageOptions: {
      ecmaVersion: 2023,
      sourceType: 'module',
      globals: {
        ...globals.browser,
        ...globals.node,
      },
    },
    rules: {
      // ===== 规模上限：解耦的硬指标 =====
      // 单个 Vue SFC 800 行、单个纯逻辑模块 800 行。超过就该拆组件 / 拆 use* 模块。
      'max-lines': ['error', { max: 800, skipBlankLines: true, skipComments: true }],
      // 单个函数 150 行；超过说明它在做多件事
      'max-lines-per-function': ['error', { max: 150, skipBlankLines: true, skipComments: true, IIFEs: false }],
      // 圈复杂度：与后端 CyclomaticComplexity 同一口径
      complexity: ['error', 20],
      // 嵌套深度
      'max-depth': ['error', 4],
      // 参数过多 → 用对象封装
      'max-params': ['error', 5],

      // ===== 真实缺陷类：默认会漏，必须开 =====
      eqeqeq: ['error', 'smart'],
      'no-var': 'error',
      'prefer-const': 'error',
      'no-unused-vars': ['error', {
        args: 'after-used',
        ignoreRestSiblings: true,
        caughtErrors: 'none',
        varsIgnorePattern: '^_',
      }],
      // console 只允许 warn/error（调试残留的 console.log 是 AI 高发）
      'no-console': ['warn', { allow: ['warn', 'error', 'info', 'debug'] }],
      'no-debugger': 'error',
      // 禁 debugger 之外的隐式全局
      'no-implicit-globals': 'error',
      // 存量清零后（2026-12-22）下列规则统一升为 error：曾经 323 条 warning 已全部改掉，
      // 此后新增的遮蔽/多余 await/缺失 await/模板属性乱序/未审 v-html 都直接挡提交。
      'no-shadow': ['error', { builtinGlobals: false }],
      'no-return-await': 'error',
      'require-await': 'error',

      // ===== Vue 约定 =====
      'vue/multi-word-component-names': 'off',
      'vue/max-attributes-per-line': 'off',
      'vue/singleline-html-element-content-newline': 'off',
      'vue/html-self-closing': 'off',
      'vue/html-indent': 'off',
      // 模板排版类规则交给 IDE / prettier，不放进闸门（2768 条噪音会淹没真正的问题）
      'vue/first-attribute-linebreak': 'off',
      'vue/html-closing-bracket-newline': 'off',
      'vue/multiline-html-element-content-newline': 'off',
      'vue/max-len': 'off',
      'vue/attributes-order': 'error',
      // 受控 Markdown/公告 HTML 必须逐处确认来源并在行内写理由豁免；新增未审 v-html 直接挡提交
      'vue/no-v-html': 'error',
      'vue/no-unused-components': 'error',
      'vue/no-unused-vars': 'error',
      'vue/require-v-for-key': 'error',
      'vue/no-use-v-if-with-v-for': 'error',
    },
  },

  // Vue SFC 里 script-setup 定义的变量绝大多数只被模板引用，基础 no-unused-vars 的 JS
  // parser 看不到 template，会把它们全部误报（ChatPage.vue 实测 155 个全是误报）。
  // 插件版 vue/no-unused-vars 能同时看 script 与 template，这里关掉基础版、保留插件版。
  {
    files: ['**/*.vue'],
    rules: {
      'no-unused-vars': 'off',
    },
  },

  // 装配层函数：这两个文件已达标 max-lines（≤800），但 useChatEngine() 主函数是
  // 「把各 useXxx/createXxx 装配起来」的线性接线（400+ 行、无逻辑分支可拆），
  // 硬拆只会把装配打散、并引入 TDZ。只豁免这两条的 max-lines-per-function，
  // 其余规则（complexity/max-params/no-unused-vars 等）对它们全部生效。
  {
    files: ['src/chat/useChatEngine.js', 'src/views/ChatPage.vue'],
    rules: {
      'max-lines-per-function': 'off',
    },
  },

  // 测试与脚本：允许大文件与 console；测试桩的参数名（如 (msg, blocks) => ...）
  // 是断言可读性的一部分，基础 no-unused-vars 会把它们当死代码误报。
  {
    files: ['test/**', '../scripts/**', '*.config.js', 'vite.config.js'],
    rules: {
      'max-lines': 'off',
      'max-lines-per-function': 'off',
      'no-console': 'off',
      'no-unused-vars': 'off',
    },
  },
]