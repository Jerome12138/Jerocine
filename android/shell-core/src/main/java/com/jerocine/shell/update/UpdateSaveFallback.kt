package com.jerocine.shell.update

/**
 * 安装包「保存到用户找得到的地方」的纯逻辑（2026-12-27，用户点名要的兜底）。
 *
 * 背景：有些电视（雷鸟等）把所有自动安装入口都堵死 —— 系统安装器拉不起、设置页也没有。
 * 用户要的是「能不能下载安装包到某处，然后让用户自行点击安装」。
 *
 * 这里只做**能单测的决策**（选哪条存储路径、要不要权限、文件名怎么规整、给用户看的位置文案），
 * 真正写 MediaStore / 公共目录在 `ApkUpdater.saveToPublicDownloads`（player-core，触系统 API 不可单测）。
 *
 * ## 两条路径（按 API 分，不按厂商分）
 *
 * - **API 29+**：`MediaStore.Downloads` 插一条 → 落在公共「下载」目录下的 `Jerocine/` 子目录。
 *   **不需要任何存储权限**，文件管理器 / 电视自带的「文件管理」都看得到。
 * - **API < 29**：写 `Environment.getExternalStoragePublicDirectory(DIRECTORY_DOWNLOADS)/Jerocine/`，
 *   需要 `WRITE_EXTERNAL_STORAGE` 运行时权限。
 *
 * **不要放 `Android/data/<包名>/`**：Android 11+ 的文件管理器看不到那里（用户找不着 = 没做）。
 */
object UpdateSaveFallback {

    /** 子目录名（用户可见） */
    const val DIR_NAME = "Jerocine"

    /**
     * 系统存储里的相对路径。
     *
     * 注意：公共下载目录的**系统名是 `Download`（单数）**，不是 `Downloads` ——
     * `Environment.DIRECTORY_DOWNLOADS` 的值就是 `"Download"`；MediaStore.Downloads 的
     * `RELATIVE_PATH` 也以 `Download/` 开头。写错成 `Downloads/` 会多出一个系统不认识的新目录。
     */
    const val RELATIVE_DIR = "Download/$DIR_NAME"

    /** 给用户看的路径（中文系统里 `Download` 显示为「下载」） */
    const val USER_LABEL = "下载/$DIR_NAME"

    const val MIME = "application/vnd.android.package-archive"

    /** 保存策略：29+ 走 MediaStore（免权限），以下写公共目录（要写权限）。 */
    enum class Strategy { MEDIA_STORE, LEGACY_PUBLIC_DIR }

    /**
     * @param needsWritePermission 是否需要 `WRITE_EXTERNAL_STORAGE`（只有 API<29 要）
     */
    data class Plan(
        val strategy: Strategy,
        val needsWritePermission: Boolean,
        val relativeDir: String,
        val userLabel: String,
    )

    /** 按 API 级别决定保存策略。 */
    fun planFor(sdkInt: Int): Plan =
        if (sdkInt >= 29) {
            Plan(Strategy.MEDIA_STORE, needsWritePermission = false, relativeDir = RELATIVE_DIR, userLabel = USER_LABEL)
        } else {
            Plan(Strategy.LEGACY_PUBLIC_DIR, needsWritePermission = true, relativeDir = RELATIVE_DIR, userLabel = USER_LABEL)
        }

    /**
     * 保存时的展示文件名：保证以 `.apk` 结尾、去掉路径分隔符与非法字符
     * （MediaStore 的 `DISPLAY_NAME` 不能带 `/`，否则插入失败）。
     */
    fun displayName(rawName: String): String {
        val base = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "Jerocine-update.apk" }
        return if (cleaned.endsWith(".apk", ignoreCase = true)) cleaned else "$cleaned.apk"
    }

    /** 已保存成功的提示里给用户看的位置（与 [USER_LABEL] 一致，单列函数便于文案统一引用） */
    fun userLocation(): String = USER_LABEL

    /**
     * 这条已存在的条目是不是「本次要保存的那一份」（同名同目录 → 重复保存时覆盖，不是新增）。
     *
     * 2026-12-27 复审 ⑤：MediaStore 对同名插入**不报错、自动改名**（`xxx (1).apk`），
     * 保存两次就会堆出多份 —— 所以插入前按这个判据把旧条目删掉。
     *
     * 兼容 MediaStore 把 `RELATIVE_PATH` 存成带尾斜杠的形态（`Download/Jerocine/`）：
     * 比较时两边都 trimEnd('/')。
     */
    fun isSameSaveTarget(
        existingName: String?,
        existingRelativePath: String?,
        targetName: String,
        targetRelativeDir: String,
    ): Boolean {
        if (existingName != targetName) return false
        return existingRelativePath.orEmpty().trimEnd('/') == targetRelativeDir.trimEnd('/')
    }
}