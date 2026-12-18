import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import UnoCSS from 'unocss/vite'
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { VitePWA } from 'vite-plugin-pwa'
import { fileURLToPath, URL } from 'node:url'

// 构建期版本目录: 部署脚本注入 JC_BUILD_TS=YYYYMMDD-HHMMSS, 产物落 dist/assets/<TS>/.
// 目的: 让 index.html 的资源引用与 Workbox precache manifest 在同一次构建里天然自洽
// (部署期不再对 index.html 做 sed 改写 —— 那会让 sw.js 的 manifest 与实际 URL 不一致,
//  导致 precache 全量 404、Service Worker 永远装不上).
// 未注入时 (本地 dev / 普通构建) 行为完全不变, 仍是 dist/assets/.
const BUILD_TS = process.env.JC_BUILD_TS ?? ''

// https://vitejs.dev/config/
export default defineConfig({
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  // 构建号注入(2026-10-31): 页面靠它判断"自己是不是旧版"(SW 更新徽标, 见 usePwaUpdate)。
  // 与 assetsDir 同源(BUILD_TS) —— 本页 JS 与它落盘的资源目录永远一致; 未注入时为空串,
  // 消费侧自动回退到旧语义(有 SW 接管就提示)。
  define: {
    __APP_BUILD__: JSON.stringify(BUILD_TS)
  },
  server: {
    host: '0.0.0.0',
    port: 3600,
    strictPort: false,
    // JEROCINE_DEV_PROXY 指向一个完整后端站点(如 https://jerocine.art)时,
    // /api 原样转发(线上后端就挂在 /api/v1 下, 不 rewrite); 真机联调用这条.
    // 未设置时走本地后端 127.0.0.1:3601 并 rewrite 掉 /api 前缀(原行为).
    //
    // /filestore 也必须一起转发(2026-12-18)：后端下发的横图/主视觉是根相对路径
    // (如 /filestore/backdrop/170474.webp), 线上由 nginx location /filestore/ 直接静态托管;
    // dev server 若不转发, 这个路径会命中 SPA 回退(返回 200 text/html) → hero 大图 / 横图裂图
    // (表现为首屏主视觉空白、竖海报错位)。本地后端模式(未设 JEROCINE_DEV_PROXY)下同理转发到 3601。
    proxy: process.env.JEROCINE_DEV_PROXY
      ? {
          '/api': {
            target: process.env.JEROCINE_DEV_PROXY,
            changeOrigin: true,
            secure: false
          },
          '/filestore': {
            target: process.env.JEROCINE_DEV_PROXY,
            changeOrigin: true,
            secure: false
          },
          // 旧 blob 前缀(迁移前存量 URL 仍在用), 与 filestore 同源静态托管
          '/statics': {
            target: process.env.JEROCINE_DEV_PROXY,
            changeOrigin: true,
            secure: false
          }
        }
      : {
          '/api': {
            target: 'http://127.0.0.1:3601',
            changeOrigin: true,
            rewrite: (path) => path.replace(/^\/api/, '')
          },
          '/filestore': {
            target: 'http://127.0.0.1:3601',
            changeOrigin: true
          },
          '/statics': {
            target: 'http://127.0.0.1:3601',
            changeOrigin: true
          }
        }
  },
  plugins: [
    UnoCSS(),
    vue(),
    AutoImport({
      imports: ['vue', 'vue-router', 'pinia', '@vueuse/core'],
      dts: 'src/types/auto-imports.d.ts',
      eslintrc: { enabled: false }
    }),
    Components({
      dirs: ['src/components/base'],
      extensions: ['vue'],
      deep: true,
      dts: 'src/types/components.d.ts'
    }),
    // Service Worker(离线包) — 见方案 §4.
    // 关键: 与上面的 build.assetsDir 版本目录配合 —— precache manifest 在**同一次构建**里
    // 按 dist 实际布局生成, 路径天然带 <TS>, 与线上 URL 自洽(不做任何部署期改写).
    VitePWA({
      // 静默更新: 新 SW 装好即 skipWaiting 激活, 用户不点下次导航/启动也是新版本
      registerType: 'autoUpdate',
      // 注册脚本内联进 index.html —— index.html 本身 no-cache, 无需再为根目录的无 hash 文件
      // (registerSW.js) 单独加缓存规则, 少一个需运维关注的产物。
      injectRegister: 'inline',
      // 不生成 web app manifest(无需"添加到主屏", 避免多一份需维护的清单)
      manifest: false,
      // 只把"页面真会用到"的图放进 precache(2026-11-10 收窄):
      // - `android-chrome-{192,512}.png` **故意不进**: 它们只在有 web app manifest 时才有
      //   意义(浏览器"添加到主屏"是从 manifest 的 icons 读), 而本项目 `manifest: false`、
      //   也没有静态 webmanifest —— 全仓搜不到任何引用, 属脚手架遗留。两张合计 381KB
      //   (512 那张 329KB, 是渐变+软阴影的 3D 渲染, 实测无损重压只值 15%), 让它躺在预缓存
      //   里等于每台设备装机时白下 381KB。文件仍在 public/ 照常发布; 哪天真要恢复
      //   "添加到主屏", 加回 manifest 与这里即可。
      // - `apple-touch-icon.png` 留着: index.html 里确有 `<link rel="apple-touch-icon">`,
      //   Safari 会取(46KB)。
      includeAssets: ['favicon*.png', 'apple-touch-icon.png', 'default-avatar.svg'],
      workbox: {
        // 显式声明, 不依赖插件默认值(§4.2 C5)
        skipWaiting: true,
        clientsClaim: true,
        cleanupOutdatedCaches: true,
        // SW 自身不生成 sourcemap(减少产物; 业务 .map 由部署脚本统一排除)
        sourcemap: false,
        // 按真实布局: 有 JC_BUILD_TS 时资源在 assets/<TS>/*, 无则 assets/*; 两种都被 ** 覆盖
        globPatterns: ['index.html', 'assets/**/*.{js,css,svg,png,ico,woff2}'],
        // 导航命中 precache 的 index.html(不是 NetworkFirst); 新鲜度由 SW 更新通道保证
        navigateFallback: '/index.html',
        navigateFallbackDenylist: [/^\/api\//],
        // 不做 API/字体 runtimeCaching: 字体外链已删除(§5.2), API 一律走网络不缓存。
        // 但静态资源要留一条运行时缓存(2026-11-02 改 NetworkFirst): 未被 precache 的资产
        // (见下方 globIgnores)在首次加载后把自身存进 Cache Storage, 二次启动弱网/离线时回退缓存。
        // 产物文件名带 hash 不可变, 缓存内容安全。
        runtimeCaching: [
          {
            urlPattern: ({ url }) => url.pathname.startsWith('/assets/'),
            // NetworkFirst: 先走网络; 网络失败不向 cache.put() 写(避免 "Failed to execute 'put' on 'Cache'" 错),
            // 回退到 stale-while-revalidate 已有的本地缓存(对 hash 文件名安全).
            // 3 秒网络超时: 弱网/离线时快速 fallback, 不等太久.
            handler: 'NetworkFirst',
            options: {
              cacheName: 'jc-assets',
              networkTimeoutSeconds: 3,
              expiration: { maxEntries: 200, maxAgeSeconds: 60 * 60 * 24 * 30 },
              cacheableResponse: { statuses: [200] }
            }
          }
        ],
        // globIgnores: video-vendor(artplayer + hls.js)不进 precache, 落盘 737KB
        // (占清单 30%)、**gzip 后 218KB** 才是真实网络成本 —— 谈收益时必须分清这两个口径。
        // 只有播放页用: usePlayer.ts 静态引入, 而引用它的只有 PlayView / LiveView 两个
        // **懒加载**路由。关键认知(最容易搞反的一点): 懒加载只决定"何时 import 执行",
        // 不决定"何时下载" ——
        // precache 是 SW install 期按清单无条件拉的, 与访客是否进播放页完全无关, 所以这
        // 218KB 是 100% 设备都要付、只服务其中一部分人。
        // 又因为 assetsDir 带 <TS>, 每次部署 166 条里 160 条 URL 都变(cache key 变)⇒ 清单
        // 全量重下, 这 218KB 是**每次部署**都付一次, 不是只首次。
        // 首次进播放页由上面那条 NetworkFirst 兜住: 该 handler 在 networkTimeoutSeconds
        // 超时且无缓存时**不 reject**, 而是继续 await 网络返回(见 NetworkFirst._handle 的
        // "we'd rather wait until the networkPromise resolves"), 所以慢链路只是"第一次慢
        // 1.8s 左右"(218KB @ 118KB/s), 不会白屏; 下完即进 jc-assets, 同版本内再进播放页
        // 命中 HTTP 长缓存 + jc-assets, 零成本。
        globIgnores: ['**/video-vendor-*']
      }
    }),
  ],
  build: {
    // 现代浏览器基线：不再为老内核降级语法，也不产出 legacy 分流产物。
    // 老浏览器用户自行升级（TV 端已是原生实现，web 只服务桌面/移动浏览器）。
    target: 'es2020',
    cssCodeSplit: true,
    // 版本目录(见顶部 BUILD_TS 说明): 有 TS 时资源落 assets/<TS>/, 否则保持 assets/
    assetsDir: BUILD_TS ? `assets/${BUILD_TS}` : 'assets',
    // sourcemap 开 hidden 模式 — .map 文件正常生成但 bundle 里不引用,
    // 浏览器不会自动加载 (不增加首屏 cost). 但 server 上文件存在,
    // 调试时手动下载 .map 配合 stack 可还原源码定位.
    sourcemap: 'hidden',
    rollupOptions: {
      output: {
        manualChunks: {
          'vue-vendor': ['vue', 'vue-router', 'pinia'],
          'video-vendor': ['artplayer', 'hls.js'],
          'utils-vendor': ['axios', '@vueuse/core']
        }
      }
    },
    minify: 'esbuild'
  },
  esbuild: {
    drop: process.env.NODE_ENV === 'production' ? ['console', 'debugger'] : []
  }
})
