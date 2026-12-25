package com.jerocine.player.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.core.view.ViewCompat;

import com.jerocine.player.R;

import java.util.ArrayList;
import java.util.List;

/**
 * JcDialog 统一列表行适配器 — 播放器全部弹窗列表的<b>唯一</b>行实现
 * (取代 framework 内部行与 appcompat include 行两套并存的旧机制, 字体/圆圈/行高不再漂移)。
 *
 * <p>行视觉 token 只定义在 jc_dialog_row.xml(14sp 主文字 / 12sp tag / 32dp 行高 / 16dp 圆圈),
 * 本类不做任何字号尺寸散写; 圆圈用 jc_dialog_radio_on/off 两态图直接切换,
 * 选中态显式绑定 checkedIndex(静态绘制 — 弹窗列表存续期内容不变、点击即 dismiss)。
 */
final class JcDialogRowAdapter extends BaseAdapter {

    private final LayoutInflater inflater;
    private final List<JcDialogItem> items = new ArrayList<>();
    private final boolean checkable;
    private int checkedIndex;
    /** 行左右内边距 —— 与弹窗标题同源({@link JcDialog#contentPaddingX}), 构造时算一次 */
    private final int padX;

    JcDialogRowAdapter(Context c, List<JcDialogItem> items, boolean checkable, int checkedIndex) {
        this.inflater = LayoutInflater.from(c);
        this.padX = JcDialog.contentPaddingX(c);
        this.items.addAll(items);
        this.checkable = checkable;
        this.checkedIndex = checkedIndex;
    }

    /**
     * 就地更新数据（不重建弹窗、不闪烁）—— 选集左右切范围 / 切源按测速排序后刷新。
     * checkedIndex 同时更新（À la static 绘制，选中态随数据重算）。
     */
    void setData(List<JcDialogItem> newItems, int newCheckedIndex) {
        items.clear();
        items.addAll(newItems);
        checkedIndex = newCheckedIndex;
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public JcDialogItem getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        View row = convertView != null
                ? convertView
                : inflater.inflate(R.layout.jc_dialog_row, parent, false);
        if (convertView == null) {
            // 行左右内边距运行时设置, 见 JcDialog#contentPaddingX 的说明
            // (布局里写 ?attr/dialogPreferredPadding 会在非 AppCompat 壳主题下 inflate 崩溃)。
            ViewCompat.setPaddingRelative(row, padX, row.getPaddingTop(),
                    padX, row.getPaddingBottom());
        }
        JcDialogItem item = items.get(position);

        ImageView radio = row.findViewById(R.id.jc_row_radio);
        if (checkable) {
            radio.setVisibility(View.VISIBLE);
            radio.setImageResource(position == checkedIndex
                    ? R.drawable.jc_dialog_radio_on : R.drawable.jc_dialog_radio_off);
        } else {
            radio.setVisibility(View.GONE);
        }

        TextView text = row.findViewById(R.id.jc_row_text);
        text.setText(item.text);

        TextView tag = row.findViewById(R.id.jc_row_tag);
        if (item.tag != null && !item.tag.isEmpty()) {
            tag.setText(item.tag);
            tag.setVisibility(View.VISIBLE);
        } else {
            tag.setVisibility(View.GONE);
        }

        // 无障碍: 整行朗读 主文字+tag
        row.setContentDescription(item.tag == null
                ? item.text : item.text + "，" + item.tag);
        return row;
    }
}
