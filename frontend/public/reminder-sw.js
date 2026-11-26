// No clinical data, authentication tokens or API responses are cached here.
self.addEventListener('install', () => self.skipWaiting())
self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()))
self.addEventListener('notificationclick', (event) => {
  event.notification.close()
  const path=event.notification.data?.url
  const url=/^\/reminders\/[A-Za-z0-9-]+$/.test(path || '') ? path : '/reminders'
  event.waitUntil(self.clients.openWindow(new URL(url,self.location.origin).href))
})
