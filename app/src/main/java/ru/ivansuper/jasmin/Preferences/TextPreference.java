package ru.ivansuper.jasmin.Preferences;

import android.content.Context;
import android.preference.Preference;
import android.util.AttributeSet;
import android.view.View;
import android.widget.TextView;

/** A plain text among the settings, shown in full however long it is. */
public class TextPreference extends Preference {
    public TextPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        setSelectable(false);
    }

    @Override
    protected void onBindView(View view) {
        super.onBindView(view);
        TextView summary = (TextView) view.findViewById(android.R.id.summary);
        if (summary != null) {
            summary.setMaxLines(100);
        }
    }
}
