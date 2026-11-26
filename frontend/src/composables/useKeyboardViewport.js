import { onMounted,onBeforeUnmount } from 'vue'
import { keyboardViewportState } from '../utils/keyboardViewport'

export function useKeyboardViewport(){
  let referenceHeight=0,width=0,open=false,frame=0
  const focused=()=>{const el=document.activeElement;return el?.isContentEditable || el?.tagName==='TEXTAREA' || (el?.tagName==='INPUT' && ['text','search','email','password','number','tel','url'].includes(el.type))}
  const sync=()=>{
    const viewport=window.visualViewport,innerHeight=window.innerHeight,currentWidth=window.innerWidth
    const height=viewport?.height || innerHeight
    if(width!==currentWidth){width=currentWidth;referenceHeight=innerHeight;open=false}
    if(!focused() && !open)referenceHeight=Math.max(innerHeight,height)
    referenceHeight=Math.max(referenceHeight,innerHeight,height)
    const state=keyboardViewportState({referenceHeight,innerHeight,visualHeight:height,offsetTop:viewport?.offsetTop || 0,scale:viewport?.scale || 1,width,focused:focused(),wasOpen:open,touch:navigator.maxTouchPoints>0 || window.matchMedia('(pointer:coarse)').matches})
    open=state.open
    document.documentElement.classList.toggle('app-keyboard-open',open)
    document.documentElement.style.setProperty('--app-keyboard-inset',`${state.inset}px`)
  }
  const schedule=()=>{cancelAnimationFrame(frame);frame=requestAnimationFrame(sync)}
  onMounted(()=>{sync();window.addEventListener('resize',schedule);window.visualViewport?.addEventListener('resize',schedule);window.visualViewport?.addEventListener('scroll',schedule);document.addEventListener('focusin',schedule);document.addEventListener('focusout',schedule)})
  onBeforeUnmount(()=>{cancelAnimationFrame(frame);window.removeEventListener('resize',schedule);window.visualViewport?.removeEventListener('resize',schedule);window.visualViewport?.removeEventListener('scroll',schedule);document.removeEventListener('focusin',schedule);document.removeEventListener('focusout',schedule);document.documentElement.classList.remove('app-keyboard-open');document.documentElement.style.removeProperty('--app-keyboard-inset')})
}
