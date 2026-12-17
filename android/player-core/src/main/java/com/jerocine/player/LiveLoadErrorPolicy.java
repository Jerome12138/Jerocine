package com.jerocine.player;

import androidx.annotation.Nullable;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;

import java.io.IOException;

/**
 * 直播的加载错误策略：**"上游明确拒绝"的错误一律不重试**（2026-12-15）。
 *
 * ## 为什么需要
 *
 * 咪咕对本站客户端版本返回 `401 BLACK_APP_OR_TERMINAL`（被拉黑）之后，
 * 播放器把它当成普通 IO 错误，按 {@link DefaultLoadErrorHandlingPolicy} 重试若干次
 * （每次都有退避间隔）——**真机实测从进入到报错用了 18 秒**，期间一直转圈。
 *
 * 对"重试也不会成功"的错误做退避重试，是纯粹的浪费：用户多等十几秒，
 * 只为了看到一条本来 1 秒就能确定的结论。
 *
 * ## 判定口径（与 {@link MiguResolver.FailureKind} 对齐）
 *
 * - {@code RESTRICTED}（版权/地域）—— 频道级事实，永不可用 → 不重试
 * - {@code UPGRADE_REQUIRED}（版本被拉黑 / 要求升级）—— 客户端级事实，本版本永不可用 → 不重试
 *
 * 其余（NETWORK / SIGN_INVALID / UNKNOWN）**保持默认重试行为**：它们是暂时性/可自愈的，
 * 重试正是它们该走的路。
 *
 * ## 为什么这算"范例"
 *
 * 这条规则对**所有**新增的取流失败原因都成立：只要某种失败被分类成"终态事实"，
 * 就必须同时做到①给用户人话、②不再无谓重试。两边漏一个，用户看到的仍然是
 * "转很久 + 一个看不懂的错误码"。
 */
public final class LiveLoadErrorPolicy implements LoadErrorHandlingPolicy {

    private final DefaultLoadErrorHandlingPolicy fallback = new DefaultLoadErrorHandlingPolicy();

    /** 是不是"重试也不会变"的终态拒绝。 */
    static boolean isTerminal(IOException exception) {
        for (Throwable t = exception; t != null; t = t.getCause()) {
            if (t instanceof MiguResolver.ResolveException) {
                MiguResolver.FailureKind kind = ((MiguResolver.ResolveException) t).kind;
                return kind == MiguResolver.FailureKind.RESTRICTED
                        || kind == MiguResolver.FailureKind.UPGRADE_REQUIRED
                        || kind == MiguResolver.FailureKind.APP_UPGRADE_REQUIRED;
            }
        }
        return false;
    }

    @Override
    public long getRetryDelayMsFor(LoadErrorInfo loadErrorInfo) {
        if (isTerminal(loadErrorInfo.exception)) {
            // C.TIME_UNSET 表示"不再重试"，播放器会直接以该错误结束本次加载
            return androidx.media3.common.C.TIME_UNSET;
        }
        return fallback.getRetryDelayMsFor(loadErrorInfo);
    }

    @Override
    public int getMinimumLoadableRetryCount(int dataType) {
        // 保留默认次数：终态错误在 getRetryDelayMsFor 里已经被掐掉，
        // 这里不必再按数据类型区分（区分会让"暂时性错误"的可用重试次数变少）。
        return fallback.getMinimumLoadableRetryCount(dataType);
    }

    @Nullable
    @Override
    public FallbackSelection getFallbackSelectionFor(FallbackOptions fallbackOptions,
                                                     LoadErrorInfo loadErrorInfo) {
        if (isTerminal(loadErrorInfo.exception)) return null;
        return fallback.getFallbackSelectionFor(fallbackOptions, loadErrorInfo);
    }
}