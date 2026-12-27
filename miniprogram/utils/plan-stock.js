// 仅处理当前计划的编辑值。汇总使用百分之一单位，避免浮点尾数。
const text = value => value == null ? '' : String(value)
const amount = value => /^[0-9]+(\.[0-9]{1,2})?$/.test(value) && Number(value) < 100000000
const validUnit = unit => /^[a-zA-Z一-龥μµ]{1,16}$/.test(unit.trim())
const normalize = unit => unit.trim().toLowerCase().replace(/^ml$/, '毫升')
let nextId = 0
const box = (row = {}) => ({
  key: row.id || 'new-' + (++nextId),
  id: row.id || null, quantity: text(row.quantity), unit: row.unit || '',
  expiryDate: row.expiryDate || '', loose: !!row.loose,
  packageSize: text(row.packageSize), shortTerm: !!row.shortTerm
})

function begin(data) {
  const source = data.draft || data
  const boxes = source.boxes.map(row => box(row))
  if (!boxes.length) boxes.push(box({ unit: source.unit || data.doseUnit }))
  return { revision: data.revision, legacy: data.legacy, restored: !!data.draft,
    threshold: text(source.threshold), unit: source.unit || '', boxes,
    doseAmount: data.doseAmount, doseUnit: data.doseUnit || '' }
}

function summary(form) {
  const totals = new Map()
  let missing = false
  for (const row of form.boxes) {
    if (!validUnit(row.unit) || !amount(row.quantity)) { missing = true; continue }
    const key = normalize(row.unit)
    const item = totals.get(key) || { value: 0, unit: row.unit.trim() }
    item.value += Math.round(Number(row.quantity) * 100)
    totals.set(key, item)
  }
  const values = Array.from(totals.values()).map(item => item.value / 100 + ' ' + item.unit)
  const total = (values.join('、') || '待填写') + (missing && values.length ? '（部分未填）' : '')
  const unknown = !Number(form.doseAmount) || !totals.has(normalize(form.doseUnit))
  return { total, unknown }
}

function payload(form, draft) {
  const boxes = form.boxes.map((row, index) => {
    const fail = reason => { throw new Error('第 ' + (index + 1) + ' 盒' + reason) }
    if ((!draft || row.quantity) && !amount(row.quantity)) fail('请填实际余量，最多两位小数')
    if (!draft && !validUnit(row.unit)) fail('请填计量单位')
    if (!draft && !row.expiryDate) fail('请选择有效期')
    if (row.loose) {
      if ((!draft || row.packageSize) && !amount(row.packageSize)) fail('请填原包装数量')
      if (!draft && (!row.shortTerm || Number(row.quantity) * 2 >= Number(row.packageSize))) {
        fail('散装小袋须少于原包装半盒，并确认短期使用和有效期')
      }
    }
    return { id: row.id, loose: row.loose, quantity: row.quantity || null, unit: row.unit.trim(), expiryDate: row.expiryDate || null,
      packageSize: row.loose && row.packageSize ? row.packageSize : null, shortTerm: row.loose && row.shortTerm }
  })
  if ((!draft || form.threshold) && !amount(form.threshold)) throw new Error('请填写低库存阈值，最多两位小数')
  if (!draft && !boxes.some(row => normalize(row.unit) === normalize(form.unit))) {
    throw new Error('阈值单位需与其中一种库存单位一致')
  }
  return { revision: form.revision, boxes, threshold: form.threshold || null, unit: form.unit.trim(), draft }
}

module.exports = { begin, box, summary, payload }
