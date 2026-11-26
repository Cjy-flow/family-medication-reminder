<script setup>
defineProps({ active:String, disabled:Boolean })
</script>
<template>
  <nav class="ai-module-nav" aria-label="AI功能模块">
    <router-link to="/ai" :class="{'is-active':active==='qa'}" :aria-current="active==='qa' ? 'page' : undefined" :aria-disabled="disabled" @click="disabled && $event.preventDefault()"><van-icon name="chat-o" /><span>智能问答</span></router-link>
    <router-link to="/plan-assistant" :class="{'is-active':active==='plans'}" :aria-current="active==='plans' ? 'page' : undefined" :aria-disabled="disabled" @click="disabled && $event.preventDefault()"><van-icon name="edit" /><span>计划录入助手</span></router-link>
  </nav>
</template>
<style scoped>
.ai-module-nav { display:flex; gap:5px; padding:5px; margin:12px auto 0; max-width:430px; border:1px solid #e6ecef; border-radius:16px; background:#eff3f5; }
.ai-module-nav a { display:flex; justify-content:center; align-items:center; gap:6px; flex:1; min-width:0; padding:10px 7px; border-radius:12px; color:#80909b; font-size:13px; white-space:nowrap; }
.ai-module-nav a.is-active { color:#167a9c; background:#fff; font-weight:600; box-shadow:0 2px 7px #365b7010; }
.ai-module-nav .van-icon { font-size:17px; }
.ai-module-nav a:focus-visible { outline:2px solid #1684e8; outline-offset:2px; }
</style>
