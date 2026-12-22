// @ts-check
// 个人设置「账号」域（从 ProfilePage.vue 抽出）：昵称、头像（emoji / 上传 / 清除）、改密码。
//
// 抽出理由：约 150 行，只关心「我是谁、怎么证明是我」；与偏好、通知、记忆、分享无关。

import { computed, ref } from 'vue'
import { message } from 'ant-design-vue'
import { changePasswordApi, updateMyProfile, uploadAvatarApi } from '../../api'
import { authUser, clearAuth, ensureAuth } from '../../utils/auth'
import { resetSessionStore } from '../store'

// emoji 可选集（比智能体图标集更生活化，便于个人辨识）
const AVATAR_EMOJIS = ['🤖', '🧠', '💡', '📚', '⚖️', '📊', '✍️', '🔍', '🛠️', '💬',
  '🎯', '🧭', '📝', '🌐', '⚡', '🌟', '🍀', '🔥', '🌈', '🐱',
  '🐶', '🦊', '🐼', '🌸', '⚓', '🎨', '🚀', '💎', '☕', '🍎']
const AVATAR_MIMES = ['image/png', 'image/jpeg', 'image/gif', 'image/webp']
const MAX_AVATAR_BYTES = 2 * 1024 * 1024

/**
 * @param {object} deps
 * @param {any} deps.router vue-router
 */
export function useProfileIdentity({ router }) {
  // ---------- 昵称 ----------
  const nickSaving = ref(false)
  const nickForm = ref({ username: '' })
  const originalNickname = ref('')
  const authAccount = computed(() => (authUser.value && authUser.value.user) || '')
  // 与已保存的昵称比对：未改动或清空时不置灰保存，避免无意义请求
  const nickDirty = computed(() => nickForm.value.username.trim() !== originalNickname.value.trim())

  async function saveNickname() {
    const name = nickForm.value.username.trim()
    if (!name) { message.warning('昵称不能为空'); return }
    if (!nickDirty.value) return
    nickSaving.value = true
    try {
      const r = await updateMyProfile(name)
      if (r && r.success !== false) {
        nickForm.value.username = name
        originalNickname.value = name
        message.success('昵称已保存')
        await ensureAuth(true) // 刷新 /auth/me 缓存 → AppLayout 的 computed userName 立即跟着变
      } else message.error(r?.msg || '保存失败')
    } catch (e) { message.error(e.message || '保存失败') }
    finally { nickSaving.value = false }
  }

  // ---------- 头像 ----------
  const avatarPreview = ref('')
  const avatarSaving = ref(false)
  const avatarFileEl = ref(/** @type {any} */ (null))
  const avatarPopOpen = ref(false) // 头像浮层：点头像弹出，点选/关闭后收起
  const avatarIsImage = computed(() => (avatarPreview.value || '').trim().startsWith('/'))
  const avatarStateText = computed(() => {
    const a = (avatarPreview.value || '').trim()
    if (!a) return '当前显示昵称首字'
    return a.startsWith('/') ? '当前显示上传图片' : '当前显示图标'
  })
  const emojiHint = computed(() => avatarIsImage.value
    ? '点选即生效，会替换当前上传的图片'
    : '点选即生效；不选则显示昵称首字')

  // 头像操作只动 avatar 列：昵称传「已保存值」而非输入框草稿，避免换头像时把未保存的昵称一起提交
  const savedNickname = () => originalNickname.value || nickForm.value.username
  // 上传图片是浮层里的一项：关掉浮层再打开文件框（头像按钮本身由 a-popover 的 click 触发弹层）
  const pickAvatar = () => { if (!avatarSaving.value) avatarPopOpen.value = false; avatarFileEl.value?.click() }

  async function pickEmoji(e) {
    if (avatarSaving.value) return
    if (avatarPreview.value === e) { avatarPopOpen.value = false; return }
    avatarSaving.value = true
    try {
      const r = await updateMyProfile(savedNickname(), e)
      if (r && r.success !== false) {
        avatarPreview.value = e; avatarPopOpen.value = false
        await ensureAuth(true); message.success('头像已更新')
      } else message.error(r?.msg || '保存失败')
    } catch (err) { message.error(err.message || '保存失败') }
    finally { avatarSaving.value = false }
  }

  async function onAvatarFile(ev) {
    const file = ev.target.files && ev.target.files[0]
    ev.target.value = '' // 允许重复选同一文件
    if (!file || avatarSaving.value) return
    // 先在前端拦格式与大小：不满足时直接说清楚，不必白跑一次上传
    if (file.type && !AVATAR_MIMES.includes(file.type)) {
      message.error('仅支持 PNG / JPEG / GIF / WebP 格式的图片')
      return
    }
    if (file.size > MAX_AVATAR_BYTES) {
      message.error('图片超过 2MB，请压缩后再上传')
      return
    }
    avatarSaving.value = true
    try {
      const r = await uploadAvatarApi(file)
      const url = r && r.data && r.data.url
      if (url) {
        avatarPreview.value = url; avatarPopOpen.value = false
        await ensureAuth(true); message.success('头像已上传')
      } else message.error('上传失败')
    } catch (err) { message.error(err.message || '上传失败') }
    finally { avatarSaving.value = false }
  }

  async function clearAvatar() {
    if (avatarSaving.value) return
    const wasImage = avatarIsImage.value
    avatarSaving.value = true
    try {
      const r = await updateMyProfile(savedNickname(), '')
      if (r && r.success !== false) {
        avatarPreview.value = ''
        avatarPopOpen.value = false
        await ensureAuth(true)
        message.success(wasImage ? '已清除上传图片' : '已恢复昵称首字')
      } else message.error(r?.msg || '操作失败')
    } catch (err) { message.error(err.message || '操作失败') }
    finally { avatarSaving.value = false }
  }

  // ---------- 改密码 ----------
  const pwdSaving = ref(false)
  const pwdError = ref('')
  const pwdForm = ref({ oldPassword: '', newPassword: '', confirm: '' })

  async function submitPwd() {
    const f = pwdForm.value
    pwdError.value = ''
    if (!f.oldPassword) { pwdError.value = '请输入当前密码'; return }
    if (!f.newPassword || f.newPassword.length < 6) { pwdError.value = '新密码至少 6 位'; return }
    if (f.newPassword !== f.confirm) { pwdError.value = '两次输入的新密码不一致'; return }
    pwdSaving.value = true
    try {
      const r = await changePasswordApi(f.oldPassword, f.newPassword)
      if (r && r.success) {
        message.success('密码已修改，请重新登录')
        clearAuth()
        resetSessionStore()
        router.push('/login')
      } else {
        message.error((r && r.msg) || '修改失败')
      }
    } catch (e) { message.error(e.message || '修改失败') }
    finally { pwdSaving.value = false }
  }

  /** 进页时把服务端身份灌进表单（用户可能已经开始输入：此时只把服务端值记为「已保存值」） */
  function seedIdentity(me) {
    if (!nickForm.value.username) nickForm.value.username = me.username || ''
    originalNickname.value = me.username || ''
    avatarPreview.value = me.avatar || ''
  }

  return {
    AVATAR_EMOJIS,
    nickSaving, nickForm, originalNickname, authAccount, nickDirty, saveNickname,
    avatarPreview, avatarSaving, avatarFileEl, avatarPopOpen, avatarIsImage, avatarStateText, emojiHint,
    pickAvatar, pickEmoji, onAvatarFile, clearAvatar,
    pwdSaving, pwdError, pwdForm, submitPwd, seedIdentity
  }
}
