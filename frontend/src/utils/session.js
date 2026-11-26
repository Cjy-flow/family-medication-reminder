export const TOKEN_KEY = 'medremind_token'
export const PROFILE_KEY = 'medremind_profile_id'

// 登录凭证和当前档案按标签页隔离，允许同一浏览器同时登录不同账号。
// 不读取旧 localStorage 会话，避免新标签页自动使用另一个页面的账号。
export const getToken = () => sessionStorage.getItem(TOKEN_KEY) || ''
export const setToken = (token) => sessionStorage.setItem(TOKEN_KEY, token || '')

export const getStoredProfileId = () => sessionStorage.getItem(PROFILE_KEY) || ''
export const setStoredProfileId = (id) => {
  if (id) sessionStorage.setItem(PROFILE_KEY, id)
  else sessionStorage.removeItem(PROFILE_KEY)
}

export const clearSession = () => {
  sessionStorage.removeItem(TOKEN_KEY)
  sessionStorage.removeItem(PROFILE_KEY)
}

/*
 * 智能问答"当前这一段对话"的身份。
 *
 * 存 sessionStorage：刷新页面留得住，关掉标签页即失效；它是会话级状态，不是账号级数据。
 *
 * 放在这里（而不是留在 AiChatView 里）的唯一原因：登录流程必须能清掉它。
 * 不清的后果很具体——重新登录后第一句提问会带着上一段（甚至上一个账号的）对话 id 打过去，
 * 后端查不到，就会另开一段，用户看到的就是"话题自己切换了"。
 */
export const AI_CONVERSATION_KEY = 'ai-current-conversation'

const conversationKey = (userId) => userId ? `${AI_CONVERSATION_KEY}:${userId}` : AI_CONVERSATION_KEY

export const getAiConversationId = (userId) => {
  try {
    return sessionStorage.getItem(conversationKey(userId)) || ''
  } catch (error) {
    // 隐私模式下 sessionStorage 可能不可用：留不住对话，但不该影响提问本身
    return ''
  }
}

export const setAiConversationId = (id, userId) => {
  try {
    if (id) sessionStorage.setItem(conversationKey(userId), id)
    else sessionStorage.removeItem(conversationKey(userId))
  } catch (error) {
    // 同上：存不下就存不下，不能因此让聊天本身报错
  }
}

/** 回到"没有进行中对话"的状态，下一句提问会开启新的一段。 */
export const clearAiConversationId = (userId) => setAiConversationId('', userId)
