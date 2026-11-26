// The floating conversation is independent of the full-page conversation and never creates plans.
export function createQuickAiSession({ ask, getContext, onReply, onError, onSending }) {
  let version=0, request=null, conversationId=''
  const identity=context=>JSON.stringify([context.userId,context.profileId,context.token])
  const cancel=()=>{version++;request?.abort();request=null;onSending(false)}
  const reset=()=>{cancel();conversationId=''}
  const send=async(question)=>{
    if(request || !question.trim())return false
    const context={...getContext()}, expected=identity(context)
    if(!context.userId || !context.token)return false
    const ownVersion=++version, ownRequest=new AbortController()
    request=ownRequest;onSending(true)
    const valid=()=>ownVersion===version && expected===identity(getContext())
    try {
      const result=await ask({question:question.trim(),profileId:context.profileId || undefined,conversationId:conversationId || undefined},{signal:ownRequest.signal,timeout:60000})
      if(!valid())return false
      if(typeof result?.answer!=='string' || !result.answer.trim())throw new Error('INVALID_ANSWER')
      if(result.conversationId)conversationId=result.conversationId
      onReply(result)
      return true
    }catch(error){if(valid() && error.code!=='ERR_CANCELED' && error.name!=='AbortError')onError(error);return false}
    finally {if(ownVersion===version){request=null;onSending(false)}}
  }
  return {send,cancel,reset}
}
