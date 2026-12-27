const pad = (value, length) => String(value).padStart(length, '0')

function dateParts(value) {
  const [birthYear = '', birthMonth = '', birthDay = ''] = String(value || '').split('-')
  return { birthYear, birthMonth, birthDay }
}

function birthDate(form, now = new Date()) {
  const parts = ['birthYear', 'birthMonth', 'birthDay'].map(key => String(form[key] || '').trim())
  if (parts.every(part => !part)) return null
  if (!/^[0-9]{4}$/.test(parts[0]) || !parts.slice(1).every(part => /^[0-9]{1,2}$/.test(part))) {
    throw new Error('请填写完整的出生年月日')
  }
  const [year, month, day] = parts.map(Number)
  const leap = year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0)
  const days = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31]
  if (!year || month < 1 || month > 12 || day < 1 || day > days[month - 1]) {
    throw new Error('请输入真实的出生日期')
  }
  const iso = [pad(year, 4), pad(month, 2), pad(day, 2)].join('-')
  const today = new Date(now.getTime() + 8 * 60 * 60 * 1000).toISOString().slice(0, 10)
  if (iso > today) throw new Error('出生日期不能晚于今天')
  return iso
}

function measurement(value, label) {
  const input = String(value || '').trim()
  if (!input) return null
  const match = /^([0-9]+)(?:\.([0-9]{1,2}))?$/.exec(input)
  const whole = match && match[1].replace(/^0+(?=[0-9])/, '')
  if (!match || input.length > 32 || whole.length > 8 || Number(input) <= 0) {
    throw new Error(label + '须大于 0，最多两位小数且整数部分最多 8 位')
  }
  return whole + '.' + (match[2] || '').padEnd(2, '0')
}

function contactPhone(value) {
  const number = String(value || '').trim().replace(/[\s()-]/g, '').replace(/^(?:\+86|0086)/, '')
  if (!number) return null
  if (!/^1[3-9][0-9]{9}$/.test(number)) throw new Error('请输入有效的 11 位紧急联系人手机号')
  return number
}

function healthText(selected, notes) {
  return [...selected.filter(item => item !== '其他'), String(notes || '').trim()].filter(Boolean).join('\n')
}

module.exports = { dateParts, birthDate, measurement, contactPhone, healthText }
