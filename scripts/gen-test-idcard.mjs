#!/usr/bin/env node
/**
 * 身份证号生成/校验小工具（毕设演示用，无第三方依赖）。
 *
 * 生成的是"格式合法"的号码（GB 11643-1999，MOD 11-2 校验位正确），
 * 不是从真实人口库查出来的；理论上仍可能与真实号码重合，因此只用在
 * 本地演示/测试库，不要写入生产环境，也不要在演示时声称是真实身份。
 *
 * 用法：
 *   node scripts/gen-test-idcard.mjs                 # 生成 10 个 18–60 岁的号
 *   node scripts/gen-test-idcard.mjs --count 5
 *   node scripts/gen-test-idcard.mjs --birth 2010-05-20 --region 110101
 *   node scripts/gen-test-idcard.mjs --check 11010519491231002X
 */

const WEIGHTS = [7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2]
const CHECK_CODES = ['1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2']

function checkDigit(first17) {
  let sum = 0
  for (let i = 0; i < 17; i += 1) sum += Number(first17[i]) * WEIGHTS[i]
  return CHECK_CODES[sum % 11]
}

function isValid(idCard) {
  const value = String(idCard || '').trim().toUpperCase()
  if (!/^\d{17}[0-9X]$/.test(value)) return false
  const year = Number(value.slice(6, 10))
  const month = Number(value.slice(10, 12))
  const day = Number(value.slice(12, 14))
  const date = new Date(year, month - 1, day)
  if (date.getFullYear() !== year || date.getMonth() !== month - 1 || date.getDate() !== day) return false
  if (year < 1900 || date.getTime() > Date.now()) return false
  return checkDigit(value.slice(0, 17)) === value[17]
}

function pad(value, length = 2) {
  return String(value).padStart(length, '0')
}

function ageOf(birth) {
  const today = new Date()
  let age = today.getFullYear() - birth.getFullYear()
  const beforeBirthday =
    today.getMonth() < birth.getMonth() ||
    (today.getMonth() === birth.getMonth() && today.getDate() < birth.getDate())
  return beforeBirthday ? age - 1 : age
}

function randomInt(min, max) {
  return min + Math.floor(Math.random() * (max - min + 1))
}

function generate({ region = '110101', birth, minAge = 18, maxAge = 60 }) {
  let date = birth
  if (!date) {
    const year = new Date().getFullYear() - randomInt(minAge, maxAge)
    const month = randomInt(1, 12)
    const days = new Date(year, month, 0).getDate()
    date = new Date(year, month - 1, randomInt(1, days))
  }
  // 顺序码：奇数分给男性、偶数分给女性；这里随机取，仅用于演示
  const sequence = pad(randomInt(0, 999), 3)
  const first17 = region + date.getFullYear() + pad(date.getMonth() + 1) + pad(date.getDate()) + sequence
  return first17 + checkDigit(first17)
}

function parseArgs(argv) {
  const args = { count: 10 }
  for (let i = 2; i < argv.length; i += 1) {
    const key = argv[i]
    const value = argv[i + 1]
    if (key === '--check') {
      args.check = value
      i += 1
    } else if (key === '--count') {
      args.count = Math.max(1, Math.min(100, Number(value) || 10))
      i += 1
    } else if (key === '--region') {
      args.region = String(value || '110101')
      i += 1
    } else if (key === '--birth') {
      const [year, month, day] = String(value || '').split('-').map(Number)
      if (!year || !month || !day) throw new Error('--birth 格式应为 YYYY-MM-DD')
      args.birth = new Date(year, month - 1, day)
      if (Number.isNaN(args.birth.getTime())) throw new Error('--birth 不是合法日期')
      i += 1
    } else if (key === '--min-age') {
      args.minAge = Number(value) || 18
      i += 1
    } else if (key === '--max-age') {
      args.maxAge = Number(value) || 60
      i += 1
    } else {
      throw new Error('未知参数：' + key)
    }
  }
  return args
}

function main() {
  const args = parseArgs(process.argv)
  if (args.check) {
    const normalized = String(args.check).trim().toUpperCase()
    console.log(normalized + ' -> ' + (isValid(normalized) ? '格式与校验位正确' : '不合法'))
    process.exit(isValid(normalized) ? 0 : 1)
  }

  console.log('区域码  出生日期    年龄  性别  身份证号            校验位')
  for (let i = 0; i < args.count; i += 1) {
    const id = generate(args)
    const birth = id.slice(6, 14)
    const birthDate = new Date(
      Number(birth.slice(0, 4)),
      Number(birth.slice(4, 6)) - 1,
      Number(birth.slice(6, 8))
    )
    const gender = Number(id[16]) % 2 === 1 ? '男' : '女'
    console.log(
      id.slice(0, 6) + '  ' + birth + '    ' + String(ageOf(birthDate)).padStart(3, ' ') + '   ' + gender +
        '    ' + id + '   ' + id[17]
    )
  }
  console.log('\n提示：以上为格式合法的虚构测试数据，仅用于本地演示与自动化测试。')
}

main()
