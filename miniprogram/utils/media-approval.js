// 每次实际传输前确认，拒绝、会话变化及弹窗失败均不发送。
module.exports = function approveMedia(kind) {
  const app = getApp()
  const session = app.getSession()
  if (!session) return Promise.resolve(false)
  const voice = kind === 'voice'
  return new Promise(resolve => wx.showModal({
    title: voice ? '允许转写这段录音？' : '允许上传这张图片？',
    content: voice
      ? '录音将由本系统后端转交已配置的语音识别服务转成文字。如包含姓名或健康资料，可取消并改为打字。'
      : '图片将上传至本系统，发送问题时可能转交已配置的图像模型。请遮挡姓名、证件和无关健康资料。',
    confirmText: voice ? '允许转写' : '允许上传',
    success: result => resolve(!!result.confirm && app.getSession() === session),
    fail: () => resolve(false)
  }))
}
