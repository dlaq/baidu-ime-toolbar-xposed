package app.moli.strokelookup;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Full-featured offline Chinese stroke-order lookup activity.
 * Supports direct CJK characters, pinyin search, 5-stroke prefix search, favorites, and history.
 */
public final class MainActivity extends Activity {
    private static final String QUICK_TRICKY = "兜爽鼎凸凹必贯肃火方万乃匕出重母戈脊";

    private StrokeDict dict;
    private HanziGraphicsStore graphicsStore;
    private HistoryStore historyStore;
    private boolean darkTheme;

    private ScrollView scrollView;
    private LinearLayout contentCol;
    private EditText searchInput;
    private LinearLayout matchSection;
    private TextView matchHeader;
    private LinearLayout matchGrid;
    private StrokeCardController cardController;
    private LinearLayout emptySections;
    private LinearLayout favGrid;
    private LinearLayout historyGrid;
    private LinearLayout trickyGrid;
    private TextView emptyHint;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        darkTheme = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;

        try {
            dict = StrokeDict.get(this);
        } catch (Throwable t) {
            Toast.makeText(this, "字库加载失败: " + t.getMessage(), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        graphicsStore = HanziGraphicsStore.get(this);
        historyStore = new HistoryStore(this);

        buildUi();
        configureSystemBars();
        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private void configureSystemBars() {
        Window win = getWindow();
        if (win == null) {
            return;
        }
        win.setStatusBarColor(Color.TRANSPARENT);
        win.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            win.setDecorFitsSystemWindows(false);
            View decor = win.getDecorView();
            if (decor != null) {
                decor.post(() -> {
                    try {
                        WindowInsetsController ctrl = decor.getWindowInsetsController();
                        if (ctrl != null) {
                            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                            ctrl.setSystemBarsAppearance(darkTheme ? 0 : mask, mask);
                        }
                    } catch (Throwable ignored) {
                    }
                });
            }
        }
    }

    private void buildUi() {
        FrameLayout outer = new FrameLayout(this);
        outer.setBackgroundColor(darkTheme ? 0xFF161920 : 0xFFF4F6FA);

        scrollView = new ScrollView(this);
        scrollView.setClipToPadding(false);

        contentCol = new LinearLayout(this);
        contentCol.setOrientation(LinearLayout.VERTICAL);
        contentCol.setPadding(dp(14), dp(10), dp(14), dp(24));

        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int maxW = Math.min(screenWidth, dp(640));
        FrameLayout.LayoutParams colLp = new FrameLayout.LayoutParams(maxW, ViewGroup.LayoutParams.WRAP_CONTENT);
        colLp.gravity = Gravity.CENTER_HORIZONTAL;
        scrollView.addView(contentCol, colLp);
        outer.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        outer.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets sys = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                scrollView.setPadding(sys.left, sys.top, sys.right, sys.bottom);
            } else {
                scrollView.setPadding(
                        insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        // Top bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.bottomMargin = dp(10);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("查笔顺");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(textPrimary());
        titleCol.addView(title);

        TextView sub = new TextView(this);
        String vecInfo = graphicsStore != null ? "含逐笔矢量动画" : "离线笔顺码表";
        sub.setText("离线 " + dict.size() + " 字 · " + vecInfo);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setTextColor(textSecondary());
        titleCol.addView(sub);
        topBar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView ruleBtn = makeChipBtn("规则", chipBg(), textPrimary());
        ruleBtn.setOnClickListener(v -> showRuleDialog());
        topBar.addView(ruleBtn);
        contentCol.addView(topBar, topLp);

        // Search box card
        LinearLayout searchCard = new LinearLayout(this);
        searchCard.setOrientation(LinearLayout.HORIZONTAL);
        searchCard.setGravity(Gravity.CENTER_VERTICAL);
        searchCard.setPadding(dp(12), dp(6), dp(8), dp(6));
        searchCard.setBackground(roundedBg(cardBg(), dp(14), cardBorder(), dp(1)));

        searchInput = new EditText(this);
        searchInput.setHint("输入汉字、拼音(如 dou)或笔顺(如 325)");
        searchInput.setHintTextColor(textSecondary());
        searchInput.setTextColor(textPrimary());
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        searchInput.setBackground(null);
        searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                onQueryChanged(s.toString());
            }
        });
        searchCard.addView(searchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pasteBtn = makeChipBtn("粘贴", accentBgSoft(), 0xFF377EF7);
        pasteBtn.setOnClickListener(v -> pasteFromClipboard());
        LinearLayout.LayoutParams pasteLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pasteLp.rightMargin = dp(6);
        searchCard.addView(pasteBtn, pasteLp);

        TextView clearBtn = makeChipBtn("清空", chipBg(), textSecondary());
        clearBtn.setOnClickListener(v -> searchInput.setText(""));
        searchCard.addView(clearBtn);

        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.bottomMargin = dp(10);
        contentCol.addView(searchCard, scLp);

        // Candidate match section (for pinyin / stroke prefix queries)
        matchSection = new LinearLayout(this);
        matchSection.setOrientation(LinearLayout.VERTICAL);
        matchSection.setVisibility(View.GONE);
        matchHeader = new TextView(this);
        matchHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        matchHeader.setTextColor(textSecondary());
        matchHeader.setPadding(dp(2), 0, 0, dp(6));
        matchSection.addView(matchHeader);
        matchGrid = new LinearLayout(this);
        matchGrid.setOrientation(LinearLayout.VERTICAL);
        matchSection.addView(matchGrid);
        LinearLayout.LayoutParams msLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msLp.bottomMargin = dp(10);
        contentCol.addView(matchSection, msLp);

        // Empty-query notice
        emptyHint = new TextView(this);
        emptyHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        emptyHint.setTextColor(textSecondary());
        emptyHint.setPadding(dp(4), dp(8), dp(4), dp(8));
        emptyHint.setVisibility(View.GONE);
        contentCol.addView(emptyHint);

        // Stroke detail card
        cardController = new StrokeCardController(
                this, dict, graphicsStore, historyStore, false, darkTheme,
                (cp, fav) -> refreshEmptySections());
        cardController.getView().setVisibility(View.GONE);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(12);
        contentCol.addView(cardController.getView(), cardLp);

        // Empty-state sections (favorites, history, common tricky chars)
        emptySections = new LinearLayout(this);
        emptySections.setOrientation(LinearLayout.VERTICAL);

        favGrid = new LinearLayout(this);
        favGrid.setOrientation(LinearLayout.VERTICAL);
        emptySections.addView(favGrid);

        historyGrid = new LinearLayout(this);
        historyGrid.setOrientation(LinearLayout.VERTICAL);
        emptySections.addView(historyGrid);

        trickyGrid = new LinearLayout(this);
        trickyGrid.setOrientation(LinearLayout.VERTICAL);
        emptySections.addView(trickyGrid);

        contentCol.addView(emptySections);
        setContentView(outer);
        refreshEmptySections();
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null) {
            text = intent.getStringExtra("text");
        }
        if (text != null && !text.trim().isEmpty()) {
            searchInput.setText(text.trim());
            searchInput.setSelection(searchInput.getText().length());
        }
    }

    private void pasteFromClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) {
            Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence cs = clip.getItemAt(0).coerceToText(this);
        if (cs != null && cs.length() > 0) {
            String s = cs.toString().trim();
            searchInput.setText(s);
            searchInput.setSelection(s.length());
        } else {
            Toast.makeText(this, "剪贴板无可用文本", Toast.LENGTH_SHORT).show();
        }
    }

    private void onQueryChanged(String raw) {
        String q = raw == null ? "" : raw.trim();
        if (q.isEmpty()) {
            matchSection.setVisibility(View.GONE);
            emptyHint.setVisibility(View.GONE);
            cardController.getView().setVisibility(View.GONE);
            emptySections.setVisibility(View.VISIBLE);
            refreshEmptySections();
            return;
        }

        emptySections.setVisibility(View.GONE);
        // 1. Direct CJK characters in query
        List<StrokeDict.Entry> cjkHits = dict.extractKnownCjk(q, 16);
        if (!cjkHits.isEmpty()) {
            matchSection.setVisibility(View.GONE);
            emptyHint.setVisibility(View.GONE);
            cardController.showEntries(cjkHits, 0, true);
            return;
        }

        // 2. Stroke prefix search (digits 1-5 or 5-stroke glyphs 一丨丿丶乙)
        String strokeNorm = StrokeDict.normalizeStrokeQuery(q);
        boolean pureStroke = !strokeNorm.isEmpty() && isPureStrokeInput(q);
        if (pureStroke) {
            List<StrokeDict.Entry> hits = dict.searchByStrokePrefix(q, 36);
            showCandidateHits("笔顺前缀「" + StrokeDict.toDigits(strokeNorm) + "」匹配（点选查看）：", hits);
            return;
        }

        // 3. Pinyin search (ASCII letters)
        if (q.matches("[a-zA-ZüÜ\\s]+")) {
            List<StrokeDict.Entry> hits = dict.searchByPinyin(q, 36);
            showCandidateHits("拼音「" + q.toLowerCase() + "」匹配（点选查看）：", hits);
            return;
        }

        matchSection.setVisibility(View.GONE);
        cardController.getView().setVisibility(View.GONE);
        emptyHint.setText("未在离线 8,133 常用汉字库中找到「" + q + "」");
        emptyHint.setVisibility(View.VISIBLE);
    }

    private static boolean isPureStrokeInput(String q) {
        for (int i = 0; i < q.length(); i++) {
            char c = q.charAt(i);
            if (Character.isWhitespace(c)) {
                continue;
            }
            if ("12345一丨丿丶乙hspnzHSPNZ".indexOf(c) < 0) {
                return false;
            }
        }
        return true;
    }

    private void showCandidateHits(String header, List<StrokeDict.Entry> hits) {
        if (hits.isEmpty()) {
            matchSection.setVisibility(View.GONE);
            cardController.getView().setVisibility(View.GONE);
            emptyHint.setText("未找到匹配的汉字，请尝试缩短查询或换其他读音");
            emptyHint.setVisibility(View.VISIBLE);
            return;
        }
        emptyHint.setVisibility(View.GONE);
        matchHeader.setText(header);
        matchSection.setVisibility(View.VISIBLE);
        populateCharGrid(matchGrid, hits, false);
        List<StrokeDict.Entry> single = new ArrayList<>(1);
        single.add(hits.get(0));
        cardController.showEntries(single, 0, false);
    }

    private void refreshEmptySections() {
        favGrid.removeAllViews();
        List<Integer> favs = historyStore.getFavorites();
        if (!favs.isEmpty()) {
            List<StrokeDict.Entry> list = entriesFromCps(favs);
            if (!list.isEmpty()) {
                addSectionHeader(favGrid, "易错字收藏（长按移除）", null, null);
                populateCharGrid(favGrid, list, true);
            }
        }

        historyGrid.removeAllViews();
        List<Integer> hist = historyStore.getHistory();
        if (!hist.isEmpty()) {
            List<StrokeDict.Entry> list = entriesFromCps(hist);
            if (!list.isEmpty()) {
                addSectionHeader(historyGrid, "最近查询", "清空", v -> {
                    historyStore.clearHistory();
                    refreshEmptySections();
                });
                populateCharGrid(historyGrid, list, false);
            }
        }

        trickyGrid.removeAllViews();
        List<StrokeDict.Entry> tricky = dict.extractKnownCjk(QUICK_TRICKY, 24);
        if (!tricky.isEmpty()) {
            addSectionHeader(trickyGrid, "常见易错笔顺速查", null, null);
            populateCharGrid(trickyGrid, tricky, false);
        }
    }

    private List<StrokeDict.Entry> entriesFromCps(List<Integer> cps) {
        List<StrokeDict.Entry> out = new ArrayList<>();
        for (int cp : cps) {
            StrokeDict.Entry e = dict.lookup(cp);
            if (e != null) {
                out.add(e);
            }
        }
        return out;
    }

    private void addSectionHeader(LinearLayout parent, String title, String actionLabel, View.OnClickListener onAction) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(6);

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(textSecondary());
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (actionLabel != null && onAction != null) {
            TextView act = new TextView(this);
            act.setText(actionLabel);
            act.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            act.setTextColor(0xFF377EF7);
            act.setPadding(dp(8), dp(2), dp(2), dp(2));
            act.setOnClickListener(onAction);
            row.addView(act);
        }
        parent.addView(row, lp);
    }

    private void populateCharGrid(LinearLayout container, List<StrokeDict.Entry> items, boolean longClickRemoveFav) {
        if (container == matchGrid) {
            container.removeAllViews();
        }
        int cols = 6;
        LinearLayout row = null;
        for (int i = 0; i < items.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(6);
                container.addView(row, rlp);
            }
            StrokeDict.Entry e = items.get(i);
            TextView tile = new TextView(this);
            tile.setText(e.getCharString());
            tile.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            tile.setTypeface(Typeface.DEFAULT_BOLD);
            tile.setTextColor(textPrimary());
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(4), dp(9), dp(4), dp(9));
            tile.setBackground(roundedBg(cardBg(), dp(10), cardBorder(), dp(1)));
            tile.setOnClickListener(v -> {
                List<StrokeDict.Entry> single = new ArrayList<>(1);
                single.add(e);
                cardController.showEntries(single, 0, true);
                if (container != matchGrid) {
                    searchInput.setText(e.getCharString());
                    searchInput.setSelection(e.getCharString().length());
                }
            });
            if (longClickRemoveFav) {
                tile.setOnLongClickListener(v -> {
                    historyStore.removeFavorite(e.codePoint);
                    Toast.makeText(this, "已从收藏移除「" + e.getCharString() + "」", Toast.LENGTH_SHORT).show();
                    refreshEmptySections();
                    return true;
                });
            }
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if ((i % cols) < cols - 1) {
                tlp.rightMargin = dp(6);
            }
            row.addView(tile, tlp);
        }
        int rem = items.size() % cols;
        if (rem != 0 && row != null) {
            for (int k = rem; k < cols; k++) {
                View spacer = new View(this);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, 1, 1f);
                if (k < cols - 1) {
                    slp.rightMargin = dp(6);
                }
                row.addView(spacer, slp);
            }
        }
    }

    private void showRuleDialog() {
        String msg = "五笔画分类（对齐国家标准笔顺 & 百度输入法9键）：\n\n"
                + "1  一  横（含提 ㇀）\n"
                + "2  丨  竖（含竖钩 亅）\n"
                + "3  丿  撇\n"
                + "4  丶  点（含捺 ㇏）\n"
                + "5  乙  折（含横折、竖折、横钩、弯钩、斜钩等）\n\n"
                + "快捷用法：\n"
                + "• 在任意 App 长按选字 → 点击「查笔顺」即可弹窗查看\n"
                + "• 下拉控制中心可添加「查笔顺」快捷磁贴\n"
                + "• 支持直接输汉字、拼音（如 dou）或五笔画数字（如 325）\n\n"
                + "数据致谢：Conway Stroke Data (CC0/CC-BY-4.0)、單手筆順輸入法 (GPL-3.0+)、Make Me a Hanzi (Arphic PL/LGPL)。";
        new AlertDialog.Builder(this)
                .setTitle("五笔画规则与说明")
                .setMessage(msg)
                .setPositiveButton("知道了", null)
                .show();
    }

    private TextView makeChipBtn(String text, int bg, int fg) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(fg);
        tv.setPadding(dp(11), dp(7), dp(11), dp(7));
        tv.setBackground(roundedBg(bg, dp(10), 0, 0));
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

    private int cardBg() { return darkTheme ? 0xFF232730 : 0xFFFFFFFF; }
    private int cardBorder() { return darkTheme ? 0xFF343B48 : 0xFFE5EAF2; }
    private int chipBg() { return darkTheme ? 0xFF313744 : 0xFFE8ECF4; }
    private int accentBgSoft() { return darkTheme ? 0xFF1F3354 : 0xFFE8F1FF; }
    private int textPrimary() { return darkTheme ? 0xFFF2F4F8 : 0xFF1E242E; }
    private int textSecondary() { return darkTheme ? 0xFFA2AAB8 : 0xFF667085; }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
