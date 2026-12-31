const api = require('../../utils/api')
const empty = { open: false, birthDate: '', guardianPhone: '', realName: '', idCardNo: '',
  identityConsent: false, error: '', busy: false, locked: false, message: '' }
Component({
  data: empty,
  lifetimes: { detached() { this.ticket = null; this.disposed = true } },
  methods: {
    start(step) {
      this.ticket = step.ticket || ''
      const locked = !!step.kind && step.kind !== 'UNKNOWN'
      this.setData({ ...empty, open: true, demo: step.demo, locked, existing: !!step.kind,
        ready: step.verificationReady, state: step.state, message: step.message || '' })
    },
    close() {
      if (this.data.busy) return
      this.ticket = null
      this.setData(empty)
      if (this.data.existing) this.triggerEvent('refresh')
    },
    field(e) {
      const key = e.currentTarget.dataset.key
      let value = e.detail.value
      if (key === 'guardianPhone') value = value.replace(/[^0-9]/g, '').slice(0, 11)
      if (key === 'identityConsent') value = !!value.length
      this.setData({ [key]: value, error: '' })
      return value
    },
    async submit(e) {
      const d = this.data
      if (d.busy || !d.open) return
      const action = e.currentTarget.dataset.action
      if (!d.locked && !d.birthDate) return this.setData({ error: '请选择本人出生日期' })
      if (action === 'apply' && !/^1[3-9][0-9]{9}$/.test(d.guardianPhone))
        return this.setData({ error: '请输入监护人的11位手机号' })
      const input = { birthDate: d.birthDate, guardianPhone: action === 'apply' ? d.guardianPhone : '',
        withdraw: action === 'withdraw' }
      if (!d.demo && (!d.existing || !d.locked)) {
        if (!d.identityConsent) return this.setData({ error: '请先阅读并确认实名核验说明' })
        Object.assign(input, { realName: d.realName, idCardNo: d.idCardNo, identityConsent: true })
      }
      this.setData({ busy: true, error: '' })
      try {
        const res = d.existing ? await api.completeAge(input) : await api.finishRegistration({ ...input, ticket: this.ticket })
        if (this.disposed) return
        if ((res.accessToken && res.userId) || (d.existing && res.state === 'ACTIVE')) {
          this.ticket = null
          this.setData(empty)
          this.triggerEvent('complete', res)
        } else if (res.state) {
          this.setData({ state: res.state, locked: true, guardianPhone: '', message: res.message,
            ...(d.existing ? { idCardNo: '', realName: '' } : {}) })
        } else throw new Error('未能完成验证，请重试')
      } catch (err) {
        if (!this.disposed) this.setData({ error: err.message || '请求失败，请稍后重试' })
      } finally {
        if (!this.disposed) this.setData({ busy: false })
      }
    }
  }
})
