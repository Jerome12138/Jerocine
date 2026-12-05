package com.jerocine.shell.router

import com.jerocine.shell.platform.KeyValueStore
import com.jerocine.shell.update.AppVersion

/**
 * 远端壳策略拉取结果的落盘（M4 Task 24）。
 *
 * 纯逻辑：只接收「服务端原始 JSON 字符串」，解析失败/字段缺失一律**静默保留旧值**
 * —— 用户此刻没在做更新相关操作，任何提示都只会烦人。
 *
 * 写入 `ShellPolicyStore`（时间戳最后写），**下次启动才生效**（本进程不热切壳）。
 */
object ShellPolicyFetcher {

    /** 返回是否成功落盘；失败静默（不抛、不提示）。 */
    fun applyRaw(store: KeyValueStore, rawJson: String?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (rawJson.isNullOrBlank()) return false
        val parsed = AppVersion.parse(rawJson) ?: return false
        ShellPolicyStore.save(store, ShellPolicy(parsed.shellPolicy.default, parsed.shellPolicy.nativePercent), nowMs)
        return true
    }
}
