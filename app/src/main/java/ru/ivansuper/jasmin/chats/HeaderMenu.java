package ru.ivansuper.jasmin.chats;

import android.annotation.TargetApi;
import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ListPopupWindow;
import android.widget.TextView;

import ru.ivansuper.jasmin.UAdapter;

/** The chat header's three-dot menu: drops down from the button, as wide as its longest line (after QipIM's WideMenu). */
@TargetApi(19)
final class HeaderMenu {
    static final boolean SUPPORTED = Build.VERSION.SDK_INT >= 19;

    private HeaderMenu() {
    }

    static void show(Activity act, View anchor, final UAdapter items, final AdapterView.OnItemClickListener click) {
        final float dp = act.getResources().getDisplayMetrics().density;
        final int padH = (int) (16 * dp), padV = (int) (11 * dp);
        BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return items.getCount();
            }

            @Override
            public Object getItem(int position) {
                return items.getItem(position);
            }

            @Override
            public long getItemId(int position) {
                return items.getItemId(position);
            }

            @Override
            public boolean areAllItemsEnabled() {
                return false;
            }

            @Override
            public boolean isEnabled(int position) {
                return items.isEnabled(position);
            }

            @Override
            public View getView(int position, View convert, ViewGroup parent) {
                TextView t = convert != null ? (TextView) convert : line(parent.getContext());
                t.setPadding(padH, padV, padH, padV);
                t.setText(items.getItem(position));
                return t;
            }
        };
        TextView probe = line(act);
        float widest = 0;
        for (int i = 0; i < items.getCount(); i++) {
            widest = Math.max(widest, probe.getPaint().measureText(String.valueOf(items.getItem(i))));
        }
        int screen = act.getResources().getDisplayMetrics().widthPixels - (int) (16 * dp);
        int width = Math.max((int) Math.ceil(widest) + 2 * padH + (int) (8 * dp), (int) (200 * dp));
        final ListPopupWindow popup = new ListPopupWindow(act);
        popup.setAdapter(adapter);
        GradientDrawable back = new GradientDrawable();
        back.setColor(0xFF2B2B2B);
        back.setCornerRadius(2 * dp);
        back.setStroke(Math.max(1, (int) dp), 0xFF505050);
        popup.setBackgroundDrawable(back);
        popup.setAnchorView(anchor);
        popup.setContentWidth(Math.min(width, screen));
        popup.setDropDownGravity(Gravity.END);
        popup.setModal(true);
        popup.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                popup.dismiss();
                click.onItemClick(parent, view, position, id);
            }
        });
        popup.show();
    }

    private static TextView line(android.content.Context c) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        t.setTextColor(0xFFFFFFFF);
        t.setLayoutParams(new android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        t.setSingleLine(false);
        t.setHorizontallyScrolling(false);
        t.setMaxLines(3);
        return t;
    }

    /** Shows a press on a header button. */
    static void ripple(View v) {
        if (Build.VERSION.SDK_INT >= 21) {
            TypedValue t = new TypedValue();
            if (v.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, t, true) && t.resourceId != 0) {
                v.setBackgroundResource(t.resourceId);
            }
        }
    }
}
