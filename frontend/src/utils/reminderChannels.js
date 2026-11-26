let registrationPromise
export async function systemReminder(task) {
  const title = '用药提醒已到时间'
  const options = { body: '请打开系统核对药品、用量及来源。', tag: `medremind-${task.id}`, data: { url: `/reminders/${task.id}` }, requireInteraction: true }
  if ('serviceWorker' in navigator && window.isSecureContext) {
    registrationPromise ||= navigator.serviceWorker.register('/reminder-sw.js').catch(() => null)
    const registration = await registrationPromise
    if (registration) {
      if (!registration.active) await new Promise(resolve => setTimeout(resolve, 700))
      try { await registration.showNotification(title, options); return } catch { /* fall back on desktop */ }
    }
  }
  const notification = new Notification(title, options)
  notification.onclick = () => { window.focus(); window.location.assign(options.data.url); notification.close() }
}
export const voiceSupported = () => typeof window !== 'undefined' && 'speechSynthesis' in window && 'SpeechSynthesisUtterance' in window
export function speakReminder() {
  if (!voiceSupported()) return
  window.speechSynthesis.cancel()
  const utterance = new SpeechSynthesisUtterance('用药提醒已到时间，请打开系统核对药品、用量和来源。')
  utterance.lang = 'zh-CN'; utterance.rate = 0.9
  const voice = window.speechSynthesis.getVoices().find(v => v.lang.startsWith('zh'))
  if (voice) utterance.voice = voice
  window.speechSynthesis.speak(utterance)
}
export function downloadCalendar(blob) {
  const url=URL.createObjectURL(blob),a=document.createElement('a')
  a.href=url;a.download='用药提醒.ics';document.body.appendChild(a);a.click();a.remove()
  setTimeout(()=>URL.revokeObjectURL(url),30000)
}
