package app.moli.strokelookup;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * Translucent floating dialog-style activity triggered from:
 *   - System text selection menu (ACTION_PROCESS_TEXT "查笔顺")
 *   - Share menu (ACTION_SEND)
 *   - Baidu IME hint bar [详] button (app.moli.strokelookup.ACTION_LOOKUP)
 *   - Quick Settings tile (reads clipboard on window focus if launched empty)
 */
public final class ProcessTextActivity extends Activity {
    private StrokeDict dict;
    private HanziGraphicsStore graphicsStore;
    private HistoryStore historyStore;
    private boolean darkTheme;

    private FrameLayout backdrop;
    private LinearLayout dialogCard;
    private StrokeCardController cardController;
    private LinearLayout fallbackInputRow;
    private EditText inlineInput;
    private TextView statusNote;

    private String pendingQuery = "";
    private boolean launchedEmpty = false;
    private boolean clipboardCheckedOnFocus = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        darkTheme = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;

        try {
            dict = StrokeDict.get(this);
        } catch (Throwable t) {
            Toast.makeText(this, "字库加载失败", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        graphicsStore = HanziGraphicsStore.get(this);
        historyStore = new HistoryStore(this);

        buildUi();
        applyIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        clipboardCheckedOnFocus = false;
        applyIntent(intent);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && launchedEmpty && !clipboardCheckedOnFocus) {
            clipboardCheckedOnFocus = true;
            tryReadClipboard();
        }
    }

    private void buildUi() {
        backdrop = new FrameLayout(this);
        backdrop.setBackgroundColor(0x00000000);
        backdrop.setOnClickListener(v -> finish());

        int screenW = getResources().getDisplayMetrics().widthPixels;
        int cardW = Math.min(screenW - dp(24), dp(500));

        dialogCard = new LinearLayout(this);
        dialogCard.setOrientation(LinearLayout.VERTICAL);
        dialogCard.setPadding(dp(12), dp(10), dp(12), dp(12));
        dialogCard.setBackground(roundedBg(darkTheme ? 0xFF1C2028 : 0xFFF7F9FC, dp(18),
                darkTheme ? 0xFF343B48 : 0xFFDCE3EE, dp(1)));
        dialogCard.setClickable(true);

        // Top action bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.bottomMargin = dp(8);

        TextView title = new TextView(this);
        title.setText("查笔顺");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(textPrimary());
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView fullBtn = makeChip("完整版", darkTheme ? 0xFF1F3354 : 0xFFE8F1FF, 0xFF377EF7);
        fullBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, MainActivity.class);
            if (!pendingQuery.isEmpty()) {
                i.putExtra("text", pendingQuery);
            }
            startActivity(i);
            finish();
        });
        LinearLayout.LayoutParams fullLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fullLp.rightMargin = dp(6);
        topBar.addView(fullBtn, fullLp);

        TextView closeBtn = makeChip("✕", darkTheme ? 0xFF313744 : 0xFFE8ECF4, textSecondary());
        closeBtn.setOnClickListener(v -> finish());
        topBar.addView(closeBtn);
        dialogCard.addView(topBar, topLp);

        // Inline input fallback (shown when launched empty with no clipboard CJK)
        fallbackInputRow = new LinearLayout(this);
        fallbackInputRow.setOrientation(LinearLayout.HORIZONTAL);
        fallbackInputRow.setGravity(Gravity.CENTER_VERTICAL);
        fallbackInputRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams fiLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fiLp.bottomMargin = dp(8);

        inlineInput = new EditText(this);
        inlineInput.setHint("输入或粘贴要查笔顺的汉字");
        inlineInput.setHintTextColor(textSecondary());
        inlineInput.setTextColor(textPrimary());
        inlineInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        inlineInput.setSingleLine(true);
        inlineInput.setPadding(dp(10), dp(8), dp(10), dp(8));
        inlineInput.setBackground(roundedBg(darkTheme ? 0xFF252A34 : 0xFFFFFFFF, dp(10),
                darkTheme ? 0xFF343B48 : 0xFFDCE3EE, dp(1)));
        LinearLayout.LayoutParams iiLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        iiLp.rightMargin = dp(6);
        fallbackInputRow.addView(inlineInput, iiLp);

        TextView goBtn = makeChip("查询", 0xFF377EF7, 0xFFFFFFFF);
        goBtn.setOnClickListener(v -> showQuery(inlineInput.getText().toString()));
        fallbackInputRow.addView(goBtn);
        dialogCard.addView(fallbackInputRow, fiLp);

        statusNote = new TextView(this);
        statusNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusNote.setTextColor(textSecondary());
        statusNote.setPadding(dp(4), dp(6), dp(4), dp(6));
        statusNote.setVisibility(View.GONE);
        dialogCard.addView(statusNote);

        // Scrollable card body
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        cardController = new StrokeCardController(this, dict, graphicsStore, historyStore, true, darkTheme, null);
        sv.addView(cardController.getView());
        dialogCard.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = Gravity.CENTER;
        backdrop.addView(dialogCard, cardLp);

        backdrop.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets sys = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                backdrop.setPadding(sys.left + dp(8), sys.top + dp(12), sys.right + dp(8), sys.bottom + dp(12));
            } else {
                backdrop.setPadding(
                        insets.getSystemWindowInsetLeft() + dp(8),
                        insets.getSystemWindowInsetTop() + dp(12),
                        insets.getSystemWindowInsetRight() + dp(8),
                        insets.getSystemWindowInsetBottom() + dp(12));
            }
            return insets;
        });

        setContentView(backdrop);
    }

    private void applyIntent(Intent intent) {
        String text = null;
        if (intent != null) {
            CharSequence cs = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
            if (cs != null) {
                text = cs.toString();
            }
            if (text == null || text.trim().isEmpty()) {
                text = intent.getStringExtra(Intent.EXTRA_TEXT);
            }
            if (text == null || text.trim().isEmpty()) {
                text = intent.getStringExtra("text");
            }
        }
        if (text != null && !text.trim().isEmpty()) {
            launchedEmpty = false;
            showQuery(text.trim());
        } else {
            launchedEmpty = true;
            fallbackInputRow.setVisibility(View.VISIBLE);
            cardController.getView().setVisibility(View.GONE);
            statusNote.setText("请输入汉字，或复制汉字后点击右上角「完整版」");
            statusNote.setVisibility(View.VISIBLE);
        }
    }

    private void tryReadClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0) {
                    CharSequence cs = clip.getItemAt(0).coerceToText(this);
                    if (cs != null && !dict.extractKnownCjk(cs, 1).isEmpty()) {
                        showQuery(cs.toString().trim());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void showQuery(String text) {
        pendingQuery = text == null ? "" : text.trim();
        List<StrokeDict.Entry> hits = dict.extractKnownCjk(pendingQuery, 12);
        if (hits.isEmpty()) {
            fallbackInputRow.setVisibility(View.VISIBLE);
            cardController.getView().setVisibility(View.GONE);
            statusNote.setText(pendingQuery.isEmpty()
                    ? "请输入汉字"
                    : "未在离线 8,133 字库中找到可查询的汉字：「" + pendingQuery + "」");
            statusNote.setVisibility(View.VISIBLE);
            return;
        }
        fallbackInputRow.setVisibility(View.GONE);
        statusNote.setVisibility(View.GONE);
        cardController.showEntries(hits, 0, true);
    }

    private TextView makeChip(String text, int bg, int fg) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(fg);
        tv.setPadding(dp(10), dp(6), dp(10), dp(6));
        tv.setBackground(roundedBg(bg, dp(9), 0, 0));
        return tv;
    }

    private GradientDrawable roundedBg(int fill, int radiusPx, int strokeColor, int strokeW) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(radiusPx);
        if (strokeW > 0) {
            gd.setStroke(strokeW, strokeColor);
        }
        return gd;
    }

    private int textPrimary() { return darkTheme ? 0xFFF2F4F8 : 0xFF1E242E; }
    private int textSecondary() { return darkTheme ? 0xFFA2AAB8 : 0xFF667085; }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
