/**
 * 计划冲突预检结果整理：纯函数，页面与测试共用。
 * 服务端 conflicts 为硬冲突（阻断保存），warnings 为药效/衔接提醒（确认后可继续）。
 */
function normalize(result) {
  const data = result || {}
  return {
    conflicts: Array.isArray(data.conflicts) ? data.conflicts : [],
    warnings: Array.isArray(data.warnings) ? data.warnings : []
  }
}

function contentOf(list) {
  const text = list.map((item) => {
    const title = item && item.title ? item.title + '：' : ''
    return '• ' + title + String(item && item.message || '')
  }).join('\n')
  return text.length > 700 ? text.slice(0, 697) + '…' : text
}

function summarize(result) {
  const { conflicts, warnings } = normalize(result)
  if (conflicts.length) {
    return {
      blocked: true,
      title: '计划存在冲突',
      content: contentOf(conflicts),
      confirmText: '返回修改'
    }
  }
  if (warnings.length) {
    return {
      blocked: false,
      title: '用药冲突提醒',
      content: contentOf(warnings),
      confirmText: '仍然提交'
    }
  }
  return { blocked: false, empty: true, title: '', content: '', confirmText: '' }
}

/** 把提醒拼进原来的保存确认文案；没有提醒时原样返回 */
function appendTo(content, result) {
  const summary = summarize(result)
  if (summary.empty) return content
  if (summary.blocked) return summary.content
  return summary.content + '\n\n' + content
}

module.exports = { normalize, summarize, appendTo }