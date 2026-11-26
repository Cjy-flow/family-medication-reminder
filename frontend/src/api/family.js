import { request } from './request'
import {
  demoClaimInvitation,
  demoCreateInvitation,
  demoListFamilyInvitations,
  demoListFamilyRelations,
  demoRespondInvitation,
  demoRevokeInvitation,
  demoRevokeRelation,
  demoUpdateAuthorizations
} from '../mock/services'

export const listFamilyRelations = (params = {}) =>
  request({ url: '/family/relations', method: 'get', params }, () => demoListFamilyRelations(params), 'family.relations')

export const listFamilyInvitations = (params = {}) =>
  request({ url: '/family/invitations', method: 'get', params }, () => demoListFamilyInvitations(params), 'family.invitations')

export const createFamilyInvitation = (data) =>
  request({ url: '/family/invitations', method: 'post', data }, () => demoCreateInvitation(data), 'family.invite')

/**
 * 凭邀请码认领：邀请时对方可能还没有账号，库里只有称呼，没有可比的账号 id。
 * 所以"这条邀请发给谁"由码来定，而不是由"称呼 == 显示名"来定。
 * 认领只把邀请挂到当前账号名下（状态仍是 PENDING），接不接受是下一步。
 */
export const claimFamilyInvitation = (data) =>
  request({ url: '/family/invitations/claim', method: 'post', data }, () => demoClaimInvitation(data), 'family.invite-claim')

export const respondFamilyInvitation = (id, data) =>
  request({ url: `/family/invitations/${id}/accept`, method: 'post', data }, () => demoRespondInvitation(id, data), 'family.invite-accept')

/**
 * 撤销邀请：发起人收回自己发出的邀请。
 * 接受/拒绝是被邀请人的动作，撤销是发起人的动作，所以是两个不同的端点。
 */
export const revokeFamilyInvitation = (id) =>
  request({ url: `/family/invitations/${id}`, method: 'delete' }, () => demoRevokeInvitation(id), 'family.invite-revoke')

export const updateCareAuthorizations = (relationId, data) =>
  request({ url: `/family/relations/${relationId}/authorizations`, method: 'put', data }, () => demoUpdateAuthorizations(relationId, data), 'family.authorizations')

export const revokeFamilyRelation = (relationId) =>
  request({ url: `/family/relations/${relationId}`, method: 'delete' }, () => demoRevokeRelation(relationId), 'family.revoke')
