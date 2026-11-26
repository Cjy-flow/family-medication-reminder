<script setup>
import { computed, onMounted, ref } from 'vue'
import { showConfirmDialog, showSuccessToast, showToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import ClaimInvitationSheet from '../../components/ClaimInvitationSheet.vue'
import EmptyState from '../../components/EmptyState.vue'
import StatusTag from '../../components/StatusTag.vue'
import {
  createFamilyInvitation,
  listFamilyInvitations,
  listFamilyRelations,
  respondFamilyInvitation,
  revokeFamilyInvitation,
  revokeFamilyRelation,
  updateCareAuthorizations
} from '../../api/family'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { copyText } from '../../utils/clipboard'
import {
  CARE_PERMISSION_LABELS,
  INVITATION_STATUS_LABELS,
  RELATION_LABELS,
  formatDate
} from '../../utils/format'

const auth = useAuthStore()
const profileStore = useProfileStore()

const relations = ref([])
const invitations = ref([])
const loading = ref(true)
const saving = ref(false)

const showInvite = ref(false)
const showClaim = ref(false)
const showAuth = ref(false)
const authRelation = ref(null)

const inviteForm = ref({ profileId: '', inviteeName: '', proposedRelation: 'RELATIVE' })
const authForm = ref([])

const relationOptions = Object.keys(RELATION_LABELS).filter((key) => key !== 'SELF').map((key) => ({ key, label: RELATION_LABELS[key] }))
const permissionKeys = Object.keys(CARE_PERMISSION_LABELS)

const pendingInvitations = computed(() => invitations.value.filter((item) => item.status === 'PENDING'))
const historyInvitations = computed(() => invitations.value.filter((item) => item.status !== 'PENDING'))
const canInvite = computed(() => profileStore.items.some((item) => item.ownerUserId === auth.user?.id || item.primaryContactUserId === auth.user?.id))

/**
 * 我在这条邀请里的身份：INVITER（我发起的）/ INVITEE（已认领到我名下的）/ ''（都不是）。
 *
 * 身份由服务端给出（myRole），前端不自己判断"这算不算发给我的"：
 * 那条规则里含"未认领时怎么算"这类细节，前端照抄一遍迟早和服务端对不上，
 * 而对不上的表现就是"按钮能点、点下去被拒"。
 *
 * myRole 缺失（后端尚未升级）时才退回显示名比对：旧后端认的确实就是显示名，
 * 所以这种兜底与它一致；新后端返回 myRole 后，这条分支不再参与判断。
 */
const roleOf = (invitation) => {
  if (invitation.myRole) return invitation.myRole
  const me = auth.user?.displayName
  if (!me) return ''
  if (invitation.inviterName === me) return 'INVITER'
  if (invitation.inviteeName === me) return 'INVITEE'
  return ''
}

const load = async () => {
  loading.value = true
  try {
    await profileStore.ensure()
    relations.value = (await listFamilyRelations({})) || []
    invitations.value = (await listFamilyInvitations({})) || []
  } catch (error) {
    // 忽略
  } finally {
    loading.value = false
  }
}

onMounted(load)

const openInvite = () => {
  const ownProfile = profileStore.items.find((item) => item.ownerUserId === auth.user?.id || item.primaryContactUserId === auth.user?.id)
  inviteForm.value = { profileId: ownProfile?.id || '', inviteeName: '', proposedRelation: 'RELATIVE' }
  showInvite.value = true
}

const submitInvite = async () => {
  if (!inviteForm.value.profileId) {
    showToast('请选择要授权的用药档案')
    return
  }
  if (!inviteForm.value.inviteeName.trim()) {
    showToast('请填写邀请对象称呼')
    return
  }
  saving.value = true
  try {
    await createFamilyInvitation({ ...inviteForm.value })
    showSuccessToast('邀请已创建')
    showInvite.value = false
    load()
  } catch (error) {
    // 已提示
  } finally {
    saving.value = false
  }
}

const openClaim = () => {
  showClaim.value = true
}

/**
 * 复制邀请码。
 *
 * 码要靠人转述给家里人（当面念、微信发），手抄 8 位十六进制并不轻松，
 * 抄错的结果是对方输入后被告知"邀请码无效"，而两边都不知道错在哪一位。
 * 所以这里失败也要说清楚——不能静默，否则用户以为复制过了。
 */
const copyCode = async (code) => {
  const ok = await copyText(code)
  showToast(ok ? '邀请码已复制' : '复制失败，请长按选中手动复制')
}

/**
 * 认领邀请码。
 *
 * 具体交互（清空输入、提交、提示）在 ClaimInvitationSheet 里：
 * 首页也有同一个入口，两处必须一模一样——包括那句"认领≠同意"。
 */
const onClaimed = () => {
  load()
}

/** 接受或拒绝：只有被邀请人能点，按钮也只为被邀请人渲染 */
const respond = async (invitation, decision) => {
  try {
    await respondFamilyInvitation(invitation.id, { decision })
    showSuccessToast(decision === 'ACCEPTED' ? '已接受邀请' : '已拒绝邀请')
    load()
  } catch (error) {
    // 已提示
  }
}

/**
 * 撤销邀请：发起人把自己发出的邀请收回。
 *
 * 与"拒绝"不是一回事：拒绝是被邀请人明确表态过，撤销是发起人单方面收回，
 * 对方可能压根没看到。所以要二次确认，并把"对方将不能再凭这条邀请加入"讲清楚。
 */
const revokeInvitation = async (invitation) => {
  try {
    await showConfirmDialog({
      title: '撤销邀请',
      message: `撤销后「${invitation.inviteeName}」将无法再凭这条邀请加入照护范围，本次撤销会留痕。`
    })
  } catch (error) {
    return
  }
  try {
    await revokeFamilyInvitation(invitation.id)
    showSuccessToast('已撤销邀请')
    load()
  } catch (error) {
    // 已提示
  }
}

const openAuth = (relation) => {
  authRelation.value = relation
  authForm.value = [...(relation.authorizations || [])]
  showAuth.value = true
}

const saveAuth = async () => {
  saving.value = true
  try {
    await updateCareAuthorizations(authRelation.value.id, { authorizations: authForm.value })
    showSuccessToast('照护授权已更新')
    showAuth.value = false
    load()
  } catch (error) {
    // 已提示
  } finally {
    saving.value = false
  }
}

const revoke = async (relation) => {
  try {
    await showConfirmDialog({ title: '撤销关系', message: '撤销后该用户将失去该档案的全部照护权限，且会留痕。' })
  } catch (error) {
    return
  }
  try {
    await revokeFamilyRelation(relation.id)
    showSuccessToast('已撤销关系')
    load()
  } catch (error) {
    // 已提示
  }
}
</script>

<template>
  <div class="page page--plain page--footer">
    <AppNav title="家庭与照护" />
    <div class="content">
      <div class="stack mt-12">
        <div class="notice">
          <van-icon name="info-o" />
          <span>家庭关系只描述关系（父母、子女、配偶等）；查看档案、提醒服药、确认服药等能力由「照护授权」逐项授予。</span>
        </div>

        <van-skeleton v-if="loading" title :row="5" style="padding: 16px;" />

        <template v-else>
          <div class="section-title" style="margin-left: 0;">待处理邀请</div>
          <div class="card card--flat" style="padding: 0;">
            <template v-if="pendingInvitations.length">
              <div v-for="invitation in pendingInvitations" :key="invitation.id" class="list-cell">
                <div class="icon"><van-icon name="envelop-o" /></div>
                <div class="body">
                  <h4>{{ invitation.profileName }} · {{ RELATION_LABELS[invitation.proposedRelation] || invitation.proposedRelation }}</h4>
                  <!--
                    同一张卡片在两种身份下说的是两件事：
                    发起人等的是对方，被邀请人等的才是自己。写反了会让人以为"这事卡在我这儿"。
                  -->
                  <p v-if="roleOf(invitation) === 'INVITER'">你邀请 {{ invitation.inviteeName }} · 等待对方确认</p>
                  <p v-else-if="roleOf(invitation) === 'INVITEE'">{{ invitation.inviterName }} 邀请你 · 等待你确认</p>
                  <p v-else>{{ invitation.inviterName }} 邀请 {{ invitation.inviteeName }}（由他人发起，你只能查看）</p>
                  <p class="small">
                    邀请码
                    <!-- 点一下就复制：这串码要转述给家里人，手抄容易错位 -->
                    <button type="button" class="copy-code" @click="copyCode(invitation.invitationCode)">
                      <span class="copy-code__value">{{ invitation.invitationCode }}</span>
                      <span class="copy-code__hint">复制</span>
                    </button>
                    · 有效期至 {{ formatDate(invitation.expiresAt) }}
                    <!-- 认领只认码：不把这句话说出来，发起人会以为对方"打开就能看到" -->
                    <template v-if="roleOf(invitation) === 'INVITER'"> · 需要对方用此码认领</template>
                  </p>
                  <div v-if="roleOf(invitation)" class="row mt-8">
                    <!-- 只有被邀请人能决定接不接受 -->
                    <template v-if="roleOf(invitation) === 'INVITEE'">
                      <van-button size="mini" type="primary" @click="respond(invitation, 'ACCEPTED')">接受</van-button>
                      <van-button size="mini" plain @click="respond(invitation, 'REJECTED')">拒绝</van-button>
                    </template>
                    <!-- 发起人手里只有"收回"：把别人的决定摆在发起人面前，等于让他以为自己能替对方答应 -->
                    <van-button v-else size="mini" plain type="danger" @click="revokeInvitation(invitation)">撤销邀请</van-button>
                  </div>
                </div>
                <StatusTag :status="invitation.status" :labels="INVITATION_STATUS_LABELS" />
              </div>
            </template>
            <EmptyState
              v-else
              title="暂无待处理邀请"
              description="收到家人给的邀请码？点下方「输入邀请码」认领；发起邀请仅限档案本人或主要联系人"
              icon="envelop-o"
            />
          </div>

          <div class="section-title" style="margin-left: 0;">家庭关系与照护授权</div>
          <div class="card card--flat" style="padding: 0;">
            <template v-if="relations.length">
              <div v-for="relation in relations" :key="relation.id" class="list-cell">
                <div class="icon"><van-icon name="friends-o" /></div>
                <div class="body">
                  <h4>{{ relation.relatedUserName || '相关用户' }} · {{ RELATION_LABELS[relation.relationType] || relation.relationType }}</h4>
                  <p>{{ relation.profileName }}</p>
                  <p class="small">
                    授权：{{ (relation.authorizations || []).map((code) => CARE_PERMISSION_LABELS[code] || code).join('、') || '暂无' }}
                  </p>
                  <div class="row mt-8">
                    <van-button size="mini" plain type="primary" @click="openAuth(relation)">调整授权</van-button>
                    <van-button size="mini" plain type="danger" @click="revoke(relation)">撤销关系</van-button>
                  </div>
                </div>
                <StatusTag :status="relation.status" />
              </div>
            </template>
            <EmptyState v-else title="暂无家庭关系" description="通过邀请把家人加入照护范围" icon="friends-o" />
          </div>

          <div v-if="historyInvitations.length" class="section-title" style="margin-left: 0;">历史邀请</div>
          <div v-if="historyInvitations.length" class="card card--flat" style="padding: 0;">
            <div v-for="invitation in historyInvitations" :key="invitation.id" class="list-cell">
              <div class="icon"><van-icon name="records" /></div>
              <div class="body">
                <h4>{{ invitation.profileName }} · {{ RELATION_LABELS[invitation.proposedRelation] || invitation.proposedRelation }}</h4>
                <p>{{ invitation.inviterName }} → {{ invitation.inviteeName }}</p>
                <!-- 历史里的码已经失效（已撤销/已拒绝/已过期），不给复制入口：免得被当成还能用的凭证发出去 -->
                <p class="small">邀请码 {{ invitation.invitationCode }}</p>
              </div>
              <StatusTag :status="invitation.status" :labels="INVITATION_STATUS_LABELS" />
            </div>
          </div>
        </template>
      </div>
    </div>

    <div class="footer-bar">
      <div class="inner">
        <!-- 认领入口必须常驻：没有它，被邀请人连"自己有没有被邀请"都无从查起 -->
        <van-button round plain type="primary" icon="invitation" @click="openClaim">输入邀请码</van-button>
        <van-button round type="primary" icon="plus" :disabled="!canInvite" @click="openInvite">发起家庭邀请</van-button>
      </div>
    </div>

    <van-popup v-model:show="showInvite" position="bottom" round>
      <div style="padding: 16px;">
        <div class="card-title"><span>发起家庭邀请</span></div>
        <van-radio-group v-model="inviteForm.profileId">
          <van-cell
            v-for="profile in profileStore.items.filter((item) => item.ownerUserId === auth.user?.id || item.primaryContactUserId === auth.user?.id)"
            :key="profile.id"
            :title="profile.displayName"
            clickable
            @click="inviteForm.profileId = profile.id"
          >
            <template #right-icon><van-radio :name="profile.id" /></template>
          </van-cell>
        </van-radio-group>
        <van-field v-model="inviteForm.inviteeName" label="邀请对象" placeholder="填写家人称呼，如：王阿姨" class="mt-12" />
        <div class="row-wrap mt-12">
          <span
            v-for="option in relationOptions"
            :key="option.key"
            class="chip"
            :class="inviteForm.proposedRelation === option.key ? 'chip--brand' : 'chip--plain'"
            @click="inviteForm.proposedRelation = option.key"
          >
            {{ option.label }}
          </span>
        </div>
        <van-button block round type="primary" class="mt-16" :loading="saving" @click="submitInvite">创建邀请</van-button>
      </div>
    </van-popup>

    <!--
      认领邀请：被邀请人凭邀请人给的码把邀请挂到自己名下。
      认领后邀请出现在「待处理邀请」，接不接受由他随后决定——这一步只解决"这条邀请是给谁的"。
      与首页右上角的入口是同一个组件，行为不会分叉。
    -->
    <ClaimInvitationSheet v-model:show="showClaim" @claimed="onClaimed" />

    <van-popup v-model:show="showAuth" position="bottom" round>
      <div style="padding: 16px;">
        <div class="card-title"><span>设置照护授权</span></div>
        <p class="muted small" style="margin: 0 0 8px;">
          {{ authRelation?.relatedUserName }} · {{ authRelation?.profileName }}
        </p>
        <van-checkbox-group v-model="authForm">
          <van-cell v-for="code in permissionKeys" :key="code" :title="CARE_PERMISSION_LABELS[code]" clickable>
            <template #right-icon><van-checkbox :name="code" /></template>
          </van-cell>
        </van-checkbox-group>
        <div class="notice notice--warn mt-12">
          <van-icon name="warning-o" />
          <span>照护授权只覆盖档案查看、计划协助与服药确认，不包含诊断、处方或剂量调整。</span>
        </div>
        <van-button block round type="primary" class="mt-16" :loading="saving" @click="saveAuth">保存授权</van-button>
      </div>
    </van-popup>
  </div>
</template>
