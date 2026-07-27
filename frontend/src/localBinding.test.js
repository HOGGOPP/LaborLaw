import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'

describe('local frontend binding', () => {
  it('binds the development server and proxy to loopback', () => {
    const viteConfig = readFileSync(
      resolve(process.cwd(), 'vite.config.js'), 'utf8')
    expect(viteConfig).toContain("host: '127.0.0.1'")
    expect(viteConfig).toContain("target: 'http://127.0.0.1:8080'")
  })

  it('binds preview to loopback', () => {
    const packageJson = JSON.parse(readFileSync(
      resolve(process.cwd(), 'package.json'), 'utf8'))
    expect(packageJson.scripts.preview).toContain('--host 127.0.0.1')
  })
})
