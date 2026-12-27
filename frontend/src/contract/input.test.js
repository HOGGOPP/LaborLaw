import { describe, expect, it, vi } from 'vitest'
import { readContractFile, textProblem } from './input'

describe('本地文件与输入校验', () => {
  it('按 Unicode 码点计数，支持大写扩展名、UTF-8 BOM 和原始换行', async () => {
    const text = '😀'.repeat(19996) + ' \r\n '
    expect(await readContractFile([new File(['\ufeff', text], 'sample.MD')])).toEqual({ text })
    expect(textProblem(text + '字')).toContain('20,000')
  })

  it('超过文件大小上限时不读取，等于上限时继续校验文本长度', async () => {
    const file = { name: 'a.txt', size: 131073, arrayBuffer: vi.fn() }
    expect((await readContractFile([file])).error).toContain('128 KiB')
    expect(file.arrayBuffer).not.toHaveBeenCalled()
    const atLimit = new File(['x'.repeat(131072)], 'a.txt')
    expect((await readContractFile([atLimit])).error).toContain('20,000')
  })

  it.each([
    [[new File(['abc'], 'a.txt.exe')], '.txt'],
    [[new File([new Uint8Array([0xc3, 0x28])], 'a.md')], 'UTF-8'],
    [[new File(['\0abc'], 'a.txt')], '二进制'],
    [[new File([' \t\n'], 'a.txt')], '非空'],
    [[{}, {}], '一个文件']
  ])('拒绝错误文件 %#', async (files, message) => {
    const result = await readContractFile(files)
    expect(result.error).toContain(message)
    expect(result.text).toBeUndefined()
  })
})
