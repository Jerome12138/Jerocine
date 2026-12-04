package com.jerocine.player;

/**
 * 直播播放失败 → 给用户看的一句话（纯函数，JVM 可测）。
 *
 * <p>为什么需要它（2026-12-04 真机反馈「有些源播放报错 2004」）：<br>
 * {@code 2004 (ERROR_CODE_IO_BAD_HTTP_STATUS)} 只是 ExoPlayer 的粗粒度分类，把
 * 403（防盗链/签名过期/运营商校验）、404（源站删了旧路径）、429（限流）、5xx
 * 全混成同一个码。用户看到「播放出错 2004」既不知道发生了什么，也不知道该做什么。
 *
 * <p>实测根因（线上四个源抽样 143 个频道）：坏频道几乎全集中在**源数据本身退化** ——
 * 移动 IPv6 OTT 源（{@code [2409:...]:6610}）对非移动网络回 403、内蒙 {@code nmtv.cn}
 * 的腾讯云 txSecret 已失效回 403。这不是播放器能修的，能做的只有：
 * <b>把话说清楚 + 告诉用户唯一有效的出路（换频道 / 换源）</b>。
 *
 * <p>返回 null 表示「没有更合适的话术」，调用方保留原有诊断文案（含错误码与地址），
 * 不要在这里硬编一句「播放出错」把排障信息吞掉。
 */
public final class LivePlaybackErrorHint {

    private LivePlaybackErrorHint() {
    }

    /** 提示里统一带的出路提示：直播页两种自救手段就是这两条。 */
    private static final String NEXT_STEP = "换个频道或切换播放源再试";

    /**
     * @param errorCode ExoPlayer 的 {@code PlaybackException.errorCode}（如 2004）
     * @param httpStatus 从异常链里取到的 HTTP 状态码；0 表示没拿到（连接被重置等）
     * @return 用户话术；null 表示不接管（调用方走原诊断文案）
     */
    public static String hintFor(int errorCode, int httpStatus) {
        // 状态码优先：同一个 2004 下，403/404/429/5xx 的处置完全不同
        if (httpStatus == 401 || httpStatus == 403) {
            return "该频道源站拒绝访问（" + httpStatus + "）· " + NEXT_STEP;
        }
        if (httpStatus == 404 || httpStatus == 410) {
            return "该频道地址已失效（" + httpStatus + "）· " + NEXT_STEP;
        }
        if (httpStatus == 429) {
            return "源站限流了（429）· 稍后再试或换个频道";
        }
        if (httpStatus >= 500 && httpStatus <= 599) {
            return "源站出错了（" + httpStatus + "）· " + NEXT_STEP;
        }

        switch (errorCode) {
            case 2001: // ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
            case 2002: // ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                return "网络连不上该频道 · 检查网络后重试，或换个频道";
            case 2003: // ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE
                return "该频道没有返回可播放的画面 · " + NEXT_STEP;
            case 2004: // ERROR_CODE_IO_BAD_HTTP_STATUS（没拿到具体状态码）
                return "该频道暂时播不了 · " + NEXT_STEP;
            // 30xx = 解析层：清单（m3u8）或容器数据本身坏了/不支持。
            // 3002 实测最常见：源站返回 HTML 错误页、或被运营商插了非 HLS 内容，
            // ExoPlayer 把它当清单解析必然失败 —— 换播放器也一样，只能换频道/换源。
            case 3001: // ERROR_CODE_PARSING_CONTAINER_MALFORMED
                return "该频道流数据损坏（3001）· " + NEXT_STEP;
            case 3002: // ERROR_CODE_PARSING_MANIFEST_MALFORMED
                return "该频道清单异常（3002）· " + NEXT_STEP;
            case 3003: // ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
            case 3004: // ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
                return "该频道格式不支持（" + errorCode + "）· " + NEXT_STEP;
            default:
                return null;
        }
    }
}
