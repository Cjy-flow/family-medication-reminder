/**
 * 居民身份证号本地校验（GB 11643-1999，MOD 11-2）。
 *
 * 与后端 IdCardValidator 使用同一套规则：前端校验只为即时提示，
 * 真正决定能否提交的是后端。两处都做，是因为"输入 18 位数字就能点提交、
 * 转圈两秒才被告知校验位错误"的体验很差，而后端也不能信任前端。
 */
const WEIGHTS = [7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2]
const CHECK_CODES = ['1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2']

function normalize(raw) {
  return String(raw || '').replace(/\s/g, '').toUpperCase()
}

function daysInMonth(year, month) {
  return new Date(year, month, 0).getDate()
}

function parseBirth(value) {
  const year = Number(value.slice(0, 4))
  const month = Number(value.slice(4, 6))
  const day = Number(value.slice(6, 8))
  if (!year || !month || !day) return null
  if (year < 1900 || month < 1 || month > 12 || day < 1) return null
  if (day > daysInMonth(year, month)) return null
  const date = new Date(year, month - 1, day)
  if (date.getFullYear() !== year || date.getMonth() !== month - 1 || date.getDate() !== day) return null
  return date
}

function ageOf(birth) {
  const today = new Date()
  let age = today.getFullYear() - birth.getFullYear()
  const beforeBirthday =
    today.getMonth() < birth.getMonth() ||
    (today.getMonth() === birth.getMonth() && today.getDate() < birth.getDate())
  if (beforeBirthday) age -= 1
  return age
}

/**
 * @returns {{valid:boolean, normalized:string, age:number, reason:string}}
 */
function validate(raw) {
  const value = normalize(raw)
  if (!value) return { valid: false, normalized: value, age: -1, reason: '请输入身份证号' }
  if (value.length !== 18) return { valid: false, normalized: value, age: -1, reason: '身份证号应为 18 位' }
  if (!/^\d{17}[0-9X]$/.test(value)) {
    return { valid: false, normalized: value, age: -1, reason: '身份证号格式不正确' }
  }
  const birth = parseBirth(value.slice(6, 14))
  if (!birth || birth.getTime() > Date.now()) {
    return { valid: false, normalized: value, age: -1, reason: '身份证号中的出生日期不合法' }
  }
  let sum = 0
  for (let i = 0; i < 17; i += 1) sum += Number(value.charAt(i)) * WEIGHTS[i]
  if (value.charAt(17) !== CHECK_CODES[sum % 11]) {
    return { valid: false, normalized: value, age: -1, reason: '身份证号校验位不正确，请核对后重试' }
  }
  return { valid: true, normalized: value, age: ageOf(birth), reason: '' }
}

/** 陈**：固定两个星号，不通过星号数量泄露姓名长度 */
function maskName(name) {
  const value = String(name || '').trim()
  if (!value) return ''
  return value.slice(0, 1) + '**'
}

/** 4****1234：保留首位与末四位 */
function maskIdCard(idCard) {
  const value = normalize(idCard)
  if (value.length < 6) return '****'
  return value.slice(0, 1) + '****' + value.slice(-4)
}

module.exports = { normalize, validate, maskName, maskIdCard }
