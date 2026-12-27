export const TEXT_LIMIT = 20000
const FILE_LIMIT = 128 * 1024

export function textProblem(text, length = Array.from(text).length) {
  if (length > TEXT_LIMIT) return '合同文本超过 20,000 个字符，请缩短后再审查。'
  if (!text.trim()) return '请输入非空的合同文本。'
  if (text.includes('\0')) return '检测到二进制内容，请使用 UTF-8 纯文本。'
  return ''
}

export async function readContractFile(files) {
  if (files?.length !== 1) return { error: '请一次选择一个文件。' }
  const [file] = files
  if (!/\.(txt|md)$/i.test(file.name)) return { error: '仅支持 .txt 或 .md 文件。' }
  if (file.size > FILE_LIMIT) return { error: '文件超过 128 KiB，请改用较小的文件。' }

  try {
    const bytes = await file.arrayBuffer()
    const text = new TextDecoder('utf-8', { fatal: true }).decode(bytes)
    const error = textProblem(text)
    return error ? { error } : { text }
  } catch {
    return { error: '无法读取文件，请确认文件可访问且使用 UTF-8 编码。' }
  }
}
