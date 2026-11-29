package edu.purdue.cs536.eval;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * BONUS-PartD: the options a run is recorded with, chosen in the "Name this run" dialog and sent
 * to the app under test with the run (it applies and remembers them before the run starts, as if
 * set with its own switches). Defaults are the last options used for that kind of run.
 * <ul>
 *   <li>Video (SA-ZL Video Stream): {@code adaptive_bitrate}, {@code age_drops}.</li>
 *   <li>AI (SA-ZL AI Notes): {@code model} (claude-opus-5-5 / claude-sonnet-5-5), {@code threads},
 *       {@code compress}, {@code smooth}.</li>
 * </ul>
 */
final class PartDOptions {
    static final String OPUS = "claude-opus-5-5";
    static final String SONNET = "claude-sonnet-5-5";

    private final Context context;
    private final String kind;
    private final SharedPreferences prefs;
    private final LinearLayout view;
    private Switch adaptiveBitrate;
    private Switch ageDrops;
    private RadioButton sonnet;
    private Switch threads;
    private Switch compress;
    private Switch smooth;

    PartDOptions(Context context, String kind) {
        this.context = context;
        this.kind = kind;
        this.prefs = context.getSharedPreferences("part_d", Context.MODE_PRIVATE);
        view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(0, dp(12), 0, 0);
        TextView title = new TextView(context);
        title.setText("Part D options");
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        view.addView(title);
        if ("video".equals(kind)) {
            adaptiveBitrate = addSwitch("Adaptive Bitrate", "video_adaptive_bitrate");
            ageDrops = addSwitch("Age-Based Drops", "video_age_drops");
        } else {
            RadioGroup models = new RadioGroup(context);
            models.setOrientation(RadioGroup.HORIZONTAL);
            RadioButton opus = radio("Opus 5.5");
            sonnet = radio("Sonnet 5.5");
            models.addView(opus);
            models.addView(sonnet);
            (SONNET.equals(prefs.getString("ai_model", OPUS)) ? sonnet : opus).setChecked(true);
            view.addView(models);
            threads = addSwitch("Message threads", "ai_threads");
            compress = addSwitch("Compress photos", "ai_compress");
            smooth = addSwitch("Smooth text", "ai_smooth");
        }
    }

    View view() {
        return view;
    }

    /** The chosen options (also remembered as the next defaults). */
    JSONObject chosen() {
        JSONObject o = new JSONObject();
        SharedPreferences.Editor e = prefs.edit();
        try {
            if ("video".equals(kind)) {
                o.put("adaptive_bitrate", adaptiveBitrate.isChecked()).put("age_drops", ageDrops.isChecked());
                e.putBoolean("video_adaptive_bitrate", adaptiveBitrate.isChecked())
                        .putBoolean("video_age_drops", ageDrops.isChecked());
            } else {
                String model = sonnet.isChecked() ? SONNET : OPUS;
                o.put("model", model).put("threads", threads.isChecked())
                        .put("compress", compress.isChecked()).put("smooth", smooth.isChecked());
                e.putString("ai_model", model).putBoolean("ai_threads", threads.isChecked())
                        .putBoolean("ai_compress", compress.isChecked()).putBoolean("ai_smooth", smooth.isChecked());
            }
        } catch (JSONException ignored) {
            // put() with a string key and a plain value doesn't throw
        }
        e.apply();
        return o;
    }

    /** The options as launch extras for the app under test. */
    static void addExtras(Intent launch, String kind, JSONObject o) {
        if (o == null) return;
        if ("video".equals(kind)) {
            launch.putExtra("adaptive_bitrate", o.optBoolean("adaptive_bitrate"))
                    .putExtra("age_drops", o.optBoolean("age_drops"));
        } else {
            launch.putExtra("model", o.optString("model", OPUS))
                    .putExtra("threads", o.optBoolean("threads"))
                    .putExtra("compress", o.optBoolean("compress"))
                    .putExtra("smooth", o.optBoolean("smooth"));
        }
    }

    private Switch addSwitch(String text, String key) {
        Switch s = new Switch(context);
        s.setText(text);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        s.setChecked(prefs.getBoolean(key, false));
        view.addView(s);
        return s;
    }

    private RadioButton radio(String text) {
        RadioButton b = new RadioButton(context);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setId(View.generateViewId());
        return b;
    }

    private int dp(int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
