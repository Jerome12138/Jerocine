import { defineConfig, mergeConfig } from 'vitest/config'
import viteConfig from './vite.config'

/**
 * vitest 配置. 与 vite.config 共享 (alias / plugins 等), 额外加测试相关字段:
 *  - include: 仅匹配单元测试 (src/**\/*.{test,spec}.ts) — 避免误吃 tests/e2e/**.spec.ts
 *    (e2e 是 Playwright 的, 不能被 vitest 跑)
 *  - environment: jsdom, 单测里用到 DOM API
 */
export default mergeConfig(
  viteConfig,
  defineConfig({
    // 本仓在 Windows 上可能经符号链接访问（工作区 → 代码仓）。
    // node 默认 realpath 会把模块解析到**物理路径**，有些开发环境的文件访问层
    // 只放行工作区路径，于是"文件存在却加载失败"。preserveSymlinks 让解析路径
    // 保持经由软链的那一层，避过这个限制。
    resolve: {
      preserveSymlinks: true
    },
    test: {
      include: ['src/**/*.{test,spec}.{ts,tsx,js,jsx}'],
      exclude: ['tests/e2e/**', 'node_modules/**', 'dist/**', 'android/**'],
      environment: 'jsdom',
      globals: true,
      // 2026-10-25 实测: 本机(symlink 工作区 + WorkBuddy brokered-fs 垫片)下并行收集
      // 会静默漏文件 —— 连续两次全量分别只收集到 89/88 个(应 91), 无任何 FAIL 行,
      // "全绿"具有欺骗性。串行后稳定 91 文件/730 用例。勿删。
      fileParallelism: false
    }
  })
)
