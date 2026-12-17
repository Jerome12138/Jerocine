package com.jerocine.player;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.jerocine.player.ui.LiveColumnAdapter;
import com.jerocine.player.ui.JcUi;
import com.jerocine.player.data.LiveFavourites;
import com.jerocine.player.data.LiveResume;
import com.jerocine.player.data.LiveLastChannel;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;

/**
 * 直播播放器 — 独立于点播 {@link PlayerActivity} 的 Activity(2026-11-07 用户拍板:
 * 直播走独立壳, 不复用点播播放器; manifest 已注册本类)。
 *
 * <p>与点播的关键差异(均 2026-11-07 用户拍板):
 * <ul>
 *   <li><b>全程不过 SimpleCache</b>: 直播滑窗写缓存语义无意义 —— 不建 CacheDataSource、
 *       不碰 PlayerActivity.sCache。清单/分片同走一份 DefaultDataSource(OkHttp 上游),
 *       同一工厂当两参传 {@link HlsManifestSplitDataSourceFactory}(直播没有 file:// 本地
 *       清单, 拆分工厂在此退化为直通, 仅为沿用同一条 HLS 装配路径)。</li>
 *   <li><b>直播不走去广告链路</b>: 不挂 FilterPlaylistParserFactory(setPlaylistParserFactory
 *       不调用), 不引 PlayerAdFilterHelper / M3u8FilterCore / PlayerSession。</li>
 *   <li><b>无进度概念</b>: 无进度行/倍速/跳片头/预取/进度轮询; 无 filmId → 天然不写影视历史;
 *       不发 playerProgress / playerClosed 等任何点播事件。</li>
 *   <li><b>←→ 双击才换源</b>: 单击只提示防误触, 判定收在 {@link LiveKeyPolicy}(窗口内同向
 *       再按一次才真换); ↑↓ 与频道键单步不回绕, 但**撞边界后同向再按一次即环到另一端**。</li>
 *   <li><b>三列浮层</b>: 源(窄条⇄展开)/频道/指南, 左右两侧互补收放、中间列宽固定; 状态、适配器、焦点、
 *       选中态与 ⭐收藏均由 {@link LiveOverlayController} 持有, 本类只做按键路由与播放动作。</li>
 * </ul>
 *
 * <p><b>事件</b>: 只发 {@code liveChannelChange}, 且每条装载路恰好一次, 唯一发出点是
 * onMediaItemTransition(PLAYLIST_CHANGED) —— 含首次装载(media3 1.4.1 对空表→非空表
 * 无条件派发 PLAYLIST_CHANGED, 2026-11-08 字节码复核; 前版「首装不触发 transition」的
 * 2026-10-18 实测结论不成立, 据此删了 loadChannel 的补发, 见 {@link #loadChannel})。
 * 2026-11-07 用户拍板(评审修复): 流自然播完(伪直播 ENDLIST / 源端停流)触发的 AUTO 前进
 * 既非装载路也非用户切台, 不发事件, 只同步下标与 UI(否则事件携带切走前的旧频道下标,
 * 壳层把没在看的频道写进 LiveLastViewed, 实际播的却是下一频道), 详见
 * {@link #syncAutoTransition}。
 * payload 键: sourceId(long, Long.parseLong 失败给 0) / sourceName / sourceIndex /
 * channelIndex / channelName / ts(long, System.currentTimeMillis())。
 *
 * <p><b>按键两态模型</b>: 直播没有进度条, 只有「抽屉聚焦/未聚焦」两态 ——
 * 抽屉内任一 View 有焦点时仅 BACK(清焦点并收抽屉)/MENU(开关抽屉)自处理, 其余一律
 * super.dispatchKeyEvent 让 RecyclerView 焦点导航自然工作; 无焦点(含隐藏)时 ↑↓/频道键切台、
 * ←→ 防误触换源、OK/空格播暂、媒体键切台。BACK 沿用 PlayerKeyEventHelper 细节:
 * DOWN 走逻辑、UP 吞掉(防系统再触发一次), 双击 2s 确认退出。
 * 全量键控只认首按 ACTION_DOWN(getRepeatCount()==0), 系统长按 repeat 一律过滤(2026-11-07
 * 用户拍板评审修复): repeat 也是 ACTION_DOWN(getRepeatCount&gt;0), 不滤则按住 ←/→ 约 500ms
 * 即被 LiveKeyPolicy 判成「双击」换源, 击穿「←→ 双击才换源」拍板; 按住 ↑/↓ 每个 repeat
 * 都整流重载一次频道; 按住 BACK/MENU 则双击确认与抽屉开关同理被击穿。
 * 手势/导航栏返回经 OnBackPressedDispatcher 也接到同一 handleBack(见 onCreate 注册处)。
 *
 * <p><b>装配</b>对照 PlayerActivity.initPlayer: OkHttp 客户端可注入则复用(newBuilder 保连接池),
 * UA 用点播同一份 {@link PlayerActivity#MEDIA_UA}; LoadControl 收窄为 20s/60s(直播滑窗无需
 * 120s 深缓冲); behind-live 自愈原样复用 {@link PlayerLiveErrorPolicy}(判定 + RecoveryGate
 * 防循环)。不注册 PlayerControl / 不实现 PlayerSession.Host —— 本类完全独立于点播会话。
 */
@OptIn(markerClass = UnstableApi.class)
public class LivePlayerActivity extends AppCompatActivity {

    // ============================ 常量 ============================

    private static final String TAG = "LivePlayer";

    /** BACK 双击确认窗口(沿用 PlayerKeyEventHelper.BACK_CONFIRM_MS = 2s)。 */
    private static final long BACK_CONFIRM_MS = 2000L;

    /** 大字频道号 OSD 停留时长（两处调用共用，避免一个 2s 一个 2000L 漂移）。 */
    private static final long OSD_DURATION_MS = 2000L;

    /** 浮层无操作自动收起：用户 2026-12-03 要求「显示 5s 后没有操作就关」。 */
    private static final long OVERLAY_IDLE_TIMEOUT_MS = 5000L;

    /** 上下滑切台的最小竖直位移（dp）：低于此值当误触，不切台。 */
    private static final int SWIPE_MIN_DP = 24;

    // ============================ sources JSON 载体 ============================

    /**
     * sources JSON 的轻量载体 — 契约同 {@code PlayerSourceHelper.parseSources}
     * ([{id,name,episodes:[{url,title}]}]), 直播侧用 org.json 自解析, 不建 PlayerSession。
     * 一个源 = 一份频道表: urls[i]/titles[i] 一一对应, i 即频道下标。
     */
    private static final class SourceInfo {
        final String id;
        final String name;
        final List<String> urls = new ArrayList<>();
        final List<String> titles = new ArrayList<>();
        /** 与 urls 等长的分组名（M3U group-title，可空串）。 */
        final List<String> groups = new ArrayList<>();
        /** 与 urls 等长的 EPG 频道 id（tvg-id，可空串）。 */
        final List<String> tvgIds = new ArrayList<>();
        /** 与 urls 等长的 EPG 频道名（tvg-name，可空串）。 */
        final List<String> tvgNames = new ArrayList<>();

        SourceInfo(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    // ============================ 状态 ============================

    private final List<SourceInfo> sources = new ArrayList<>();
    private int currentSourceIndex;
    private int currentChannelIndex;
    private ExoPlayer player;

    /** 直播 behind-live/reset 兜底防循环闸门(与 PlayerActivity 同款, 原样复用)。 */
    private final PlayerLiveErrorPolicy.RecoveryGate liveRecoveryGate =
            new PlayerLiveErrorPolicy.RecoveryGate(
                    PlayerLiveErrorPolicy.MAX_RECOVERS_PER_WINDOW,
                    PlayerLiveErrorPolicy.RECOVERY_WINDOW_MS);

    /** 最近一次 BACK 按下时刻(双击确认退出用; 收抽屉成功后归零重计)。 */
    private long lastBackAt = 0L;

    /**
     * 影片名(按契约接收 EXTRA_FILM_NAME)。直播页无标题栏(布局没有 title 视图),
     * 且无 filmId → 不写影视历史, 该字段暂无消费点, 仅解析留存保持载荷契约完整。
     */
    private String filmName;

    /** 正在切台/换源(装载起 true, STATE_READY 清) — 与点播 episodeSwitching 同语义的直播版。 */
    private boolean switching;

    /** 媒体源分派工厂（FLV 阶段 0）：保留引用是为了「解析失败 → 一次性降级」时标记地址。 */
    private JcMediaSourceFactory jcFactory;
    /** 咪咕设备侧签名取流（阶段 2）：migu:// 在 loader 线程现签成真实地址。 */
    private MiguResolver miguResolver;
    private LiveCatalogClient catalogClient;
    private java.util.concurrent.ExecutorService catalogExecutor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    /** 自取目录时的加载态（覆盖层）。 */
    private android.widget.LinearLayout liveLoading;
    private android.widget.TextView liveLoadingText;
    /**
     * 咪咕 token 过期重签闸门：pid → 上次重签时刻（elapsedRealtime）。
     *
     * <p>playurl 给的地址带时效 token，HLS 直播会一直重拉同一张播放列表；token 过了以后
     * 表现为分片/清单 4xx（661）。此时把解析缓存丢掉重新签一次即可，不必让用户手动切台。
     */
    private final java.util.Map<String, Long> miguRefreshAtMs = new java.util.HashMap<>();
    /** 同一频道两次重签的最小间隔：太密会变成「反复重载」的死循环。 */
    private static final long MIGU_REFRESH_MIN_INTERVAL_MS = 60_000L;

    /**
     * 加载超时（2026-12-15）。
     *
     * <p>取值口径：正常进入是 1~2 秒；慢网/远区 5~8 秒也能起来。
     * 15 秒还没任何事件（BUFFERING/READY/错误）基本就是“永远不会来了”（上游拒绝/网络半死），
     * 继续等对用户毫无价值 —— 此时收 UI + 告诉他可换台/换源，比无限黑屏好。
     */
    private static final long LOAD_TIMEOUT_MS = 15_000L;
    /** 媒体 HTTP 客户端：fetchMiguPlayurl 复用同一个（每次新建会白扔连接池，取流变慢）。 */
    private OkHttpClient mediaHttp;
    /** FLV 断流重连闸门：3 次 / 60s 窗口，间隔 1s→2s→4s。 */
    private final FlvReconnectPolicy.Gate flvReconnectGate = new FlvReconnectPolicy.Gate();
    private final Handler reconnectHandler = new Handler(Looper.getMainLooper());

    /**
     * 播放器里当前 playlist 所属的源下标（从未装载为 -1）—— M2 快路径判据：
     * 同源整表未变时，切台只需 seek，不必 setMediaItems 重建 timeline。
     */
    private int loadedSourceIndex = -1;

    /** 按源缓存的 MediaItem 整表（懒构建；同源多次切台不再逐条 fromUri）。 */
    private final List<List<MediaItem>> playlistCache = new ArrayList<>();

    /** 本次切台的起始时刻（elapsedRealtime）；STATE_READY 时算「按键 → 首帧」耗时。 */
    private long switchTraceStartMs = 0L;

    // ============================ 视图 ============================

    private PlayerView playerView;
    private ProgressBar bufferSpinner;

    /**
     * 全屏加载层的显隐闸门（2026-12-15 第二次修）。
     * 「谁负责收」原来散落在目录成功/切台/BUFFERING/READY/错误多处，漏一处就永远收不回。
     * 判据与全部边界见 {@link LiveLoadingGate}，事件序列由 LiveLoadingGateTest 钉住。
     */
    private final LiveLoadingGate loadingGate = new LiveLoadingGate();

    /**
     * 「加载中必有终点」的守卫（2026-12-15）。
     *
     * <p>直播只有「成功 / 出错」两条收口路径是不够的：上游拒绝（如咪咕把旧客户端版本拉黑）、
     * 网络半死、流永远 buffer 这几种情况**不会来任何事件**，加载层就永远盖在屏幕上。
     * 超时到点就收掉加载层并给出可操作的下一步提示（见 {@link LoadDeadline}）。
     */
    private final LoadDeadline loadingDeadline = new LoadDeadline(LOAD_TIMEOUT_MS);

    /**
     * 「连续失败 → 自动换源」的判定（2026-12-15 用户要求）。
     * 终态拒绝（版权受限/客户端被拉黑）1 次即换；网络类连续 3 次才换。
     * 门槛与轮转规则见 {@link LiveSourceFailover}，由 LiveSourceFailoverTest 钉住。
     */
    private final LiveSourceFailover sourceFailover = new LiveSourceFailover();

    /** 正在显示的"是否换源"弹窗（防止连续失败叠出多层弹窗）。 */
    private android.app.AlertDialog failoverDialog;
    private final Handler loadingDeadlineHandler = new Handler(Looper.getMainLooper());
    private final Runnable loadingTimeout = () -> {
        if (loadingDeadline.expired(SystemClock.elapsedRealtime(), loadingGate.isShowing())) {
            hideLoading();
            hideBufferSpinner();
            showCenterToast("加载超时：可换个频道或换个直播源", 5000);
            Log.w(TAG, "直播加载超时（无 BUFFERING/READY/错误事件）");
        }
    };
    private TextView resolutionBadge;
    private String currentResolution = "";
    private TextView centerToast;
    private ImageView centerIcon;
    private View channelOsd;
    private TextView osdNumber;
    private TextView osdName;

    // ============================ 三列浮层（控制器持有状态与适配器） ============================

    private LiveOverlayController overlayController;
    private SharedPreferences livePrefs;

    /** 最近观看连续时长计时：进入频道开始，切走/退出时结算。 */
    private long watchStartMs;
    /**
     * 本次进入直播页的**累计**观看时长（跨频道累加）。
     *
     * <p>与「最近观看」的单频道 30 分钟不同：它回答的是「用户这次是不是在看直播」，
     * 用来决定退出应用后要不要在下次冷启动直接续播（{@code LiveResume}）。
     */
    private long liveSessionWatchMs;
    private String watchSourceId;
    private int watchChannelIndex;

    // ============================ Handler ============================

    private final Handler toastHandler = new Handler(Looper.getMainLooper());
    private final Handler iconHandler = new Handler(Looper.getMainLooper());
    /**
     * 角落/中央 OSD 的隐藏计时。
     *
     * <p>**必须与 toastHandler 分开**：showChannelOsd / closeOverlay 以前直接
     * {@code toastHandler.removeCallbacksAndMessages(null)}「清掉 OSD 计时」，顺手把
     * 中央 toast 的隐藏回调也清了 —— 于是「播放出错…」这类 8s 提示在浮层开着时切台
     * 会**永久停在屏幕上**（真机 2026-12-04 反馈）。两者生命周期不同，不能共用一个队列。
     */
    private final Handler osdHandler = new Handler(Looper.getMainLooper());
    /** 浮层无操作自动收起计时（独立 Handler：showCenterToast 会清空 toastHandler 的全部回调）。 */
    private final Handler overlayIdleHandler = new Handler(Looper.getMainLooper());
    private final Runnable overlayIdleClose = this::closeOverlay;

    /** MENU/INFO 长按阈值：与系统长按一致（各厂商可能调过，取运行时值）。 */
    private static final long MENU_LONG_PRESS_MS = ViewConfiguration.getLongPressTimeout();
    /**
     * 「到头/到尾两连按成环」闸门（2026-12-04 用户要求）。
     *
     * <p>第一下只提示、同向第二下才环到另一端；正常切台成功即清空，
     * 免得残留按键把下次撞边界当成「第一下」。
     */
    private final LiveKeyPolicy.BoundaryWrap boundaryWrap = new LiveKeyPolicy.BoundaryWrap();
    /** 长按 MENU 的独立计时器（不共用 overlayIdleHandler：后者的清空点是「浮层收起」）。 */
    private final Handler menuKeyHandler = new Handler(Looper.getMainLooper());
    /** 本次 MENU 按压是否已经触发过长按动作（是则 UP 不再当短按）。 */
    private boolean menuLongFired;
    /**
     * 长按 MENU = 「只看收藏」（2026-12-04 用户定稿）。
     *
     * <p>自己计时而不用 {@code event.isLongPress()}：后者依赖 View 的按键分发，而这里按键在
     * {@code dispatchKeyEvent} 就被路由接管了，拿不到系统判定。无收藏时控制器只提示不切换。
     */
    private final Runnable menuLongPress = () -> {
        menuLongFired = true;
        if (overlayController != null && overlayController.isOpen()) {
            overlayController.toggleFavouritesOnly();
        }
    };

    // ============================ 生命周期 ============================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_live_player);
        hideSystemUi();

        playerView = findViewById(R.id.player_view);
        // ⚠️ PlayerView 必须**不可聚焦**(2026-10-10 焦点教训, 同 PlayerActivity):
        // 全屏 View 一旦可聚焦就会截胡 D-pad 焦点搜索, 焦点聚上去就出不来。
        // XML 已设 false, 代码级再设一次防 PlayerView 构造器内 setFocusable。
        playerView.setFocusable(false);
        playerView.setFocusableInTouchMode(false);
        installTouchGestures(playerView);
        installOverlayDismiss();
        installOverlayColumnSwipe();
        bufferSpinner = findViewById(R.id.buffer_spinner);
        liveLoading = findViewById(R.id.live_loading);
        liveLoadingText = findViewById(R.id.live_loading_text);
        resolutionBadge = findViewById(R.id.resolution_badge);
        centerToast = findViewById(R.id.center_toast);
        centerIcon = findViewById(R.id.center_icon);
        channelOsd = findViewById(R.id.channel_osd);
        osdNumber = findViewById(R.id.channel_osd_number);
        osdName = findViewById(R.id.channel_osd_name);
        // 三列浮层：视图与适配器全部交由控制器（Activity 只转发动作）+ 宿主回调
        livePrefs = getSharedPreferences(LiveLastChannel.prefsName(), MODE_PRIVATE);
        overlayController = new LiveOverlayController(this,
                findViewById(R.id.live_overlay),
                findViewById(R.id.column_src),
                findViewById(R.id.column_channels),
                findViewById(R.id.column_guide));
        overlayController.attach(new LiveOverlayController.Host() {
            @Override public void switchSource(int pos) {
                LivePlayerActivity.this.switchSource(pos, false);
            }

            @Override public void switchChannel(int pos) {
                switchChannelByClick(pos);
            }
        });

        // AndroidX OnBackPressedDispatcher 接管返回(predictive back / 系统手势 / 导航栏返回
        // 都走这里), 必须注册 callback —— 否则手势/导航栏返回会被 dispatcher 默认直接
        // finish(), 绕过 handleBack 的「收抽屉 + 双击 2s 确认退出」契约, 与遥控器 BACK
        // (dispatchKeyEvent)行为不一致(同 PlayerActivity:222 已修的同款缺口,
        // 2026-11-07 用户拍板评审修复)。
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleBack();
            }
        });

        initPlayer();

        // 解析载荷: EXTRA_SOURCES_JSON(契约同 PlayerSourceHelper.parseSources) +
        // EXTRA_CURRENT_SOURCE_ID + EXTRA_START_INDEX(频道下标) + EXTRA_FILM_NAME。
        // 不读 EXTRA_IS_LIVE —— 本 Activity 天生直播。EXTRA_FILM_NAME 仅按契约接收:
        // 直播页无标题栏(布局没有 title 视图), 暂无处展示, 解析留存备后用。
        Intent intent = getIntent();
        filmName = intent.getStringExtra(PlayerActivity.EXTRA_FILM_NAME);

        String apiBase = intent.getStringExtra(PlayerActivity.EXTRA_API_BASE);
        // 直播指南列：接口根由调用方传入；复用播放器的 OkHttp 连接池
        overlayController.setEpgSource(apiBase, new LiveEpgClient(buildMediaHttp()));

        // 直播页数据**一律由播放器自取**（2026-12-04 用户定稿「不兼容旧的了」）：
        // 入口只负责启动播放器，payload 里的 sources/episodes 不再支持 ——
        // 旧载荷只带 url/title，分组列会退化成唯一一个「全部频道」，正是「分组没显示」
        // 的来源；接口根缺失就直接明说，不再退回载荷假装能播。
        if (apiBase == null || apiBase.trim().isEmpty()) {
            failAndFinish("直播接口未配置");
            return;
        }
        beginCatalogLoad(apiBase,
                intent.getStringExtra(PlayerActivity.EXTRA_CURRENT_SOURCE_ID),
                intent.getIntExtra(PlayerActivity.EXTRA_START_INDEX, 0));
    }

    // ============================ 自取目录（catalog 模式） ============================

    /**
     * 先显示加载态、再去拉「源列表 + 上次看的那个源的频道」，拿到就起播，其余源后台补。
     *
     * <p>为什么这么做（2026-12-04 用户要求 + 实测 3.5s 冷启动）：
     * <ul>
     *   <li>点「直播」要立刻有反应 —— 播放器先起来，加载态自己盖在上面；</li>
     *   <li>起播只依赖一个源，不必等全部源 × 全部频道拉齐；</li>
     *   <li>两个壳都只负责「启动播放器」，取数逻辑集中在这里，行为天然一致。</li>
     * </ul>
     *
     * <p>失败语义：一个源都拿不到频道 → 提示后退出（不留在黑屏上）。
     */
    /**
     * @param prefSourceId     首选起播源（null/空 = 按「上次看的源」）；旧前端载荷兜底时
     *                         传载荷里的源，保证用户点的频道不被「上次观看」抢走。
     * @param prefChannelIndex 首选频道下标（<0 = 按上次观看的下标）
     */
    private void beginCatalogLoad(final String apiBase, final String prefSourceId,
                                  final int prefChannelIndex) {
        showLoading("正在进入直播…");
        if (apiBase == null || apiBase.trim().isEmpty()) {
            failAndFinish("直播接口未配置");
            return;
        }
        if (catalogClient == null) {
            catalogClient = new LiveCatalogClient(apiBase, this::fetchCatalogJson);
        }
        if (catalogExecutor == null) {
            catalogExecutor = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "live-catalog");
                t.setDaemon(true);
                return t;
            });
        }
        final boolean preferHint = prefSourceId != null && !prefSourceId.isEmpty();
        final String lastSourceId = preferHint ? prefSourceId : LiveLastChannel.sourceId(livePrefs);
        final int lastChannel = preferHint && prefChannelIndex >= 0
                ? prefChannelIndex : LiveLastChannel.channelIndex(livePrefs);
        catalogExecutor.execute(() -> {
            List<LiveCatalogClient.Source> list;
            try {
                list = catalogClient.fetchSources();
            } catch (Exception e) {
                Log.w(TAG, "直播目录拉取失败: " + e.getMessage());
                postCatalogFailure("直播加载失败，请稍后重试");
                return;
            }
            if (list.isEmpty()) {
                postCatalogFailure("暂无直播源");
                return;
            }
            // 上次看过的源优先试；拿不到频道就顺着往下找第一个有频道的源。
            List<LiveCatalogClient.Source> order = new ArrayList<>(list);
            for (int i = 0; i < order.size(); i++) {
                if (String.valueOf(order.get(i).id).equals(lastSourceId)) {
                    order.add(0, order.remove(i));
                    break;
                }
            }
            LiveCatalogClient.Source picked = null;
            List<LiveCatalogClient.Channel> pickedChannels = null;
            for (LiveCatalogClient.Source src : order) {
                try {
                    List<LiveCatalogClient.Channel> chs = catalogClient.fetchChannels(src.id);
                    if (!chs.isEmpty()) {
                        picked = src;
                        pickedChannels = chs;
                        break;
                    }
                } catch (Exception e) {
                    Log.w(TAG, "源 " + src.id + " 频道拉取失败: " + e.getMessage());
                }
            }
            if (picked == null) {
                postCatalogFailure("暂无可播放的直播频道");
                return;
            }
            final LiveCatalogClient.Source fp = picked;
            final List<LiveCatalogClient.Channel> fch = pickedChannels;
            runOnUiThreadSafe(() -> {
                if (isFinishing() || isDestroyed()) return;
                sources.clear();
                int sel = 0;
                for (LiveCatalogClient.Source src : list) {
                    SourceInfo info = new SourceInfo(String.valueOf(src.id), src.name);
                    if (src.id == fp.id) {
                        fillSource(info, fch);
                        sel = sources.size();
                    }
                    sources.add(info);
                }
                currentSourceIndex = sel;
                currentChannelIndex = LiveLastChannel.clampChannel(lastChannel, sources.get(sel).urls.size());
                java.util.Set<String> gs = new java.util.LinkedHashSet<>(sources.get(sel).groups);
                Log.i(TAG, "直播目录: 源 " + list.size() + "，起播 " + sources.get(sel).id
                        + "（" + sources.get(sel).urls.size() + " 频道 / "
                        + gs.size() + " 个分组）");
                startFromParsedSources();
                loadRemainingSources(list, fp.id);
            });
        });
    }

    /** 起播后把其余源的频道按顺序补进来（串行，避免一次打满服务端）。 */
    private void loadRemainingSources(final List<LiveCatalogClient.Source> all, final long pickedId) {
        if (catalogExecutor == null) return;
        catalogExecutor.execute(() -> {
            for (LiveCatalogClient.Source src : all) {
                if (src.id == pickedId) continue;
                final List<LiveCatalogClient.Channel> chs;
                try {
                    chs = catalogClient.fetchChannels(src.id);
                } catch (Exception e) {
                    Log.w(TAG, "源 " + src.id + " 频道拉取失败: " + e.getMessage());
                    continue;
                }
                final long sid = src.id;
                runOnUiThreadSafe(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    for (SourceInfo info : sources) {
                        if (info.id.equals(String.valueOf(sid))) {
                            if (info.urls.isEmpty() && !chs.isEmpty()) {
                                fillSource(info, chs);
                                refreshOverlaySourceNames();
                            }
                            break;
                        }
                    }
                });
            }
        });
    }

    /** 把目录频道灌进源（urls/titles/groups/tvg* 五表等长）。 */
    private static void fillSource(SourceInfo info, List<LiveCatalogClient.Channel> chs) {
        info.urls.clear();
        info.titles.clear();
        info.groups.clear();
        info.tvgIds.clear();
        info.tvgNames.clear();
        for (LiveCatalogClient.Channel c : chs) {
            info.urls.add(c.url);
            info.titles.add(c.name);
            info.groups.add(c.group);
            info.tvgIds.add(c.tvgId);
            info.tvgNames.add(c.tvgName);
        }
    }

    /** 源列文案（空源标「（暂无频道）」，让点不动的行自我解释）。 */
    private void refreshOverlaySourceNames() {
        List<String> srcNames = new ArrayList<>();
        for (SourceInfo s : sources) {
            srcNames.add(s.urls.isEmpty() ? s.name + "（暂无频道）" : s.name);
        }
        overlayController.setSources(srcNames);
    }

    /** 载荷就绪后的统一起播入口（两条路径共用）。 */
    private void startFromParsedSources() {
        SourceInfo current = currentSource();
        if (current == null || current.urls.isEmpty()) {
            failAndFinish("没有可播放的频道");
            return;
        }
        refreshOverlaySourceNames();
        // **不要在这里 hideLoading()**（2026-12-15 用户第 8 条）：
        // 目录解析完成 ≠ 频道出画，紧接着还要拉流/解码，慢的时候是**纯黑屏无提示**。
        // 改为保持居中加载层，直到第一帧真正可播（见 onPlaybackStateChanged 的 STATE_READY）。
        showLoading("正在加载直播流…");
        loadChannel(currentSourceIndex, currentChannelIndex);
        syncOverlayHighlight();
    }

    private void postCatalogFailure(final String msg) {
        runOnUiThreadSafe(() -> failAndFinish(msg));
    }

    /** 统一「提示 + 延时退出」：黑屏上什么都没有比退回上一页更糟。 */
    private void failAndFinish(String msg) {
        hideLoading();
        showCenterToast(msg, 2000);
        toastHandler.postDelayed(() -> {
            if (!isFinishing()) finish();
        }, 2000);
    }

    private void showLoading(String text) {
        loadingGate.show();
        if (liveLoadingText != null) liveLoadingText.setText(text);
        if (liveLoading != null) liveLoading.setVisibility(View.VISIBLE);
        if (bufferSpinner != null) bufferSpinner.setVisibility(View.GONE);
        // 起一次超时计时：任何一次无事件的"永远加载"都会在这里被收掉
        loadingDeadline.start(SystemClock.elapsedRealtime());
        loadingDeadlineHandler.removeCallbacks(loadingTimeout);
        loadingDeadlineHandler.postDelayed(loadingTimeout, LOAD_TIMEOUT_MS);
    }

    private void hideLoading() {
        loadingGate.hide();
        loadingDeadline.cancel();
        loadingDeadlineHandler.removeCallbacks(loadingTimeout);
        if (liveLoading != null) liveLoading.setVisibility(View.GONE);
    }

    private void runOnUiThreadSafe(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else mainHandler.post(r);
    }

    /** 目录接口取文本（OkHttp，普通 UA；不带咪咕那几个头）。 */
    private String fetchCatalogJson(String url) throws java.io.IOException {
        okhttp3.Request req = new okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", PlayerActivity.MEDIA_UA)
                .build();
        OkHttpClient client = mediaHttp != null ? mediaHttp : buildMediaHttp();
        try (okhttp3.Response resp = client.newCall(req).execute()) {
            okhttp3.ResponseBody body = resp.body();
            return body == null ? "" : body.string();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 退出/退后台: 结算当前频道的连续观看时长(≥30min 才计入最近观看)
        stopWatchAndRecord();
        // 不后台播: 离开/熄屏/切后台即暂停
        if (player != null && player.isPlaying()) player.pause();
    }

    @Override
    protected void onStart() {
        super.onStart();
        // 回到前台：上次 onStop 把播放器 stop 到了 IDLE（解码器/输出表面已释放），
        // 这里按原 playlist 续上；直播是「跟当前时刻」的语义，重连到直播沿即可。
        if (player != null && player.getPlaybackState() == Player.STATE_IDLE
                && player.getMediaItemCount() > 0) {
            player.prepare();
            player.setPlayWhenReady(true);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // 页面不可见即停播并释放解码器/输出表面（2026-12-04：直播之后去播点播会出现
        // 「有声音没画面」——两个 Activity 先后抢同一组硬件解码实例，前一个不释放时，
        // 后一个的**视频**渲染器初始化会失败，而音频走另一路所以照常有声）。
        // 保留 playlist（不清 mediaItems），回来在 onStart 里 prepare 续播。
        if (player != null) player.stop();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopWatchAndRecord(); // 退出兜底结算(loadChannel 已结算时 watchSourceId 为空, 此处无副作用)
        // 退出直播页：看满 30 分钟就置「下次冷启动直接续播」，否则顺手清掉 ——
        // 否则「上次看满 30 分钟」的旧标记会被下次短暂点开直播继承（用户 2026-12-04 要求语义是
        // 「上一次播放是直播且看够久」）。VOD 侧 PlayerActivity 启动时会清这个标记。
        LiveResume.mark(this, liveSessionWatchMs >= LiveFavourites.WATCH_THRESHOLD_MS,
                System.currentTimeMillis());
        toastHandler.removeCallbacksAndMessages(null);
        iconHandler.removeCallbacksAndMessages(null);
        reconnectHandler.removeCallbacksAndMessages(null);
        overlayIdleHandler.removeCallbacksAndMessages(null); // 浮层自动收起计时随本页一起撤销
        menuKeyHandler.removeCallbacksAndMessages(null);     // MENU 长按计时
        osdHandler.removeCallbacksAndMessages(null);         // 角落 OSD 的自动隐藏计时
        if (catalogExecutor != null) {
            catalogExecutor.shutdownNow(); // 在途的目录请求随页销毁作废（回调里有 isFinishing 守卫）
            catalogExecutor = null;
        }
        if (player != null) {
            player.release();
            player = null;
        }
    }

    // ============================ 装配 ============================

    /**
     * 装配直播播放器 — 对照 PlayerActivity.initPlayer 的直播差异版:
     * ① 全程不过 SimpleCache(不建 CacheDataSource、不碰 PlayerActivity.sCache);
     * ② 不走去广告链路(不调 setPlaylistParserFactory, 不引 PlayerAdFilterHelper/
     *    M3u8FilterCore/PlayerSession)—— 2026-11-07 用户拍板;
     * ③ 清单/分片同一份 DefaultDataSource 工厂(无缓存链路可拆), 同一工厂当两参传
     *    HlsManifestSplitDataSourceFactory 沿用同一条 HLS 装配路径;
     * ④ 缓冲收窄 20s/60s(直播滑窗, 无需点播 30s/120s 的深缓冲)。
     */
    private void initPlayer() {
        OkHttpClient http = buildMediaHttp();
        mediaHttp = http;
        // 清单与分片共用同一工厂: OkHttp 上游包一层 DefaultDataSource(非 http(s) 协议
        // 由 DefaultDataSource 兜底, OkHttpDataSource 对其会抛 Malformed URL), 再同参传给
        // 拆分工厂 —— 无 SimpleCache 可绕, DATA_TYPE_MANIFEST 分流在此退化为直通。
        DataSource.Factory okHttp = new OkHttpDataSource.Factory(http)
                .setUserAgent(PlayerActivity.MEDIA_UA);
        DataSource.Factory dataSourceFactory = new DefaultDataSource.Factory(this, okHttp);
        // 咪咕：migu:// 虚拟地址在 loader 线程现签。签名本地算（方案 C：常量由服务器下发，
        // 上游改常量只改服务端、不必更 APK；本地签名零网络、无每频道请求）。非 migu 地址原样放行。
        miguResolver = new MiguResolver(this::fetchMiguPlayurl, new MiguResolver.OrgJsonParser(),
                this::followMiguPlaylist);
        MiguSignConfigLoader.fetchAsync(getIntent().getStringExtra(PlayerActivity.EXTRA_API_BASE),
                this::fetchMiguPlayurl);
        // token 预刷新（2026-12-04）：后台重签成功后，若正好是当前频道就静默换址 ——
        // 用户看不到失败提示，也不用等重签（token 失效后再签会有一次可见卡顿）。
        miguResolver.setTokenListener(pid -> runOnUiThreadSafe(() -> {
            if (isFinishing() || isDestroyed()) return;
            SourceInfo cur = currentSource();
            if (cur == null || currentChannelIndex < 0 || currentChannelIndex >= cur.urls.size()) return;
            String uri = cur.urls.get(currentChannelIndex);
            if (!MiguResolver.isMiguUri(uri) || !pid.equals(MiguResolver.pidOf(uri))) return;
            Log.i(TAG, "咪咕 token 已预刷新，静默换址: pid=" + pid);
            loadChannel(currentSourceIndex, currentChannelIndex, true);
        }));
        DataSource.Factory resolvedDs = JcMediaSourceFactory.wrapMigu(dataSourceFactory, miguResolver);
        HlsMediaSource.Factory hlsFactory = new HlsMediaSource.Factory(
                new HlsManifestSplitDataSourceFactory(resolvedDs, resolvedDs));
        hlsFactory.setAllowChunklessPreparation(true);
        // 终态拒绝（咪咕被拉黑 / 版权受限）不重试：真机实测默认策略会白等 18 秒才报错
        hlsFactory.setLoadErrorHandlingPolicy(new LiveLoadErrorPolicy());
        // FLV 阶段 0：按地址后缀分派 —— .flv/.ts/mp4 等容器直连走 Progressive（纯 OkHttp，
        // **不入缓存**：直播是无限流，写盘会无限增长）；m3u8/无后缀仍走 HLS（现状不变）。
        jcFactory = new JcMediaSourceFactory(hlsFactory, resolvedDs);
        jcFactory.setLoadErrorHandlingPolicy(new LiveLoadErrorPolicy());
        MediaSource.Factory msFactory = jcFactory;
        // 解码: 硬解吃不消时回退软解; 异步队列送解码(全机型强制开, 同点播)
        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(this)
                .setEnableDecoderFallback(true)
                .forceEnableMediaCodecAsynchronousQueueing();
        // 缓冲: 起播门槛 1.0s(M2 从 1.5s 下调), 卡顿后 2.5s 恢复; 稳态 20s / 上限 60s;
        // 留 30s 回看缓冲。参数集中在 LiveLoadControlPolicy（纯函数可测）。
        LiveLoadControlPolicy lc = LiveLoadControlPolicy.LIVE;
        LoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(lc.minBufferMs(), lc.maxBufferMs(),
                        lc.bufferForPlaybackMs(), lc.bufferForPlaybackAfterRebufferMs())
                .setPrioritizeTimeOverSizeThresholds(true)
                .setBackBuffer(lc.backBufferMs(), true)
                .build();
        player = new ExoPlayer.Builder(this, renderersFactory)
                .setMediaSourceFactory(msFactory)
                .setLoadControl(loadControl)
                .build();
        playerView.setPlayer(player);
        player.addListener(new Player.Listener() {

            @Override
            public void onPlaybackStateChanged(int state) {
                syncBufferSpinner();
                // BUFFERING / READY 都算「播放器已接手」→ 全屏加载层退场
                // （判据集中在本字段的闸门上；出错由 onPlayerError 收，见 LiveLoadingGate）
                if (loadingGate.onPlaybackState(state)) hideLoading();
                if (state == Player.STATE_READY) {
                    // 首帧可播 → 加载层已在上面按闸门收掉，这里不再重复
                    // 播放正常 → FLV 重连额度复位（一次抖动不该吃掉整场会话的额度）
                    flvReconnectGate.reset();
                    // 收掉上一个频道的失败提示：切到能播的台后还挂着「播放出错…」
                    // 会让人以为当前台也坏了（真机 2026-12-04 回报）。
                    dismissCenterToast();
                    // M2 埋点：切台「按键 → 首帧」耗时（优化效果靠它验证，不占日志量）
                    if (switching && switchTraceStartMs > 0L) {
                        long cost = SystemClock.elapsedRealtime() - switchTraceStartMs;
                        Log.d(TAG, "切台首帧 " + channelName(currentChannelIndex) + " " + cost + "ms");
                        switchTraceStartMs = 0L;
                    }
                    switching = false; // 装载完成, 清切台标记
                    // 有画面 = 这个源是好的：清零它的连续失败计数（否则几次抖动会累积成"误判整源不可用"）
                    sourceFailover.recordSuccess(currentSourceIndex);
                }
            }

            @Override
            public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                if (player == null) return;
                if (!playWhenReady) {
                    // 暂停: 中央暂停图标持久显示 + 弹出抽屉(不抢焦点, 暂停中不排自动隐藏)
                    if (player.getPlaybackState() == Player.STATE_READY) {
                        showCenterIconPersistent(R.drawable.ic_pause);
                    }
                } else {
                    showCenterIcon(R.drawable.ic_play, 600);
                }
            }

            /** 分辨率实时更新: 码率切换/切台后都会回调; 未就绪宽高为 0 → 隐藏. */
            @Override
            public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
                if (resolutionBadge == null) return;
                String label = PlayerQuality.resolutionLabel(videoSize.width, videoSize.height);
                if (label == null) {
                    currentResolution = "";
                } else {
                    resolutionBadge.setText(label);
                    currentResolution = label;
                }
                // 角标与 OSD 抢同一个位置，只由 syncResolutionBadge 统一裁决
                syncResolutionBadge();
                // 分辨率变了 → 正在显示的角落 OSD 跟着刷新，别让卡上挂着旧分辨率
                refreshOsd();
            }

            /**
             * liveChannelChange 的唯一发出点 —— 全部装载路(含首次装载: media3 1.4.1 对
             * 空表→非空表无条件派发 PLAYLIST_CHANGED, 2026-11-08 复核)都经过这里;
             * 按规格「不在别处重复」, 除此之外任何路径都不再发同一次装载的事件。
             *
             * <p>reason 必须过滤(2026-11-07 用户拍板评审修复): 只认 PLAYLIST_CHANGED ——
             * 全部装载路都经 loadChannel 的 setMediaItems → PLAYLIST_CHANGED; 流自然播完
             * (伪直播 ENDLIST / 源端正常停流)触发的 AUTO 前进是「静默换台」, 不发事件
             * (既非装载路也非用户切台), 只同步下标与 UI, 见 {@link #syncAutoTransition};
             * SEEK/REPEAT 当前无产生点(本类换源/换频道全走 setMediaItems, 无 seekTo* 切台,
             * 未设 repeat mode), 不发。
             */
            @Override
            public void onMediaItemTransition(MediaItem mediaItem, int reason) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                    emitLiveChannelChange();
                    return;
                }
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    syncAutoTransition();
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                // **出错必须先收全屏加载层**（2026-12-15 用户实测：一直 loading，然后报错 2000）。
                // 源不可用时永远走不到 BUFFERING/READY，不收的话黑屏被加载层一直盖着。
                if (loadingGate.onError()) hideLoading();
                // 出错后不该再有一个"没文字的转圈"留在屏幕中央（用户实测：先全屏 loading 消失、
                // 再出现一个没有文字的 loading 一直转）。缓冲圈只在 BUFFERING 有意义；
                // 自愈路径重新 prepare 会再进 BUFFERING，那时它会自己回来。
                hideBufferSpinner();
                // behind-live/reset 类 → seekToDefaultPosition+prepare 重定位滑窗边缘,
                // 不弹错; 防循环由 RecoveryGate 短窗限次(与 PlayerActivity 同款, 原样复用)。
                if (maybeRecoverBehindLive(error)) return;
                // 咪咕专属判定必须排在最前：版权受限若先落到 FLV 重连，会白等 7s 再提示，
                // 还会把重连额度烧掉（后面真抖动时就没得用了）。
                if (maybeReportMiguFailure(error)) return;
                // 咪咕地址过期（token 时效）→ 丢掉缓存重签重载；必须排在 FLV 重连之前：
                // 咪咕是 HLS，走不到 FLV 重连，但顺序上先给「重签」机会更符合因果。
                if (maybeRefreshMiguToken(error)) return;
                // FLV(渐进式)直播断流: 单条长连接，断了只能整条重开；限次 + 退避
                if (maybeReconnectFlv(error)) return;
                // HLS 解析失败但其实是 FLV（无后缀源）: 一次性降级为 Progressive
                if (maybeDowngradeToProgressive(error)) return;
                // 其余报错: center toast 即可, **不自动退出** —— 用户可切台自救。
                String currentUrl = "";
                try {
                    if (player != null && player.getCurrentMediaItem() != null
                            && player.getCurrentMediaItem().localConfiguration != null) {
                        currentUrl = String.valueOf(
                                player.getCurrentMediaItem().localConfiguration.uri);
                    }
                } catch (Exception ignore) {
                }
                // 用户话术优先（403/404/429/5xx 的处置完全不同），第二行保留错误码与地址：
                // 排障仍要它，但别让用户第一眼只看到「播放出错 2004」。
                int httpStatus = httpStatusOf(error);
                String friendly = PlaybackErrorHint.hintFor(error.errorCode, httpStatus, PlaybackErrorHint.NEXT_STEP_LIVE);
                // URL 必须经 ErrorDiag.safeUrl 脱敏再上屏(签名不印在屏幕上, 同点播口径)。
                String detail = ErrorDiag.safeUrl(currentUrl);
                if (friendly != null) {
                    Log.w(TAG, "直播播放失败 code=" + error.errorCode + " http=" + httpStatus
                            + " url=" + detail);
                    // 网络类失败也算一次「这个源可能不行」：连续 3 次（中间没有成功过）就自动换源。
                    // 单频道坏不会触发（成功即清零），整源宕机（Free-TV 实测主机连不上）会被接住。
                    if (offerFailoverToNextSource("当前直播源连续无法连接", false)) return;
                    showCenterToast(friendly + "\n" + detail, 6000);
                } else {
                    // 未覆盖的码：保留原诊断行，并补上状态码（截图即可定性）
                    if (offerFailoverToNextSource("当前直播源连续无法连接", false)) return;
                    String statusText = httpStatus > 0 ? (" HTTP " + httpStatus) : "";
                    showCenterToast("播放出错 " + error.errorCode + " ("
                            + error.getErrorCodeName() + ")" + statusText + "\n" + detail, 8000);
                }
            }
        });
    }

    /**
     * 播放侧共享 HTTP 客户端(清单与分片同一实例, 共享连接池): 壳层可注入自己的媒体客户端
     * (newBuilder 复用连接池/TLS 策略), 未注入则自建。超时口径同点播 buildMediaHttp:
     * connect/read/write 各 30s; callTimeout 0(不设整次请求总时限, 长分片不被掐断);
     * 连接失败重试 + 跟随 http/https 重定向(直播源 302 跳转常见)。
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
     * behind-live/reset 类报错自愈(逻辑同 PlayerActivity.maybeRecoverBehindLive):
     * 判定与限次都在 {@link PlayerLiveErrorPolicy}; 额度用尽走报错路径(可见性优先)。
     *
     * @return true = 已兜底(调用方短路, 不再走报错路径)
     */
    private boolean maybeRecoverBehindLive(PlaybackException error) {
        if (player == null) return false;
        if (!PlayerLiveErrorPolicy.isBehindLiveError(error.errorCode, error.getCause())) {
            return false;
        }
        if (!liveRecoveryGate.tryAcquire(SystemClock.elapsedRealtime())) {
            android.util.Log.w("LivePlayerActivity", "live recovery suppressed by loop guard");
            return false;
        }
        android.util.Log.w("LivePlayerActivity", "behind-live/reset -> seekToDefaultPosition+prepare");
        player.seekToDefaultPosition();
        player.prepare();
        return true;
    }

    // ============================ 载荷解析 / 适配器 ============================

    // ============================ 装载 ============================

    /** 当前源(下标越界/无源时返回 null)。 */
    private SourceInfo currentSource() {
        if (currentSourceIndex < 0 || currentSourceIndex >= sources.size()) return null;
        return sources.get(currentSourceIndex);
    }

    /**
     * 装载一个频道: 该源 urls → List&lt;MediaItem&gt;, 从 channelIndex 起播。
     *
     * <p>换源: 调用方先更新 currentSourceIndex 并用
     * {@link LiveKeyPolicy#channelIndexForNewSource} 钳制频道下标;
     * 换频道: 调用方用 {@link LiveKeyPolicy#stepChannel} 步进(单步不回绕, 成环由边界闸门负责)。本方法只同步
     * 状态字段并驱动播放器(setMediaItems/prepare/setPlayWhenReady(true))。
     *
     * <p>liveChannelChange 全部由 onMediaItemTransition(PLAYLIST_CHANGED) 发, 本方法不补发。
     * 前版曾以「setMediaItems 首装不触发 transition」为由补发, 但该前提经 media3 1.4.1
     * 字节码复核不成立: ExoPlayerImpl.evaluateMediaItemTransitionReason 对
     * 空表→非空表无条件返回 PLAYLIST_CHANGED(首装旧 timeline 是 Timeline.EMPTY),
     * setMediaItems 调用内同步派发 → 补发导致首装恰好双发(2026-11-08 复审修复)。
     * 首装派发时本方法已先写好 currentSourceIndex/currentChannelIndex, 事件载荷正确。
     */
    private void loadChannel(int sourceIndex, int channelIndex) {
        loadChannel(sourceIndex, channelIndex, false);
    }

    /**
     * @param silent true = 静默重载（token 预刷新换址）：不结算/重启观看计时、不弹频道 OSD、
     *               不打断「连续观看 ≥30 分钟」的累计。语义上仍是同一个频道在播。
     */
    private void loadChannel(int sourceIndex, int channelIndex, boolean silent) {
        if (player == null || sourceIndex < 0 || sourceIndex >= sources.size()) return;
        SourceInfo src = sources.get(sourceIndex);
        if (channelIndex < 0 || channelIndex >= src.urls.size()) return;
        if (!silent) stopWatchAndRecord(); // 结算离开频道的连续观看时长(≥30min 才计入最近观看)
        List<MediaItem> items = cachedPlaylist(sourceIndex);
        if (items.isEmpty()) return;

        // M2: 同源/表未变/换频道 ⇒ 走 seek 快路径，不重建 timeline。
        LivePlaylistSwitcher.Mode mode = LivePlaylistSwitcher.decide(
                loadedSourceIndex, sourceIndex,
                player.getMediaItemCount(), src.urls.size(),
                player.getCurrentMediaItemIndex(), channelIndex);

        currentSourceIndex = sourceIndex;
        currentChannelIndex = channelIndex;
        // 静默重载（token 预刷新换址）不算「进入新频道」：不重启计时，否则「连续观看 ≥30 分钟」
        // 会被每 20 多分钟一次的换址清零，最近观看永远记不上。
        if (!silent) startWatch();
        switching = true;
        switchTraceStartMs = SystemClock.elapsedRealtime();

        if (mode == LivePlaylistSwitcher.Mode.SEEK_ONLY) {
            player.seekToDefaultPosition(channelIndex);
            if (player.getPlaybackState() == Player.STATE_IDLE) player.prepare();
            player.setPlayWhenReady(true);
            // seek 不产生 PLAYLIST_CHANGED，手动补发：否则壳层「上次观看」会停在旧频道
            // (PL2-1 契约：liveChannelChange 每条装载路恰好一次)。
            emitLiveChannelChange();
        } else {
            player.setMediaItems(items, channelIndex, 0);
            player.prepare();
            player.setPlayWhenReady(true);
            // PLAYLIST_CHANGED 由 Player.Listener 统一发事件；此处只需记 playlist 归属
            loadedSourceIndex = sourceIndex;
        }
        // 频道反馈统一在本方法出口发 —— 用户 2026-12-03 反馈「遥控切台不出频道名浮窗」：
        // 之前只有换源/点行两条路补了 OSD，而 ↑↓/←→ 切台走的 SEEK_ONLY 快路径不产生
        // PLAYLIST_CHANGED、也没有 OSD，等于遥控切台全程无反馈。
        if (!silent) showChannelOsd(channelIndex + 1, channelName(channelIndex));
    }

    /**
     * 取该源的 MediaItem 整表（懒构建并缓存）。源表在会话内不变（intent 解析一次），
     * 故缓存无需失效；文档句很轻（URI + 元数据），整源缓存内存可控。
     */
    private List<MediaItem> cachedPlaylist(int sourceIndex) {
        while (playlistCache.size() <= sourceIndex) playlistCache.add(null);
        List<MediaItem> cached = playlistCache.get(sourceIndex);
        if (cached == null) {
            SourceInfo src = sources.get(sourceIndex);
            cached = new ArrayList<>(src.urls.size());
            for (String url : src.urls) cached.add(MediaItem.fromUri(url));
            playlistCache.set(sourceIndex, cached);
        }
        return cached;
    }

    /**
     * AUTO 前进(当前频道流自然播完, 播放列表默认 REPEAT_MODE_OFF 下 ExoPlayer 自动切到
     * 下一媒体项)的状态同步 —— 播放列表是整源频道表(本方法上文的 loadChannel), AUTO 前进
     * 即实际播放的频道变了, 但 currentChannelIndex 只在 loadChannel/switchSource 更新,
     * 不同步则: ①此后 stepChannelBy 按过期下标步进(↓ 重载已在播频道、↑ 回到被跳过的频道);
     * ②抽屉高亮停在旧频道; ③OSD 不出, 换台完全无感知。这里把下标对齐到播放器实际位置并
     * 刷新抽屉高亮 + OSD。事件**不发**(2026-11-07 用户拍板评审修复, 见 onMediaItemTransition
     * 注释): AUTO 非装载路也非用户切台, 壳层 LiveLastViewed 保留用户最后一次主动选台,
     * 下次起播回到该频道, 不把无人值守的停流切台写进「上次观看」。
     */
    private void syncAutoTransition() {
        if (player == null) return;
        int idx = player.getCurrentMediaItemIndex();
        SourceInfo src = currentSource();
        if (src == null || idx < 0 || idx >= src.urls.size() || idx == currentChannelIndex) {
            return; // 下标越界/原地: 不动状态(收尾 item 播完走 STATE_ENDED, 不经过这里)
        }
        currentChannelIndex = idx;
        showChannelOsd(idx + 1, channelName(idx));
    }

    /**
     * 切台步进(↑↓ / 频道键 / 媒体键): {@link LiveKeyPolicy#stepChannel} 单步不回绕;
     * 撞边界时第一下只提示, 同方向 2.5s 内再按一下才环到另一端（{@link LiveKeyPolicy.BoundaryWrap}）。
     * 每次切台: loadChannel + OSD(「源名 · 频道名」2s) + showDrawer(false)(不抢焦点)。
     */
    private void stepChannelBy(int delta) {
        SourceInfo src = currentSource();
        if (src == null) return;
        int size = src.urls.size();
        int target = LiveKeyPolicy.stepChannel(currentChannelIndex, delta, size);
        if (target == currentChannelIndex) {
            // 到头/到尾：第一下只提示（否则像按键失灵），同方向紧接再按一下才环到另一端。
            // 2026-12-04 用户要求「形成环」，同时要求提示写清楚「再按一次」的后果，
            // 否则用户不知道第二下会跳走（旧文案只说「已经是最后一个」）。
            boolean wrap = size > 1
                    && boundaryWrap.wrapOnSecondPress(delta, SystemClock.elapsedRealtime());
            if (wrap) {
                int wrapped = delta > 0 ? 0 : size - 1;
                loadChannel(currentSourceIndex, wrapped);
                syncOverlayHighlight();
                showLiveHint(delta > 0 ? "已回到第一个频道" : "已回到最后一个频道", 1500);
            } else {
                showLiveHint(delta > 0
                        ? "已经是最后一个频道了 · 再按一次回到第一个"
                        : "已经是第一个频道了 · 再按一次回到最后一个", 2000);
            }
            return;
        }
        boundaryWrap.clear();
        loadChannel(currentSourceIndex, target);
        // zap 拍板要求抽屉自动弹出 —— 弹出的就是频道列表, 高亮必须跟着走到新频道
        // (2026-11-08 复审修复: 此前只有 OSD 换了名, 抽屉 ▶ 还停在上一个频道)。
        // (2026-11-08 复审修复: 此前只有 OSD 换了名, 高亮还停在旧频道)。
        syncOverlayHighlight();
    }

    /**
     * 换源(←→ 双击放行 / 抽屉 chip 点击): 更新 currentSourceIndex, 频道下标用
     * {@link LiveKeyPolicy#channelIndexForNewSource}(当前频道下标, 新源频道数)钳制保留;
     * 刷新两个列表( chip 只需刷新高亮, 频道表整体替换 ), OSD, 抽屉按调用方意图开/保持。
     *
     * @param keepDrawerOpen true = 抽屉保持开(chip 点击路径); false = 收成无焦点态
     *                       (←→ 双击路径 showDrawer(false), 不抢焦点)
     */
    private void switchSource(int targetIndex, boolean keepDrawerOpen) {
        if (targetIndex < 0 || targetIndex >= sources.size()
                || targetIndex == currentSourceIndex) {
            return; // 越界/原地: 无动作(源不回绕, 与切台到头停住同口径)
        }
        SourceInfo target = sources.get(targetIndex);
        if (target.urls.isEmpty()) {
            // 空源(无频道)不切入, 免得黑屏；但必须有反馈 —— 咪咕源因上游不可用就是空表，
            // 原先这里静默 return，用户点一下没反应，只能当成功能坏了（2026-12-03 反馈）。
            showLiveHint(target.name + " 暂无可用频道", 2000);
            return;
        }
        currentChannelIndex = LiveKeyPolicy.channelIndexForNewSource(
                currentChannelIndex, target.urls.size());
        loadChannel(targetIndex, currentChannelIndex); // 内部出口负责 OSD
        syncOverlayHighlight();
    }

    /** 抽屉频道行点击切频道: 下标即 titles 下标(点击路径不步进, 越界/原地静默忽略)。 */
    private void switchChannelByClick(int channelIndex) {
        SourceInfo src = currentSource();
        if (src == null || channelIndex < 0 || channelIndex >= src.urls.size()
                || channelIndex == currentChannelIndex) {
            return;
        }
        loadChannel(currentSourceIndex, channelIndex); // 内部出口负责 OSD
        syncOverlayHighlight();
    }

    // ============================ 按键 ============================

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        // 任一按键（含长按 repeat）都是「有操作」：把浮层的无操作自动收起计时往后推。
        // 放在 repeat 过滤**之前**：按住 ↓ 滚列表只看得到 repeat 事件，
        // 若只在首按重置，长按超过5s 会被当成「无操作」把浮层关掉。
        if (event.getAction() == KeyEvent.ACTION_DOWN) touchOverlayIdleTimer();
        // BACK 必须全权处理: DOWN 走逻辑, UP/repeat 一并吞掉(同原口径, 防系统再触发一次,
        // 双击 2s 确认不被击穿)。
        if (code == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                return handleBack();
            }
            return true;
        }
        // MENU/INFO 在浮层态自己处理按压时长：短按切收藏、长按「只看收藏」。
        // 理由同 BACK —— 必须在 repeat 过滤之前接管，否则长按的 repeat 会被放行。
        if ((code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_INFO)
                && overlayController != null
                && overlayController.uiState().state() == LiveUiState.State.OVERLAY) {
            return handleOverlayMenuKey(event);
        }
        // 全量键控只认首按 ACTION_DOWN(getRepeatCount()==0); repeat 放行 super
        // (长按 ←/→ 的 repeat 会击穿 700ms 双击窗口, 长按 ↑/↓ 每个 repeat 都整流重载)。
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() > 0) {
            return super.dispatchKeyEvent(event);
        }
        // 画面态/浮层态两态路由: 浮层态 ↑↓ 不在此处理, 交 super 让当前列 RecyclerView 焦点导航
        LiveKeyRouter.Action action = LiveKeyRouter.route(
                toRouterState(overlayController.uiState().state()),
                toRouterColumn(overlayController.uiState().currentColumn()), code);
        switch (action) {
            case ZAP_PREV: stepChannelBy(-1); return true;
            case ZAP_NEXT: stepChannelBy(+1); return true;
            // 换源已不再占用方向键（2026-12-03 定稿）：画面态 ←→ 与 ↑↓ 同样是切台，
            // 换源只能进浮层在「源」列按 OK。
            case OPEN_OVERLAY: openOverlay(); return true;
            case MOVE_COLUMN_LEFT: moveColumn(false); return true;
            case MOVE_COLUMN_RIGHT: moveColumn(true); return true;
            case OK_ACTIVATE: activateCurrentColumn(); return true;
            case COLLECT_TOGGLE: toggleCollectCurrent(); return true;
            case PLAY_PAUSE: togglePlayPause(); return true;
            case CLOSE: closeOverlay(); return true;
            case EXIT: return handleBack();
            default: return super.dispatchKeyEvent(event); // ↑↓ 等浮层态交给 RecyclerView
        }
    }

    /**
     * 浮层态 MENU/INFO：DOWN 起计时，UP 决定短按还是长按。
     *
     * <p>短按必须等到 UP 才知道「按得够不够久」，所以切收藏比遥控器其它键晚约 100ms ——
     * 这是同时支持短按/长按的必然代价（与系统长按的观感一致）。
     */
    private boolean handleOverlayMenuKey(KeyEvent event) {
        switch (event.getAction()) {
            case KeyEvent.ACTION_DOWN:
                if (event.getRepeatCount() == 0) {
                    menuLongFired = false;
                    menuKeyHandler.removeCallbacks(menuLongPress);
                    menuKeyHandler.postDelayed(menuLongPress, MENU_LONG_PRESS_MS);
                }
                return true; // repeat 一并吞掉：长按期间不重复触发
            case KeyEvent.ACTION_UP:
                menuKeyHandler.removeCallbacks(menuLongPress);
                if (!menuLongFired) {
                    // 短按：仅频道列切收藏（与 LiveKeyRouter 的口径一致）
                    if (overlayController.uiState().currentColumn()
                            == LiveUiState.Column.CHANNELS) {
                        toggleCollectCurrent();
                    }
                }
                menuLongFired = false;
                return true;
            default:
                return true;
        }
    }

    /** LiveUiState.Column → LiveKeyRouter.Column 映射(两枚举同构)。 */
    private static LiveKeyRouter.Column toRouterColumn(LiveUiState.Column c) {
        switch (c) {
            case SRC: return LiveKeyRouter.Column.SRC;
            case GUIDE: return LiveKeyRouter.Column.GUIDE;
            default: return LiveKeyRouter.Column.CHANNELS;
        }
    }

    /** LiveUiState.State → LiveKeyRouter.State 映射(两枚举同构)。 */
    private static LiveKeyRouter.State toRouterState(LiveUiState.State s) {
        return s == LiveUiState.State.OVERLAY ? LiveKeyRouter.State.OVERLAY
                : LiveKeyRouter.State.PLAYING;
    }

    /**
     * 系统手势/导航栏返回兜底(同 PlayerActivity.onBackPressed 的同款缺口, 2026-11-07
     * 用户拍板评审修复): 与遥控器 BACK 走同一个 handleBack(收抽屉 → 双击 2s 确认退出),
     * 不调 super —— 默认直接 finish() 会绕过二次确认。正常路径已被 onCreate 注册的
     * OnBackPressedCallback 接管(此后本覆写不会再被 dispatcher 走到), 这里只兜
     * callback 缺位/直调的残口; handleBack 恒返回 true, 无需再落 super。
     */
    @Override
    @android.annotation.SuppressLint("MissingSuperCall")
    public void onBackPressed() {
        handleBack();
    }

    /**
     * BACK 统一处理(DOWN 才进来): 浮层**可见** → 关浮层(内含清焦点);
     * 否则双击 2s 确认退出(文案沿用点播「再按一次返回退出播放」)。
     * 按浮层可见性而非焦点判定: 与 MENU/INFO 的开关口径一致, 避免「想关浮层反而退出」。
     * 关浮层后归零双击计时, 退出确认从头算。遥控 BACK(dispatchKeyEvent)与系统
     * 手势/导航栏返回(OnBackPressedCallback / 本覆写)三路共此一逻辑。
     */
    private boolean handleBack() {
        if (overlayController != null && overlayController.isOpen()) {
            closeOverlay();
            lastBackAt = 0L;
            return true;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackAt < BACK_CONFIRM_MS) {
            lastBackAt = 0L;
            finish();
        } else {
            lastBackAt = now;
            showCenterToast("再按一次返回退出播放", 1800);
        }
        return true;
    }

    /**
     * 触屏手势（平板/触屏盒子用；遥控器路径完全不变）：
     *
     * <ul>
     *   <li>单击画面：浮层关 → 开；浮层开 → 关（开浮层时右侧画面已被浮层根拦住，
     *       实际由 {@link #installOverlayDismiss} 负责关）。</li>
     *   <li>上下滑：切台（上滑下一个、下滑上一个，与 ↑↓ 同口径）；
     *       左右滑不切源（用户明确要求不做）。</li>
     * </ul>
     *
     * <p>用 GestureDetector 而不是自算阈值：它的 tap / fling 判定互斥，
     * 不会出现「滑动完又当成一次单击把浮层关了」的误触。
     */
    private void installTouchGestures(View target) {
        final int swipeMinPx = (int) (SWIPE_MIN_DP * getResources().getDisplayMetrics().density);
        final GestureDetector detector = new GestureDetector(this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(@NonNull MotionEvent e) {
                        return true; // 不接住 DOWN 的话后面收不到 tap/fling
                    }

                    @Override public boolean onSingleTapUp(@NonNull MotionEvent e) {
                        if (overlayController != null && overlayController.isOpen()) {
                            closeOverlay();
                        } else {
                            openOverlay();
                        }
                        return true;
                    }

                    @Override public boolean onFling(MotionEvent e1, MotionEvent e2,
                                                     float velocityX, float velocityY) {
                        if (e1 == null || e2 == null) return false;
                        // 浮层开着时不切台：手势留给列表滚动
                        if (overlayController != null && overlayController.isOpen()) return false;
                        float dy = e2.getY() - e1.getY();
                        float dx = e2.getX() - e1.getX();
                        // 只认竖直方向（左右滑明确不做）
                        if (Math.abs(dy) <= Math.abs(dx)) return false;
                        if (Math.abs(dy) < swipeMinPx) return false;
                        stepChannelBy(dy < 0 ? +1 : -1);
                        return true;
                    }
                });
        target.setOnTouchListener((v, event) -> detector.onTouchEvent(event));
    }

    /** 浮层空白处（右侧画面、列间缝）点一下 → 收起浮层。 */
    private void installOverlayDismiss() {
        View overlay = findViewById(R.id.live_overlay);
        if (overlay != null) overlay.setOnClickListener(v -> closeOverlay());
    }

    /**
     * 浮层内左右滑 → 切当前列（与遥控 ←→ 同口径）。
     *
     * <p>列表是纵向 RecyclerView，它会把整串事件吃在下层，所以手势要挂在两处：
     * 列头/间隙靠 columns_row 的 OnTouchListener，列表本体靠 addOnItemTouchListener
     * （只喂给 detector、不拦截，列表照常滚动与点击）。
     */
    private void installOverlayColumnSwipe() {
        final int minPx = (int) (SWIPE_MIN_DP * getResources().getDisplayMetrics().density);
        final GestureDetector detector = new GestureDetector(this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(@NonNull MotionEvent e) {
                        return true;
                    }

                    @Override public boolean onFling(MotionEvent e1, MotionEvent e2,
                                                     float velocityX, float velocityY) {
                        if (e1 == null || e2 == null) return false;
                        float dx = e2.getX() - e1.getX();
                        float dy = e2.getY() - e1.getY();
                        // 纵向滑动留给列表自己滚
                        if (Math.abs(dx) <= Math.abs(dy)) return false;
                        if (Math.abs(dx) < minPx) return false;
                        moveColumn(dx < 0); // 左滑 = 看右边的列
                        return true;
                    }
                });

        View row = findViewById(R.id.columns_row);
        if (row != null) row.setOnTouchListener((v, e) -> detector.onTouchEvent(e));

        int[] ids = { R.id.column_src, R.id.column_channels, R.id.column_guide };
        for (int id : ids) {
            final View column = findViewById(id);
            if (!(column instanceof androidx.recyclerview.widget.RecyclerView)) continue;
            ((androidx.recyclerview.widget.RecyclerView) column)
                    .addOnItemTouchListener(new androidx.recyclerview.widget.RecyclerView.SimpleOnItemTouchListener() {
                        @Override public boolean onInterceptTouchEvent(
                                @NonNull androidx.recyclerview.widget.RecyclerView rv,
                                @NonNull MotionEvent e) {
                            detector.onTouchEvent(e);
                            return false; // 不拦：列表滚动/行点击照旧
                        }
                    });
        }
    }

    /** 播/暂切换。 */
    private void togglePlayPause() {
        if (player == null) return;
        if (player.getPlayWhenReady()) {
            player.pause();
        } else {
            player.play();
        }
    }

    // ============================ 三列浮层（委托控制器） ============================

    /** 打开浮层（控制器内部：恒为常态——焦点在频道列、源列窄条，不记忆上次所在列）。 */
    private void openOverlay() {
        overlayController.open();
        // 浮层态右上角常驻频道卡：复用同一个 channel_osd，打开即刷新一次
        // （它和分辨率角标同位置，刷新后 syncResolutionBadge 会把角标让开）
        refreshOsd();
        touchOverlayIdleTimer();
    }

    /** 关闭浮层；落一次记忆。 */
    private void closeOverlay() {
        overlayIdleHandler.removeCallbacksAndMessages(null);
        overlayController.close();
        // 浮层收了 → 角落 OSD 跟着收（回到只显示分辨率角标的画面态）
        if (channelOsd != null) {
            osdHandler.removeCallbacksAndMessages(null);
            channelOsd.setVisibility(View.GONE);
            syncBufferSpinner();
        }
        syncResolutionBadge(); // 把分辨率角标还回来
        saveLastChannel();
    }

    /**
     * 浮层无操作自动收起：任何一次按键/触摸都算「有操作」，把 5s 计时往后推一次。
     *
     * <p>只在浮层打开时挂计时（关着时什么也不做）：打开后 5s 内没人动就自动关，
     * 免得上一次开的浮层一直压在画面上。
     */
    private void touchOverlayIdleTimer() {
        overlayIdleHandler.removeCallbacks(overlayIdleClose);
        if (overlayController != null && overlayController.isOpen()) {
            overlayIdleHandler.postDelayed(overlayIdleClose, OVERLAY_IDLE_TIMEOUT_MS);
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        // 触屏操作也算「有操作」：滑动列表、点行、点空白都要把自动收起计时推后。
        // MOVE 也要算：手指按住慢慢拖一个长列表时只有 DOWN 一次，若只看 DOWN，
        // 拖过 5s 就会被当成「无操作」把浮层抽走（2026-12-03 自查）。
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            touchOverlayIdleTimer();
        }
        return super.dispatchTouchEvent(ev);
    }

    /**
     * 需要用户看见的短提示：浮层开着时落到浮层左下角提示位（中央 toast 会被 720dp 的
     * 浮层本体遮住），浮层关着时仍用中央 toast。
     */
    private void showLiveHint(String msg, long durationMs) {
        if (overlayController != null && overlayController.isOpen()) {
            overlayController.flashHint(msg);
        } else {
            showCenterToast(msg, durationMs);
        }
    }

    /** ←→ 横移当前列（不回绕，到头停住）。 */
    private void moveColumn(boolean right) {
        overlayController.moveColumn(right);
    }

    /** OK 执行当前列动作。 */
    private void activateCurrentColumn() {
        overlayController.activate();
    }

    /** 频道列聚焦行切换收藏（MENU/INFO）。 */
    private void toggleCollectCurrent() {
        overlayController.toggleCollect();
    }

    /** 切台/换源后同步浮层数据/高亮（控制器内部判断浮层是否打开）+ 落记忆。 */
    private void syncOverlayHighlight() {
        SourceInfo src = currentSource();
        if (src != null) {
            overlayController.onChannelChanged(src.id, src.titles, src.groups,
                    src.tvgIds, src.tvgNames, currentSourceIndex,
                    currentChannelIndex);
        }
        saveLastChannel();
    }

    // ---- 观看时长计时（最近观看：连续 ≥30min 才计入）----

    private void startWatch() {
        watchStartMs = System.currentTimeMillis();
        SourceInfo src = currentSource();
        if (src != null) { watchSourceId = src.id; watchChannelIndex = currentChannelIndex; }
    }

    private void stopWatchAndRecord() {
        if (watchSourceId == null) return;
        long dur = System.currentTimeMillis() - watchStartMs;
        liveSessionWatchMs += Math.max(0L, dur); // 跨频道累加：续播只看「这次看了多久」
        if (dur >= LiveFavourites.WATCH_THRESHOLD_MS) {
            overlayController.recordWatch(watchSourceId, watchChannelIndex, dur);
        }
        watchSourceId = null;
    }

    // ---- 记忆与恢复 ----

    private void saveLastChannel() {
        if (livePrefs == null) return;
        SourceInfo src = currentSource();
        LiveLastChannel.save(livePrefs, src != null ? src.id : "", currentChannelIndex);
    }

    /** LiveKeyRouter.Column → LiveUiState.Column 映射（两枚举同构）。 */
    private static LiveUiState.Column toLiveColumn(LiveKeyRouter.Column c) {
        switch (c) {
            case SRC: return LiveUiState.Column.SRC;
            case GUIDE: return LiveUiState.Column.GUIDE;
            default: return LiveUiState.Column.CHANNELS;
        }
    }

    // ============================ OSD / 中央反馈 ============================

    /**
     * 咪咕 playurl 请求（v1 签名接口，在 loader 线程同步执行）。
     * <p>android 头是**必需**的：{@code AppVersion / TerminalId / X-UP-CLIENT-CHANNEL-ID /
     * ClientId}，缺一个、或值不对，v1 接口回 {@code 401 节目异常} 或只给 540P。
     * <p><b>不要带 {@code appCode}</b>（2026-12-17 实测）：带上
     * {@code appCode=miguvideo_default_android} 会被上游判黑名单，回
     * {@code 401 BLACK_APP_OR_TERMINAL}；去掉该头即恢复（720P 仍可拿）。
     */
    private String fetchMiguPlayurl(String url) throws java.io.IOException {
        okhttp3.Request req = new okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", PlayerActivity.MEDIA_UA)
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

    /**
     * 跟随 302 取最终地址（{@link MiguResolver.RedirectResolver} 的生产实现）。
     *
     * <p>主清单会跳到另一台 CDN（路径不变、主机/端口变），子清单又是相对地址；
     * 不取跳转后的地址，播放器会把子清单解析到旧主机上 → 661。
     */
    private String followMiguPlaylist(String url) throws java.io.IOException {
        okhttp3.Request req = new okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", PlayerActivity.MEDIA_UA)
                .build();
        OkHttpClient client = mediaHttp != null ? mediaHttp : buildMediaHttp();
        try (okhttp3.Response resp = client.newCall(req).execute()) {
            if (!resp.isSuccessful()) {
                throw new java.io.IOException("咪咕播放列表 HTTP " + resp.code());
            }
            okhttp3.ResponseBody body = resp.body();
            if (body != null) body.close();
            // resp.request() 是 OkHttp 跟随重定向后的**最终**请求，其 URL 即最终地址
            return resp.request().url().toString();
        }
    }

    /**
     * 咪咕地址过期 → 重签重载（同一频道 60s 内只做一次）。
     *
     * <p>为什么需要：playurl 给的地址带时效 token，而 HLS 直播会**一直重拉同一张播放列表**；
     * token 过期后表现为清单/分片 4xx（上游 661），播放器自己重试同一个 URL 永远不会成功。
     * 这里把解析缓存丢掉、重新走一遍 playurl（含 720P→540P 回落），再重载当前频道。
     *
     * <p>只在「像是过期/不可用」的错误上触发：HTTP 状态不对、内容类型不对、IO 类。
     * 纯解码错误不重签（重签也不会有用），交给外层报错。
     */
    private boolean maybeRefreshMiguToken(PlaybackException error) {
        String uri = currentMediaUri();
        if (!MiguResolver.isMiguUri(uri) || miguResolver == null) return false;
        boolean stale = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                || error.errorCode == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE
                || error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
                || error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                || error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND;
        // 2026-12-15：解析阶段的失败（NETWORK / SIGN_INVALID / UNKNOWN）也该给一次重签机会 ——
        // 它们同样是"地址不可用"，只是发生在取地址而不是取分片的时候。
        if (!stale) stale = hasResolveFailure(error);
        if (!stale) return false;
        String pid = MiguResolver.pidOf(uri);
        if (pid.isEmpty()) return false;
        long now = SystemClock.elapsedRealtime();
        Long last = miguRefreshAtMs.get(pid);
        if (last != null && now - last < MIGU_REFRESH_MIN_INTERVAL_MS) return false;
        miguRefreshAtMs.put(pid, now);
        miguResolver.clear(); // 丢掉 60s 缓存里那条已经失效的地址
        Log.w(TAG, "咪咕地址疑似过期，重签重载: pid=" + pid);
        showCenterToast("正在刷新播放地址…", 1500);
        loadChannel(currentSourceIndex, currentChannelIndex);
        return true;
    }

    /**
     * 异常链里是否有「可以靠重签解决」的咪咕解析失败。
     *
     * <p>和 {@link #maybeReportMiguFailure} 的分工：那里判定**频道级事实**（受限/被拉黑，重试无意义），
     * 这里判定**地址级事实**（网络抖动、签名失效，值得重签一次）。
     */
    private static boolean hasResolveFailure(PlaybackException error) {
        for (Throwable t = error.getCause(); t != null; t = t.getCause()) {
            if (t instanceof MiguResolver.ResolveException) {
                MiguResolver.FailureKind kind = ((MiguResolver.ResolveException) t).kind;
                return kind == MiguResolver.FailureKind.NETWORK
                        || kind == MiguResolver.FailureKind.SIGN_INVALID
                        || kind == MiguResolver.FailureKind.UNKNOWN;
            }
        }
        return false;
    }

    /**
     * 从异常链里捞 HTTP 状态码（没拿到返回 0）。
     *
     * <p>必须判子类：父类 {@code HttpDataSourceException} 只有 dataSpec/type，
     * 状态码在 {@code InvalidResponseCodeException.responseCode} 上（已核对 media3 1.4.1）。
     */
    private static int httpStatusOf(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof HttpDataSource.InvalidResponseCodeException) {
                return ((HttpDataSource.InvalidResponseCodeException) t).responseCode;
            }
        }
        return 0;
    }

    /**
     * 咪咕解析失败分类：版权/地域受限、上游要求升级客户端，都是**频道级**事实，
     * 重试无意义，也不该记成源失败（否则一个受限频道会把整源拖进阶梯停用）。
     *
     * <p>2026-12-15 新增 {@code UPGRADE_REQUIRED}：线上实测咪咕对本站模拟的客户端版本
     * 返回 `code=413 / rid=WUDALIANSAI_FUFEI_VERSION_UPGRADE /「当前版本不支持播放该内容，
     * 请升级最新版本」`。此前它被当成"签名失效"反复重签（每次 7s 超时 ×4），
     * 用户看到的就是「一直转圈，几十秒后报 2000」。现在一次就给出确定结论。
     */
    private boolean maybeReportMiguFailure(PlaybackException error) {
        for (Throwable t = error.getCause(); t != null; t = t.getCause()) {
            if (t instanceof MiguResolver.ResolveException) {
                MiguResolver.FailureKind kind = ((MiguResolver.ResolveException) t).kind;
                if (kind == MiguResolver.FailureKind.RESTRICTED) {
                    showCenterToast("该频道暂不可用（版权限制）", 4000);
                    return true;
                }
                if (kind == MiguResolver.FailureKind.UPGRADE_REQUIRED
                        || kind == MiguResolver.FailureKind.APP_UPGRADE_REQUIRED
                        || kind == MiguResolver.FailureKind.RESTRICTED) {
                    // 不自动切台：用户可能就想看这个台，贸然跳走更像"乱跳"。
                    // 但必须把人话给到，并且**立刻收掉缓冲圈**，避免一直转。
                    hideBufferSpinner();
                    final boolean needAppUpgrade = kind == MiguResolver.FailureKind.APP_UPGRADE_REQUIRED;
                    // 但这两种是**源级**事实（版权受限 / 客户端被拉黑 / 签名算法版本超限）：
                    // 同源其它频道一样会失败，所以按用户要求直接换到另一个直播源（门槛见 LiveSourceFailover）。
                    if (!offerFailoverToNextSource(needAppUpgrade
                            ? "咪咕签名需升级 App 才可用"
                            : (kind == MiguResolver.FailureKind.UPGRADE_REQUIRED
                                ? "咪咕频道暂不可用（上游已停用本客户端的旧版本）"
                                : "该频道暂不可用（版权限制）"), true)) {
                        showCenterToast(needAppUpgrade
                                ? "咪咕签名需升级 App 才可用（算法结构版本已超出当前客户端支持范围）"
                                : (kind == MiguResolver.FailureKind.UPGRADE_REQUIRED
                                    ? "咪咕频道暂不可用（上游已停用本客户端的旧版本）；可换个频道或换直播源"
                                    : "该频道暂不可用（版权限制）；可换个频道或换直播源"), 6000);
                    }
                    Log.w(TAG, "咪咕拒绝本客户端（源级终态）: " + t.getMessage());
                    return true;
                }
                // 2026-12-15：其余类别也必须有人话。原来只认上面两种，
                // NETWORK / SIGN_INVALID / UNKNOWN 都落到外层的"÷2000 裸错误码"，
                // 用户完全不知道是签名、网络还是地址不对。
                // 这里给出分类结论；**不返回 true**，把决定权交回上层（重签/重连/报错）。
                if (kind == MiguResolver.FailureKind.NETWORK) {
                    Log.w(TAG, "咪咕取流网络失败: " + t.getMessage());
                    showCenterToast("咪咕取流失败（网络），正在重试…", 2500);
                } else if (kind == MiguResolver.FailureKind.SIGN_INVALID) {
                    Log.w(TAG, "咪咕签名失效: " + t.getMessage());
                    showCenterToast("咪咕播放地址失效，正在重新获取…", 2500);
                } else {
                    Log.w(TAG, "咪咕解析失败(UNKNOWN): " + t.getMessage());
                    showCenterToast("咪咕频道解析失败；可换个频道或换直播源", 4000);
                }
            }
        }
        return false;
    }

    /**
     * 记录一次**源级**失败；够了就**弹窗问用户**要不要换到下一个源（2026-12-15 用户定案）。
     *
     * <p>**不自动切**：用户明确要求"不自动切了，弹窗提示确认吧"。自动切走会打断
     * 用户可能的其它意图（他就想看这个台、会自己按 ← 换源），弹窗把决定权交回给遥控器。
     *
     * <p>门槛仍由 {@link LiveSourceFailover} 决定：终态拒绝（版权受限/客户端被拉黑）
     * 1 次即问；网络类连续 3 次（中间没成功过）才问。避免"单频道坏一次就弹窗打扰"。
     *
     * @param reason   失败原因（弹窗正文）
     * @param terminal true = 源级终态拒绝
     * @return true = 已经弹了弹窗（调用方不必再弹"不可用"的 toast）
     */
    private boolean offerFailoverToNextSource(String reason, boolean terminal) {
        boolean dead = sourceFailover.recordFailure(currentSourceIndex, terminal);
        if (!dead) return false;
        if (failoverDialog != null && failoverDialog.isShowing()) {
            // 已经在问了，别叠第二层弹窗（连续失败会连着触发）
            return true;
        }
        Integer next = sourceFailover.nextSourceIndex(currentSourceIndex, sources.size());
        if (next == null) {
            showCenterToast("所有直播源当前都不可用，请稍后再试", 6000);
            Log.w(TAG, "换源询问终止：所有直播源均判定不可用");
            return true;
        }
        final int targetIndex = next;
        SourceInfo target = sources.get(next);
        final String targetName = target == null ? ("源" + next) : target.name;
        Log.w(TAG, "询问换源: " + currentSourceIndex + " -> " + next + "（" + targetName + "）");
        failoverDialog = com.jerocine.player.ui.JcDialog.message(this)
                .title("当前直播源无法播放")
                .message(reason + "。\n\n是否切换到「" + targetName + "」？")
                .cancelButton("留在本台", null)
                .confirmButton("切换源", () -> {
                    if (isFinishing() || isDestroyed()) return;
                    // 换源后频道下标按新源钳制，从该源第一个频道起播
                    // （不猜"同名频道"——两源频道体系不同，猜了会播错台）
                    currentSourceIndex = targetIndex;
                    currentChannelIndex = 0;
                    refreshOverlaySourceNames();
                    loadChannel(currentSourceIndex, currentChannelIndex);
                })
                .show();
        return true;
    }

    /** 收掉中央缓冲圈（错误路径专用：出错后不该再转圈）。 */
    private void hideBufferSpinner() {
        if (bufferSpinner != null) bufferSpinner.setVisibility(View.GONE);
    }

    /** 当前媒体项地址（无则空串）。 */
    private String currentMediaUri() {
        try {
            if (player != null && player.getCurrentMediaItem() != null
                    && player.getCurrentMediaItem().localConfiguration != null) {
                return String.valueOf(player.getCurrentMediaItem().localConfiguration.uri);
            }
        } catch (Exception ignore) {
        }
        return "";
    }

    /** 当前这条是否已被判定/强制为渐进式（FLV/TS 等容器直连）。 */
    private boolean isProgressiveNow(String uri) {
        if (uri.isEmpty()) return false;
        return (jcFactory != null && jcFactory.isForcedProgressive(uri))
                || JcSourceKind.decide(uri) == JcSourceKind.Kind.PROGRESSIVE;
    }

    /**
     * FLV 直播断流原地重连：只对渐进式生效（HLS 有分片续拉，不需要这套）。
     * 限次 + 退避由 {@link FlvReconnectPolicy.Gate} 决定；额度用尽后落到可见报错。
     */
    private boolean maybeReconnectFlv(PlaybackException error) {
        if (player == null) return false;
        if (!isProgressiveNow(currentMediaUri())) return false;
        if (!FlvReconnectPolicy.isLiveDisconnect(error.errorCode, error.getCause())) return false;
        long delay = flvReconnectGate.tryAcquire(SystemClock.elapsedRealtime());
        if (delay < 0L) {
            Log.w(TAG, "FLV 重连额度用尽(60s 内 3 次)，交给报错路径");
            return false;
        }
        Log.w(TAG, "FLV 断流， " + delay + "ms 后重连");
        showCenterToast("直播断流，正在重连…", (int) Math.max(1200L, delay));
        reconnectHandler.postDelayed(() -> {
            if (player == null) return;
            player.seekToDefaultPosition();
            player.prepare();
        }, delay);
        return true;
    }

    /**
     * 解析失败 → 一次性降级为 Progressive。
     *
     * <p>救的是「无后缀但其实是 FLV」这类源（判据保守走 HLS，解析不了才降级）。
     * 按地址记入工厂的降级名单，重载即生效；同一地址只降级一次（幂等，防来回抖）。
     */
    private boolean maybeDowngradeToProgressive(PlaybackException error) {
        if (player == null || jcFactory == null) return false;
        String uri = currentMediaUri();
        if (uri.isEmpty() || jcFactory.isForcedProgressive(uri)) return false;
        // 咪咕的封装由服务端拼的 f 参数决定，本地强制 Progressive 只会把 HLS 内容当 FLV 解
        if (MiguResolver.isMiguUri(uri)) return false;
        if (!FlvReconnectPolicy.isParseFailure(error.errorCode, error.getCause())) return false;
        Log.w(TAG, "解析失败，降级 Progressive 重载: " + ErrorDiag.safeUrl(uri));
        jcFactory.forceProgressive(uri);
        loadChannel(currentSourceIndex, currentChannelIndex);
        return true;
    }

    /**
     * 切台/换源 OSD: center_toast 显示「源名 · 频道名」2s。频道名空串时以「频道 N」兜底,
     * 免得 OSD 出现悬空的「源A · 」。
     */
    private void showOsd() {
        SourceInfo src = currentSource();
        if (src == null) return;
        String channelName = (currentChannelIndex >= 0 && currentChannelIndex < src.titles.size())
                ? src.titles.get(currentChannelIndex) : "";
        if (channelName.isEmpty()) channelName = "频道 " + (currentChannelIndex + 1);
        showCenterToast(src.name + " · " + channelName, 2000);
    }

    /** 频道名: 下标越界/空串时以「频道 N」兜底, 免得 OSD 出现悬空名。 */
    private String channelName(int idx) {
        SourceInfo src = currentSource();
        if (src == null || idx < 0 || idx >= src.titles.size())
            return "频道 " + (idx + 1);
        String n = src.titles.get(idx);
        return n == null || n.isEmpty() ? "频道 " + (idx + 1) : n;
    }

    /**
     * 频道 OSD：切台/换源时在**右上角**显示「频道名（主）+ 第 N 频道 · 分辨率（次）」。
     *
     * <p>2026-12-04 用户拍板两次：
     * <ul>
     *   <li>名称放主位、序号弱化（不再是画面中央一个巨大数字）；</li>
     *   <li>**无浮层时也落在右上角**，不再居中 —— 播放器画面中央永远留给内容，
     *       角落卡小、信息密度高，比中央大字更不打断观看。</li>
     * </ul>
     *
     * <p>两种形态共用同一个 {@code channel_osd} 控件，只有「活多久」不同：
     * 画面态 {@link #OSD_DURATION_MS} 后自动消失；浮层态常驻（浮层里没有别处显示频道名，
     * 原 channel_info_bar 已按用户要求去掉）。
     *
     * <p>它与分辨率角标占同一个角落，谁显示由 {@link #syncResolutionBadge()} 统一裁决。
     */
    private void showChannelOsd(int channelNumber, String channelName) {
        if (channelOsd == null) return;
        boolean overlayOpen = overlayController != null && overlayController.isOpen();
        if (!overlayOpen) {
            // 画面态是「一次性提示」，中央的图标/toast 先让位，免得同时压两层。
            // toast 用 dismissCenterToast（连隐藏回调一起收），否则它的延时回调还会
            // 在后面触发一次“暂停图标停留”之类的副作用。
            if (centerIcon != null) centerIcon.setVisibility(View.GONE);
            iconHandler.removeCallbacksAndMessages(null);
            dismissCenterToast();
        }

        applyOsdPlacement();
        if (osdName != null) osdName.setText(buildOsdName(channelName));
        osdNumber.setText(buildOsdSecondary(channelNumber));
        channelOsd.setVisibility(View.VISIBLE);
        syncBufferSpinner(); // OSD 卡片半透明，缓冲圈会透过来 —— 真机 2026-12-03
        syncResolutionBadge(); // 角标与 OSD 同位置，OSD 上就让角标下

        // 浮层态是「常驻信息」而非一次性提示：不挂隐藏计时器，切台只刷新内容。
        // 用 osdHandler 而非 toastHandler —— 见字段注释（共用会误清中央 toast 的隐藏回调）。
        osdHandler.removeCallbacksAndMessages(null);
        if (!overlayOpen) {
            osdHandler.postDelayed(() -> {
                if (channelOsd != null) channelOsd.setVisibility(View.GONE);
                syncBufferSpinner(); // OSD 收了，若还在缓冲就把中央缓冲圈还回去
                syncResolutionBadge(); // 角标补位
            }, OSD_DURATION_MS);
        }
    }

    /**
     * OSD 主标题：频道名（2026-12-04 起名称是主位，分辨率挪到次要行）。
     *
     * <p>以前名称上挂「· 720P」是因为主位是数字、名称只能当副标；现在反过来，
     * 分辨率放进 {@link #buildOsdSecondary}，名称保持纯文本、可被 ellipsize 安心截断。
     */
    private CharSequence buildOsdName(String channelName) {
        return channelName == null ? "" : channelName;
    }

    /**
     * OSD 次要行：「第 N 频道」，角落态再拼上分辨率。
     *
     * <p>序号弱化成一句说明而不是一个巨大数字：用户切台想知道「这是哪个台」，
     * 而不是「这是第几号」；序号只在想报给别人的场景才用得上，所以留成小字。
     *
     * <p>分辨率拼在这里而不是主标题：主标题要能被 ellipsize 截断（长频道名），
     * 分辨率属于「同位置角标的替代品」，放次行既清楚又不挤。
     */
    private CharSequence buildOsdSecondary(int channelNumber) {
        String base = "第 " + channelNumber + " 频道";
        if (currentResolution.isEmpty()) return base;
        SpannableString span = new SpannableString(base + " · " + currentResolution);
        span.setSpan(new ForegroundColorSpan(JcUi.col(this, R.color.jc_accent)),
                base.length(), span.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return span;
    }

    /**
     * 频道 OSD 固定落在右上角（2026-12-04 用户要求「无浮层时也在右上角，不要中央」）。
     *
     * <p>以前分「中央大字 / 角落小卡」两套，中央那套会把正在看的画面压掉一块；
     * 现在只保留角落形态，画面中央永久留给内容。
     */
    private void applyOsdPlacement() {
        if (!(channelOsd.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) channelOsd.getLayoutParams();
        float d = getResources().getDisplayMetrics().density;
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.setMargins(0, (int) (18 * d), (int) (18 * d), 0);
        lp.width = FrameLayout.LayoutParams.WRAP_CONTENT;
        channelOsd.setLayoutParams(lp);
        // 小卡片：留白不能沿用旧中央态的 52dp；名称主位 18sp、次要行 11.5sp
        int padH = 20;
        int padV = 14;
        channelOsd.setPadding(dp(padH), dp(padV), dp(padH), dp(padV));
        if (osdName != null) osdName.setTextSize(18);
        if (osdNumber != null) osdNumber.setTextSize(11.5f);
    }

    /**
     * 分辨率角标与 OSD 的**唯一**可见性裁决点。
     *
     * <p>两者占同一个右上角：OSD 在（画面态 2s / 浮层态常驻）就让角标上；
     * 浮层开着但 OSD 已收（不可能，浮层态常驻）—— 总之规则只有一条：
     * 「OSD 可见 或 浮层开着 或 没有分辨率 → 角标隐藏」。
     */
    private void syncResolutionBadge() {
        if (resolutionBadge == null) return;
        boolean osdShowing = channelOsd != null && channelOsd.getVisibility() == View.VISIBLE;
        boolean overlayOpen = overlayController != null && overlayController.isOpen();
        boolean hasResolution = !currentResolution.isEmpty();
        resolutionBadge.setVisibility(
                (!osdShowing && !overlayOpen && hasResolution) ? View.VISIBLE : View.GONE);
    }

    /** dp → px（OSD 动态内边距用）。 */
    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /**
     * 收掉中央 toast（含它尚未触发的隐藏回调）。
     *
     * <p>必须「清计时器 + 置 GONE」成对出现：只 removeCallbacks 不隐藏，待隐的提示会永久留在屏幕上。
     */
    private void dismissCenterToast() {
        toastHandler.removeCallbacksAndMessages(null);
        if (centerToast != null) centerToast.setVisibility(View.GONE);
    }

    /** 浮层态刷新右上角常驻 OSD（打开浮层、切台、分辨率变化时调用）。 */
    /**
     * 正在显示时刷新右上角 OSD 内容（切台、分辨率变化）。
     *
     * <p>不再要求「浮层开着」：画面态的 2s 提示同样要跟着分辨率更新，
     * 否则会出现「卡上写着 480P，实际已经是 720P」。
     */
    private void refreshOsd() {
        if (channelOsd == null || channelOsd.getVisibility() != View.VISIBLE) return;
        SourceInfo src = currentSource();
        if (src == null || currentChannelIndex < 0) return;
        showChannelOsd(currentChannelIndex + 1, channelName(currentChannelIndex));
    }

    /**
     * 中央缓冲圈与大字 OSD 互斥：OSD 卡片底色是半透明玻璃，缓冲圈会从后面透出来
     * （2026-12-03 真机：切台瞬态在「4」右侧露出一圈虚线）。只有一个地方算可见性，
     * 免得「OSD 收起后缓冲圈忘了还回来」。
     */
    private void syncBufferSpinner() {
        if (bufferSpinner == null) return;
        boolean buffering = player != null && player.getPlaybackState() == Player.STATE_BUFFERING;
        boolean osdShowing = channelOsd != null && channelOsd.getVisibility() == View.VISIBLE;
        bufferSpinner.setVisibility(buffering && !osdShowing ? View.VISIBLE : View.GONE);
    }

    /** 中央 toast(与中央图标互斥, 同 PlayerActivity 惯例); 由 Handler 定时消失。 */
    private void showCenterToast(String msg, long durationMs) {
        if (centerIcon != null) centerIcon.setVisibility(View.GONE);
        iconHandler.removeCallbacksAndMessages(null);
        // 与大字 OSD 互斥：两者都居中，叠在一起 toast 会被 OSD 卡片压成暗字
        // （2026-12-03 真机所见：切到第一个频道时「已经是第一个频道了」被 OSD 盖住）。
        if (channelOsd != null) {
            toastHandler.removeCallbacksAndMessages(null);
            channelOsd.setVisibility(View.GONE);
            syncBufferSpinner();
        }
        centerToast.setText(msg);
        centerToast.setVisibility(View.VISIBLE);
        toastHandler.removeCallbacksAndMessages(null);
        toastHandler.postDelayed(() -> {
            centerToast.setVisibility(View.GONE);
            // 若仍处暂停态, toast 结束后恢复「暂停图标停留」(同 PlayerActivity 惯例)
            if (player != null && !player.getPlayWhenReady()
                    && player.getPlaybackState() == Player.STATE_READY) {
                showCenterIconPersistent(R.drawable.ic_pause);
            }
        }, durationMs);
    }

    /** 中央图标(限时): 与 toast 互斥。 */
    private void showCenterIcon(int drawableRes, long durationMs) {
        if (centerIcon == null) return;
        toastHandler.removeCallbacksAndMessages(null);
        if (centerToast != null) centerToast.setVisibility(View.GONE);
        centerIcon.setImageResource(drawableRes);
        centerIcon.setVisibility(View.VISIBLE);
        iconHandler.removeCallbacksAndMessages(null);
        iconHandler.postDelayed(() -> centerIcon.setVisibility(View.GONE), durationMs);
    }

    /** 中央图标(持久, 暂停态): 与 toast 互斥, 无自动消失。 */
    private void showCenterIconPersistent(int drawableRes) {
        if (centerIcon == null) return;
        toastHandler.removeCallbacksAndMessages(null);
        if (centerToast != null) centerToast.setVisibility(View.GONE);
        iconHandler.removeCallbacksAndMessages(null);
        centerIcon.setImageResource(drawableRes);
        centerIcon.setVisibility(View.VISIBLE);
    }

    // ============================ 事件 ============================

    /** 事件出口帮手: 同包直调 {@link JerocinePlayer#dispatch}(包级静态派发)。 */
    private static void emit(String name, JSONObject payload) {
        JerocinePlayer.dispatch(name, payload);
    }

    /**
     * 组装并发出 liveChannelChange。payload 键名固定:
     * sourceId(long, Long.parseLong(source.id), 解析失败给 0) / sourceName / sourceIndex /
     * channelIndex / channelName / ts(long, System.currentTimeMillis())。
     */
    private void emitLiveChannelChange() {
        try {
            JSONObject p = new JSONObject();
            SourceInfo src = currentSource();
            long sourceId = 0L;
            if (src != null && src.id != null && !src.id.isEmpty()) {
                try {
                    sourceId = Long.parseLong(src.id);
                } catch (NumberFormatException ignore) {
                    sourceId = 0L; // 非数字 id 一律给 0
                }
            }
            p.put("sourceId", sourceId);
            p.put("sourceName", src != null ? src.name : "");
            p.put("sourceIndex", currentSourceIndex);
            p.put("channelIndex", currentChannelIndex);
            String channelName = (src != null && currentChannelIndex >= 0
                    && currentChannelIndex < src.titles.size())
                    ? src.titles.get(currentChannelIndex) : "";
            p.put("channelName", channelName);
            p.put("ts", System.currentTimeMillis());
            emit("liveChannelChange", p);
        } catch (Exception ignore) {
        }
    }

    // ============================ 杂项 ============================

    /** 沉浸式全屏(同 PlayerActivity.hideSystemUi)。 */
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
}
