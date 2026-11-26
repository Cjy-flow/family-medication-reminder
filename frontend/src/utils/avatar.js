/**
 * 头像取值与渲染。
 *
 * 头像有三种形态，共用同一个方框渲染：
 * 1. 预置头像编号（a1..a8）——「emoji + 渐变底」，key 必须与后端
 *    AuthService.AVATARS 白名单一致，否则保存会被拒绝；
 * 2. 上传的图片路径（/api/v1/avatars/…）；
 * 3. 没选过（null/空串）——回退到昵称首字。
 *
 * 预置头像仍然保留：不是每个用户都想上传自己的照片，而选一个 emoji
 * 比"从相册翻一张图"快得多。上传只是多出来的一个选择。
 */
export const AVATAR_PRESETS = [
  { key: 'a1', emoji: '💊', background: 'linear-gradient(135deg, #2f7cf6, #62b0ff)' },
  { key: 'a2', emoji: '🌿', background: 'linear-gradient(135deg, #12b981, #5fd6a8)' },
  { key: 'a3', emoji: '☀️', background: 'linear-gradient(135deg, #f59e0b, #fbbf24)' },
  { key: 'a4', emoji: '🌙', background: 'linear-gradient(135deg, #6366f1, #9aa2ff)' },
  { key: 'a5', emoji: '🐱', background: 'linear-gradient(135deg, #ec4899, #f9a8d4)' },
  { key: 'a6', emoji: '🍀', background: 'linear-gradient(135deg, #0ea5a4, #5eead4)' },
  { key: 'a7', emoji: '🎧', background: 'linear-gradient(135deg, #8b5cf6, #c4b5fd)' },
  { key: 'a8', emoji: '🫧', background: 'linear-gradient(135deg, #0ea5e9, #7dd3fc)' }
]

/** 没选过、或编号已失效时返回 null，调用方回退到昵称首字 */
export const avatarPreset = (key) => AVATAR_PRESETS.find((item) => item.key === key) || null

/**
 * 是不是一张图片，而不是预置头像编号。
 *
 * 认三种来源：
 * - /api/v1/avatars/…  后端上传后返回的站内路径（正常情况）；
 * - data:image/…       演示模式下的本地图片（后端不可用时只在内存里预览）；
 * - http(s)://…        以后换 CDN 或对象存储时的绝对地址。
 *
 * 判断要收敛在这个文件里：组件、选择面板、演示数据都调同一个函数，
 * 否则"这张要不要当图片画"会在不同页面给出不同答案。
 */
export const isAvatarImage = (value) =>
  typeof value === 'string' &&
  (value.startsWith('/api/v1/avatars/') || value.startsWith('data:image/') || /^https?:\/\//i.test(value))

/**
 * 昵称首字（含 emoji 等代理对时也取完整的一个字符）。
 * 昵称可能为空，兜底给一个"用"字，避免渲染出一个空方块。
 */
export const initialOf = (name) => {
  const text = (name || '').trim()
  return text ? [...text][0] : '用'
}

/**
 * 渐变底色；没选头像时与原来的默认头像保持一致。
 * 上传的图片自己铺满整个头像，渐变底只在图片加载失败的一瞬间露出来，用中性灰更稳妥。
 */
export const avatarBackground = (key) =>
  isAvatarImage(key) ? '#eef1f6' : (avatarPreset(key)?.background || 'linear-gradient(135deg, var(--brand), #4fb0ff)')

/** 头像里显示的内容：选了预置头像就是 emoji，否则是昵称首字；图片没有文字 */
export const avatarText = (key, name) => (isAvatarImage(key) ? '' : (avatarPreset(key)?.emoji || initialOf(name)))
