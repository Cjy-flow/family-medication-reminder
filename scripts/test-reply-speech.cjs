const { test } = require('node:test')
const assert = require('node:assert/strict')
const api = {}
require.cache[require.resolve('../miniprogram/utils/api')] = { exports: api }
const { createReplySpeech } = require('../miniprogram/utils/reply-speech')
const tick = () => new Promise(resolve => setImmediate(resolve))

function setup() {
  const players = [], deleted = [], errors = [], active = []
  global.wx = {
    env: { USER_DATA_PATH: 'local' },
    getFileSystemManager: () => ({
      writeFile: ({ success }) => success(),
      unlink: ({ filePath }) => deleted.push(filePath)
    }),
    createInnerAudioContext() {
      const item = { play() { this.played = true }, stop() { this.stopped = true },
        destroy() { this.destroyed = true }, onEnded(fn) { this.end = fn }, onError() {} }
      players.push(item)
      return item
    }
  }
  api.synthesizeAiReply = async () => new ArrayBuffer(64)
  return { player: createReplySpeech(id => active.push(id), error => errors.push(error)),
    players, deleted, errors, active }
}

test('开始另一条播放时停止上一条，停止后释放音频文件', async () => {
  const { player, players, deleted, active } = setup()
  await player.play('first', '文字一')
  await player.play('second', '文字二')
  assert.equal(players[0].stopped, true)
  assert.equal(players[0].destroyed, true)
  assert.equal(players[1].played, true)
  player.stop()
  assert.equal(players[1].stopped, true)
  assert.equal(deleted.length, 2)
  assert.equal(active.at(-1), '')
})

test('关闭播放或切页时，尚未返回的音频不能开始播放', async () => {
  const { player, players } = setup()
  let deliver
  api.synthesizeAiReply = () => new Promise(resolve => { deliver = resolve })
  const pending = player.play('late', '文字')
  player.stop()
  deliver(new ArrayBuffer(64))
  await pending
  assert.equal(players.length, 0)
})

test('长回复依次读完，期间不会漏掉后面的句子', async () => {
  const { player, players } = setup()
  const called = []
  api.synthesizeAiReply = async text => { called.push(text); return new ArrayBuffer(64) }
  const source = '测'.repeat(451)
  await player.play('long', source)
  assert.equal(called.length, 1)
  players[0].end()
  await tick()
  assert.equal(called.join(''), source)
  assert.equal(players[1].played, true)
  player.stop()
})

test('未配置语音服务时显示错误且不伪装正在播放', async () => {
  const { player, players, errors, active } = setup()
  api.synthesizeAiReply = async () => { throw new Error('unavailable') }
  await player.play('one', '文字')
  assert.equal(players.length, 0)
  assert.match(errors[0], /暂不可用/)
  assert.equal(active.at(-1), '')
})

test('关闭自动播报立即停止，离开问答页时也停止', () => {
  let settings, ai, stopped = 0
  const app = { stopAiSpeech: () => { stopped++ } }
  global.getApp = () => app
  global.Page = page => { settings = page }
  require('../miniprogram/pages/reminder-settings/reminder-settings')
  global.Page = page => { ai = page }
  require('../miniprogram/pages/ai/ai')
  const storage = {}
  global.wx = { setStorageSync: (key, value) => { storage[key] = value } }
  settings.changeVoice.call({ setData() {} }, { detail: { value: false } })
  assert.equal(storage.autoSpeakAi, false)
  assert.equal(stopped, 1)
  const page = { data: {}, abortRecording() {}, replySpeech: { stop() { stopped++ } }, replyPageVisible: true }
  ai.onHide.call(page)
  assert.equal(page.replyPageVisible, false)
  assert.equal(stopped, 2)
})
