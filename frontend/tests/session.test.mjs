import assert from 'node:assert/strict'
import { test } from 'node:test'
import {
  TOKEN_KEY, PROFILE_KEY, AI_CONVERSATION_KEY,
  getToken, setToken, getStoredProfileId, setStoredProfileId,
  clearSession, getAiConversationId, setAiConversationId, clearAiConversationId
} from '../src/utils/session.js'

function storage() {
  const items = new Map()
  return {
    getItem: (key) => items.get(key) ?? null,
    setItem: (key, value) => items.set(key, String(value)),
    removeItem: (key) => items.delete(key)
  }
}

test('不同标签页的账号、档案和对话互相隔离，退出一个账号不影响另一个', () => {
  const tabA = storage()
  const tabB = storage()
  globalThis.localStorage = storage()
  globalThis.sessionStorage = tabA
  setToken('account-a-token')
  setStoredProfileId('profile-a')
  setAiConversationId('conversation-a')

  globalThis.sessionStorage = tabB
  assert.equal(getToken(), '')
  assert.equal(getStoredProfileId(), '')
  assert.equal(getAiConversationId(), '')
  setToken('account-b-token')
  setStoredProfileId('profile-b')
  setAiConversationId('conversation-b')

  globalThis.sessionStorage = tabA
  assert.equal(getToken(), 'account-a-token')
  assert.equal(getStoredProfileId(), 'profile-a')
  assert.equal(getAiConversationId(), 'conversation-a')
  clearSession()
  clearAiConversationId()
  assert.equal(getToken(), '')

  globalThis.sessionStorage = tabB
  assert.equal(getToken(), 'account-b-token')
  assert.equal(getStoredProfileId(), 'profile-b')
  assert.equal(getAiConversationId(), 'conversation-b')
  assert.equal(localStorage.getItem(TOKEN_KEY), null)
  assert.equal(localStorage.getItem(PROFILE_KEY), null)
})

test('不会从旧的共享存储自动带入其他账号', () => {
  globalThis.localStorage = storage()
  globalThis.sessionStorage = storage()
  localStorage.setItem(TOKEN_KEY, 'legacy-other-account')
  localStorage.setItem(PROFILE_KEY, 'legacy-profile')
  assert.equal(getToken(), '')
  assert.equal(getStoredProfileId(), '')
  setToken('current-account')
  setStoredProfileId('current-profile')
  assert.equal(getToken(), 'current-account')
  assert.equal(getStoredProfileId(), 'current-profile')
  assert.equal(sessionStorage.getItem(AI_CONVERSATION_KEY), null)
})

test('同一标签页的 AI 对话暂存按账号隔离', () => {
  globalThis.sessionStorage = storage()
  setAiConversationId('private-a', 'user-a')
  setAiConversationId('private-b', 'user-b')
  assert.equal(getAiConversationId('user-a'), 'private-a')
  assert.equal(getAiConversationId('user-b'), 'private-b')
  clearAiConversationId('user-b')
  assert.equal(getAiConversationId('user-b'), '')
  assert.equal(getAiConversationId('user-a'), 'private-a')
})
