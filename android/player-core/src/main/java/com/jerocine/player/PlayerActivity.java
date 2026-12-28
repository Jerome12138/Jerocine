package com.jerocine.player;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.cache.Cache;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

import com.jerocine.player.download.DownloadEngine;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;

/**
 * Jerocine 原生视频播放器(公共模块).
 *
 * 启动模式:
 *   A) 单 URL: EXTRA_URL + EXTRA_TITLE
 *   B) 单源 playlist: EXTRA_PLAYLIST_URLS + EXTRA_PLAYLIST_TITLES + EXTRA_START_INDEX
 *   C) 多源(v3): EXTRA_SOURCES_JSON + EXTRA_CURRENT_SOURCE_ID + EXTRA_START_INDEX
 *
 * 缓存: SimpleCache 1GB LRU(壳缓存目录下 video_cache)
 * 倍速: 0.5 / 1 / 1.3 / 1.5 / 2 / 3
 * 遥控: ←→ ±10s(长按渐进步进, 自动浮现面板) / ↑↓ 唤出面板 / Enter 播暂(自动浮现面板)
 *       / Menu·Info 控制面板 / Back 双击退出
 *
 * 本类只做三件事: ① 装配视图与 helper; ② 实现 {@link PlayerSession.Host} 的 UI 出口;
 * ③ 向 {@link PlayerControl} 注册自身 / 上报播放结局.
 * 播放状态与跨 helper 操作都在 {@link PlayerSession}.
 */
@OptIn(markerClass = UnstableApi.class)
public class PlayerActivity extends AppCompatActivity implements PlayerSession.Host {

    public static final String EXTRA_URL = "url";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_PLAYLIST_URLS = "playlist_urls";
    public static final String EXTRA_PLAYLIST_TITLES = "playlist_titles";
    public static final String EXTRA_START_INDEX = "start_index";
    public static final String EXTRA_RESUME_MS = "resume_ms";
    public static final String EXTRA_SKIP_INTRO_MS = "skip_intro_ms";
    public static final String EXTRA_SKIP_OUTRO_MS = "skip_outro_ms";
    public static final String EXTRA_AUTO_NEXT = "auto_next";
    public static final String EXTRA_FILM_ID = "film_id";
    public static final String EXTRA_FILM_NAME = "film_name";
    /** 影片年份（弹幕聚合接口 title 匹配用, 2026-12-25 弹幕 M1; 缺省 0 = 不传）。 */
    public static final String EXTRA_FILM_YEAR = "film_year";
    public static final String EXTRA_SOURCES_JSON = "sources_json";
    /** 接口根（到 /api/v1，无尾斜杠）：直播指南列按需拉 EPG 用；影片不读。 */
    public static final String EXTRA_API_BASE = "extra_api_base";
    public static final String EXTRA_CURRENT_SOURCE_ID = "current_source_id";
    /**
     * 直播「自取目录」标志（2026-12-04 用户拍板）：置 true 且未带 sources 时，
     * LivePlayerActivity 先显示加载态、自己拉源/频道（先前台拉上次看的源立即起播，
     * 其余源后台补），不再要求壳层先凑齐数据 —— 点「直播」即刻有反应，两端逻辑一致。
     */
    public static final String EXTRA_CATALOG = "catalog_mode";
    /** 直播标志(Q③): 直播入口 buildLivePlayerPayload 必须带上;
     *  旧载荷不传 = false(向后兼容, 一律按 VOD 处理)。
     *  （无载荷的入口一律按 VOD 处理。） */
    public static final String EXTRA_IS_LIVE = "is_live";
    public static final String EXTRA_CACHE_DIR = "cache_dir";

    /** 播放事件回调 — 壳层实现并设置, 播放器在关键节点触发. */
    public interface PlayerEventCallback {
        void onPlayerEvent(String name, JSONObject payload);
    }

    static void emit(String name, JSONObject payload) {
        JerocinePlayer.dispatch(name, payload);
    }

    /** 改当前播放器倍速 — 由 {@link PlayerControl#setSpeed} 在主线程回调. */
    void applyPlaybackSpeed(float speed) {
        ExoPlayer p = session == null ? null : session.player;
        if (p != null) p.setPlaybackParameters(new PlaybackParameters(speed));
    }

    private static final long CACHE_SIZE = 1024L * 1024L * 1024L; // 1GB
    private static final long PROGRESS_TICK_MS = 5000L;
    /** 播放侧 UA(清单/分片同一份) — 源站可能按 UA 给不同表, 各数据源必须一致。 */
    static final String MEDIA_UA = "Jerocine/1.0 (Android TV)";

    /**
     * 并行缓存开关持久化(buffer-perf 规格 D②/§3.6): 播放器侧 SharedPreferences 文件
     * "jerocine"(与 PlayerAdFilterHelper 同文件不同键, MODE_PRIVATE), 键
     * "buffer_parallel_enabled"(boolean, 默认 false = 顺序写保底)。本类是该键唯一读写方,
     * 键名只在此定义一次 —— 禁止第三处硬编码(对齐 ShellPrefs「键名只在此定义一次」口吻)。
     */
    // 包内可见: PlayerDialogHelper 的弹幕设置面板同文件读写(2026-12-25 M3)
    static final String PLAYER_PREFS_FILE = "jerocine";
    private static final String PREF_BUFFER_PARALLEL = "buffer_parallel_enabled";
    /** 弹幕开关持久化(2026-12-25 M1): 键名只在此定义一次。默认**关**（对齐 web jc-danmaku: 2026-10-26 起默认关）。 */
    static final String PREF_DANMU_ENABLED = "danmu_enabled";
    // 弹幕设置面板持久化(M3, 2026-12-25): 包内可见 —— PlayerDialogHelper 的设置弹窗同文件读写
    /** 透明度(%); 字号/速度存千分位(scale×1000); 显示区域存「占屏高 %」(2026-12-25 改语义)。 */
    static final String PREF_DANMU_OPACITY = "danmu_opacity";
    static final String PREF_DANMU_FONT = "danmu_font";
    /** ⚠️ 新 key：旧 "danmu_area" 存的是「底部预留%」(0=满屏…)，语义不同 —— 不读旧 key，默认半屏。 */
    static final String PREF_DANMU_AREA = "danmu_area_pct";
    static final String PREF_DANMU_SPEED = "danmu_speed";

    /** 进程内单例, 避免重开时 "Another SimpleCache instance" 报错 — 进程级资源, 必须静态. */
    private static SimpleCache sCache;
    /** sCache 当前指向的缓存目录(与 intent 期望目录不一致时重建, 支持离线播放切到下载缓存区). */
    private static File sCacheDir;

    /** 当前播放缓存实例(与播放器共用; BufferPrefetcher 写缓存缓冲用, 同包访问). */
    static SimpleCache cacheInstance() {
        return sCache;
    }

    private final Handler toastHandler = new Handler(Looper.getMainLooper());
    private final Handler iconHandler = new Handler(Looper.getMainLooper());
    private final Handler progressHandler = new Handler(Looper.getMainLooper());

    /** 最近一次播放状态 — onDestroy 判断是否自然播完 */
    private int lastPlayerState = -1;

    private PlayerSession session;
    private PlayerView playerView;
    private ProgressBar bufferSpinner;
    private TextView titleText;
    private TextView episodesCount;
    private TextView resolutionBadge;
    private Button adFilterButton;
    /** 底栏"切本地/切在线"按钮(仅当前源本集有本地副本时可见; 文案随当前态翻转)。 */
    private Button btnLocalToggle;
    /** 开关类按钮左上角的状态点(绿=开/灰=关) — 叠在按钮上的兄弟 View. */
    private View dotAdFilter;
    private View dotSpeed;
    private View dotSkip;
    private TextView speedText;
    private TextView adFilterBadge;
    private TextView centerToast;
    private ImageView centerIcon;

    private PlayerAdFilterHelper adFilterHelper;
    private PlayerSkipHelper skipHelper;
    private PlayerGestureHelper gestureHelper;
    private PlayerDialogHelper dialogHelper;
    private PlayerKeyEventHelper keyEventHelper;
    private PlayerSourceHelper sourceHelper;
    private PlayerPrefetchHelper prefetchHelper;
    /** 缓存缓冲(网络差预取, 更多菜单触发); 退出时 cancel. */
    private BufferPrefetcher bufferPrefetcher;
    /**
     * 缓冲进行中(更多菜单「取消缓冲」显隐依据)。start 同步成功后置 true,
     * 收尾(完成/失败/取消/启动同步异常)复位 —— 取消的收尾统一走当前实例的
     * onError("已取消"), 不在 cancel 调用处双写状态/恢复播放。
     */
    private boolean bufferInProgress;
    /**
     * 源测速排程标记(buffer-perf 规格 D⑦/§3.4): onCreate 与 onNewIntent 两个入口均可为
     * 「首次」, 本标记保证每 Activity 会话至多排程一次探测(初筛守卫不过则不置位,
     * 之后的装载入口仍可成为「首次」)。
     */
    private boolean hasProbed;
    /** 源测速 5s 延时器 — onDestroy 与其它 handler 一并 removeCallbacksAndMessages。 */
    private final Handler probeHandler = new Handler(Looper.getMainLooper());

    // ---- 卡顿看门狗跨源 failover(P3, 方案-高峰卡顿单机缓解-2026-11-09 §三) ----
    /** P2b 探测结果缓存(onSourceProbeDone 存, 看门狗选目标复用; 会话内存, 不落盘不上报) */
    private List<SourceSpeedRanker.Result> lastProbeResults;
    /** 产生 {@link #lastProbeResults} 时的影片 id —— 看门狗换片守卫必须比对这个,
     *  而不是拿当前 filmId 自比(那等于恒真, 评审 F1); 换片(onNewIntent)时与结果一起清 */
    private String lastProbeFilmId;
    /** 全量源后台刷新在途标记：直接存 filmId（null = 无在途）。
     *  用 filmId 而非 boolean：换片(onNewIntent) 时旧片的在途响应不得阻断新片拉取 */
    private String sourcesRefreshInFlightFilm;
    /** 手动「测速」在途标志 */
    private boolean manualProbeInFlight;
    // ============================ 弹幕(2026-12-25 M1) ============================
    /** 弹幕渲染封装（DFM 收口, 见 PlayerDanmuOverlay）; 本地/无网络入口时为空壳。 */
    private PlayerDanmuOverlay danmuOverlay;
    /** 弹幕数据助手（聚合接口拉取 + 池缓存, 见 PlayerDanmuHelper）。 */
    private PlayerDanmuHelper danmuHelper;
    /** 用户级总开关（SharedPreferences "jerocine"/danmu_enabled, 默认关对齐 web）。 */
    private boolean danmuEnabled = false;
    /** 当前集是否确认有弹幕: null=未知(拉取中/未拉), false=确认无(弱化按钮+点击提示), true=有。 */
    private Boolean danmuAvailableForCurrent;
    /** 底栏「弹幕」按钮（弱化渲染用, PlayerView 控制视图懒加载现取）。 */
    private Button btnDanmuView;
    /** 弹幕时钟校准轮询 — onDestroy 与其它 handler 一并清理。 */
    private final Handler danmuClockHandler = new Handler(Looper.getMainLooper());
    private final Runnable danmuTick = new Runnable() {
        @Override
        public void run() {
            if (danmuOverlay != null && session != null && session.player != null) {
                danmuOverlay.sync(session.player.getCurrentPosition(), session.player.isPlaying());
            }
            danmuClockHandler.postDelayed(this, 500);
        }
    };
    /** 看门狗定时器 — onDestroy 与其它 handler 一并清理 */
    private final Handler stallHandler = new Handler(Looper.getMainLooper());
    /** 本轮 STATE_BUFFERING 起点(elapsedRealtime); 0=未在计时 */
    private long stallSince;
    /** 本集内看门狗已换源次数(切集归零; 上限/冷却口径见 StallFailoverPolicy) */
    private int stallFailoverCount;
    private long lastStallFailoverAt;
    /**
     * 最近一次**进入卡顿计时**的时刻（elapsedRealtime；0 = 从未卡过）。
     * 测速探针完成时用它判断「近期是否真的卡过」—— 没卡过就只缓存测速结果，不主动换源
     * （用户 2026-12-14：明明当前不卡也会自动切，切得太频繁）。
     */
    private long lastStallDetectedAt;
    /** 上次看门狗换到的源下标(-1=无): 测速结果不变时 pickBest 恒定, 防止同一目标反复横跳 */
    private int lastFailoverTarget = -1;
    /** P3 观测: 上次候选预过滤后「可精确对齐」的源个数（写进决策日志/事件, 便于线上看错切率） */
    private int lastAlignableCount = 0;
    /** Q② 直播 behind-live/reset 兜底防循环闸门(短窗限次). */
    private final PlayerLiveErrorPolicy.RecoveryGate liveRecoveryGate =
            new PlayerLiveErrorPolicy.RecoveryGate(
                    PlayerLiveErrorPolicy.MAX_RECOVERS_PER_WINDOW,
                    PlayerLiveErrorPolicy.RECOVERY_WINDOW_MS);

    /** 媒体源分派工厂（FLV 阶段 0）：保留引用用于「解析失败 → 一次性降级」。 */
    private JcMediaSourceFactory jcFactory;
    /** 咪咕设备侧签名取流（阶段 2）。 */
    private MiguResolver miguResolver;
    /** 媒体 HTTP 客户端（fetchMiguPlayurl 复用，避免每次签名都新建连接池）。 */
    private OkHttpClient mediaHttp;
    /** FLV 断流重连闸门（3 次 / 60s，间隔 1s→2s→4s）。 */
    private final FlvReconnectPolicy.Gate flvReconnectGate = new FlvReconnectPolicy.Gate();
    private final Handler flvReconnectHandler = new Handler(Looper.getMainLooper());

    // ============================ 生命周期 ============================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PlayerControl.get().attach(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_player);
        hideSystemUi();

        session = new PlayerSession(this);
        // 切源弹窗 → 宿主 的动作通道（2026-12-18）：打开弹窗自动刷新全量源 / 「测速」按钮
        session.sourcesRefreshRequester = this::requestSourcesRefresh;
        session.sourceProbeRequester = this::manualSourceProbe;
        // 上一次播放已经不是直播了 → 清掉「冷启动续播直播」标记（用户 2026-12-04 要求）。
        // 放在这里而不是 onDestroy：进点播即事实成立，不用等退出。
        com.jerocine.player.data.LiveResume.mark(this, false, System.currentTimeMillis());

        // 本地文件打开(文件管理器「打开方式」ACTION_VIEW): 立即标记本地模式,
        // 后续跳过 HLS 广告过滤链路, 用 DefaultMediaSourceFactory 自动识别 mp4/ts/m3u8.
        if (LocalPlayback.isLocalAction(getIntent().getAction()) && getIntent().getData() != null) {
            session.localPlayback = true;
            session.localUri = getIntent().getData().toString();
            session.localTitle = LocalPlayback.displayTitle(
                    getIntent().getData().getLastPathSegment(),
                    getIntent().getStringExtra(EXTRA_TITLE));
        }

        // 下载页「播放」无影片上下文时: EXTRA_URL 是本地过滤后清单(file://) + EXTRA_CACHE_DIR
        // 指到下载缓存区(供 buildCacheFactory 复用引擎缓存实例)。不再置独立"离线模式":
        // startFromIntent 走单 URL 兼容装载后, 会话即 isSingleLocalPlaylist(),
        // 与"已下载集播本地"共用同一套判定(见 PlayerModes 类注释)。

        playerView = findViewById(R.id.player_view);
        // ⚠️ PlayerView 必须**不可聚焦**(2026-10-10 实测): 全屏 View 一旦可聚焦,D-pad 焦点搜索
        // 从底栏按钮往"上"找时必被它截胡, 聚到它之后焦点就出不去了 ⇒ 底栏/进度条焦点失效。
        // 按键处理不依赖 PlayerView 焦点 —— 全部走 Activity 级 PlayerKeyEventHelper(见
        // dispatchKeyEvent), 控制条内部按钮各自可聚焦即可。代码级再设一次, 防 PlayerView
        // 构造器内 setFocusable。
        playerView.setFocusable(false);
        playerView.setFocusableInTouchMode(false);
        bufferSpinner = findViewById(R.id.buffer_spinner);
        titleText = findViewById(R.id.title_text);
        episodesCount = findViewById(R.id.episodes_count);
        resolutionBadge = findViewById(R.id.resolution_badge);
        centerToast = findViewById(R.id.center_toast);
        centerIcon = findViewById(R.id.center_icon);

        speedText = findViewById(R.id.speed_text);
        adFilterBadge = findViewById(R.id.ad_filter_badge);

        // helper 之间互不引用: 只依赖 session(状态) + session.host()(UI 出口)
        skipHelper = new PlayerSkipHelper(session);
        adFilterHelper = new PlayerAdFilterHelper(this, session);
        gestureHelper = new PlayerGestureHelper(session);
        dialogHelper = new PlayerDialogHelper(session);
        keyEventHelper = new PlayerKeyEventHelper(session);
        initDanmu();

        // AndroidX OnBackPressedDispatcher 接管返回(predictive back / 系统左滑手势 /
        // 导航栏返回都走这里), 必须注册 callback —— 否则左滑手势返回会被 dispatcher
        // 默认直接 finish() 退出播放器, 绕过 keyEventHelper.handleBack 的
        // "控制条收起 → 双击确认退出"逻辑(与遥控器 BACK 行为不一致).
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                keyEventHelper.handleBack();
            }
        });
        sourceHelper = new PlayerSourceHelper(session);
        prefetchHelper = new PlayerPrefetchHelper(session);

        // 开关初值统一走静态 getter(键名/默认值定义在 PlayerAdFilterHelper, 不在各处硬编码)
        session.adFilterOn = PlayerAdFilterHelper.isAdFilterEnabled(this);
        // 本地模式不显示广告过滤角标: 隐藏它的 hideOnlineControls() 只在控制面板首次变为
        // VISIBLE 时才被调用(见下方 ControllerVisibilityListener), 而面板默认 GONE
        // (setControllerAutoShow(false)) → 不加守卫的话, 本地文件起播后会闪现一个
        // 与本地播放毫无关系的"广告过滤"状态点, 直到用户首次唤出控制面板才消失。
        if (!session.localPlayback) {
            adFilterHelper.updateAdFilterBadge();
        }

        View titleBar = findViewById(R.id.title_bar);
        // 面板可见时: ① 标题栏跟随显隐 ② 进度条默认获焦(用户期望"面板出→进度条选中")
        playerView.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) v -> {
            titleBar.setVisibility(v);
            // 控制面板根节点在 PlayerView 内部(懒加载), 每次显隐时现取, 避免 onCreate 时为空
            View controlsRoot = playerView.findViewById(R.id.player_controls_root);
            if (controlsRoot != null) controlsRoot.setVisibility(v);
            if (v == View.VISIBLE) {
                // "过滤"/"倍速"/"跳过"/"切本地/在线"按钮(含左上角状态点)在 PlayerView 的控制视图里(懒加载): 面板显示时取到
                adFilterButton = playerView.findViewById(R.id.btn_ad_filter);
                dotAdFilter = playerView.findViewById(R.id.dot_ad_filter);
                dotSpeed = playerView.findViewById(R.id.dot_speed);
                dotSkip = playerView.findViewById(R.id.dot_skip);
                btnLocalToggle = playerView.findViewById(R.id.btn_local_toggle);
                if (session.localPlayback || session.isSingleLocalPlaylist()) {
                    hideOnlineControls(); // 本地文件/单集本地: 隐藏在线专属控件(过滤/换源/选集/上下集/跳过)
                    // 倍速/退出对本地文件同样有意义(可调速、可退出), 且不在 hideOnlineControls 的
                    // 隐藏列表里 —— 所以**必须**绑定监听器, 否则它们是"可见但点不动"的死按钮。
                    // TV 遥控器上表现为"按了没反应", 很容易被当成播放器卡死。
                    dialogHelper.bindControlButtons();
                    renderSpeedDot(isSpeedOn());
                } else {
                    dialogHelper.bindControlButtons();
                    renderAdFilterSwitch(session.adFilterOn);
                    renderSpeedDot(isSpeedOn());
                    renderSkipDot(session.skipEnabled);
                    // 弹幕状态点每次面板显隐都重渲染(2026-12-25 修): 此前只在首次 toggle 后才渲染,
                    // 重新打开影片时 dot 还是布局默认灰点 —— 实际开着却显示关
                    renderDanmuSwitch(danmuEnabled);
                }
                bindMoreMenu(); // 在线与本地模式都要(本地=选择本地文件/诊断)
                bindBottomFocusMemory(); // 底部按钮行焦点记忆(进度条 ↓ 恢复上次选中)
                updateLocalOnlineUi(); // 按当前集本地/在线态刷新角标与切换按钮(每面板次显隐都要重算)
                // Q③ 直播: 无进度概念 —— 整行隐藏(位置/时间条/时长), 焦点直落底部按钮行;
                // ±10s seek 的屏蔽在 PlayerKeyEventHelper/PlayerGestureHelper(session.isLiveNow)。
                View progressRow = playerView.findViewById(R.id.jc_progress_row);
                if (progressRow != null) {
                    progressRow.setVisibility(session.isLiveNow() ? View.GONE : View.VISIBLE);
                }
                playerView.post(() -> {
                    if (session.isLiveNow()) {
                        keyEventHelper.focusBottomRow();
                        return;
                    }
                    View prog = playerView.findViewById(androidx.media3.ui.R.id.exo_progress);
                    if (prog != null) prog.requestFocus();
                });
            }
        });
        // media3 自带的"播暂自动弹面板"关闭(2026-10-11): 面板浮现改为在按键层显式控制 ——
        // 快进快退/播暂/切集等操作后由 PlayerKeyEventHelper.showPanelIfHidden() 唤起,
        // 触摸手势路径维持单击切面板语义, 不受 media3 auto-show 干扰
        playerView.setControllerAutoShow(false);
        playerView.setOnTouchListener(gestureHelper::onPlayerTouch);
        // 暂停/缓冲中面板不主动消失(策略见 PlayerAutoHidePolicy); 起播前也按当前态初始化
        playerView.setControllerShowTimeoutMs(
                PlayerAutoHidePolicy.timeoutMs(false, true));

        applySkipSettingsFromIntent(getIntent());

        if (session.localPlayback) {
            initLocalPlayer();
        } else {
            initPlayer();
            sourceHelper.startFromIntent(getIntent());
            // 启动只传当前源（壳层瘦身）⇒ 其余源先用进程内存缓存补全，再后台向服务器动态刷新（2026-12-18）
            maybeBootstrapSources();
            // 单集本地清单(下载页无上下文播单集): 把清单登记进本地副本表,
            // 之后 isEpisodePlayingLocal(0) 恒为 true —— 角标/按钮/自愈/预取与"已下载集播本地"同轨。
            if (session.isSingleLocalPlaylist() && !session.currentRawUrls.isEmpty()) {
                java.util.Map<Integer, String> m = new java.util.HashMap<>();
                m.put(0, session.currentRawUrls.get(0));
                session.localEpisodePlaylists = m;
            }
            // 后台源测速排程(P2b, D⑦): 装载完成后初筛, 5s 延迟探测, 不阻塞起播
            maybeScheduleSourceProbe();
        }
    }

    /** 账号记忆: 壳层按 mid 从账号/本地取跳过秒数传来(默认 90/60, 关闭则传 0); 值 > 0 即视为已开启. */
    private void applySkipSettingsFromIntent(Intent intent) {
        long iMs = intent.getLongExtra(EXTRA_SKIP_INTRO_MS, 0L);
        long oMs = intent.getLongExtra(EXTRA_SKIP_OUTRO_MS, 0L);
        session.skipIntroMs = iMs > 0 ? iMs : PlayerSkipHelper.DEFAULT_SKIP_INTRO_MS;
        session.skipOutroMs = oMs > 0 ? oMs : PlayerSkipHelper.DEFAULT_SKIP_OUTRO_MS;
        session.skipEnabled = (iMs > 0 || oMs > 0);
        session.autoNext = intent.getBooleanExtra(EXTRA_AUTO_NEXT, true);
    }

    /**
     * 本地文件播放器: 不经 HLS 广告过滤链路, 用 DefaultMediaSourceFactory 按扩展名自动识别
     * mp4 / 裸 ts / 本地 m3u8(相对分片由 media3 按文件目录解析). 无缓存(文件已本地),
     * 复用同一套渲染器/缓冲参数/分辨率角标.
     */
    private void initLocalPlayer() {
        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(this)
                .setEnableDecoderFallback(true)
                .forceEnableMediaCodecAsynchronousQueueing();
        // 缓冲参数走统一策略(D⑥): 本地文件模式恒现状值(peak 不影响)
        LoadControl loadControl = buildLoadControl("local");
        final ExoPlayer player = new ExoPlayer.Builder(this, renderersFactory)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(this))
                .setLoadControl(loadControl)
                .build();
        session.player = player;
        playerView.setPlayer(player);

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                lastPlayerState = state;
                bufferSpinner.setVisibility(state == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
                updateControllerAutoHide(); // 暂停/缓冲中面板不主动消失(本地播放同轨)
            }

            @Override
            public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                updateControllerAutoHide();
            }

            @Override
            public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
                if (resolutionBadge == null) return;
                String label = PlayerQuality.resolutionLabel(videoSize.width, videoSize.height);
                resolutionBadge.setVisibility(label == null ? View.GONE : View.VISIBLE);
                if (label != null) resolutionBadge.setText(label);
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                showCenterToast("本地文件播放失败: " + error.getErrorCodeName(), 2600);
            }
        });

        titleText.setText(session.localTitle.isEmpty() ? "本地视频" : session.localTitle);
        player.setMediaItem(MediaItem.fromUri(Uri.parse(session.localUri)));
        player.prepare();
        player.setPlayWhenReady(true);
    }

    /**
     * LoadControl 统一装配(P2a, buffer-perf 规格 D⑤/D⑥/§3.3): 本地/在线两处装配收敛到
     * 此, 消灭两份逐字副本(改一漏一即本地/在线行为分叉)。参数表见
     * {@link PlayerLoadControlPolicy}: 非高峰在线 = 本地恒定 = {30_000, 120_000, 1_500,
     * 2_500}(现状 golden); 高峰在线 = {60_000, 150_000, 3_000, 5_000}。
     * 高峰判定用 {@link PeakWindow}(java.util.Calendar/TimeZone 口径, 禁 java.time),
     * 每次装配取一次; setBufferDurationsMs 位次不变 (min, max, playback, rebuffer)。
     *
     * @param mode "local" / "online"(仅用于 logcat 核对)
     */
    private LoadControl buildLoadControl(String mode) {
        boolean peak = PeakWindow.isPeak(System.currentTimeMillis(), TimeZone.getDefault());
        // 缓冲参数不按设备档位区分（2026-12-25 用户口径：不要为 LITE 降缓冲，会影响播放体验）。
        PlayerLoadControlPolicy p = PlayerLoadControlPolicy.resolve("local".equals(mode), peak);
        android.util.Log.i("JcLoadControl", "mode=" + mode + " peak=" + peak
                + " buffer=" + p.minBufferMs() + "/" + p.maxBufferMs() + "/"
                + p.bufferForPlaybackMs() + "/" + p.bufferForPlaybackAfterRebufferMs()
                + " back=" + p.backBufferMs());
        return new DefaultLoadControl.Builder()
                .setBufferDurationsMs(p.minBufferMs(), p.maxBufferMs(),
                        p.bufferForPlaybackMs(), p.bufferForPlaybackAfterRebufferMs())
                .setPrioritizeTimeOverSizeThresholds(true)
                .setBackBuffer(p.backBufferMs(), true)
                .build();
    }

    private void initPlayer() {
        OkHttpClient http = buildMediaHttp();
        mediaHttp = http;
        DataSource.Factory cacheFactory = buildCacheFactory(http);
        DataSource.Factory manifestFactory = buildManifestDataSourceFactory(http);
        // 端侧本地广告过滤: 全 HLS 内容用自定义播放列表解析器, 抓到 m3u8 后用本地内核剔除广告再解析.
        // 本地清单(file://)是下载时已过滤的产物, 直接放行, 无需按会话形态切换解析器 ——
        // 统一挂在工厂上, 在线/本地分片装载同一条路(2026-10-09 去掉 offlinePlayback 特例)。
        // Q①(2026-11-05): DATA_TYPE_MANIFEST(master/媒体清单)绕过 SimpleCache 每次回源 ——
        // 直播清单被缓存成静态快照 → PlaylistStuckException 的根因; 分片维持 CacheDataSource。
        HlsMediaSource.Factory hlsFactory = new HlsMediaSource.Factory(
                new HlsManifestSplitDataSourceFactory(manifestFactory, cacheFactory));
        hlsFactory.setPlaylistParserFactory(adFilterHelper.new FilterPlaylistParserFactory());
        hlsFactory.setAllowChunklessPreparation(true);
        // FLV 阶段 0：容器直连（.flv/.ts/mp4/mkv/m4a）走 Progressive，数据源用**不带 cache** 的
        // manifestFactory（纯 OkHttp + DefaultDataSource，兼容 file:// 本地集）；m3u8/无后缀仍走 HLS。
        // 咪咕：migu:// 现签成真实地址。签名本地算（方案 C：常量由服务器下发，上游改常量只改
        // 服务端、不必更 APK；本地签名零网络、无每频道请求）。
        miguResolver = new MiguResolver(this::fetchMiguPlayurl,
                new MiguResolver.OrgJsonParser(), this::followMiguPlaylist);
        MiguSignConfigLoader.fetchAsync(getIntent().getStringExtra(PlayerActivity.EXTRA_API_BASE),
                this::fetchMiguPlayurl);
        DataSource.Factory resolvedManifest = JcMediaSourceFactory.wrapMigu(manifestFactory, miguResolver);
        // 咪咕 HLS 回落用**无广告过滤**的 HLS 工厂：migu 清单形态与常规 IPTV 不同，
        // 走过滤链路有误删分片风险（方案 §4.3）。它同样不入 SimpleCache。
        HlsMediaSource.Factory hlsNoFilter = new HlsMediaSource.Factory(
                new HlsManifestSplitDataSourceFactory(resolvedManifest, resolvedManifest));
        hlsNoFilter.setAllowChunklessPreparation(true);
        jcFactory = new JcMediaSourceFactory(hlsFactory, resolvedManifest)
                .withMiguHlsFactory(hlsNoFilter);
        MediaSource.Factory msFactory = jcFactory;
        // 解码: 硬解吃不消时回退软解; 异步队列送解码(全机型强制开)
        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(this)
                .setEnableDecoderFallback(true)
                .forceEnableMediaCodecAsynchronousQueueing();
        // 缓冲参数走统一策略(P2a, buffer-perf 规格 D⑤/D⑥): 非高峰 = 现状四值(golden),
        // 高峰在线放大一档 —— 高峰判定在装配时刻取一次, 会话内不热切换(跨峰边界
        // 沿用装配档位, 已知限制); 此前这里与 initLocalPlayer 各有一份逐字副本。
        LoadControl loadControl = buildLoadControl("online");
        final ExoPlayer player = new ExoPlayer.Builder(this, renderersFactory)
                .setMediaSourceFactory(msFactory)
                .setLoadControl(loadControl)
                .build();
        session.player = player;
        playerView.setPlayer(player);

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                lastPlayerState = state;
                // 卡顿看门狗(P3): STATE_BUFFERING 连续计时, READY/IDLE/ENDED 清表。
                // 仅在线监听挂 —— failover 是多源在线语义(本地文件监听不挂, 守卫再兜一层)。
                if (state == Player.STATE_BUFFERING) {
                    armStallWatchdog();
                } else {
                    disarmStallWatchdog();
                }
                bufferSpinner.setVisibility(state == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
                updateControllerAutoHide(); // 暂停/缓冲中面板不主动消失
                updateFilterLoadingText(state);
                if (state == Player.STATE_READY) {
                    session.episodeSwitching = false;
                    if (!session.introSkippedForCurrent) {
                        skipHelper.applySkipIntro();
                        session.introSkippedForCurrent = true;
                    }
                    // 起播弹一次"过滤状态"(每集一次); 本地集清单已过滤, 无过滤状态可弹(角标显示"本集本地播放")
                    if (!session.filterToastShownForEpisode
                            && !session.isEpisodePlayingLocal(session.player.getCurrentMediaItemIndex())) {
                        session.filterToastShownForEpisode = true;
                        adFilterHelper.showFilterStatus();
                    }
                }
            }

            @Override
            public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                updateControllerAutoHide(); // 暂停/缓冲中面板不主动消失
                if (session.player == null) return;
                if (!playWhenReady) {
                    // 暂停: 中央暂停图标持久显示 + 弹控制面板
                    if (session.player.getPlaybackState() == Player.STATE_READY) {
                        showCenterIconPersistent(R.drawable.ic_pause);
                        if (playerView != null) playerView.showController();
                    }
                } else {
                    showCenterIcon(R.drawable.ic_play, 600);
                }
            }

            /** 弹幕暂停跟随(2026-12-25 M1): DFM 内部时钟独立于播放器, 播放态变化即同步暂停/恢复。 */
            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                if (danmuOverlay != null) danmuOverlay.onPlayingChanged(isPlaying);
            }

            /** 倍速变化: DFM 按真实时间走, 只重锚点, 漂移交给下一轮 danmuTick 校准(不清屏)。 */
            @Override
            public void onPlaybackParametersChanged(PlaybackParameters playbackParameters) {
                if (danmuOverlay != null) danmuOverlay.rebase();
            }

            /**
             * 诊断：首帧是否真的渲染出来了。
             *
             * <p>用来区分「有声音没画面」的两种成因：有这条日志 = 渲染器正常出帧，
             * 问题在显示层/遮挡；完全没有 = 视频渲染器没起来（解码器或输出表面）。
             * 2026-12-04 加（用户反馈「直播完去点播黑屏有声音」，当轮没能复现取证）。
             */
            @Override
            public void onRenderedFirstFrame() {
                android.util.Log.i("PlayerActivity", "首帧已渲染（视频渲染器正常出帧）");
            }

            /** 分辨率实时更新: 码率切换/切集后都会回调; 未就绪宽高为 0 → 隐藏. */
            @Override
            public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
                android.util.Log.i("PlayerActivity",
                        "videoSize " + videoSize.width + "x" + videoSize.height);
                if (resolutionBadge == null) return;
                String label = PlayerQuality.resolutionLabel(videoSize.width, videoSize.height);
                if (label == null) {
                    resolutionBadge.setVisibility(View.GONE);
                } else {
                    resolutionBadge.setText(label);
                    resolutionBadge.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onMediaItemTransition(MediaItem mediaItem, int reason) {
                session.introSkippedForCurrent = false;
                session.outroPromptShown = false;
                session.episodeSwitching = true;
                // 切集(选集 seek / 上下一集 / 自动连播): 旧集的缓冲窗口作废, 停掉在途预取
                // (切集经 seekTo* 走这里; 整表重载的切源/启动不走这里, 由 onPlaylistReloaded 管)
                cancelBufferPrefetch();
                resetStallFailoverForEpisode(); // 看门狗计数按集归零(冷却跨集保留防横跳)
                session.resetFilterStateForEpisode();
                updateTitleForCurrent();
                updateLocalOnlineUi(); // 切集后按新集本地/在线态刷新角标与切换按钮
                maybeOtherSourceToast();
                try {
                    JSONObject p = new JSONObject();
                    p.put("filmId", filmId());
                    p.put("episodeIndex", session.player.getCurrentMediaItemIndex());
                    p.put("fromIndex", session.lastMediaItemIndex);
                    session.lastMediaItemIndex = session.player.getCurrentMediaItemIndex();
                    p.put("source", session.currentSourceLabel());
                    p.put("epid", epidOfCurrentEpisode());
                    p.put("reason", reason);
                    emit("playerEpisodeChange", p);
                } catch (Exception ignore) {
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                // Q②(2026-11-05) 直播兜底: behind-live/reset 类 → seekToDefaultPosition+prepare
                // 重定位滑窗边缘, 不弹错不退出; 防循环由 RecoveryGate 短窗限次。其余路径原样。
                if (maybeRecoverBehindLive(error)) return;
                // FLV 直播断流（单条长连接）：限次 + 退避重连，不走「换源」语义
                if (maybeReconnectFlv(error)) return;
                // 解析失败但其实是 FLV（无后缀源）：一次性降级 Progressive
                if (maybeDowngradeToProgressive(error)) return;
                PlayerControl.get().markPlaybackFailed();
                String currentUrl = "";
                try {
                    if (session.player != null && session.player.getCurrentMediaItem() != null
                            && session.player.getCurrentMediaItem().localConfiguration != null) {
                        currentUrl = String.valueOf(
                                session.player.getCurrentMediaItem().localConfiguration.uri);
                    }
                } catch (Exception ignore) {
                }
                HttpFailure httpFail = extractHttpFailure(error);
                String failedUrl = httpFail.url;
                final int errIdx = session.player != null
                        ? session.player.getCurrentMediaItemIndex() : -1;

                // 【本地优先播放的本集失败】当前 item 是本地 file:// 清单 → 本地缓存异常
                // (清单损坏/分片缺失), 线路自愈无意义; 自动切回在线一次(preferOnlineIdx.add
                // 已存在时返回 false, 天然防循环), 用户仍可在底栏再切回本地。
                if (currentUrl.startsWith("file://") && !session.isSingleLocalPlaylist()
                        && errIdx >= 0 && errIdx < session.currentRawUrls.size()
                        && session.preferOnlineIdx.add(errIdx)) {
                    PlayerControl.get().clearPlaybackFailure();
                    session.retryCurrentItem(errIdx, "本地缓存读取失败, 已切换在线播放");
                    return;
                }

                String causeDetail = "";
                try {
                    Throwable cause = error.getCause();
                    while (cause != null) {
                        causeDetail += "\n  ↳ " + cause.getClass().getSimpleName() + ": "
                                + (cause.getMessage() == null ? "" : cause.getMessage());
                        cause = cause.getCause();
                    }
                } catch (Exception ignore) {
                }
                try {
                    JSONObject p = new JSONObject();
                    p.put("code", error.errorCode);
                    p.put("errorCodeName", error.getErrorCodeName());
                    p.put("message", error.getMessage() == null ? "" : error.getMessage());
                    // 供前端上报/日志用: 脱敏版(不含源站签名)。
                    // 注意不要改成完整 URL —— 前端日志/上报链路会把签名一起带走。
                    // 若前端确实需要原地址做换源重试, 应另行走壳层接口而非事件字段。
                    p.put("currentUrl", ErrorDiag.safeUrl(currentUrl));
                    p.put("causeDetail", causeDetail);
                    // 【关键】真实 HTTP 状态码: errorCode 2004 只说明"非 2xx",
                    // 把 403(防盗链/签名过期) / 404(源站路径失效) / 429(限流) 混在一起,
                    // 后台无法区分根因。加了这两个字段才能按 status 分布看问题:
                    //   403 集中 → 源站防盗链或签名过期, 需重取清单
                    //   404 集中 → 源站把旧哈希路径删了(只能重试/换源)
                    //   429 集中 → 被限流, 必须退避
                    p.put("httpStatus", httpFail.statusCode);
                    p.put("failedUrl", ErrorDiag.safeUrl(failedUrl));
                    p.put("episodeIndex", errIdx);
                    emit("playerError", p);
                } catch (Exception ignore) {
                }
                // URL 必须脱敏后再上屏: 代理 URL 的尾部恰好是 src=<编码后的源站 URL>,
                // 而源站常带时效签名(?token=xxx&sign=yyy) → 直接显示尾部 60 字符会把
                // 签名印在电视屏幕上, 截图/录屏/直播都会扩散出去。
                // 保留 host + 路径末两段 + 非签名参数, 诊断信息基本不丢。
                String safeUrl = ErrorDiag.safeUrl(currentUrl);
                // 状态码直接打屏: 用户截图就能定性, 不必再翻后台。
                // 0 = 非 HTTP 类失败(连接被重置/超时/解析), 此时不显示以免误读成"状态码 0"。
                String statusText = httpFail.statusCode > 0 ? (" HTTP " + httpFail.statusCode) : "";
                // 与直播同一套话术（403/404/429/5xx、2001-2004、3001-3004）；没命中就保留
                // 原来的「播放出错 <码>」诊断行 —— 不吞排障信息（2026-12-04 用户反馈 3002 无映射）。
                String friendly = PlaybackErrorHint.hintFor(
                        error.errorCode, httpFail.statusCode, PlaybackErrorHint.NEXT_STEP_VOD);
                String headline = friendly != null
                        ? friendly
                        : "播放出错 " + error.errorCode + " (" + error.getErrorCodeName() + ")" + statusText;
                showCenterToast(headline + "\n" + safeUrl + causeDetail, 8000);
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    if (!isFinishing()) finish();
                }, 8000);
            }
        });

        skipHelper.startOutroWatcher();
        progressHandler.postDelayed(progressTick, PROGRESS_TICK_MS);
    }

    /**
     * Q②(2026-11-05) — 直播 behind-live/reset 类报错自愈: {@code seekToDefaultPosition()}
     * 跳回当前滑窗边缘 + {@code prepare()} 重新装载, 不弹错不退出。
     * 判定与限次在 {@link PlayerLiveErrorPolicy}(纯逻辑, 带单测); 短窗内额度用尽即拒绝,
     * 让报错走原路径(可见性优先, 防兜底重试死循环)。
     *
     * @return true = 已兜底(调用方短路, 不再走报错路径)
     */
    private boolean maybeRecoverBehindLive(PlaybackException error) {
        if (session.player == null) return false;
        if (!PlayerLiveErrorPolicy.isBehindLiveError(error.errorCode, error.getCause())) {
            return false;
        }
        if (!liveRecoveryGate.tryAcquire(SystemClock.elapsedRealtime())) {
            android.util.Log.w("PlayerActivity", "live recovery suppressed by loop guard");
            return false;
        }
        android.util.Log.w("PlayerActivity", "behind-live/reset -> seekToDefaultPosition+prepare");
        session.player.seekToDefaultPosition();
        session.player.prepare();
        return true;
    }

    /** 当前媒体项地址（无则空串）。 */
    private String currentMediaUri() {
        try {
            if (session.player != null && session.player.getCurrentMediaItem() != null
                    && session.player.getCurrentMediaItem().localConfiguration != null) {
                return String.valueOf(
                        session.player.getCurrentMediaItem().localConfiguration.uri);
            }
        } catch (Exception ignore) {
        }
        return "";
    }

    /** 当前是否渐进式（已被判定或强制降级）。 */
    private boolean isProgressiveNow(String uri) {
        if (uri.isEmpty()) return false;
        return (jcFactory != null && jcFactory.isForcedProgressive(uri))
                || JcSourceKind.decide(uri) == JcSourceKind.Kind.PROGRESSIVE;
    }

    /**
     * FLV 直播断流原地重连。**仅在直播态 + 渐进式**生效：
     * 点播的 Progressive 断了没有「续上」的语义（应该报错而不是反复重开）。
     */
    private boolean maybeReconnectFlv(PlaybackException error) {
        if (session.player == null || !session.isLiveNow()) return false;
        if (!isProgressiveNow(currentMediaUri())) return false;
        if (!FlvReconnectPolicy.isLiveDisconnect(error.errorCode, error.getCause())) return false;
        long delay = flvReconnectGate.tryAcquire(SystemClock.elapsedRealtime());
        if (delay < 0L) {
            android.util.Log.w("PlayerActivity", "FLV 重连额度用尽(60s 内 3 次)");
            return false;
        }
        android.util.Log.w("PlayerActivity", "FLV 断流，" + delay + "ms 后重连");
        session.host().showCenterToast("直播断流，正在重连…", (int) Math.max(1200L, delay));
        flvReconnectHandler.postDelayed(() -> {
            if (session.player == null) return;
            session.player.seekToDefaultPosition();
            session.player.prepare();
        }, delay);
        return true;
    }

    /**
     * 解析失败 → 一次性降级 Progressive（救「无后缀其实是 FLV」）。
     * 用 retryCurrentItem 重建 MediaSource，工厂据降级名单改走 Progressive。
     */
    private boolean maybeDowngradeToProgressive(PlaybackException error) {
        if (session.player == null || jcFactory == null) return false;
        String uri = currentMediaUri();
        if (uri.isEmpty() || jcFactory.isForcedProgressive(uri)) return false;
        if (!FlvReconnectPolicy.isParseFailure(error.errorCode, error.getCause())) return false;
        int idx = session.player.getCurrentMediaItemIndex();
        if (idx < 0 || idx >= session.currentRawUrls.size()) return false;
        android.util.Log.w("PlayerActivity", "解析失败，降级 Progressive: " + ErrorDiag.safeUrl(uri));
        jcFactory.forceProgressive(uri);
        session.retryCurrentItem(idx, "正在切换播放格式…");
        return true;
    }

    /** 5s 一次发 playerProgress 给壳层(含 filmId + episodeIndex + position). 不传 duration(仅退出时落). */
    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            try {
                if (session.player != null && session.player.isPlaying()) {
                    maybeRefreshPrefetchNearOutro();
                    if (!skipHelper.inNoRecordTail()) {
                        JSONObject p = new JSONObject();
                        p.put("filmId", filmId());
                        p.put("episodeIndex", session.player.getCurrentMediaItemIndex());
                        p.put("source", session.currentSourceLabel());
                        p.put("epid", epidOfCurrentEpisode());
                        p.put("position", session.player.getCurrentPosition() / 1000.0);
                        emit("playerProgress", p);
                    }
                }
            } catch (Exception ignore) {
            } finally {
                progressHandler.postDelayed(this, PROGRESS_TICK_MS);
            }
        }
    };

    /**
     * 接近片尾(剩余 ≤ 跳过片尾秒数 + 60s) → 预取下一集的过滤后清单, 让切集不再白等端侧过滤.
     *
     * 这是预取的**唯一触发点**: 不做"起播就预取下一集" —— 预取结果 TTL 只有 10min, 而一集
     * 30~45min, 起播时预取的那份到切集时必然过期。5s 轮询一次调用, 去重节流都在
     * {@link PlayerPrefetchHelper#schedule()} 里(结果还新鲜就直接返回)。
     */
    private void maybeRefreshPrefetchNearOutro() {
        if (!session.autoNext || !session.adFilterOn) return;
        long duration = session.player.getDuration();
        long pos = session.player.getCurrentPosition();
        if (duration <= 0 || pos <= 0) return;
        long remaining = duration - pos;
        if (remaining > PlayerPrefetchHelper.NEAR_OUTRO_LEAD_MS + session.skipOutroMs) return;
        prefetchHelper.schedule();
    }

    /**
     * 播放侧共享 HTTP 客户端(清单与分片同一实例, 共享连接池):
     * connect/read 用 30s 无数据超时; 不设整次请求总时限, 否则长分片/MP4 会在固定时间被掐断.
     * 壳层可注入自己的媒体客户端(放宽 TLS 兼容老设备), 未注入则自建.
     */
    private static OkHttpClient buildMediaHttp() {
        OkHttpClient injected = JerocinePlayer.mediaClient();
        OkHttpClient.Builder builder = (injected != null)
                ? injected.newBuilder() : new OkHttpClient.Builder();
        return builder
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .followRedirects(true)
                .followSslRedirects(true)
                .build();
    }

    /**
     * 咪咕 playurl 请求（v1 签名接口，loader 线程同步执行）。
     * <p>android 头是必需项：{@code AppVersion / TerminalId / X-UP-CLIENT-CHANNEL-ID /
     * ClientId}，值不对就是 401「节目异常」或只给 540P。
     * <p><b>不要带 {@code appCode}</b>（2026-12-17 实测）：带上即被判黑名单，
     * 回 {@code 401 BLACK_APP_OR_TERMINAL}；去掉即恢复。
     */
    private String fetchMiguPlayurl(String url) throws java.io.IOException {
        okhttp3.Request req = new okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", MEDIA_UA)
                .header("AppVersion", MiguSigner.appVersion())
                .header("TerminalId", "android")
                .header("X-UP-CLIENT-CHANNEL-ID", MiguSigner.channelId())
                // 少 ClientId 上游只给 540P；AppVersion 必须与签名同源，否则 401
                // 不要带 appCode：旧版 AppVersion + appCode 会被判 BLACK_APP_OR_TERMINAL（2026-12-17 实测）
                .header("ClientId", MiguSigner.clientId())
                .build();
        OkHttpClient client = mediaHttp != null ? mediaHttp : buildMediaHttp();
        try (okhttp3.Response resp = client.newCall(req).execute()) {
            okhttp3.ResponseBody body = resp.body();
            return body == null ? "" : body.string();
        }
    }

    /** 跟随 302 取最终地址（子清单是相对地址，必须按跳转后的主机解析）。 */
    private String followMiguPlaylist(String url) throws java.io.IOException {
        okhttp3.Request req = new okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", MEDIA_UA)
                .build();
        OkHttpClient client = mediaHttp != null ? mediaHttp : buildMediaHttp();
        try (okhttp3.Response resp = client.newCall(req).execute()) {
            if (!resp.isSuccessful()) {
                throw new java.io.IOException("咪咕播放列表 HTTP " + resp.code());
            }
            okhttp3.ResponseBody body = resp.body();
            if (body != null) body.close();
            return resp.request().url().toString();
        }
    }

    /**
     * Q①(2026-11-05): 清单(master/媒体表)数据源 —— 绕过 SimpleCache, 每 targetDuration
     * 轮询都拿到最新表。DefaultDataSource 包装 OkHttp 上游: file:// 本地下载集清单委给
     * FileDataSource(见下 buildCacheFactory 内注释), http(s) 走 OkHttp, 两类来源都通。
     */
    private DataSource.Factory buildManifestDataSourceFactory(OkHttpClient http) {
        OkHttpDataSource.Factory okHttp = new OkHttpDataSource.Factory(http)
                .setUserAgent(MEDIA_UA);
        return new androidx.media3.datasource.DefaultDataSource.Factory(this, okHttp);
    }

    private DataSource.Factory buildCacheFactory(OkHttpClient http) {
        // 进程内单例; 若 intent 指定了不同的缓存目录(如离线播放指到下载缓存区),
        // 释放旧实例并重建, 否则继续用播放缓存(video_cache)
        File wantDir = resolveCacheDir();
        // 关键: 下载缓存区已被 DownloadEngine 的 SimpleCache 进程级独占(见 heldCacheFor 注释),
        // 这里绝不能自己 new —— 会抛 IllegalStateException 导致离线播放点「播放」必崩。
        // 复用引擎实例, 同时保住它的 NoOpCacheEvictor(已下载分片不参与淘汰)。
        SimpleCache engineCache = DownloadEngine.heldCacheFor(wantDir);
        if (engineCache != null) {
            sCacheDir = wantDir;
            sCache = engineCache;
        } else {
            if (sCache != null && !wantDir.equals(sCacheDir)) {
                try {
                    sCache.release();
                } catch (Exception ignore) {
                }
                sCache = null;
            }
            if (sCache == null) {
                sCacheDir = wantDir;
                sCache = new SimpleCache(
                        sCacheDir,
                        new LeastRecentlyUsedCacheEvictor(CACHE_SIZE),
                        new StandaloneDatabaseProvider(getApplicationContext()));
            }
        }
        // HTTP 客户端构建抽至 buildMediaHttp(): 与清单免缓存数据源共享同一实例/连接池
        OkHttpDataSource.Factory okHttp = new OkHttpDataSource.Factory(http)
                .setUserAgent(MEDIA_UA);
        // 【2026-10-08 修"离线播放 Malformed URL"】上游必须包一层 DefaultDataSource:
        // 离线播放的清单是 file://(下载时过滤落库的本地副本), OkHttpDataSource 对
        // 非 http(s) 直接抛 "Malformed URL"; DefaultDataSource 会把 file:// 委给
        // FileDataSource、http(s) 委给 base 工厂(OkHttp), 两类来源都通。
        // 在线播放行为不变(全部来源都是 http(s), DefaultDataSource 纯转发)。
        androidx.media3.datasource.DefaultDataSource.Factory upstream =
                new androidx.media3.datasource.DefaultDataSource.Factory(this, okHttp);
        DataSource.Factory onlineFactory = new CacheDataSource.Factory()
                .setCache(sCache)
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
        // 【本地优先播放】在线会话里, 已下载集的清单是 file://、分片在**下载缓存区**
        // (key = 源站分片 URL) —— sCache(video_cache) 里根本没有它们。用 RoutingDataSource
        // 把"已下载"的分片请求路由到 DownloadEngine 的下载缓存实例(命中即零网络,
        // 缺口部分经 upstream 回源, 无害), 其余请求照走 video_cache。
        // 判定用缓存索引内存查询(微秒级); 离线播放(sCache 本身就是下载缓存)无需路由。
        if (engineCache != null) return onlineFactory; // 离线播放: 单缓存
        DownloadEngine engine = DownloadEngine.existing();
        if (engine == null) return onlineFactory;
        final Cache dlCache = engine.cache();
        DataSource.Factory downloadedFactory = new CacheDataSource.Factory()
                .setCache(dlCache)
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
        return () -> new RoutingDataSource(dlCache,
                onlineFactory.createDataSource(), downloadedFactory.createDataSource());
    }

    /**
     * 按"分片是否已在下载缓存区"路由的数据源 — 本地优先播放的分片拾取器。
     * 清单(file://)与未下载分片走常规链路(video_cache); 已下载分片直读下载缓存。
     */
    private static final class RoutingDataSource implements DataSource {
        private final Cache downloadCache;
        private final DataSource online;
        private final DataSource downloaded;
        private DataSource active;

        RoutingDataSource(Cache downloadCache, DataSource online, DataSource downloaded) {
            this.downloadCache = downloadCache;
            this.online = online;
            this.downloaded = downloaded;
        }

        @Override
        public void addTransferListener(TransferListener transferListener) {
            // 两个 delegate 都挂: open 前不知道会路由到哪边, 索性两边都登记
            online.addTransferListener(transferListener);
            downloaded.addTransferListener(transferListener);
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            String scheme = dataSpec.uri.getScheme();
            boolean http = "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
            boolean hit = false;
            if (http) {
                try {
                    hit = downloadCache.getCachedBytes(
                            dataSpec.uri.toString(), 0, androidx.media3.common.C.LENGTH_UNSET) > 0;
                } catch (Exception ignore) {
                    // 索引查询异常按未命中处理, 走在线链路
                }
            }
            active = hit ? downloaded : online;
            return active.open(dataSpec);
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            return active.read(buffer, offset, length);
        }

        @Override
        public Uri getUri() {
            return active == null ? null : active.getUri();
        }

        @Override
        public java.util.Map<String, java.util.List<String>> getResponseHeaders() {
            return active == null ? java.util.Collections.emptyMap()
                    : active.getResponseHeaders();
        }

        @Override
        public void close() throws IOException {
            if (active != null) {
                try {
                    active.close();
                } finally {
                    active = null;
                }
            }
        }
    }

    /** 视频缓存目录: 壳层可经 EXTRA_CACHE_DIR 指定, 否则用壳默认缓存目录下 video_cache. */
    private File resolveCacheDir() {
        String extra = getIntent().getStringExtra(EXTRA_CACHE_DIR);
        File dir = (extra != null && !extra.isEmpty())
                ? new File(extra)
                : new File(getCacheDir(), "video_cache");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

/**
 * 一次遍历异常链, 同时取出「失败请求 URL」与「HTTP 状态码」。
 *
 * <p><b>为什么必须补状态码</b>: {@code PlaybackException} 的 errorCode 粒度太粗 ——
 * {@code 2004 (ERROR_CODE_IO_BAD_HTTP_STATUS)} 把403(防盗链/签名过期)、404(源站路径失效)、
 * 429(限流) 全混在一起, 后台只能靠猜。而这三者的根因与后续策略完全不同:
 * 403 要重取清单换签名、404 是源站把旧哈希路径删了(只能重试/换源)、
 * 429 必须退避。之前只能靠用户截图才能定位, 就是因为这里没埋。
 *
 * <p>状态码在 {@code HttpDataSource.InvalidResponseCodeException.responseCode} 上 ——
 * 注意父类 {@code HttpDataSourceException} 只有 dataSpec/type, **没有** status,
 * 所以必须判子类(已核对 media3 1.4.1 的类结构)。
 */
private static final class HttpFailure {
    String url = "";
    int statusCode;
}

private static HttpFailure extractHttpFailure(Throwable error) {
    HttpFailure out = new HttpFailure();
    Throwable cause = error;
    while (cause != null) {
        if (cause instanceof HttpDataSource.InvalidResponseCodeException) {
            HttpDataSource.InvalidResponseCodeException e =
                    (HttpDataSource.InvalidResponseCodeException) cause;
            if (out.url.isEmpty() && e.dataSpec != null && e.dataSpec.uri != null) {
                out.url = e.dataSpec.uri.toString();
            }
            if (out.statusCode == 0) out.statusCode = e.responseCode;
        } else if (cause instanceof HttpDataSource.HttpDataSourceException) {
            // 非 2xx 之外的 HTTP 错误(如连接被重置)也带 dataSpec, 状态码留 0
            HttpDataSource.HttpDataSourceException e =
                    (HttpDataSource.HttpDataSourceException) cause;
            if (out.url.isEmpty() && e.dataSpec != null && e.dataSpec.uri != null) {
                out.url = e.dataSpec.uri.toString();
            }
        }
        cause = cause.getCause();
    }
    return out;
}

/** 从异常链里捞出真正失败的请求 URL(HttpDataSourceException 会带 dataSpec)。 */
private static String failedRequestUrl(Throwable error) {
    return extractHttpFailure(error).url;
}

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        return keyEventHelper.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        // 安卓系统手势/导航栏返回: 与遥控器 BACK 走同一个 handleBack (控制条收起 → 双击确认退出).
        // 不调 super 默认直接 finish, 否则左滑返回会绕过二次确认.
        if (!keyEventHelper.handleBack()) {
            super.onBackPressed();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        // 回到前台：恢复视频 surface 渲染（与下面 onStop 的释放配对）
        if (playerView != null) playerView.onResume();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // 被其它 Activity 完全遮住（如从「更多 → 下载管理」进了下载页）时释放视频 surface。
        //
        // 起因（2026-12-14 真机取证）：投影仪（MStar K625 / Android 6）上「播放器仍在下面、
        // 上层再叠下载页」时，合成器崩在 hwcomposer：
        //   Fatal signal 11 (SIGSEGV) in tid hwcVsyncThread  >>> /system/bin/surfaceflinger <<<
        //   #01 pc ... hwcomposer.maxim.so (platform_event_thread+1368)
        // 随后系统进入 BootAnimation（整机重启）→ 用户看到的是「卡一下黑屏、应用没了」。
        // 这是**设备侧图形驱动**的缺陷（tombstone 里没有我们任何一帧），端侧能做的是
        // 别让视频层一直活着：PlayerView.onPause() 会释放 SurfaceView 的 surface，
        // 合成器上就只剩上层界面；播放状态不变（音频继续），回来 onStart 重新挂。
        //
        // 这与 LivePlayerActivity.onStop 里 `player.stop()` 是同一条教训的另一半：
        // 那边解决「两个 Activity 抢解码器」，这边解决「两层 surface 压在老合成器上」。
        if (!isFinishing() && playerView != null) playerView.onPause();
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 离开/熄屏/切后台都会走 onPause(比 onDestroy 可靠) → 立即记一次进度
        emitProgressNow();
        // 复位手势长按 2x 倍速: 用户长按视频区进入 2x 后未抬手就按 HOME/切后台时,
        // MotionEvent 不再派发 → cancelGesture() 不会被调用(它只在 ACTION_POINTER_DOWN 里触发),
        // 回来后播放器继续以 2.0 倍速播放且倍速状态点还亮着, 用户不知道是残留。
        if (gestureHelper != null) gestureHelper.cancelGesture();
        if (session.player != null && session.player.isPlaying()) session.player.pause();
    }

    /**
     * P0-3c / **U6-c**（2026-11-11 拍板按 c）：当前集的**集身份**（epid）—— **只读服务端派生表下发的值**。
     *
     * <p><b>为什么不再本地现算</b>：客户端算的那套（`epidFor`，**不含锚点**）与服务端落库口径
     * （`EpidFor`，**含锚点**）是**两种变体**；并存会让 `user_history.epid` 与服务端派生表对不上
     * （续播只能落到②档甚至回退）。按 (c) 统一为"**单一权威 = 服务端**"：端侧只读；
     * 未派生 / 老载荷 / 无剧集上下文 ⇒ 空串（**不产错值**，端侧自然回退 `episodeIndex` 下标）。
     *
     * <p>（F5 的"结果缓存"随之不再需要：这里退化为一次 O(1) 数组取值。`rawTitles` 仍有 web 侧在填充，
     * 保留供排查/测试 —— 端侧已不再消费它算 epid。）
     */
    private String epidOfCurrentEpisode() {
        try {
            if (session == null || session.player == null) return "";
            int idx = session.player.getCurrentMediaItemIndex();
            if (session.currentSourceIndex < 0 || session.currentSourceIndex >= session.sourceList.size()) return "";
            java.util.List<String> given = session.sourceList.get(session.currentSourceIndex).epids;
            if (given == null || idx < 0 || idx >= given.size()) return "";
            String e = given.get(idx);
            return e == null ? "" : e;
        } catch (Exception ignore) {
            return "";
        }
    }

    private void emitProgressNow() {
        try {
            if (session.localPlayback || session.isSingleLocalPlaylist()) return; // 本地模式无影片/剧集上下文, 不上报进度
            if (session.player == null || skipHelper.inNoRecordTail()) return;
            JSONObject p = new JSONObject();
            p.put("filmId", filmId());
            p.put("episodeIndex", session.player.getCurrentMediaItemIndex());
            p.put("source", session.currentSourceLabel());
            p.put("epid", epidOfCurrentEpisode());
            p.put("position", session.player.getCurrentPosition() / 1000.0);
            emit("playerProgress", p);
        } catch (Exception ignore) {
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        PlayerControl.get().detach(this);
        skipHelper.stopOutroWatcher();
        prefetchHelper.shutdown(); // 停掉在途预取(否则后台线程还占着 socket 跑一次没人要的过滤)
        if (bufferPrefetcher != null) bufferPrefetcher.cancel(); // 停掉缓存缓冲(已写分片留在缓存)
        bufferInProgress = false; // Activity 销毁, 取消的 onError 回调不再有消费方
        toastHandler.removeCallbacksAndMessages(null);
        iconHandler.removeCallbacksAndMessages(null);
        progressHandler.removeCallbacksAndMessages(null);
        probeHandler.removeCallbacksAndMessages(null); // 待发的源测速延时任务一并撤(D⑦)
        danmuClockHandler.removeCallbacksAndMessages(null); // 弹幕时钟校准一并撤(2026-12-25 M1)
        if (danmuHelper != null) danmuHelper.shutdown();
        if (danmuOverlay != null) danmuOverlay.release();
        stallHandler.removeCallbacksAndMessages(null); // 看门狗计时一并撤(P3)
        final ExoPlayer player = session.player;
        boolean playbackEnded = player != null && lastPlayerState == Player.STATE_ENDED;
        // 本地模式: 不向壳层上报播放结局(无 web 心跳/无剧集上下文)
        if (!session.localPlayback && !session.isSingleLocalPlaylist()
                && (playbackEnded || !(player != null && skipHelper.inNoRecordTail()))) {
            try {
                JSONObject p = new JSONObject();
                p.put("filmId", filmId());
                if (player != null) {
                    p.put("position", player.getCurrentPosition() / 1000.0);
                    p.put("duration", player.getDuration() > 0 ? player.getDuration() / 1000.0 : 0);
                    p.put("episodeIndex", player.getCurrentMediaItemIndex());
                    p.put("source", session.currentSourceLabel());
                    p.put("epid", epidOfCurrentEpisode());
                    if (playbackEnded) p.put("ended", true);
                }
                emit("playerClosed", p);
            } catch (Exception ignore) {
            }
        }
        if (player != null) {
            player.release();
            session.player = null;
        }
        // sCache 故意不 release: 进程内复用, 退出时缓存继续保留供下次用。
        // 离线播放时 sCache 是 DownloadEngine 持有的实例(见 buildCacheFactory) ——
        // 那更不能 release: 引擎无release 出口, 解锁后重新 new 会与在途下载抢同一目录。
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // 本地文件再打开(文件管理器在应用存活时再次调起 / 本地模式再选文件):
        // recreate 重走 onCreate 装配本地模式, 旧实例走 onDestroy 释放.
        if (LocalPlayback.isLocalAction(intent.getAction()) && intent.getData() != null) {
            setIntent(intent);
            recreate();
            return;
        }
        setIntent(intent);
        // 与 onCreate 一致地按新片重置跳过设置(含开关), 否则换片会沿用上一片的 skipEnabled
        applySkipSettingsFromIntent(intent);
        session.introSkippedForCurrent = false;
        // 换片(同实例 onNewIntent, singleTop): 看门狗/测速状态全部归零(评审 F1) ——
        // 旧片的探测结果/换片守卫 id/去重目标/计数/手动选源标记不得沿用给新片;
        // hasProbed 归零让新片重新排程探测(否则旧片测速会驱动新片自动换源)。
        hasProbed = false;
        lastProbeResults = null;
        lastProbeFilmId = null;
        lastFailoverTarget = -1;
        stallFailoverCount = 0;
        lastStallFailoverAt = 0;
        lastAlignableCount = 0;
        disarmStallWatchdog();
        session.sourceManuallyPicked = false;
        sourceHelper.startFromIntent(intent);
        // 弹幕上下文随片重置(2026-12-25 审查): helper 持有 onCreate 时 Intent 的片名/年份/片 id,
        // 换片(singleTop onNewIntent)不重建会拿旧片名拉旧片弹幕灌进新片 —— 宁错, 必须重建。
        if (danmuHelper != null) danmuHelper.shutdown();
        danmuHelper = createDanmuHelper();
        // 换片/重进：同样补全全量源（进程内存缓存 → 向服务器动态刷新，2026-12-18）
        maybeBootstrapSources();
        // 后台源测速排程(P2b, D⑦): onNewIntent 与 onCreate 均可为「首次」(hasProbed 去重)
        maybeScheduleSourceProbe();
    }

    private void hideSystemUi() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        );
    }

    // ============================ PlayerSession.Host ============================

    @Override
    public Context context() {
        return this;
    }

    /**
     * 提示浮层（倍速/seek/换源/缓冲进度等）。
     *
     * 2026-12-14 用户要求：**正在播放时缩小并移到页面顶部**，别挡住主画面；
     * 暂停/缓冲中仍居中（那时没有画面要看，居中更醒目）。
     */
    @Override
    public void showCenterToast(String msg, long durationMs) {
        // 与中央图标互斥(防重叠)
        if (centerIcon != null) centerIcon.setVisibility(View.GONE);
        iconHandler.removeCallbacksAndMessages(null);
        // 「播放中」的判据要同时满足：正在播 + 已就绪。
        // 只看 isPlaying() 会把**缓冲**算成播放中（playWhenReady=true + STATE_BUFFERING），
        // 而缓冲时画面是停住的，提示正该居中让用户看见。
        ExoPlayer p = session.player;
        boolean healthyPlayback = p != null && p.isPlaying() && p.getPlaybackState() == Player.STATE_READY;
        applyToastPlacement(healthyPlayback);
        centerToast.setText(msg);
        centerToast.setVisibility(View.VISIBLE);
        toastHandler.removeCallbacksAndMessages(null);
        toastHandler.postDelayed(() -> {
            centerToast.setVisibility(View.GONE);
            // 若仍处暂停态, toast 结束后恢复"暂停图标停留"
            if (session.player != null && !session.player.getPlayWhenReady()
                    && session.player.getPlaybackState() == Player.STATE_READY) {
                showCenterIconPersistent(R.drawable.ic_pause);
            }
        }, durationMs);
    }

    /** 播放中：顶部小号；暂停/缓冲：居中常规（尺寸与内距都由 dimen 令牌给） */
    private void applyToastPlacement(boolean playing) {
        if (centerToast == null) return;
        android.view.ViewGroup.LayoutParams raw = centerToast.getLayoutParams();
        if (!(raw instanceof android.widget.FrameLayout.LayoutParams)) return;
        android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) raw;
        if (playing) {
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
            lp.topMargin = getResources().getDimensionPixelSize(R.dimen.jc_player_toast_top_margin);
            centerToast.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                    getResources().getDimension(R.dimen.jc_player_toast_fs_compact));
            centerToast.setPadding(
                    getResources().getDimensionPixelSize(R.dimen.jc_player_toast_px_compact),
                    getResources().getDimensionPixelSize(R.dimen.jc_player_toast_py_compact),
                    getResources().getDimensionPixelSize(R.dimen.jc_player_toast_px_compact),
                    getResources().getDimensionPixelSize(R.dimen.jc_player_toast_py_compact));
        } else {
            lp.gravity = android.view.Gravity.CENTER;
            lp.topMargin = 0;
            centerToast.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                    getResources().getDimension(R.dimen.jc_player_toast_fs_normal));
            centerToast.setPadding(
                    getResources().getDimensionPixelSize(R.dimen.jc_player_toast_px_normal),
                    getResources().getDimensionPixelSize(R.dimen.jc_player_toast_py_normal),
                    getResources().getDimensionPixelSize(R.dimen.jc_player_toast_px_normal),
                    getResources().getDimensionPixelSize(R.dimen.jc_player_toast_py_normal));
        }
        centerToast.setLayoutParams(lp);
    }

    @Override
    public void showCenterIcon(int drawableRes, long durationMs) {
        if (centerIcon == null) return;
        toastHandler.removeCallbacksAndMessages(null);
        if (centerToast != null) centerToast.setVisibility(View.GONE);
        centerIcon.setImageResource(drawableRes);
        centerIcon.setVisibility(View.VISIBLE);
        iconHandler.removeCallbacksAndMessages(null);
        iconHandler.postDelayed(() -> centerIcon.setVisibility(View.GONE), durationMs);
    }

    @Override
    public void showCenterIconPersistent(int drawableRes) {
        if (centerIcon == null) return;
        toastHandler.removeCallbacksAndMessages(null);
        if (centerToast != null) centerToast.setVisibility(View.GONE);
        iconHandler.removeCallbacksAndMessages(null);
        centerIcon.setImageResource(drawableRes);
        centerIcon.setVisibility(View.VISIBLE);
    }

    @Override
    public void hideGestureToast() {
        toastHandler.removeCallbacksAndMessages(null);
        if (centerToast != null) centerToast.setVisibility(View.GONE);
        if (session.player != null && !session.player.getPlayWhenReady()
                && session.player.getPlaybackState() == Player.STATE_READY) {
            showCenterIconPersistent(R.drawable.ic_pause);
        }
    }

    @Override
    public void finishPlayer() {
        finish();
    }

    @Override
    public void updateTitleForCurrent() {
        int idx = session.player != null ? session.player.getCurrentMediaItemIndex() : 0;
        if (idx >= 0 && idx < session.playlistTitles.size()) {
            titleText.setText(session.playlistTitles.get(idx));
        }
        if (episodesCount != null) {
            int total = session.playlistTitles.size();
            // 仅多集时显示集数角标(单集/单 URL 不显示"共 1 集")
            if (total > 1) {
                episodesCount.setText("共 " + total + " 集");
                episodesCount.setVisibility(View.VISIBLE);
            } else {
                episodesCount.setVisibility(View.GONE);
            }
        }
        // 弹幕重拉钩子(2026-12-25 M1): 装载/切集/切源都汇到本方法 —— 池键命中直接复用,
        // 未命中后台拉取; 本地播放/单 URL 在 helper 内静默跳过。
        // 总开关关闭时不拉(2026-12-25 审查, 对齐 web 关=不拉, 省接口不白拉)。
        // 新集可用性归零(拉取结果回来重新判定弱化, 2026-12-25)
        danmuAvailableForCurrent = null;
        renderDanmuWeak(true);
        if (danmuEnabled && danmuHelper != null) danmuHelper.requestForCurrent();
    }

    @Override
    public void emitEvent(String name, JSONObject payload) {
        emit(name, payload);
    }

    @Override
    public String filmId() {
        String id = getIntent().getStringExtra(EXTRA_FILM_ID);
        return id == null ? "" : id;
    }

    @Override
    public void toggleAdFilter() {
        adFilterHelper.toggleAdFilter();
    }

    @Override
    public boolean danmuEnabled() {
        return danmuEnabled;
    }

    @Override
    public void toggleDanmu() {
        danmuEnabled = !danmuEnabled;
        getSharedPreferences(PLAYER_PREFS_FILE, MODE_PRIVATE).edit()
                .putBoolean(PREF_DANMU_ENABLED, danmuEnabled).apply();
        renderDanmuSwitch(danmuEnabled);
        if (danmuOverlay != null) danmuOverlay.setEnabled(danmuEnabled);
        if (danmuEnabled && danmuHelper != null) danmuHelper.requestForCurrent();
        showCenterToast(danmuEnabled ? "弹幕已开启" : "弹幕已关闭", 1200);
    }

    @Override
    public void onDanmuButtonClicked() {
        if (!danmuEnabled) {
            // 确认无弹幕的片: 点击只提示不开启(2026-12-25 口径, 按钮此时也是弱化的)
            if (Boolean.FALSE.equals(danmuAvailableForCurrent)) {
                showCenterToast("本片暂无弹幕", 1500);
                return;
            }
            toggleDanmu(); // 关→开(原 M1 行为)
            return;
        }
        dialogHelper.showDanmuSettingsDialog(); // 开→设置面板(内含关闭弹幕)
    }

    @Override
    public void onDanmuSettingChanged(String key, int value) {
        getSharedPreferences(PLAYER_PREFS_FILE, MODE_PRIVATE).edit().putInt(key, value).apply();
        applyDanmuPrefsToOverlay();
    }

    @Override
    public void renderDanmuSwitch(boolean on) {
        // 底栏"弹幕"按钮状态点是 PlayerView 控制视图里懒加载的, 每次刷新时现取
        renderStatusDot(playerView != null ? playerView.findViewById(R.id.dot_danmu) : null, on);
    }

    /** 无弹幕时弱化底栏"弹幕"按钮(2026-12-25): alpha 0.4 提示不可用; 有弹幕/未知恢复全亮。 */
    private void renderDanmuWeak(boolean available) {
        if (btnDanmuView == null && playerView != null) {
            btnDanmuView = playerView.findViewById(R.id.btn_danmu);
        }
        if (btnDanmuView != null) {
            btnDanmuView.setAlpha(available ? 1f : 0.4f);
        }
    }

    /** 弹幕装配(2026-12-25 M1): 弹幕图层在 activity 布局(非控制条懒加载), onCreate 可直接取。 */
    private void initDanmu() {
        master.flame.danmaku.ui.widget.DanmakuView dv = findViewById(R.id.jc_danmaku_view);
        danmuOverlay = new PlayerDanmuOverlay(dv);
        danmuEnabled = getSharedPreferences(PLAYER_PREFS_FILE, MODE_PRIVATE)
                .getBoolean(PREF_DANMU_ENABLED, false); // 默认关（对齐 web jc-danmaku 默认 false）
        danmuOverlay.setEnabled(danmuEnabled);
        applyDanmuPrefsToOverlay();
        danmuHelper = createDanmuHelper();
        danmuClockHandler.postDelayed(danmuTick, 500);
    }

    /** 把持久化的弹幕设置(透明度/字号/区域/速度)应用到 DFM —— onCreate 与设置面板改动共用。 */
    private void applyDanmuPrefsToOverlay() {
        if (danmuOverlay == null) return;
        android.content.SharedPreferences p = getSharedPreferences(PLAYER_PREFS_FILE, MODE_PRIVATE);
        int opacity = p.getInt(PREF_DANMU_OPACITY, DanmuSettingsPresets.OPACITY_DEFAULT);
        int font = p.getInt(PREF_DANMU_FONT, DanmuSettingsPresets.FONT_MILLI_DEFAULT);
        int area = p.getInt(PREF_DANMU_AREA, DanmuSettingsPresets.AREA_PCT_DEFAULT);
        int speed = p.getInt(PREF_DANMU_SPEED, DanmuSettingsPresets.SPEED_MILLI_DEFAULT);
        danmuOverlay.setOpacity(opacity / 100f);
        danmuOverlay.setTextScale(font / 1000f);
        danmuOverlay.setAreaPercent(area);
        danmuOverlay.setSpeedFactor(speed / 1000f);
    }

    /** 按当前 Intent 的影片上下文构造数据助手 —— onCreate 与 onNewIntent(换片)都要重跑(见 onNewIntent 注释)。 */
    private PlayerDanmuHelper createDanmuHelper() {
        return new PlayerDanmuHelper(session,
                getIntent().getStringExtra(EXTRA_API_BASE),
                getIntent().getStringExtra(EXTRA_FILM_NAME),
                getIntent().getIntExtra(EXTRA_FILM_YEAR, 0),
                filmId(),
                (key, items) -> {
                    if (isFinishing() || isDestroyed()) return;
                    // 诊断(2026-12-25 真机无弹幕排查): 回调是否到达
                    android.util.Log.i("PlayerDanmu", "ui callback key=" + key + " n=" + items.size()
                            + " overlay=" + (danmuOverlay != null)
                            + " player=" + (session.player != null));
                    // 空/失败也算结果: 弱化按钮 + 点击提示「无弹幕」(2026-12-25)
                    danmuAvailableForCurrent = !items.isEmpty();
                    renderDanmuWeak(!items.isEmpty());
                    // 空列表也要灌（2026-12-25 审查）: 切到无弹幕的集/拉取失败时清掉上一集残留的
                    // drawTask 弹幕; 原只认 !isEmpty → 旧集弹幕会继续在新集时间轴上画。
                    if (danmuOverlay != null && session.player != null) {
                        danmuOverlay.setEpisode(items, session.player.getCurrentPosition());
                    }
                });
    }

    @Override
    public void renderAdFilterSwitch(boolean on) {
        // 底栏"过滤"按钮/状态点是 PlayerView 控制视图里懒加载的, 首次刷新时现取
        if (adFilterButton == null && playerView != null) {
            adFilterButton = playerView.findViewById(R.id.btn_ad_filter);
        }
        if (adFilterButton == null) return;
        // 文案恒定、不变色; 开关状态只由左上角状态点表达
        adFilterButton.setText("去广告");
        if (dotAdFilter == null && playerView != null) {
            dotAdFilter = playerView.findViewById(R.id.dot_ad_filter);
        }
        renderStatusDot(dotAdFilter, on);
    }

    /** 面板显示时绑定「更多」菜单(每次现取, 与其它懒加载控件一致).
     *  注意: btn_more 在 media3 控制视图(exo_player_control_view.xml)里, 由 PlayerView
     *  inflate —— 必须用 Activity 根视图 findViewById; bindMoreMenu 在面板 show 回调里调用,
     *  届时控制视图已挂到视图树, 现取不会为 null。 */
    private void bindMoreMenu() {
        View more = findViewById(R.id.btn_more);
        if (more == null) return;
        more.setOnClickListener(v -> showMoreMenu());
    }

    /**
     * 底部按钮行焦点记忆(2026-10-11 用户要求): 聚焦行内任一按钮即记入 session.lastBottomBtnId,
     * 供下次从进度条 ↓ 恢复"上次选中的按钮"(决策见 PlayerBottomRowFocus, 默认第一个可见按钮)。
     * 面板每次显示时重绑(幂等); ←→ 空间导航与 OK 点击引发的焦点变化都会经过监听器。
     */
    private void bindBottomFocusMemory() {
        View.OnFocusChangeListener remember = (v, hasFocus) -> {
            if (hasFocus) session.lastBottomBtnId = v.getId();
        };
        for (int id : PlayerBottomRowFocus.ROW_IDS) {
            View b = playerView.findViewById(id);
            if (b != null) b.setOnFocusChangeListener(remember);
        }
    }

    /**
     * 本地模式: 隐藏在线专属控件(广告过滤/换源/选集/上下集/跳片头 + 标题栏角标),
     * 保留: 倍速/进度/手势/分辨率/更多(本地播放入口与诊断).
     */
    private void hideOnlineControls() {
        int[] inPlayerView = {R.id.btn_ad_filter, R.id.dot_ad_filter, R.id.btn_source,
                R.id.btn_episodes, R.id.btn_prev, R.id.btn_next, R.id.btn_skip, R.id.dot_skip,
                R.id.btn_danmu, R.id.dot_danmu, R.id.btn_local_toggle};
        for (int id : inPlayerView) {
            View v = playerView != null ? playerView.findViewById(id) : null;
            if (v != null) v.setVisibility(View.GONE);
        }
        if (adFilterBadge != null) adFilterBadge.setVisibility(View.GONE);
        if (episodesCount != null) episodesCount.setVisibility(View.GONE);
    }

    /**
     * 更多菜单 — 收纳非常用项(用户拍板): 下载管理 / 缓存缓冲 / 中转 / 诊断.
     * 播放器右上角保留原有显示(过滤广告/倍速/分辨率/总集数)不变。
     * 本地模式: 只留「选择本地文件播放 / 诊断信息」。
     *
     * <p><b>不含分辨率</b>(用户拍板): 原先有一项只做 toast 展示、点下去什么也不做,
     * 而右上角常有分辨率角标 —— 不能切换的项放进菜单只会让人以为能点, 故移除。
     * 若将来真要做分辨率切换, 应做成带 RadioGroup 的子菜单而不是这一行。
     */
    private void showMoreMenu() {
        if (session.localPlayback) {
            final String[] localItems = {"选择本地文件播放", "诊断信息"};
            com.jerocine.player.ui.JcDialog.list(this)
                    .title("更多")
                    .items(localItems)
                    .onItemClick((d, i) -> {
                        if (i == 0) openLocalFilePicker();
                        else if (i == 1) showDiagnostics();
                    })
                    .show();
            return;
        }
        // 单集本地清单(下载页无上下文播单集): 无在线可切, 缓冲/中转也无指代对象 → 只留下载管理与诊断
        if (session.isSingleLocalPlaylist()) {
            final String[] offItems = {"下载管理", "诊断信息"};
            com.jerocine.player.ui.JcDialog.list(this)
                    .title("更多")
                    .items(offItems)
                    .onItemClick((d, i) -> {
                        if (i == 0) openDownloadManager();
                        else if (i == 1) showDiagnostics();
                    })
                    .show();
            return;
        }
        final java.util.List<String> items = new java.util.ArrayList<>();
        final java.util.List<Runnable> actions = new java.util.ArrayList<>();
        items.add("下载管理");
        actions.add(this::openDownloadManager);
        // 本地/在线分集判定: 本地集的"缓冲/中转"无指代对象(分片已在本地), 不展示
        int curIdx = session.player != null ? session.player.getCurrentMediaItemIndex() : -1;
        boolean curLocal = curIdx >= 0 && session.isEpisodePlayingLocal(curIdx);
        // 直播会话不展示"缓存缓冲": 滑窗直播的分片很快滑出窗口, 把当前快照写缓存语义无意义
        // 且占用 LRU(Q④ 只短路了自动预取, 此为 BufferPrefetcher 触发点的同口径追补, 第1轮评审)。
        if (!curLocal && !session.isLiveNow()) {
            items.add("缓存缓冲");
            actions.add(this::showBufferDialog);
            // 缓冲进行中 ⇒ 追加取消入口(2026-11-08 用户要求): 引擎本就支持 cancel
            // (已写分片留在缓存), 此前没有 UI 入口, 想停只能退出播放页。
            if (bufferInProgress) {
                items.add("取消缓冲");
                actions.add(this::cancelBufferPrefetch);
            }
            // 并行缓存开关(buffer-perf 规格 D②): 仅与「缓存缓冲」同支展示(在线动态列表
            // 且当前集非本地且非直播); 更多菜单既有 list 形态, 翻转文案零组件改动。
            items.add(bufferParallelEnabled() ? "并行缓存： 开" : "并行缓存： 关");
            actions.add(this::toggleBufferParallel);
        }
        // 本集本地⇄在线切换已移至底栏按钮(去广告右侧, 用户拍板); 菜单里只保留"别源已下载"的换源入口
        android.util.Log.i("JcLocal", "more menu: curIdx=" + curIdx
                + " curLocal=" + curLocal
                + " mapSize=" + session.localEpisodePlaylists.size());
        if (curIdx >= 0 && session.otherSourceHasEpisode(curIdx)) {
            // 本集在别的源有已完成下载(如下载时 lz 源、续播恢复成 bf 源): 严格匹配下
            // 不自动播本地, 但必须给用户一条可达路径 —— 一键换到已下载的源并本地起播。
            com.jerocine.player.download.DownloadTask t = session.otherSourceTask(curIdx);
            int srcIdx = session.indexOfSourceKey(t.sourceKey);
            if (srcIdx >= 0) {
                final int idx = curIdx;
                final int target = srcIdx;
                String srcLabel = (t.sourceName != null && !t.sourceName.isEmpty())
                        ? t.sourceName : t.sourceKey;
                items.add("本集已在「" + srcLabel + "」源下载 · 换源播本地");
                actions.add(() -> {
                    long pos = session.player != null ? session.player.getCurrentPosition() : 0L;
                    // 用户显式选源(buffer-perf 规格 D⑧): 置位后源测速自动切换永久让位
                    session.sourceManuallyPicked = true;
                    // 与 PlayerDialogHelper 的换源流程一致: 必须先更新 currentSourceIndex,
                    // 否则 loadPlaylistIntoPlayer 里的 refreshLocalDownloads 仍按旧源查, 本地优先不生效。
                    session.currentSourceIndex = target;
                    session.loadSourceIntoPlayer(target, idx, pos);
                    session.host().showCenterToast("已切到「"
                            + session.sourceList.get(target).name + "」源本地播放", 2000);
                });
            }
        }
        items.add("诊断信息");
        actions.add(this::showDiagnostics);
        com.jerocine.player.ui.JcDialog.list(this)
                .title("更多")
                .items(items.toArray(new String[0]))
                .onItemClick((d, i) -> {
                    if (i >= 0 && i < actions.size()) actions.get(i).run();
                })
                .show();
    }

    /**
     * 播放列表整表重载(启动/切源/开关切换, PlayerSession.loadPlaylistIntoPlayer 调):
     * 切源后旧源分片 URL 全变, 在途缓冲写的是旧源分片、永远命中不了 → 停掉。
     * 启动场景无在途缓冲, cancelBufferPrefetch 按 bufferInProgress 守卫 no-op。
     */
    @Override
    public void onPlaylistReloaded() {
        cancelBufferPrefetch();
    }

    /** 更多菜单 → 本集本地/在线切换: 切后重装当前集并保留进度。 */
    /** 底栏「切本地/切在线」(Host 回调): 按当前集翻转 preferOnlineIdx 并原位重装(保留进度). */
    @Override
    public void toggleLocalOnline() {
        int idx = session.player != null ? session.player.getCurrentMediaItemIndex() : -1;
        if (!session.isEpisodeLocalAvailable(idx)) return; // 无本地副本/单集本地: 无可切
        // 本地⇄在线 = 换播放路径(本地不走播放缓存链路), 在途缓冲失去对象 → 同"切源"口径停掉
        cancelBufferPrefetch();
        if (session.preferOnlineIdx.contains(idx)) {
            session.preferOnlineIdx.remove(idx);
            session.retryCurrentItem(idx, "已切换本地播放");
        } else {
            session.preferOnlineIdx.add(idx);
            session.retryCurrentItem(idx, "已切换在线播放");
        }
        updateLocalOnlineUi();
    }

    /**
     * 按当前集本地/在线态刷新两处 UI(切集/切换/面板显隐时都要调):
     * <ul>
     *   <li>右上角原"去广告"角标位: 本地集显示「本集本地播放」, 在线集维持过滤角标不动
     *       (在线是默认态, 不做额外标识 —— 用户拍板);</li>
     *   <li>底栏「切本地/切在线」: 仅当前源本集有本地副本且存在在线替代时可见;
     *       本地集同时隐藏"去广告"按钮与状态点(本地分片已过滤过, 开关无指代对象)。</li>
     * </ul>
     */
    private void updateLocalOnlineUi() {
        if (session.localPlayback) return; // 本地文件模式: 控件已整体隐藏(hideOnlineControls), 无集概念
        int idx = session.player != null ? session.player.getCurrentMediaItemIndex() : -1;
        boolean local = session.isEpisodePlayingLocal(idx);
        boolean avail = session.isEpisodeLocalAvailable(idx);
        if (local) {
            renderLocalBadge();
        } else if (idx >= 0) {
            adFilterHelper.updateAdFilterBadge(); // 恢复常规过滤角标(切回在线时)
        }
        if (adFilterButton != null) adFilterButton.setVisibility(local ? View.GONE : View.VISIBLE);
        if (dotAdFilter != null) dotAdFilter.setVisibility(local ? View.GONE : View.VISIBLE);
        if (btnLocalToggle != null) {
            btnLocalToggle.setVisibility(avail ? View.VISIBLE : View.GONE);
            if (avail) btnLocalToggle.setText(PlayerModes.localToggleText(local));
        }
    }

    /** 右上角角标 → 「本集本地播放」(绿点; 占原"去广告"角标位). */
    private void renderLocalBadge() {
        if (adFilterBadge == null) return;
        adFilterBadge.setText(PlayerModes.localBadgeText());
        adFilterBadge.setCompoundDrawablesRelativeWithIntrinsicBounds(
                R.drawable.jc_badge_dot_ok, 0, 0, 0);
        adFilterBadge.setVisibility(View.VISIBLE);
    }

    /** 播到"本集在别的源已下载"的在线集时, 每集弹一次提示(完整会话才弹). */
    private void maybeOtherSourceToast() {
        int idx = session.player != null ? session.player.getCurrentMediaItemIndex() : -1;
        if (idx < 0 || session.localPlayback || session.isSingleLocalPlaylist()) return;
        if (session.isEpisodeLocalAvailable(idx)) return; // 当前源就有本地副本, 无需提示
        if (!session.otherSourceHasEpisode(idx)) return;
        if (!session.otherSourceToastShown.add(idx)) return; // 每集只弹一次
        com.jerocine.player.download.DownloadTask t = session.otherSourceTask(idx);
        session.host().showCenterToast(
                PlayerModes.otherSourceToastText(t != null ? t.sourceName : null), 2400);
    }

    /** 本地播放 SAF 选文件请求码. */
    private static final int REQ_OPEN_LOCAL = 4001;

    /** 更多菜单 → 选择本地文件播放: SAF 选文件 → 持久读授权 → 本地模式新实例承载. */
    private void openLocalFilePicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*"); // .ts 常被识别为 application/octet-stream, 放开类型让用户自选
        try {
            startActivityForResult(i, REQ_OPEN_LOCAL);
        } catch (Exception e) {
            showCenterToast("系统文件选择器不可用", 1800);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_OPEN_LOCAL || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignore) {
            // 部分文件管理器只给本次临时授权 — 当前进程播放不受影响, 忽略
        }
        Intent play = new Intent(this, PlayerActivity.class);
        play.setAction(Intent.ACTION_VIEW);
        play.setData(uri);
        play.putExtra(EXTRA_TITLE, LocalPlayback.displayTitle(uri.getLastPathSegment(), null));
        play.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(play);
        finish();
    }

    /** 更多菜单 → 缓存缓冲: 选时长, 暂停播放后后台预取前 N 分钟分片(写播放缓存区). */
    private void showBufferDialog() {
        final double[] options = {5.0, 15.0, 30.0, 0.0};
        final String[] labels = {"缓冲 5 分钟", "缓冲 15 分钟", "缓冲 30 分钟", "缓冲本集"};
        com.jerocine.player.ui.JcDialog.list(this)
                .title("缓存缓冲")
                .items(labels)
                .onItemClick((d, i) -> startBufferPrefetch(options[i], labels[i]))
                .cancelButton("取消")
                .show();
    }

    /**
     * 启动缓存缓冲(路径 B): 暂停 → BufferPrefetcher 从**当前播放位置**起, 把往后 N 分钟
     * 分片写进播放缓存区(minutes=0 = 到片尾) → 完成自动恢复播放(CacheDataSource 命中缓存,
     * 卡顿缓解)。相对当前位置而非片头 —— 片头段要么已看过(播放路径已写过缓存), 要么不是
     * 卡顿发生的地方(2026-11-08 用户拍板)。
     * 缓冲中再次进入会先 cancel 旧的再开始新的.
     */
    private void startBufferPrefetch(double minutes, String label) {
        if (session == null || session.player == null) return;
        int idx = session.player.getCurrentMediaItemIndex();
        if (session.currentRawUrls.isEmpty() || idx < 0 || idx >= session.currentRawUrls.size()) {
            showCenterToast("当前集无可缓冲的片源", 1800);
            return;
        }
        // 本地播放中的集分片已在下载缓存区, 缓冲无意义(统一判定, 含单集本地)
        if (session.isEpisodePlayingLocal(idx)) {
            showCenterToast("本集已下载, 无需缓冲", 1800);
            return;
        }
        if (sCache == null) {
            showCenterToast("缓存区未就绪, 稍后再试", 1800);
            return;
        }
        // 相对窗口起点 = 发起时的播放位置(暂停不改变 position, 读一次定格)
        final double offsetSec = Math.max(0L, session.player.getCurrentPosition()) / 1000.0;
        final boolean playing = session.player.getPlayWhenReady();
        session.player.pause();
        if (bufferPrefetcher != null) bufferPrefetcher.cancel();
        // cancel 会 shutdownNow 旧实例的线程池, 旧实例不可复用 → 每次都重建;
        // 69d9efb 重写本文件时删掉了这行实例化, start 必现 NPE 被 catch 吃成
        // 「缓存缓冲启动失败: 未知错误」(2026-11-05 排查报告 §④)。
        // 并行缓存开关(buffer-perf 规格 D①/D②): 开 = 固定池 3 路并发写
        // (禁 cachedThreadPool —— DownloadEngine OOM 教训); 默认关 = 1 顺序档,
        // 与改前观测行为逐值一致。
        bufferPrefetcher = new BufferPrefetcher(sCache, bufferParallelEnabled() ? 3 : 1);
        // 实例身份守卫(第2轮评审修复): 闭包捕获本次发起缓冲的实例, 回调首行比对字段。
        // 缓冲#1 途中改选缓冲#2 时, startBufferPrefetch 在主线程同步执行 cancel#1→new#2→
        // #2.start —— #1 被中断后在主线程 post 的 onError("已取消")必在 #2 start 之后才被
        // main looper 送达, 不丢弃的话会按 #1 闭包里的 playing 恢复播放, 破坏 #2 的
        // "缓冲中暂停"语义(BufferPrefetcher.start 注释里的②, 由本守卫而非 cancelled 分支解决)。
        final BufferPrefetcher startedInstance = bufferPrefetcher;
        // 必须用播放器**实际会请求的** URL: 端侧本地过滤的 blob 清单里分片是源站 CDN
        // 直链(绝对化), 与原始源站 URL 的路径一致 → SimpleCache 的键就是 URL 字符串,
        // 直接用原始源站 URL 预取即可命中。
        final String srcUrl = session.currentRawUrls.get(idx);
        showCenterToast("正在缓冲 " + label + " · 播放暂停, 更多菜单可取消", 2400);
        try {
            bufferPrefetcher.start(srcUrl, minutes, offsetSec,
                (cached, target) -> {
                    // 实例身份守卫(buffer-perf 规格 D⑨②/§3.1, 本消费点现状无守卫):
                    // 并行/失败拖尾下, 取消后的迟到进度 toast 不得覆盖「已取消/失败」终态提示。
                    if (bufferPrefetcher != startedInstance) return;
                    int pct = target > 0 ? (int) (cached * 100.0 / target) : 0;
                    // duration 必须 ≥ 分片下载间隔: toast 是"覆盖+定时消失"式, 1.2s 时
                    // 分片间隔稍大就闪没, 下片完成才再冒出来 —— 用户看到的是"弹窗一会
                    // 消失一会出现", 且最后一个被看清的百分比会被误读成"缓冲到 X% 就
                    // 直接完成了"(真机反馈 2026-10-10)。5s 续命视觉上即常驻,
                    // 完成时被"缓存完成"覆盖。
                    showCenterToast("缓存缓冲 " + Math.min(pct, 100) + "% · " + label, 5000);
                },
                new BufferPrefetcher.CompletionListener() {
                    @Override
                    public void onComplete() {
                        if (bufferPrefetcher != startedInstance) return; // 已被新缓冲顶替的旧实例: 静默丢弃
                        bufferInProgress = false;
                        showCenterToast("缓存完成 · 已恢复播放", 2200);
                        if (session.player != null && playing) session.player.setPlayWhenReady(true);
                    }

                    @Override
                    public void onError(String message) {
                        if (bufferPrefetcher != startedInstance) return; // 旧实例的"已取消"不再 toast/恢复播放
                        bufferInProgress = false;
                        // 用户在更多菜单主动取消 → cancel() 会异步回 onError("已取消"),
                        // 换成人话; 其余照旧透传失败原因。
                        showCenterToast("已取消".equals(message)
                                ? "已取消缓冲 · 已恢复播放" : message, 2400);
                        if (session.player != null && playing) session.player.setPlayWhenReady(true);
                    }
                });
            // start() 同步返回(worker.execute 异步跑)且未抛 → 视为"缓冲进行中":
            // 更多菜单由此挂出「取消缓冲」; 收尾(完成/失败/取消)在回调里复位。
            bufferInProgress = true;
        } catch (Exception e) {
            // start() 同步抛异常(如线程池已 shutdown)→ 不会触发回调,
            // 上面捕获的 playing 就丢了, 播放会停在暂停态无人恢复。
            android.util.Log.w("PlayerActivity", "buffer prefetch failed", e);
            bufferPrefetcher = null;
            bufferInProgress = false;
            showCenterToast("缓存缓冲启动失败: "
                    + (e.getMessage() == null ? "未知错误" : e.getMessage()), 2400);
            if (session.player != null && playing) session.player.setPlayWhenReady(true);
        }
    }

    /**
     * 更多菜单 → 取消缓冲: 停止写剩余分片(已写分片留在缓存, 无害), 随后由当前实例的
     * onError("已取消") 统一收尾 —— 换文案 + 按 bufferResumePlay 恢复播放(见 onError)。
     * 不在这里直接 resume: 恢复播放只走回调一条路, 避免"cancel 后回调迟到但状态已双写"。
     */
    private void cancelBufferPrefetch() {
        if (!bufferInProgress || bufferPrefetcher == null) return; // 菜单项只在缓冲中挂出, 不可达兜底
        bufferPrefetcher.cancel();
    }

    /** 并行缓存开关读取(D②): 默认关 = 顺序写(与现状逐值同语义的零变化保底)。 */
    private boolean bufferParallelEnabled() {
        return getSharedPreferences(PLAYER_PREFS_FILE, MODE_PRIVATE)
                .getBoolean(PREF_BUFFER_PARALLEL, false);
    }

    /** 更多菜单 → 并行缓存开关行: 点击翻转 → 落盘 → toast(文案 D② 定稿)。 */
    private void toggleBufferParallel() {
        boolean next = !bufferParallelEnabled();
        getSharedPreferences(PLAYER_PREFS_FILE, MODE_PRIVATE).edit()
                .putBoolean(PREF_BUFFER_PARALLEL, next).apply();
        showCenterToast(next ? "并行缓存已开启： 3 路并发写缓存" : "并行缓存已关闭", 2000);
    }

    // ============================ 全量片源自取（启动只传当前源的配套，2026-12-18） ============================

    /**
     * 启动/换片后：载荷里只有当前源（壳层瘦身，防 627KB extras 撞 Binder 上限闪退），
     * 其余源先用**进程内存**缓存（同一进程内的上一片数据）即时补全，再向服务器刷新。
     * 老载荷（全量源）或本地文件/单 URL/直播 直接跳过。
     */
    private void maybeBootstrapSources() {
        if (session.localPlayback || session.currentBypassFilter) return;
        if (session.isLiveNow()) return;
        if (session.sourceList.size() != 1) return; // 已经是全量源（老载荷）或尚未装载
        String fid = filmId();
        if (fid.isEmpty()) return;
        ArrayList<PlayerSession.SourceData> cached = PlayerSourcesRemote.recall(fid);
        if (cached != null) applyFreshSources(cached);
        requestSourcesRefresh();
    }

    /** 合并 fresh 全量源并刷新 UI（保持当前源/播放不中断）。 */
    private void applyFreshSources(ArrayList<PlayerSession.SourceData> fresh) {
        int newIdx = PlayerSourcesRemote.mergeInPlace(session.sourceList,
                session.currentSourceIndex, fresh);
        if (newIdx < 0) return;
        session.currentSourceIndex = newIdx;
        // 源表变了：单源时早退的探测排程现在可能成立（首次才排，已排过不重排）
        maybeScheduleSourceProbe();
        if (dialogHelper != null) dialogHelper.onSourcesUpdated();
    }

    /** 后台刷新全量源（同一片在途去重）；失败（sources=null）不覆盖旧列表。 */
    private void requestSourcesRefresh() {
        final String fid = filmId();
        String apiBase = getIntent().getStringExtra(EXTRA_API_BASE);
        if (fid.isEmpty() || apiBase == null || apiBase.trim().isEmpty()) return;
        if (fid.equals(sourcesRefreshInFlightFilm)) return; // 该片已有在途刷新
        sourcesRefreshInFlightFilm = fid;
        final OkHttpClient client = mediaHttp != null ? mediaHttp : buildMediaHttp();
        PlayerSourcesRemote.fetchAsync(apiBase, fid, client, sources -> {
            if (fid.equals(sourcesRefreshInFlightFilm)) sourcesRefreshInFlightFilm = null;
            if (isFinishing() || isDestroyed()) return;
            if (!fid.equals(filmId())) {
                // 换片（onNewIntent）后旧片的响应才到：丢弃，并为新片重新拉一次
                requestSourcesRefresh();
                return;
            }
            if (sources == null) return; // 失败不覆盖旧列表
            applyFreshSources(sources);
        });
    }

    /** 切源弹窗「测速」按钮：立刻一轮源测速（绕过节流，用户显式动作），完成后刷新弹窗显示。 */
    private void manualSourceProbe() {
        if (session.sourceList.size() < 2) {
            showCenterToast("仅一个源, 无需测速", 1500);
            return;
        }
        if (manualProbeInFlight) return;
        manualProbeInFlight = true;
        final List<PlayerSession.SourceData> sources = new ArrayList<>(session.sourceList);
        final int curEp = session.player != null ? session.player.getCurrentMediaItemIndex() : 0;
        final String probedFilmId = filmId();
        final List<String> curTitles = session.sourceList.get(session.currentSourceIndex).titles;
        SourceProbeHelper.probe(sources, curEp, curTitles, session.currentSourceIndex, results -> {
            manualProbeInFlight = false;
            if (isFinishing() || isDestroyed()) return;
            lastProbeResults = results;
            lastProbeFilmId = probedFilmId;
            session.speedById = buildSpeedById(sources, results);
            boolean anySuccess = false;
            for (SourceSpeedRanker.Result r : results) anySuccess |= r.ok;
            SourceProbeThrottle.processWide().recordRound(
                    android.os.SystemClock.elapsedRealtime(), anySuccess);
            if (dialogHelper != null) dialogHelper.onSourcesUpdated();
            // 测速结果上报(2026-12-25): 每轮一批样本 → 服务端 30 天滚动 + 采集源管理 P90。
            reportSourceSpeeds(sources, results);
        });
    }

    /** 一轮源测速结果上报服务端(source_speed_sample; 采集源管理页 P90 延时用); 失败静默。 */
    private void reportSourceSpeeds(List<PlayerSession.SourceData> sources,
                                    List<SourceSpeedRanker.Result> results) {
        String apiBase = getIntent().getStringExtra(EXTRA_API_BASE);
        if (apiBase == null || apiBase.trim().isEmpty() || results == null || results.isEmpty()) return;
        SourceSpeedReporter.reportAsync(apiBase, sources, results,
                mediaHttp != null ? mediaHttp : buildMediaHttp());
    }

    /** 测速结果按源 id 建映射（弹窗显示用）：results 与 sources 同序同长。 */
    private static java.util.Map<String, SourceSpeedRanker.Result> buildSpeedById(
            List<PlayerSession.SourceData> sources, List<SourceSpeedRanker.Result> results) {
        java.util.Map<String, SourceSpeedRanker.Result> m = new java.util.HashMap<>();
        if (sources == null || results == null) return m;
        for (SourceSpeedRanker.Result r : results) {
            if (r.sourceIndex < 0 || r.sourceIndex >= sources.size()) continue;
            String id = sources.get(r.sourceIndex).id;
            if (id != null && !id.isEmpty()) m.put(id, r);
        }
        return m;
    }

    // ============================ 后台源测速择优(P2b, buffer-perf 规格 D⑦/D⑧) ============================

    /**
     * 起播装载完成后尝试排程后台源测速(D⑦/§3.4): 初筛守卫(≥2 源 / !单URL / !直播 /
     * !本地文件)全过才 postDelayed 5s —— 完全不阻塞起播路径; 不满足则本会话不排程
     * (hasProbed 不置位, 之后的装载入口仍可成为「首次」)。
     * 调用点: onCreate 与 onNewIntent 的 startFromIntent 之后(两处都算「首次装载完成」)。
     */
    private void maybeScheduleSourceProbe() {
        if (hasProbed || isFinishing()) return;
        if (session.localPlayback || session.currentBypassFilter) return; // 本地文件/单URL: 无多源语义
        if (session.isLiveNow()) return; // 直播滑窗清单无测速语义(统一判定出口, 比载荷标志更严)
        if (session.sourceList.size() < 2) return; // 单源无从择优
        hasProbed = true;
        probeHandler.postDelayed(this::runSourceProbe, 5_000L);
    }

    /** 排程到期(主线程): 进程级节流/熔断({@link SourceProbeThrottle})把关后发起一轮探测。 */
    private void runSourceProbe() {
        long now = SystemClock.elapsedRealtime();
        if (!SourceProbeThrottle.processWide().shouldProbe(now)) {
            android.util.Log.i(SourceProbeHelper.TAG,
                    "throttle: skip probe (interval < 30min or circuit broken)");
            return;
        }
        // 5s 延时窗口内源表可能被 parseSources 先清空(SOURCES_INVALID 路径不清回,
        // currentSourceIndex 残留): 无界 get 会主线程 IndexOutOfBounds(评审 F2,
        // 防御缺口 —— 第一方链路当前不可达, 未来出现第二调用方即成真崩溃)。
        if (session.sourceList.isEmpty()
                || session.currentSourceIndex < 0
                || session.currentSourceIndex >= session.sourceList.size()) {
            android.util.Log.i(SourceProbeHelper.TAG, "skip probe: source list empty/unbound");
            return;
        }
        // 源表快照: 探测期间不重解析源表; 排程后换片的极端情形由决策期 filmId 守卫兜底。
        // SourceData 只读(parseSources 只在 startFromIntent 写, 本会话的装载已全部完成)。
        final List<PlayerSession.SourceData> sources = new ArrayList<>(session.sourceList);
        final int curEp = session.player != null ? session.player.getCurrentMediaItemIndex() : 0;
        final String probedFilmId = filmId();
        // probe() 立即返回(整批在后台编排线程 jc-source-probe 上跑, 终审修复):
        // 主线程此处不做任何网络等待; 完成回调 post 回主线程(onSourceProbeDone)。
        SourceProbeHelper.probe(sources, curEp, session.sourceList.get(session.currentSourceIndex).titles,
                session.currentSourceIndex, results -> {
                    onSourceProbeDone(probedFilmId, results);
                    reportSourceSpeeds(sources, results);
                });
    }

    /**
     * 探测完成(主线程, 每会话至多一次 —— 探测本身每会话一次): 记录进程级节流 →
     * {@link SourceSpeedRanker} 择优 → D⑧ 守卫①~⑦在**探测完成时重查**全过才切换。
     * 切换复用 showSourceDialog 同一执行序列(PlaybackTarget.switchSource → 先写
     * currentSourceIndex → loadSourceIntoPlayer, 铁律 §0.3: 顺序错 = refreshLocalDownloads
     * 按旧源查、本地优先失效); 自动切换本身不置位 sourceManuallyPicked。
     */
    /**
     * P3 候选预过滤（与 web 侧同口径）: 只保留「切过去能**精确对齐**到同一集」的源。
     *
     * <p>为什么必要: {@link SourceSpeedRanker#pickBest} 只按速度择优 —— 若最快的源与当前集
     * 对不上，随后的 {@code switchSourceAligned(strictAuto=true)} 只能返回 null、**放弃整次换源**
     * （用户继续卡）；而**次快但可对齐**的源本来就能用上。
     *
     * <p>当前源的结果**必须保留**（{@code pickBest} 的 margin 比较需要它）。
     */
    /**
     * 可自动切的候选（纯函数，2026-12-14）。
     *
     * **不再碰 session**、也不再在主线程跑：只吃「结果 + 当前集 + 当前源 + 源列表快照」，
     * 判定交给 {@link AlignGate}（epid 严格相等，缺数据才回退集名现算且只认 EXACT）。
     * 这里之所以要挪出主线程：一集 100 条标题 × 多个源的对齐计算会触发 ANR
     * （投影仪 API 23，栈见 EpisodeKey.PARSE_CACHE 注释）。
     */
    private static AlignableOutcome alignableIn(
            List<SourceSpeedRanker.Result> results,
            int curEp,
            int curSourceIndex,
            List<PlayerSession.SourceData> sources) {
        if (results == null || results.isEmpty() || sources.isEmpty() || curEp < 0) {
            return new AlignableOutcome(results, 0);
        }
        int curIdx = Math.max(0, Math.min(curSourceIndex, sources.size() - 1));
        PlayerSession.SourceData cur = sources.get(curIdx);
        List<SourceSpeedRanker.Result> out = new ArrayList<>();
        int alignable = 0;
        for (SourceSpeedRanker.Result r : results) {
            if (r.sourceIndex < 0 || r.sourceIndex >= sources.size()) continue;
            // 当前源的结果必须保留（pickBest 的 margin 比较要用它）
            if (r.sourceIndex == curSourceIndex) {
                out.add(r);
                continue;
            }
            PlayerSession.SourceData tgt = sources.get(r.sourceIndex);
            // 自动切源只在优选源（2026-12-25 用户口径）: tier 非 preferred 的源不进候选
            // （未评/普通/较差一律不进；当前源的结果上方已保留，供 pickBest 的 margin 比较）。
            if (!SourceTier.isPreferred(tgt.tier)) continue;
            if (AlignGate.canAutoSwitch(curEp, cur.epids, cur.titles, tgt.epids, tgt.titles)) {
                out.add(r);
                alignable++;
            }
        }
        return new AlignableOutcome(out, alignable);
    }

    /** 后台对齐结果（可切候选 + 可切数量，数量只用于日志） */
    private static final class AlignableOutcome {
        final List<SourceSpeedRanker.Result> list;
        final int count;

        AlignableOutcome(List<SourceSpeedRanker.Result> list, int count) {
            this.list = list;
            this.count = count;
        }
    }

    /** 对齐判定专用后台线程（单线程守护）：避免把集名/epid 归一压在主线程 */
    private static final java.util.concurrent.ExecutorService ALIGN_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "episode-align");
                t.setDaemon(true);
                return t;
            });

    private void onSourceProbeDone(String probedFilmId, List<SourceSpeedRanker.Result> results) {
        // 探测批次确实跑完了一轮 → 无论切不切都记录节流(探测流量已发生)
        boolean anySuccess = false;
        for (SourceSpeedRanker.Result r : results) {
            anySuccess |= r.ok;
        }
        // 结果缓存(P3): 卡顿看门狗选目标复用同一份测速, 不再二次探测;
        // 探测时刻的 filmId 一并缓存 —— 看门狗的换片守卫要拿它与当下比对(评审 F1)
        lastProbeResults = results;
        lastProbeFilmId = probedFilmId;
        SourceProbeThrottle.processWide().recordRound(SystemClock.elapsedRealtime(), anySuccess);
        if (isFinishing() || isDestroyed()) return;

        // **主线程只做快照**（2026-12-14）：对齐判定（集名/epid 归一）挪到后台线程，
        // 否则一集 100 条标题在多源上现算会把主线程拖到 ANR（投影仪实测）。
        final int probeCurEp = session.player != null ? session.player.getCurrentMediaItemIndex() : -1;
        final int snapshotCurSourceIndex = session.currentSourceIndex;
        final List<PlayerSession.SourceData> sources = new ArrayList<>(session.sourceList);
        // 测速结果给切源弹窗显示用（按源 id 映射，源表顺序变也不怕）
        session.speedById = buildSpeedById(sources, results);
        ALIGN_EXECUTOR.execute(() -> {
            AlignableOutcome outcome = alignableIn(results, probeCurEp, snapshotCurSourceIndex, sources);
            runOnUiThread(() -> applyProbeDecision(
                    probedFilmId, results, outcome, snapshotCurSourceIndex));
        });
    }

    /**
     * 后台算完对齐后的决策与执行（回到主线程）。
     *
     * @param snapshotCurSourceIndex 快照时刻的当前源；与此刻不一致说明期间已手动换源/换片，
     *                               直接丢弃这次探源结果（否则会把用户刚选的源又切走）。
     */
    private void applyProbeDecision(
            String probedFilmId,
            List<SourceSpeedRanker.Result> results,
            AlignableOutcome outcome,
            int snapshotCurSourceIndex) {
        if (isFinishing() || isDestroyed() || session == null || session.sourceList.isEmpty()) return;
        if (snapshotCurSourceIndex != session.currentSourceIndex) return;
        lastAlignableCount = outcome.count;
        int best = SourceSpeedRanker.pickBest(outcome.list, session.currentSourceIndex);
        // 探针是**周期性**跑的，不代表用户此刻卡。没有近期卡顿证据就只把测速结果留下来
        // （看门狗真卡时会复用 lastProbeResults），不主动换源 —— 否则「明明流畅也被切走」。
        if (!StallEvidence.fresh(lastStallDetectedAt, SystemClock.elapsedRealtime())) {
            android.util.Log.i(SourceProbeHelper.TAG,
                    "decision: no switch (no recent stall; probe results cached only) best=" + best);
            return;
        }
        String blockReason = autoSwitchBlockReason(probedFilmId, best);
        if (blockReason != null) {
            android.util.Log.i(SourceProbeHelper.TAG, "decision: no switch (reason="
                    + blockReason + ") best=" + best
                    + " current=" + session.currentSourceIndex
                    + " alignable=" + lastAlignableCount);
            return;
        }
        int curIdx = session.player.getCurrentMediaItemIndex();
        // 复用 showSourceDialog 同一执行序列(D⑧): 钳位落点 → 先写 currentSourceIndex → 装载
        long curPos = session.player.getCurrentPosition();
        PlaybackTarget target = PlaybackTarget.switchSourceAligned(best, curIdx, curPos,
                session.sourceList.get(session.currentSourceIndex).titles,
                session.sourceList.get(best).titles, true);
        if (target == null) {
            android.util.Log.i(SourceProbeHelper.TAG,
                    "decision: no switch (align not exact) best=" + best);
            return;
        }
        session.currentSourceIndex = target.sourceIndex;
        session.loadSourceIntoPlayer(target.sourceIndex, target.episodeIndex, target.positionMs);
        android.util.Log.i(SourceProbeHelper.TAG, "decision: auto-switch current="
                + session.currentSourceIndex + " -> " + best + " (episode=" + target.episodeIndex
                + " pos=" + target.positionMs + "ms)");
        session.host().showCenterToast("已自动切换到更快的「"
                + session.sourceList.get(best).name + "」源", 2400);
    }

    /**
     * D⑧ 守卫①~⑦(探测完成时重查 —— 5s 延迟 + 探测期间用户可能已手动操作):
     * 全过返回 null(可以切), 否则返回不切的原因(决策 logcat 一行含原因)。
     */
    private String autoSwitchBlockReason(String probedFilmId, int best) {
        if (best == SourceSpeedRanker.NONE) return "ranker: no strictly-better source";
        if (probedFilmId == null || !probedFilmId.equals(filmId())) return "film changed during probe";
        if (session.sourceList.size() < 2) return "sources < 2";                    // ①
        if (session.currentBypassFilter) return "bypass (single url) session";      // ②
        if (session.isLiveNow()) return "live session";                             // ③
        if (session.sourceManuallyPicked) return "user picked source manually";     // ④
        if (bufferInProgress) return "buffer in progress";                          // ⑤
        int idx = session.player != null ? session.player.getCurrentMediaItemIndex() : -1;
        if (idx < 0) return "no current episode";
        if (session.isEpisodePlayingLocal(idx)) return "current episode is local";  // ⑥
        if (session.otherSourceHasEpisode(idx)) return "episode downloaded on other source"; // ⑥
        if (best >= session.sourceList.size()) return "stale best index";           // ⑥' 防御
        return null;
    }

    // ============================ 卡顿看门狗跨源 failover(P3, 方案-高峰卡顿单机缓解 §三) ============================

    /** STATE_BUFFERING 起 12s 计时(StallFailoverPolicy.STALL_THRESHOLD_MS); 到期 onStallFire。 */
    private void armStallWatchdog() {
        stallHandler.removeCallbacksAndMessages(null);
        stallSince = android.os.SystemClock.elapsedRealtime();
        // ⚠️ 不在这里记 lastStallDetectedAt（2026-12-25 审查）：一进缓冲就记会把「1-2s 的正常缓冲」
        // 也点亮 120s 证据窗口，探针在窗口内完成就主动切源 —— 用户口径「播得好好的也被切」。
        // 证据只在真正越过 STALL_THRESHOLD_MS(12s) 时记录，见 onStallFire。
        stallHandler.postDelayed(this::onStallFire, StallFailoverPolicy.STALL_THRESHOLD_MS);
    }

    private void disarmStallWatchdog() {
        stallHandler.removeCallbacksAndMessages(null);
        stallSince = 0;
    }

    /** 切集归零计数(冷却/去重目标跨集保留 —— 30s 冷却继续压制链式横跳)。 */
    private void resetStallFailoverForEpisode() {
        stallFailoverCount = 0;
    }

    /**
     * 看门狗到期(主线程): 连续缓冲超阈值 —— 守卫({@link StallFailoverPolicy}) → 测速结果择优
     * ({@link SourceSpeedRanker}, 复用 P2b 探测缓存, 不二次探测) → 复用 D⑧ 守卫全集
     * ({@link #autoSwitchBlockReason}, 含"用户手动选过源永不覆盖") → 复用切源执行序列。
     * 没有显著更快(≥20%)的源就不换: 盲轮换去同样慢的源只是换一种卡, 继续缓冲不打扰。
     */
    private void onStallFire() {
        if (session.player == null || isFinishing() || isDestroyed()) return;
        ExoPlayer p = session.player;
        long now = android.os.SystemClock.elapsedRealtime();
        // 走到这一步 = 连续缓冲已越过 STALL_THRESHOLD_MS(12s), 是「真卡过」—— 记录证据,
        // 探针路径的 120s 窗口据此放行主动切源(2026-12-25 起只在越线时记, 见 armStallWatchdog)
        lastStallDetectedAt = stallSince;
        boolean ok = StallFailoverPolicy.shouldFailover(
                now - stallSince,
                lastStallFailoverAt == 0 ? Long.MAX_VALUE : now - lastStallFailoverAt,
                stallFailoverCount,
                p.getPlayWhenReady(),
                session.sourceList.size() - 1,
                session.episodeSwitching || bufferInProgress);
        if (!ok) return;
        // 与 onSourceProbeDone 同一口径（2026-12-14）：epid 严格相等才可切。
        // 这处仍在主线程，但走的是 AlignGate 的 epid 快路径（O(1)，不解析集名）；
        // 只有整片缺 epid 时才回退 parse（缓存已按用户口径撤掉：自动切源只认 epid 全等，
        // parse 只在这一条极少走的回退路径上，量级够小）。
        int best = SourceSpeedRanker.pickBest(
                alignableIn(lastProbeResults, p.getCurrentMediaItemIndex(),
                        session.currentSourceIndex, session.sourceList).list,
                session.currentSourceIndex);
        String blockReason = (best == SourceSpeedRanker.NONE) ? "no faster source in probe results"
                : (best == lastFailoverTarget) ? "same as last failover target (dedup)"
                // 换片守卫必须比对「测速时刻」的 filmId(lastProbeFilmId), 不能拿当前 filmId
                // 自比 —— 那是恒真式, 旧片的测速结果会驱动新片换源(评审 F1)
                : autoSwitchBlockReason(lastProbeFilmId, best);
        if (blockReason != null) {
            android.util.Log.i("StallFailover", "no switch (reason=" + blockReason
                    + ") bufferingMs=" + (now - stallSince));
            return;
        }
        // 切换序列与 onSourceProbeDone 逐行同款(D⑧ 铁律 §0.3): 先写 currentSourceIndex 再装载
        int fromIdx = session.currentSourceIndex;
        int curIdx = p.getCurrentMediaItemIndex();
        long curPos = p.getCurrentPosition();
        PlaybackTarget target = PlaybackTarget.switchSourceAligned(best, curIdx, curPos,
                session.sourceList.get(session.currentSourceIndex).titles,
                session.sourceList.get(best).titles, true);
        if (target == null) {
            android.util.Log.i("StallFailover", "auto-switch skipped (align not exact) best=" + best);
            return;
        }
        session.currentSourceIndex = target.sourceIndex;
        session.loadSourceIntoPlayer(target.sourceIndex, target.episodeIndex, target.positionMs);
        stallFailoverCount += 1;
        lastStallFailoverAt = now;
        lastFailoverTarget = best;
        android.util.Log.i("StallFailover", "auto-switch current=" + fromIdx + " -> " + best
                + " (episode=" + target.episodeIndex + " pos=" + target.positionMs
                + "ms bufferingMs=" + (now - stallSince) + ")");
        session.host().showCenterToast("持续缓冲, 已自动切换到「"
                + session.sourceList.get(best).name + "」源", 2400);
        try {
            JSONObject pd = new JSONObject();
            pd.put("filmId", filmId());
            pd.put("fromSourceIndex", fromIdx);
            pd.put("toSourceIndex", best);
            pd.put("episodeIndex", target.episodeIndex);
            pd.put("positionMs", target.positionMs);
            emit("playerStallFailover", pd);
        } catch (Exception ignore) {
        }
    }

    /** 更多菜单 → 下载管理: 透传影片上下文给 DownloadActivity(选集/下载中/已完成三 tab). */
    private void openDownloadManager() {
        // **跳转前**先释放视频 surface 并暂停（2026-12-14 第二次修）。
        //
        // 第一版把释放放在 onStop，实测无效：onStop 在 startActivity 之后才触发，
        // 此时转场已经开始，合成器要同时处理「视频层 + 新页面上滑」——
        // 这台投影仪（MStar K625 / API 23）在这种组合下稳定崩在 hwcomposer：
        //   Fatal signal 11 (SIGSEGV) in tid hwcVsyncThread >>> surfaceflinger <<<
        //   #01 hwcomposer.maxim.so (platform_event_thread+1368) → 整机重启（BootAnimation）
        // 提前释放后，转场期间台上只剩一个普通界面层，避开那个组合。
        // 回来时 onStart 会重新挂上 surface，播放位置不变。
        if (session.player != null && session.player.isPlaying()) session.player.pause();
        if (playerView != null) playerView.onPause();
        Intent i = new Intent(this, com.jerocine.player.download.DownloadActivity.class);
        i.putExtra(EXTRA_FILM_ID, filmId());
        i.putExtra(EXTRA_FILM_NAME, getIntent().getStringExtra(EXTRA_FILM_NAME));
        // 大载荷（sources_json）走 PlayerPayloadStore 转成文件路径，不直接塞 extras（会撞 Binder 上限）
        PlayerPayloadStore.putInto(i, this, PlayerPayloadStore.load(getIntent()));
        startActivity(i);
    }

    /** 更多菜单 → 诊断信息: 安卓版本/设备/内核/媒体库/代理, 帮助判断播放异常归属. */
    private void showDiagnostics() {
        StringBuilder sb = new StringBuilder();
        sb.append("安卓版本: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("设备: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n");
        sb.append("WebView 内核: ").append(webViewVersion()).append("\n");
        sb.append("媒体库: media3 1.4.1 (ExoPlayer)\n");
        sb.append("广告过滤: ").append(session.adFilterOn ? "开" : "关").append("\n");
        sb.append("当前片源: ").append(session.currentSourceIndex + 1).append("/")
                .append(session.sourceList.size());
        com.jerocine.player.ui.JcDialog.message(this)
                .title("诊断信息")
                .message(sb.toString())
                .confirmButton("知道了")
                .show();
    }

    /** WebView 内核版本(用 UA 提取, 不启动 WebView 实例). */
    private String webViewVersion() {
        try {
            String ua = android.webkit.WebSettings.getDefaultUserAgent(this);
            if (ua != null && ua.contains("Chrome/")) {
                int s = ua.indexOf("Chrome/") + 7;
                int e = ua.indexOf(' ', s);
                if (e < 0) e = ua.length();
                return "Chromium " + ua.substring(s, e);
            }
            return ua == null ? "未知" : ua;
        } catch (Exception e) {
            return "未知";
        }
    }

    /**
     * "正在准备视频 · 广告过滤中"提示: 仅起播/切集加载期(缓冲中且广告过滤开启)显示,
     * 播放就绪或非缓冲状态隐藏. 与 web 播放器 loading 文案对齐.
     */
    /**
     * 暂停/缓冲中控制面板不主动消失(用户要求 2026-10-09, 策略见 {@link PlayerAutoHidePolicy})。
     * media3 的自动收起是 show() 时排一个延时任务 — 暂停时唤出也会被收、缓冲中照样收。
     * 这里按状态切超时, 并对"面板当前可见"的场景清理/重排那个延时任务:
     *   保持可见(暂停/缓冲) → 超时 0 + hide→show 清掉已排任务(同帧同步执行, 无闪烁;
     *       showController 在播放抑制时会 no-op, 故先查 suppression, 抑制时面板保持原状);
     *   播放中 → 恢复 3s, 可见则 show() 重排计时。
     * 监听点: onPlaybackStateChanged + onPlayWhenReadyChanged(在线/本地两套监听器都挂)。
     */
    private void updateControllerAutoHide() {
        if (playerView == null || session.player == null) return;
        boolean buffering = session.player.getPlaybackState() == Player.STATE_BUFFERING;
        boolean playWhenReady = session.player.getPlayWhenReady();
        playerView.setControllerShowTimeoutMs(
                PlayerAutoHidePolicy.timeoutMs(buffering, playWhenReady));
        if (!playerView.isControllerFullyVisible()) return;
        boolean hold = PlayerAutoHidePolicy.shouldHoldVisible(buffering, playWhenReady);
        boolean suppressed = session.player.getPlaybackSuppressionReason()
                != Player.PLAYBACK_SUPPRESSION_REASON_NONE;
        if (hold) {
            if (!suppressed) {
                // show() 只在超时>0 时重排延时任务 → 先 hide 清旧的再 show(永不自动收)
                playerView.hideController();
                playerView.showController();
            }
        } else {
            playerView.showController(); // 重排 3s 自动收起
        }
    }

    /**
     * 是否处于**起播/切集的广告过滤窗口**: 缓冲中、正在切集、开着广告过滤、且当前集不是本地。
     *
     * <p>这个窗口里播放器在等"过滤后的清单"(本地 M3u8FilterCore 过滤 —— master 层已免 POST
     * 直通, 只有媒体列表一趟, 见 PlayerUrls.hasMediaSegments), 媒体分片尚未开始装载 ——
     * 所以 `getBufferedPercentage()` 恒 0。
     * 本判定服务 {@link #updateFilterLoadingText} —— 显示「正在准备视频 · 广告过滤中」。
     * (普通缓冲的「缓冲中 x%」toast 已于 2026-10-18 整体下线, 无需再抑制。)
     * 本地集清单已过滤过, 不存在"过滤中"(统一判定, 见 PlayerModes)。
     */
    private boolean isFilteringWindow(int state) {
        if (state != Player.STATE_BUFFERING) return false;
        if (!session.episodeSwitching || !session.adFilterOn) return false;
        int idx = session.player != null ? session.player.getCurrentMediaItemIndex() : -1;
        return !session.isEpisodePlayingLocal(idx);
    }

    private void updateFilterLoadingText(int state) {
        View tv = findViewById(R.id.filter_loading_text);
        if (tv == null) return;
        tv.setVisibility(isFilteringWindow(state) ? View.VISIBLE : View.GONE);
    }

    /** 状态点: 开=绿点, 关=灰点. */
    private void renderStatusDot(View dot, boolean on) {
        if (dot == null) return;
        dot.setBackgroundResource(on ? R.drawable.jc_status_dot_on : R.drawable.jc_status_dot_off);
    }

    /** 当前播放倍速是否 ≠ 1.0(非 1.0 即算"倍速开启", 含手势长按临时 2x). */
    private boolean isSpeedOn() {
        return session.player != null
                && Math.abs(session.player.getPlaybackParameters().speed - 1f) > 0.001f;
    }

    @Override
    public void renderSpeedDot(boolean on) {
        if (dotSpeed == null && playerView != null) {
            dotSpeed = playerView.findViewById(R.id.dot_speed);
        }
        renderStatusDot(dotSpeed, on);
    }

    @Override
    public void renderSkipDot(boolean on) {
        if (dotSkip == null && playerView != null) {
            dotSkip = playerView.findViewById(R.id.dot_skip);
        }
        renderStatusDot(dotSkip, on);
    }

    @Override
    public PlayerView playerView() {
        return playerView;
    }

    @Override
    public void renderAdFilterBadge(AdFilterStatus status) {
        if (adFilterBadge == null) return;
        if (status == null) {
            adFilterBadge.setVisibility(View.GONE);
            return;
        }
        int dot;
        if (status.tone == AdFilterStatus.Tone.BLUE) {
            dot = R.drawable.jc_badge_dot_busy;
        } else if (status.tone == AdFilterStatus.Tone.GRAY) {
            dot = R.drawable.jc_badge_dot_idle;
        } else {
            dot = R.drawable.jc_badge_dot_ok;
        }
        adFilterBadge.setText(status.text);
        adFilterBadge.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, 0, 0, 0);
        adFilterBadge.setVisibility(View.VISIBLE);
    }

    @Override
    public void renderSpeedText(String label) {
        if (speedText != null) speedText.setText(label);
    }

    @Override
    public boolean dispatchToSuper(KeyEvent event) {
        return super.dispatchKeyEvent(event);
    }
}
