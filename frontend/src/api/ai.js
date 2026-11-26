import { request } from './request'
import {
  demoApplySuggestion,
  demoAsk,
  demoDeleteConversations,
  demoGetConversation,
  demoListConversations,
  demoPinConversation,
  demoRenameConversation,
  demoUploadAiImage
} from '../mock/services'

export const askAi = (data, {signal,timeout} = {}) => request({ url: '/ai/ask', method: 'post', data, ...(signal ? {signal} : {}), ...(timeout ? {timeout} : {}) }, () => demoAsk(data), 'ai.ask')

/**
 * 上传随问随传的图片，返回 { id }；发送时把 id 放进 askAi 的 imageId。
 * previewUrl 只在演示模式用来本地回显（真实后端从上传的文件自己存）。
 */
export const uploadAiImage = (file, previewUrl) => {
  const data = new FormData()
  data.append('file', file)
  return request({ url: '/ai/images', method: 'post', data, timeout: 30000 },
    () => demoUploadAiImage(file, previewUrl), 'ai.image-upload')
}

export const listAiConversations = () =>
  request({ url: '/ai/conversations', method: 'get' }, () => demoListConversations(), 'ai.conversations')

export const getAiConversation = (id) =>
  request({ url: `/ai/conversations/${id}`, method: 'get' }, () => demoGetConversation(id), 'ai.conversation')

/** 批量删除历史对话（物理删除；返回实际删掉的 id） */
export const deleteAiConversations = (ids) =>
  request({ url: '/ai/conversations/delete', method: 'post', data: { ids } }, () => demoDeleteConversations(ids), 'ai.conversations-delete')

/** 编辑对话名称 */
export const renameAiConversation = (id, title) =>
  request({ url: `/ai/conversations/${id}/rename`, method: 'post', data: { title } },
    () => demoRenameConversation(id, title), 'ai.conversation-rename')

/** 置顶 / 取消置顶 */
export const pinAiConversation = (id, pinned) =>
  request({ url: `/ai/conversations/${id}/pin`, method: 'post', data: { pinned } },
    () => demoPinConversation(id, pinned), 'ai.conversation-pin')

export const applyAiSuggestion = (id, data) =>
  request({ url: `/ai/suggestions/${id}/apply`, method: 'post', data }, () => demoApplySuggestion(id, data), 'ai.apply')
