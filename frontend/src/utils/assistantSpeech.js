/** Own only this assistant's utterance; a closed/muted assistant must not speak a late answer. */
export function createAssistantSpeech({ synthesis, Utterance, onState=()=>{}, onError=()=>{}, setTimer=setTimeout, clearTimer=clearTimeout }) {
  let current=null,timer=null
  const supported=Boolean(synthesis && typeof Utterance==='function' && typeof synthesis.speak==='function')
  const stop=()=>{
    const owned=current;current=null;clearTimer(timer);timer=null
    if(owned){owned.onstart=owned.onend=owned.onerror=null;try{synthesis.cancel()}catch{}}
    onState(false)
  }
  const speak=text=>{
    stop()
    if(!supported){onError('当前浏览器不支持语音朗读，文字回答照常显示');return false}
    if(synthesis.speaking || synthesis.pending){onError('设备正在播放其他语音，请稍后点击朗读');return false}
    const clean=String(text || '').replace(/```[\s\S]*?```/g,'').replace(/\[([^\]]+)\]\([^)]*\)/g,'$1').replace(/[#*_`>]/g,'').trim()
    if(!clean)return false
    let utterance
    try{utterance=new Utterance(clean.length>1200 ? clean.slice(0,1200)+'。内容较长，完整回答请查看文字。' : clean)}catch{onError('当前设备无法启动语音朗读，文字回答照常显示');return false}
    utterance.lang='zh-CN';utterance.rate=1;utterance.volume=1
    try{const voice=synthesis.getVoices?.().find(item=>/^zh([-_]|$)/i.test(item.lang));if(voice)utterance.voice=voice}catch{}
    current=utterance
    utterance.onstart=()=>{if(current===utterance){clearTimer(timer);timer=null;onState(true)}}
    utterance.onend=()=>{if(current===utterance){current=null;clearTimer(timer);timer=null;onState(false)}}
    utterance.onerror=event=>{if(current!==utterance)return;current=null;clearTimer(timer);timer=null;onState(false);if(!['canceled','interrupted'].includes(event.error))onError('朗读暂不可用，可点击回答旁的播放按钮重试')}
    timer=setTimer(()=>{if(current===utterance){stop();onError('语音未能自动播放，请点击回答旁的播放按钮重试')}},6000)
    try{synthesis.speak(utterance);return true}catch{stop();onError('朗读暂不可用，请检查设备声音设置');return false}
  }
  return {speak,stop,supported}
}
