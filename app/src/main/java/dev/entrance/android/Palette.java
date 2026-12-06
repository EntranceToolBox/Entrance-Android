package dev.entrance.android;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

final class Palette {
    final boolean dark;
    final int background;
    final int surface;
    final int text;
    final int subdued;
    final int primary;
    final int onPrimary;
    final int secondary;
    final int onSecondary;
    final int outline;
    final int danger;

    Palette(Context context) {
        dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (Build.VERSION.SDK_INT >= 31) {
            background = context.getColor(dark
                    ? android.R.color.system_neutral1_900 : android.R.color.system_neutral1_10);
            surface = context.getColor(dark
                    ? android.R.color.system_neutral2_800 : android.R.color.system_neutral2_50);
            text = context.getColor(dark
                    ? android.R.color.system_neutral1_100 : android.R.color.system_neutral1_900);
            subdued = context.getColor(dark
                    ? android.R.color.system_neutral2_200 : android.R.color.system_neutral2_700);
            primary = context.getColor(dark
                    ? android.R.color.system_accent1_200 : android.R.color.system_accent1_600);
            onPrimary = context.getColor(dark
                    ? android.R.color.system_accent1_800 : android.R.color.system_accent1_0);
            secondary = context.getColor(dark
                    ? android.R.color.system_accent2_700 : android.R.color.system_accent2_100);
            onSecondary = context.getColor(dark
                    ? android.R.color.system_accent2_100 : android.R.color.system_accent2_900);
            outline = context.getColor(dark
                    ? android.R.color.system_neutral2_500 : android.R.color.system_neutral2_400);
        } else {
            background = color(dark ? "#101715" : "#F7FBF8");
            surface = color(dark ? "#202C28" : "#E7EFEB");
            text = color(dark ? "#E3EBE7" : "#14201C");
            subdued = color(dark ? "#BCCAC2" : "#44554E");
            primary = color(dark ? "#88D5C3" : "#17695D");
            onPrimary = color(dark ? "#003830" : "#FFFFFF");
            secondary = color(dark ? "#344B42" : "#CEE8DC");
            onSecondary = color(dark ? "#D9EFE5" : "#102D24");
            outline = color(dark ? "#82968B" : "#71837A");
        }
        danger = color(dark ? "#FFB4AB" : "#BA1A1A");
    }

    JSONObject asJson() throws JSONException {
        return new JSONObject()
                .put("dark", dark)
                .put("background", hex(background))
                .put("surface", hex(surface))
                .put("text", hex(text))
                .put("subdued", hex(subdued))
                .put("primary", hex(primary))
                .put("onPrimary", hex(onPrimary))
                .put("danger", hex(danger));
    }

    private static String hex(int value) {
        return String.format(Locale.ROOT, "#%06x", value & 0xFFFFFF);
    }

    private static int color(String value) {
        return Color.parseColor(value);
    }
}
