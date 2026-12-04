package com.jerocine.player.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.jerocine.player.R;

import java.util.ArrayList;
import java.util.List;

/**
 * 直播浮层通用行适配器（纯 UI 层）。行 = 序号 + 名称（+ 可选 ⭐），**不显示分组名**。
 *
 * <p>三列（源 / 频道 / 指南）共用本适配器，仅数据不同。当前项「▶ + 品牌色 + 加粗」
 * 高亮，已收藏行显示 ⭐；点击经回调给 Activity。
 *
 * <p>实现约束：player-core 未直接声明 recyclerview 依赖，androidx.recyclerview 由 material
 * 1.12.0 传递提供（解析到 1.0.0），因此只用 1.0.0 就有的 API（getAdapterPosition）。
 */
public class LiveColumnAdapter extends RecyclerView.Adapter<LiveColumnAdapter.RowVH> {

    /** 行点击回调 — position 即 names 下标 */
    public interface OnRowClick {
        void onRowClick(int position);
    }

    /** 行长按回调（触屏切收藏用；遥控器仍走 MENU 键）。 */
    public interface OnRowLongClick {
        void onRowLongClick(int position);
    }

    private final LayoutInflater inflater;
    private final Context context;
    /** 名称 — 构造时深拷贝，之后只经 {@link #setRows} 整体替换 */
    private final List<String> names = new ArrayList<>();
    /** 是否已收藏（与 names 等长；源/分组列恒 false） */
    private final List<Boolean> stars = new ArrayList<>();
    /** 当前选中行下标 — 高亮(▶/品牌色/加粗)的唯一依据 */
    private int currentIndex;
    /** 当前**焦点**行下标 — 遥控 OK 作用的行（与选中项可能不同） */
    private int focusedIndex = RecyclerView.NO_POSITION;
    private final OnRowClick listener;
    /** 长按回调（可空：源列 / 分组列 / 指南列不响应长按） */
    private OnRowLongClick longListener;

    public LiveColumnAdapter(Context context, OnRowClick listener) {
        this.inflater = LayoutInflater.from(context);
        this.context = context;
        this.listener = listener;
    }

    /** 注入长按回调（只有频道列需要，其余列不设）。 */
    public void setOnRowLongClick(OnRowLongClick l) {
        this.longListener = l;
    }

    /** 整体替换行数据并整表刷新；null 视为清空。stars 与 names 等长，不足补 false。 */
    public void setRows(List<String> n, List<Boolean> s) {
        names.clear();
        if (n != null) names.addAll(n);
        stars.clear();
        if (s != null) stars.addAll(s);
        while (stars.size() < names.size()) stars.add(false);
        focusedIndex = RecyclerView.NO_POSITION; // 数据换血后旧焦点下标已失效
        notifyDataSetChanged();
    }

    /** 刷新当前选中行高亮 — 只 notify 新旧两行，不整表刷。 */
    public void setCurrentIndex(int idx) {
        if (idx == currentIndex) return;
        int old = currentIndex;
        currentIndex = idx;
        if (old >= 0 && old < names.size()) notifyItemChanged(old);
        if (idx >= 0 && idx < names.size()) notifyItemChanged(idx);
    }

    public int currentIndex() { return currentIndex; }

    /** 当前焦点行下标（未聚焦时返回 -1）；OK 键应按它执行而不是选中项。 */
    public int focusedIndex() { return focusedIndex; }

    @NonNull @Override
    public RowVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View row = inflater.inflate(R.layout.item_live_row, parent, false);
        // 触屏「一次点击即生效」：行是 focusableInTouchMode 的，View.onTouchEvent 遇到
        // 「可触摸聚焦但当前无焦点」会把首次 ACTION_DOWN 只当作 requestFocus 吞掉
        // （表现就是要连点两下）。这里在 DOWN 阶段先把焦点拿到手，后续 DOWN→UP
        // 就能正常走 click；不消费事件（返回 false），RecyclerView 的滚动不受影响。
        // 遥控器路径完全不变：遥控器不进 touch mode，仍是「方向键聚焦 + OK 执行」。
        row.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN && !v.isFocused()) {
                v.requestFocus();
            }
            return false;
        });
        // 焦点缩放照 UI 稿 .row.focus 的 transform:scale(1.02)（焦点环由 jc_live_row_bg 的 stroke 画）
        row.setOnFocusChangeListener((v, hasFocus) -> {
            v.animate().scaleX(hasFocus ? 1.02f : 1f).scaleY(hasFocus ? 1.02f : 1f)
                    .setDuration(120).start();
            if (hasFocus) {
                RecyclerView rv = (RecyclerView) v.getParent();
                if (rv != null) focusedIndex = rv.getChildAdapterPosition(v);
            } else {
                RecyclerView rv = (RecyclerView) v.getParent();
                if (rv != null && rv.getChildAdapterPosition(v) == focusedIndex) {
                    focusedIndex = RecyclerView.NO_POSITION;
                }
            }
        });
        return new RowVH(row);
    }

    @Override
    public void onBindViewHolder(@NonNull RowVH h, int pos) {
        boolean current = pos == currentIndex;
        // selected 交给 selector 画「紫青渐变底」，focused 由系统状态驱动 —— 两者可叠加，
        // 所以必须每次 bind 都显式写（回收复用的行会残留上一行的状态）。
        h.row.setSelected(current);
        h.number.setText(String.valueOf(pos + 1));
        h.name.setText(current ? "▶ " + names.get(pos) : names.get(pos));
        // UI 稿 .row.current .nm：白色加粗（选中态文字一律白色系，不用品牌青）
        h.name.setTextColor(JcUi.col(context, R.color.jc_text));
        h.name.setTypeface(null, current ? Typeface.BOLD : Typeface.NORMAL);
        boolean star = pos < stars.size() && stars.get(pos);
        h.star.setVisibility(star ? View.VISIBLE : View.GONE);
        h.row.setOnClickListener(v -> {
            int p = h.getAdapterPosition();
            if (p != RecyclerView.NO_POSITION && listener != null) listener.onRowClick(p);
        });
        // 长按 = 切收藏：平板/触屏盒子没有 MENU 键，否则根本无从收藏。
        // 源/分组/指南列没注入长按回调，这里自然不响应（仍返回 false 不吞事件）。
        h.row.setOnLongClickListener(v -> {
            int p = h.getAdapterPosition();
            if (p == RecyclerView.NO_POSITION || longListener == null) return false;
            longListener.onRowLongClick(p);
            return true;
        });
    }

    @Override public int getItemCount() { return names.size(); }

    /** 行 VH — item 根即 live_row 本体，findViewById 拿回同一实例 */
    static final class RowVH extends RecyclerView.ViewHolder {
        final View row;
        final TextView number;
        final TextView name;
        final TextView star;
        RowVH(@NonNull View itemView) {
            super(itemView);
            row = itemView;
            number = itemView.findViewById(R.id.row_number);
            name = itemView.findViewById(R.id.row_name);
            star = itemView.findViewById(R.id.row_star);
        }
    }
}
