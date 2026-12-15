package com.jerocine.shell.settings;

/**
 * 壳层 prefs 契约 —— **唯一声明处**。
 *
 * 2026-12-14：Web 壳已删除，本类曾经承载的「切壳」相关键一并移除：
 * - `KEY_SHELL_MODE`（auto / web / native 用户选择）
 * - `KEY_SHELL_DEFAULT` / `KEY_SHELL_NATIVE_PERCENT` / `KEY_SHELL_POLICY_TS`（远端壳策略与灰度分桶）
 * - `KEY_SHELL_INSTALL_ID`（灰度分桶输入）
 *
 * 只剩一个壳之后这些键既无写入端也无读取端，留着只会让后来者以为还有切壳能力。
 * **文件名与剩余键名仍只在此定义一次**：键名漂移会导致设置错配这类静默 bug。
 */
public final class ShellPrefs {

    /** SharedPreferences 文件名 */
    public static final String NAME = "jerocine_prefs";

    /** 服务器地址（设备码登录/站点跳转用；设置抽屉可改） */
    public static final String KEY_SERVER_URL = "server_url";

    private ShellPrefs() {}
}