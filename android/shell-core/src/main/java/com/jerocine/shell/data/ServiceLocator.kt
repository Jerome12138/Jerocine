package com.jerocine.shell.data

import com.jerocine.shell.platform.KeyValueStore
import com.jerocine.shell.settings.ShellPrefs

/**
 * 极简依赖提供者。支持运行时切换服务器地址（同一 APK 连不同后端，参考现有 app 设计）。
 * API base = 服务器地址 + /api/v1/
 *
 * 2026-10-29 解耦: "安卓自身调用的接口域"与"页面站点地址"分离 ——
 *   - 接口根: 构建期注入(JEROCINE_API_BASE, 含 /api 不含 /v1, 形状同前端 VITE_API_BASE),
 *     运行时不可变; 未注入时构建期占位为 *.invalid(见 :app build.gradle, 防"悄悄连错家")
 *     —— 接口全失败, 必须注入真实域; 仅显式空注入(-PjerocineApiBase="")才回退旧行为;
 *   - 站点地址: serverBase, 设置抽屉可改, 只影响 web 壳加载页 / device 登录页。
 */
object ServiceLocator {

    /** 出厂站点地址兜底 —— 仅注入值(JEROCINE_WEB_BASE)为空时才会用到; 占位域名, 公开仓不存真实域名 */
    private const val DEFAULT_SERVER = "https://jerocine.invalid"

    /** 构建期注入的接口根(含 /api, 不含 /v1); 空 = 未注入 */
    @Volatile
    private var injectedApiBase: String = ""

    @Volatile
    var token: String? = null
        private set

    @Volatile
    var serverBase: String = DEFAULT_SERVER
        private set
        /* 语义(2026-10-29 解耦后): 站点地址 —— web 壳加载页 / device 登录页 / 出厂默认。
           安卓自身接口不再跟随它(走 injectedApiBase), 除非构建未注入(空→回退旧行为)。 */

    @Volatile
    lateinit var tokenStore: TokenStore
        private set

    /** 仅用于把"后端地址"镜像进壳层共享 prefs(见 setServer), 不持有 Activity */
    /** 壳层共享 prefs（`jerocine_prefs`）的写入口 —— 不持有 Activity（R4/R5） */
    private var shellPrefsStore: KeyValueStore? = null

    fun init(
        store: KeyValueStore,
        shellPrefs: KeyValueStore,
        injectedApiBase: String = "",
        injectedWebBase: String = "",
    ) {
        applyInjectedApiBase(injectedApiBase)
        // 出厂站点地址: 构建注入值优先, 注入为空才落占位 DEFAULT_SERVER。
        // serverBase 之后仍会被持久化 prefs 覆盖(见下)。
        serverBase = injectedWebBase.trim().ifBlank { DEFAULT_SERVER }
        shellPrefsStore = shellPrefs
        tokenStore = TokenStore(store)
        token = tokenStore.token
        tokenStore.server?.takeIf { it.isNotBlank() }?.let { serverBase = it }
        // 老 web 壳用户升级到单包后的一次性迁移: 后端地址此前只存在壳层 prefs
        // (jerocine_prefs/server_url), TokenStore.server 还是空 ⇒ 不迁移的话原生壳会连默认后端。
        if (tokenStore.server.isNullOrBlank()) {
            shellPrefs.getString(ShellPrefs.KEY_SERVER_URL, null)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let {
                    serverBase = it
                    tokenStore.server = it
                }
        }
        rebuild()
    }

    val isLoggedIn: Boolean get() = !token.isNullOrBlank()

    @JvmStatic
    fun reduceMotionMode(): String =
        if (::tokenStore.isInitialized) tokenStore.reduceMotion else "auto"

    /**
     * 构建期注入接口根(JEROCINE_API_BASE, 形状同前端 VITE_API_BASE: 含 /api、不含版本号)。
     * 由 Application 启动时调用一次; 与 setServer 无关 —— 接口域不随"设置抽屉改站点地址"漂移。
     */
    fun applyInjectedApiBase(url: String?) {
        injectedApiBase = url?.trim()?.trimEnd('/') ?: ""
    }

    /**
     * 当前生效的接口根(到 /api/v1, 无尾斜杠; Retrofit baseUrl 再补 "/")。
     * 注入优先; 仅显式空注入(构建期 -PjerocineApiBase="")才回退 serverBase 旧行为 ——
     * 默认构建占位为 *.invalid(见 :app build.gradle), 该回退对普通自构建不可达。诊断/测试可读。
     */
    val effectiveApiBase: String
        get() {
            val injected = injectedApiBase.trim().trimEnd('/')
            return if (injected.isNotEmpty()) "$injected/v1"
            else serverBase.trimEnd('/') + "/api/v1"
        }

    private fun apiBase(): String = effectiveApiBase + "/"

    
    /**
     * 运行时切换站点地址(web 壳加载页等)。Java 侧(web 壳 WebShellActivity)也要能调,
     * 故 @JvmStatic, 与 saveToken/currentToken 一致。
     * 注意: 只影响站点地址; 接口域由构建注入(applyInjectedApiBase), 不随这里变。
     */
    @JvmStatic
    fun setServer(url: String) {
        serverBase = url.trim().trimEnd('/')
        if (::tokenStore.isInitialized) tokenStore.server = serverBase
        // 镜像到壳层共享 prefs —— web 壳读的是 jerocine_prefs/server_url(UpdateChecker /
        // promptServerUrl 都是它)。单包内两壳必须收敛到同一个后端地址, 否则切换壳模式后
        // 会连到不同后端。键名只在 ShellPrefs 定义一次。
        shellPrefsStore?.putString(ShellPrefs.KEY_SERVER_URL, serverBase)
        rebuild()
    }

    fun saveLogin(token: String, userName: String) {
        this.token = token
        if (::tokenStore.isInitialized) {
            tokenStore.token = token
            tokenStore.userName = userName
        }
    }

    /**
     * 仅存 token（web 壳登录时只有 jwt, 没有 userName —— userName 由前端 localStorage 管理）。
     * 供 Java 侧 UpdateChecker / JerocineBridge 调用, 统一 token 存储到 TokenStore(加密),
     * 切壳模式时登录态不丢。
     */
    @JvmStatic
    fun saveToken(token: String?) {
        // 换账号（token 变化）时清掉用户私有缓存：per-write 失效管不到"上一个人留下的列表"
        val previous = this.token
        this.token = token
        if (::tokenStore.isInitialized) tokenStore.token = token
        if (previous != token && ::userRepository.isInitialized) userRepository.clearUserCache()
    }

    /** 当前 token(Java 侧可读); 未登录返回 null */
    @JvmStatic
    fun currentToken(): String? = token

    fun logout() {
        token = null
        if (::tokenStore.isInitialized) tokenStore.clear()
        // 退出即清用户私有缓存，避免下一个登录账号在本进程里看到上一个人的收藏/历史
        if (::userRepository.isInitialized) userRepository.clearUserCache()
    }

    @Volatile
    lateinit var api: JerocineApi

    lateinit var repository: FilmRepository

    /**
     * 首页落盘快照（2026-12-13）。由 platform 层注入文件位置后创建；
     * 为 null 时等于「不做落盘缓存」（冷启动仍走骨架屏），不影响其它逻辑。
     */
    @Volatile
    var homeSnapshot: com.jerocine.shell.data.cache.SnapshotCache? = null
        private set

    /** 注入快照文件（platform 层在 init 时调用；重复调用可换位置，用于测试/切库） */
    fun installHomeSnapshot(file: java.io.File) {
        homeSnapshot = com.jerocine.shell.data.cache.SnapshotCache(file)
    }

    @Volatile
    lateinit var userRepository: UserRepository
        private set

    @Volatile
    lateinit var liveRepository: LiveRepository
        private set

    /** API 用 OkHttp（严格 TLS，携带登录 token） */
    @Volatile
    lateinit var httpClient: okhttp3.OkHttpClient
        private set

    /**
     * 媒体用 OkHttp（放宽 TLS + 浏览器 UA）：供 Coil 海报 + ExoPlayer 分片复用。
     * 老设备 CA 库太旧、海外源 CDN 证书链验不过 —— 公开内容走这条链绕开。token 绝不经此。
     */
    @Volatile
    lateinit var mediaClient: okhttp3.OkHttpClient
        private set

    private fun rebuild() {
        httpClient = ApiClient.okhttp { token }
        mediaClient = ApiClient.mediaOkhttp()
        val retrofit = ApiClient.retrofit(apiBase(), httpClient)
        api = retrofit.create(JerocineApi::class.java)
        repository = FilmRepository(api)
        // userKey 由 token 派生（不是常量）：退出→换账号后必须错过上一个人的缓存，
        // 否则收藏/历史列表会把前一个用户的数据直接展示给后一个用户（隐私级）
        userRepository = UserRepository(
            retrofit.create(UserApi::class.java),
            userKey = { UserRepository.tokenKey(token) },
        )
        liveRepository = LiveRepository(retrofit.create(JerocineApi::class.java))
    }
}
