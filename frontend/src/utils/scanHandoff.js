// One-use, in-memory transfer. Images never go into localStorage or a public URL.
let pending = null
export function offerScan(file, userId, profileId) {
  pending = { file, userId, profileId, expiresAt: Date.now() + 5 * 60 * 1000 }
}
export function takeScan(userId, profileId) {
  const value = pending
  pending = null
  return value && value.userId === userId && value.profileId === profileId && value.expiresAt > Date.now() ? value.file : null
}
