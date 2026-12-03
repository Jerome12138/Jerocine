package com.jerocine.player.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.jerocine.player.R;

import java.util.ArrayList;
import java.util.List;

/**
 * 四列浮层通用行适配器（纯 UI 层）。行 = 序号 + 名称（+ 可选 ⭐）。
 *
 * <p>四列（源 / 频道分组 / 频道 / 指南）共用本适配器，仅数据不同。当前项「▶ + 品牌色 + 加粗」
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

    public LiveColumnAdapter(Context context, OnRowClick listener) {
        this.inflater = LayoutInflater.from(context);
        this.context = context;
        this.listener = listener;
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
        // 焦点缩放照 makeStepperRow: focus 时 scaleX/Y 1.04 / 120ms
        row.setOnFocusChangeListener((v, hasFocus) -> {
            v.animate().scaleX(hasFocus ? 1.04f : 1f).scaleY(hasFocus ? 1.04f : 1f)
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
        h.number.setText(String.valueOf(pos + 1));
        h.name.setText(current ? "▶ " + names.get(pos) : names.get(pos));
        h.name.setTextColor(JcUi.col(context, current ? R.color.jc_accent : R.color.jc_text));
        h.name.setTypeface(null, current ? Typeface.BOLD : Typeface.NORMAL);
        boolean star = pos < stars.size() && stars.get(pos);
        h.star.setVisibility(star ? View.VISIBLE : View.GONE);
        h.row.setOnClickListener(v -> {
            int p = h.getAdapterPosition();
            if (p != RecyclerView.NO_POSITION && listener != null) listener.onRowClick(p);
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
