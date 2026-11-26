import { reactive, watch } from 'vue'

const KEY='medremind.ai-floating'
const defaults=()=>({enabled:true,muted:false,edge:'right',ratio:.55})
let owner='', restoring=false
const key=()=>`${KEY}:${owner}`
const read=()=>{
  try {
    const value=owner ? JSON.parse(localStorage.getItem(key()) || 'null') : null
    if(!value || typeof value!=='object') return defaults()
    return {enabled:typeof value.enabled==='boolean' ? value.enabled : true,muted:typeof value.muted==='boolean' ? value.muted : false,edge:value.edge==='left' ? 'left' : 'right',ratio:typeof value.ratio==='number' && Number.isFinite(value.ratio) ? Math.min(1,Math.max(0,value.ratio)) : .55}
  } catch {return defaults()}
}
export const aiFloatingPreferences=reactive(defaults())
export function setAiFloatingOwner(userId) {
  if(owner===(userId || '')) return
  owner=userId || ''; restoring=true
  Object.assign(aiFloatingPreferences,read()); restoring=false
}
export function resetAiFloatingPosition() { aiFloatingPreferences.edge='right'; aiFloatingPreferences.ratio=.55 }
watch(aiFloatingPreferences,()=>{
  if(restoring || !owner) return
  try {localStorage.setItem(key(),JSON.stringify(aiFloatingPreferences))} catch { /* optional local preference */ }
},{deep:true,flush:'sync'})
if(typeof window!=='undefined') window.addEventListener('storage',event=>{
  if(!owner || event.key!==key()) return
  restoring=true; Object.assign(aiFloatingPreferences,read()); restoring=false
})
