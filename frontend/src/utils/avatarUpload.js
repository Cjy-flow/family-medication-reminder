/**
 * 头像上传前的本地处理：校验 → 缩放 → 转成可上传的 JPEG。
 *
 * 为什么在浏览器里先压一遍：手机随手拍的一张照片动辄 4–8MB、4000px 宽，
 * 而头像最终只显示一两百像素。原样上传的话，用户要等、服务器要解码一张
 * 上亿像素的图（内存直接顶到几百 MB），磁盘也会被几十倍的冗余数据占满。
 * 这里统一缩到 512，既够两倍屏清晰，又把体积压到几十 KB。
 *
 * 输出固定 JPEG：头像框是方的、不透明，PNG 的透明通道在这里没有意义，
 * 而同样画质下 JPEG 小一个数量级。透明区域会被铺成白色，由这里负责，
 * 免得服务端还要再判一次。
 */

/** 与后端 multipart 上限一致：超过就在前端拦下，不必让用户等一个必然失败的请求 */
const MAX_SOURCE_BYTES = 8 * 1024 * 1024

/** 最长边。两倍屏下 200px 的头像用 512 已足够，再大只是浪费流量 */
const MAX_SIDE = 512

const QUALITY = 0.85

/** 标记"这句话可以直接给用户看"，与请求层抛出的错误区分开（那些已经被提示过） */
const fail = (message) => Object.assign(new Error(message), { friendly: true })

/**
 * 读成可绘制的图源。
 *
 * 优先用 createImageBitmap：它会按 EXIF 里的方向信息把图摆正，
 * 否则手机竖拍的照片在头像里会躺倒 90 度，而用户在相册里看是正常的。
 * 解不了的格式（如 HEIC）退回 <img>，再不行就明确告诉用户换一张。
 */
const loadSource = async (file) => {
  if (typeof createImageBitmap === 'function') {
    try {
      return await createImageBitmap(file, { imageOrientation: 'from-image' })
    } catch (error) {
      // 交给下面的兜底路径再试一次
    }
  }

  const url = URL.createObjectURL(file)
  try {
    return await new Promise((resolve, reject) => {
      const image = new Image()
      image.onload = () => resolve(image)
      image.onerror = () => reject(fail('这张图片打不开，换一张试试'))
      image.src = url
    })
  } finally {
    URL.revokeObjectURL(url)
  }
}

/**
 * @param {File} file 用户从相册/文件管理器选中的文件
 * @returns {Promise<{ formData: FormData, dataUrl: string }>}
 *   formData 用于真实上传；dataUrl 是同一张图的本地预览，
 *   后端不可用时演示数据只能拿到浏览器里的这一份。
 */
export async function prepareAvatar(file) {
  if (!file) throw fail('请选择一张图片')
  if (!String(file.type).startsWith('image/')) throw fail('只支持图片文件')
  if (file.size > MAX_SOURCE_BYTES) throw fail('图片不能超过 8MB')

  const source = await loadSource(file)
  const width = source.width || source.naturalWidth || 0
  const height = source.height || source.naturalHeight || 0
  if (!width || !height) throw fail('这张图片打不开，换一张试试')

  const ratio = Math.min(1, MAX_SIDE / Math.max(width, height))
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(1, Math.round(width * ratio))
  canvas.height = Math.max(1, Math.round(height * ratio))

  const ctx = canvas.getContext('2d')
  if (!ctx) throw fail('当前浏览器无法处理图片，请换一张试试')

  // JPEG 没有透明通道，先铺白底；不铺的话透明区域会变成黑色
  ctx.fillStyle = '#ffffff'
  ctx.fillRect(0, 0, canvas.width, canvas.height)
  ctx.imageSmoothingQuality = 'high'
  ctx.drawImage(source, 0, 0, canvas.width, canvas.height)
  if (typeof source.close === 'function') source.close()

  const dataUrl = canvas.toDataURL('image/jpeg', QUALITY)
  const blob = await new Promise((resolve) => canvas.toBlob(resolve, 'image/jpeg', QUALITY))
  if (!blob) throw fail('图片处理失败，请换一张试试')

  const formData = new FormData()
  // 字段名必须与后端 @RequestPart("file") 一致
  formData.append('file', blob, 'avatar.jpg')
  return { formData, dataUrl }
}
