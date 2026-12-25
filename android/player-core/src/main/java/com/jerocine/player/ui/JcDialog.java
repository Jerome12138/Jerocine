package com.jerocine.player.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.view.ViewCompat;

import com.jerocine.player.R;

import java.util.ArrayList;
import java.util.List;

/**
 * 播放器通用弹窗组件 — 设计见 docs/播放器通用弹窗组件设计-JcDialog-2026-10-09.md。
 * 借鉴 Element Plus 的 props-slot-event 模式: <b>外框固定(标题/内容/按钮区)、内容插槽化、参数驱动</b>。
 *
 * <p>三个入口只是预设内容区插槽类型, 返回同一 builder, props 通用:
 * <ul>
 *   <li>{@link #list}: 列表型 — checkable 控制左侧圆圈(合并普通列表/单选),
 *       条目 tag 有无控制右侧灰标(合并单选/单选带tag);</li>
 *   <li>{@link #message}: 文本型(确认/信息), 按钮文案可传参(默认「确定」/「取消」);</li>
 *   <li>{@link #custom}: 自定义 View 插槽, 外框/标题/按钮仍由组件固定。</li>
 * </ul>
 *
 * <p>外框 jc_dialog_frame.xml 自绘(不使用 AlertDialog 自带 title/buttons),
 * AlertDialog 仅作窗口容器(沿用 JcPlayerDialog 玻璃底主题);
 * {@link #show()} 是统一出口: props 校验 + 80% 屏高上限(内容少时 wrap 不拉伸)。
 * 版式 token 只在 frame/row 布局与本类, 业务代码零字号散写。
 */
public final class JcDialog {

    /** 列表项点击回调; dialog 参数用于需要 stayOnItemClick 时手动 dismiss。 */
    public interface ItemClick {
        void onClick(AlertDialog dialog, int position);
    }

    private final Context ctx;
    private final int slot;

    private CharSequence title;
    private final List<JcDialogItem> items = new ArrayList<>();
    private boolean checkable = false;
    private int checkedIndex = -1;
    private CharSequence message;
    private View content;
    private ItemClick onItemClick;
    private boolean autoDismiss = true;
    /** 列表本身的按键监听（选集弹窗：左右键单击切范围）。 */
    private android.view.View.OnKeyListener listKeyListener;
    /** 标题栏右侧文字按钮(如切源弹窗的「测速」): 点击不关闭弹窗。 */
    private CharSequence headerActionText;
    private Runnable headerActionAction;
    private CharSequence positiveText;
    private Runnable positiveAction;
    private CharSequence negativeText;
    private Runnable negativeAction;
    private boolean cancelable = true;

    private JcDialog(Context ctx, int slot) {
        this.ctx = ctx;
        this.slot = slot;
    }

    // ---------------- 入口(预设插槽类型) ----------------

    public static JcDialog list(Context c) {
        return new JcDialog(c, JcDialogRules.SLOT_LIST);
    }

    public static JcDialog message(Context c) {
        return new JcDialog(c, JcDialogRules.SLOT_MESSAGE);
    }

    public static JcDialog custom(Context c) {
        return new JcDialog(c, JcDialogRules.SLOT_CUSTOM);
    }

    // ---------------- props ----------------

    public JcDialog title(CharSequence t) {
        this.title = t;
        return this;
    }

    /** 富条目列表(tag 可选)。 */
    public JcDialog items(List<JcDialogItem> list) {
        items.clear();
        items.addAll(list);
        return this;
    }

    /** 便捷重载: 纯文字条目(tag=null)。 */
    public JcDialog items(String[] arr) {
        items.clear();
        for (String s : arr) {
            items.add(new JcDialogItem(s));
        }
        return this;
    }

    /** 列表左侧圆圈开关(默认 false = 纯菜单列表)。 */
    public JcDialog checkable(boolean v) {
        this.checkable = v;
        return this;
    }

    /** 初始选中下标(-1 = 无选中; checkable=false 时忽略)。 */
    public JcDialog checkedIndex(int i) {
        this.checkedIndex = i;
        return this;
    }

    public JcDialog onItemClick(ItemClick l) {
        this.onItemClick = l;
        return this;
    }

    /** 点击列表项后是否自动关闭(默认 true)。 */
    public JcDialog stayOnItemClick() {
        this.autoDismiss = false;
        return this;
    }

    /**
     * 给列表本体挂按键监听（返回 true = 消费）—— 选集弹窗用左右键切集范围。
     * 列表是弹窗首焦点（见 buildListView），按键会先到这里。
     */
    public JcDialog onListKey(android.view.View.OnKeyListener l) {
        this.listKeyListener = l;
        return this;
    }

    public JcDialog message(CharSequence m) {
        this.message = m;
        return this;
    }

    /**
     * 标题栏右侧文字按钮(默认隐藏)。与底部按钮不同: 点击只执行动作、**不关闭**弹窗。
     * 显示时标题右内边距收为 0, 按钮右内边距对齐 contentPaddingX。
     */
    public JcDialog headerAction(CharSequence text, Runnable action) {
        this.headerActionText = text;
        this.headerActionAction = action;
        return this;
    }

    /** 自定义内容插槽(外框/标题/按钮仍由组件管)。 */
    public JcDialog content(View v) {
        this.content = v;
        return this;
    }

    /** 正向按钮, 文案默认「确定」, 仅关闭无动作。 */
    public JcDialog confirmButton() {
        return confirmButton(null, null);
    }

    /** 正向按钮, 自定义文案, 仅关闭无动作。 */
    public JcDialog confirmButton(CharSequence text) {
        return confirmButton(text, null);
    }

    /** 正向按钮: 自定义文案 + 动作(先执行动作再关闭)。 */
    public JcDialog confirmButton(CharSequence text, Runnable action) {
        this.positiveText = text != null ? text : "确定";
        this.positiveAction = action;
        return this;
    }

    /** 负向按钮, 文案默认「取消」, 仅关闭无动作。 */
    public JcDialog cancelButton() {
        return cancelButton(null);
    }

    public JcDialog cancelButton(CharSequence text) {
        return cancelButton(text, null);
    }

    /** 负向按钮: 自定义文案 + 动作(先执行动作再关闭)。 */
    public JcDialog cancelButton(CharSequence text, Runnable action) {
        this.negativeText = text != null ? text : "取消";
        this.negativeAction = action;
        return this;
    }

    /**
     * 返回键/点外部是否可关闭(默认 true, 即 AlertDialog 原生语义)。
     * 「强制更新」等必须让用户点正向按钮的场景用 {@code cancelable(false)}。
     */
    public JcDialog cancelable(boolean v) {
        this.cancelable = v;
        return this;
    }

    // ---------------- 展示 ----------------

    /**
     * 标题/列表行/自定义内容共用的水平内边距 = 主题的 dialogPreferredPadding(默认 24dp)。
     * 自定义 View 的内容区想与标题左对齐时用这个, 别再散写 24dp(主题一改就漂移)。
     *
     * <p>⚠️ 用 {@code resolveAttribute(..., true)} 解析并**自带兜底** —— 原生壳主题不是
     * AppCompat 系, 解析不到该属性时返回 24dp。布局里**不能**写
     * {@code ?attr/dialogPreferredPadding}: 那样由 Activity inflater 解析, 解析不到会在
     * View 构造时直接抛 UnsupportedOperationException(2026-10-12 真机实测), 而这里只是取值。</p>
     */
    public static int contentPaddingX(Context c) {
        TypedValue v = new TypedValue();
        if (c.getTheme().resolveAttribute(
                androidx.appcompat.R.attr.dialogPreferredPadding, v, true)) {
            if (v.resourceId != 0) {
                return c.getResources().getDimensionPixelSize(v.resourceId);
            }
            return TypedValue.complexToDimensionPixelSize(
                    v.data, c.getResources().getDisplayMetrics());
        }
        return (int) (24 * c.getResources().getDisplayMetrics().density);
    }

    private static final int NO_BUTTON_BOTTOM_PAD_DP = 16;

    /**
     * 列表弹窗句柄 —— 支持不关窗就地刷新(选集切范围 / 切源测速排序)，避免 dismiss+重建导致闪烁。
     */
    public static final class ListHandle {
        private final AlertDialog dialog;
        private final TextView titleView;
        private final ListView listView;
        private final JcDialogRowAdapter adapter;

        ListHandle(AlertDialog dialog, TextView titleView, ListView listView,
                   JcDialogRowAdapter adapter) {
            this.dialog = dialog;
            this.titleView = titleView;
            this.listView = listView;
            this.adapter = adapter;
        }

        /** 就地刷新标题与列表数据(checkedIndex 为数据内下标)，不关闭、不重建弹窗。 */
        public void update(CharSequence newTitle, List<JcDialogItem> items, int newCheckedIndex) {
            if (items == null || items.isEmpty()) {
                throw new IllegalArgumentException("JcDialog.ListHandle: items 不能为空");
            }
            titleView.setText(newTitle);
            adapter.setData(items, newCheckedIndex);
        }

        /** 定位到指定行并请求焦点(D-pad)。 */
        public void setSelection(int position) {
            listView.post(() -> {
                listView.setSelection(position);
                listView.requestFocus();
            });
        }

        public void requestFocus() {
            listView.post(listView::requestFocus);
        }

        public void setTitle(CharSequence newTitle) {
            titleView.setText(newTitle);
        }

        public boolean isShowing() {
            return dialog.isShowing();
        }

        public void dismiss() {
            dialog.dismiss();
        }
    }

    /** 统一出口: props 校验 → 装配外框 → show → 80% 屏高上限。返回弹窗句柄。 */
    public AlertDialog show() {
        return showInternal(null);
    }

    /** 列表弹窗出口: 返回可原地刷新的 {@link ListHandle}(不关窗刷新，防闪烁)。 */
    public ListHandle showList() {
        if (slot != JcDialogRules.SLOT_LIST) {
            throw new IllegalStateException("JcDialog.showList: 仅列表弹窗可用");
        }
        final ListHandle[] out = new ListHandle[1];
        showInternal(out);
        return out[0];
    }

    private AlertDialog showInternal(ListHandle[] handleOut) {
        JcDialogRules.validate(slot, title, !items.isEmpty(), items.size(),
                message != null, content != null, checkable, checkedIndex);

        AlertDialog dialog = new AlertDialog.Builder(ctx, R.style.JcPlayerDialog).create();
        View frame = LayoutInflater.from(ctx).inflate(R.layout.jc_dialog_frame, null);

        TextView titleView = frame.findViewById(R.id.jc_dialog_title);
        titleView.setText(title);
        // 左右内边距运行时设置(与列表行/自定义内容同一来源), 上下 16dp 保持 XML 里的值。
        // 见 contentPaddingX 的说明: 布局里不能写 ?attr/dialogPreferredPadding。
        final int padX = contentPaddingX(ctx);
        TextView headerAction = frame.findViewById(R.id.jc_dialog_header_action);
        boolean hasHeaderAction = headerActionText != null;
        // 有标题栏右侧按钮时标题右内边距收为 0，按钮自带 contentPaddingX 右距(贴弹窗右缘)
        ViewCompat.setPaddingRelative(titleView,
                padX, titleView.getPaddingTop(), hasHeaderAction ? 0 : padX,
                titleView.getPaddingBottom());
        if (hasHeaderAction) {
            headerAction.setText(headerActionText);
            headerAction.setVisibility(View.VISIBLE);
            ViewCompat.setPaddingRelative(headerAction,
                    headerAction.getPaddingLeft(), headerAction.getPaddingTop(),
                    padX, headerAction.getPaddingBottom());
            headerAction.setOnClickListener(v -> {
                if (headerActionAction != null) headerActionAction.run();
            });
        } else {
            headerAction.setVisibility(View.GONE);
        }

        ViewGroup box = frame.findViewById(R.id.jc_dialog_content);
        ListView listView = null;
        JcDialogRowAdapter adapter = null;
        switch (slot) {
            case JcDialogRules.SLOT_LIST:
                ListParts parts = new ListParts();
                listView = buildListView(dialog, parts);
                adapter = parts.adapter;
                box.addView(listView);
                break;
            case JcDialogRules.SLOT_MESSAGE:
                box.addView(wrapScroll(buildMessageView()));
                break;
            default: // SLOT_CUSTOM
                box.addView(wrapScroll(content));
                break;
        }

        boolean hasButtons = setupButtons(frame, dialog);
        // 无按钮时按钮区 GONE, 内容区直接贴底 → 补 16dp 底距(2026-10-09 用户拍板)
        if (!hasButtons) {
            box.setPadding(0, 0, 0, (int) (NO_BUTTON_BOTTOM_PAD_DP
                    * ctx.getResources().getDisplayMetrics().density));
        }

        dialog.setView(frame);
        dialog.setCancelable(cancelable);
        dialog.show();
        capHeight(dialog);
        // D-pad 首焦点：**有按钮的弹窗一律落到确认（正向）按钮**（2026-12-15 用户要求）。
        // 不能再靠 AlertDialog 的默认焦点顺序 —— 按钮栏里负向/正向谁先拿到焦点取决于
        // 面板装配顺序，用户在真机上遇到过焦点停在「取消」侧。
        // 列表型弹窗（选集/换源/机型选择）不抢：它们的首焦点是列表自身（见 buildListView）。
        if (hasButtons && slot != JcDialogRules.SLOT_LIST) {
            Button positive = frame.findViewById(R.id.jc_dialog_positive);
            Button negative = frame.findViewById(R.id.jc_dialog_negative);
            final View target = positive.getVisibility() == View.VISIBLE ? positive : negative;
            target.post(target::requestFocus);
        }
        if (handleOut != null) {
            handleOut[0] = new ListHandle(dialog, titleView, listView, adapter);
        }
        return dialog;
    }

    /** buildListView 回传 adapter(供 ListHandle 就地刷新)。 */
    private static final class ListParts {
        JcDialogRowAdapter adapter;
    }

    private ListView buildListView(AlertDialog dialog, ListParts parts) {
        ListView lv = new ListView(ctx);
        lv.setDivider(null);
        JcDialogRowAdapter adapter = new JcDialogRowAdapter(ctx, items, checkable, checkedIndex);
        parts.adapter = adapter;
        lv.setAdapter(adapter);
        lv.setOnItemClickListener((p, v, pos, id) -> {
            if (onItemClick != null) onItemClick.onClick(dialog, pos);
            if (autoDismiss) dialog.dismiss();
        });
        // D-pad 首焦点: 有选中项落选中项, 否则首项
        final int focus = checkable ? Math.max(0, checkedIndex) : 0;
        lv.post(() -> {
            lv.setSelection(focus);
            lv.requestFocus();
        });
        if (listKeyListener != null) lv.setOnKeyListener(listKeyListener);
        return lv;
    }

    private TextView buildMessageView() {
        TextView tv = new TextView(ctx);
        tv.setText(message);
        // token: 正文 15sp jc_text(与列表主文字同一档)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTextColor(ctx.getResources().getColor(R.color.jc_text));
        int padX = contentPaddingX(ctx);
        tv.setPadding(padX, (int) (padX * 0.25f), padX, (int) (padX * 0.75f));
        return tv;
    }

    /** 内容超高时可滚动(诊断信息长文本/自定义面板)。 */
    private View wrapScroll(View body) {
        if (body.getParent() != null) {
            throw new IllegalStateException("JcDialog: content view 已有 parent, 请先从旧容器移除");
        }
        ScrollView sc = new ScrollView(ctx);
        // 焦点放大可越界绘制(2026-12-25): 内容容器这层此前没关裁剪 —— 底行/行首按钮的
        // 焦点框被 ScrollView 裁掉(用户实测「底部/左右被遮挡」)。全链 clip=false 才放得出来。
        sc.setClipChildren(false);
        sc.setClipToPadding(false);
        sc.addView(body, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sc;
    }

    /** 装配按钮区; 无任何按钮时整块 GONE。返回是否配置了按钮。 */
    private boolean setupButtons(View frame, AlertDialog dialog) {
        LinearLayout btnRow = frame.findViewById(R.id.jc_dialog_buttons);
        Button pos = frame.findViewById(R.id.jc_dialog_positive);
        Button neg = frame.findViewById(R.id.jc_dialog_negative);
        if (positiveText == null && negativeText == null) {
            btnRow.setVisibility(View.GONE);
            return false;
        }
        if (positiveText != null) {
            pos.setText(positiveText);
            pos.setOnClickListener(v -> {
                if (positiveAction != null) positiveAction.run();
                dialog.dismiss();
            });
        } else {
            pos.setVisibility(View.GONE);
        }
        if (negativeText != null) {
            neg.setText(negativeText);
            neg.setOnClickListener(v -> {
                if (negativeAction != null) negativeAction.run();
                dialog.dismiss();
            });
        } else {
            neg.setVisibility(View.GONE);
        }
        return true;
    }

    /**
     * 高度上限 80% 屏(选集/换源等大列表弹窗), 内容少时保持 wrap_content 不拉伸。
     * 不能用 UNSPECIFIED 量 decor: ListView wrap-content 只实测前几个子项、其余按均值
     * 估算 → 30 集的选集弹窗实际远超 80% 却被判成"没超"。
     * 改用 AT_MOST(maxH) 上限测量, 量到上限即钉死。
     */
    private void capHeight(AlertDialog dialog) {
        android.view.Window win = dialog.getWindow();
        if (win == null) return;
        View decor = win.getDecorView();
        android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int maxH = (int) (dm.heightPixels * 0.8f);
        decor.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));
        if (decor.getMeasuredHeight() >= maxH) {
            android.view.WindowManager.LayoutParams lp = win.getAttributes();
            lp.height = maxH;
            win.setAttributes(lp);
        }
    }
}
