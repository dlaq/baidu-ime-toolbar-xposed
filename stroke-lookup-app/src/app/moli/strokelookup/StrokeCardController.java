package app.moli.strokelookup;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared stroke-order detail card controller used by both MainActivity and ProcessTextActivity.
 */
public final class StrokeCardController {
    public interface Listener {
        void onFavoriteChanged(int cp, boolean isFavorite);
    }

    private final Context context;
    private final StrokeDict dict;
    private final HanziGraphicsStore graphicsStore;
    private final HistoryStore historyStore;
    private final boolean compact;
    private final boolean darkTheme;
    private final Listener listener;

    private final LinearLayout root;
    private final HorizontalScrollView charStripScroll;
    private final LinearLayout charStripRow;

    private final TextView bigCharView;
    private final TextView pinyinBadge;
    private final TextView countBadge;
    private final TextView favBtn;
    private final TextView copyBtn;

    private final StrokeCanvasView canvasView;
    private final TextView replayBtn;
    private final TextView prevBtn;
    private final TextView playPauseBtn;
    private final TextView nextBtn;
    private final TextView numToggleBtn;
    private final TextView speedBtn;

    private final TextView stepCallout;
    private final TextView trickyBanner;
    private final LinearLayout pillsContainer;
    private final LinearLayout drillRow;
    private final TextView drillStatus;
    private final TextView footerRule;

    private final List<TextView> pillViews = new ArrayList<>();
    private final TextView[] drillButtons = new TextView[5];

    private List<StrokeDict.Entry> entries = new ArrayList<>();
    private int activeEntryIdx = 0;
    private StrokeDict.Entry currentEntry;
    private int speedIdx = 1; // 0=慢(0.6x), 1=中(1.0x), 2=快(1.7x)
    private static final float[] SPEEDS = {0.6f, 1.0f, 1.7f};
    private static final String[] SPEED_LABELS = {"慢速", "中速", "快速"};
    private static final char[] DRILL_CODES = {'h', 's', 'p', 'n', 'z'};
    private static final String[] DRILL_LABELS = {"1 一", "2 丨", "3 丿", "4 丶", "5 乙"};

    private int drillStep = 0;
    private int wrongFlashIdx = -1;

    public StrokeCardController(Context context,
                                StrokeDict dict,
                                HanziGraphicsStore graphicsStore,
                                HistoryStore historyStore,
                                boolean compact,
                                boolean darkTheme,
                                Listener listener) {
        this.context = context;
        this.dict = dict;
        this.graphicsStore = graphicsStore;
        this.historyStore = historyStore;
        this.compact = compact;
        this.darkTheme = darkTheme;
        this.listener = listener;

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));
        root.setBackground(roundedBg(cardBg(), dp(16), cardBorder(), dp(1)));

        // Multi-char strip
        charStripScroll = new HorizontalScrollView(context);
        charStripScroll.setHorizontalScrollBarEnabled(false);
        charStripScroll.setVisibility(View.GONE);
        charStripRow = new LinearLayout(context);
        charStripRow.setOrientation(LinearLayout.HORIZONTAL);
        charStripScroll.addView(charStripRow);
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stripLp.bottomMargin = dp(8);
        root.addView(charStripScroll, stripLp);

        // Header row
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        bigCharView = new TextView(context);
        bigCharView.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 28 : 34);
        bigCharView.setTextColor(textPrimary());
        bigCharView.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams bigLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bigLp.rightMargin = dp(10);
        header.addView(bigCharView, bigLp);

        LinearLayout metaCol = new LinearLayout(context);
        metaCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);

        LinearLayout badgeRow = new LinearLayout(context);
        badgeRow.setOrientation(LinearLayout.HORIZONTAL);
        badgeRow.setGravity(Gravity.CENTER_VERTICAL);

        pinyinBadge = makeTagView("", accentBgSoft(), 0xFF377EF7);
        pinyinBadge.setSingleLine(true);
        LinearLayout.LayoutParams pyLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pyLp.rightMargin = dp(6);
        badgeRow.addView(pinyinBadge, pyLp);

        countBadge = makeTagView("", chipBg(), textSecondary());
        countBadge.setSingleLine(true);
        badgeRow.addView(countBadge);
        metaCol.addView(badgeRow);
        header.addView(metaCol, metaLp);

        favBtn = makeActionBtn("☆", chipBg(), textPrimary());
        favBtn.setOnClickListener(v -> {
            if (currentEntry != null) {
                boolean fav = historyStore.toggleFavorite(currentEntry.codePoint);
                updateFavButton();
                Toast.makeText(context, fav ? "已加入易错字收藏" : "已取消收藏", Toast.LENGTH_SHORT).show();
                if (listener != null) {
                    listener.onFavoriteChanged(currentEntry.codePoint, fav);
                }
            }
        });
        LinearLayout.LayoutParams favLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        favLp.rightMargin = dp(6);
        header.addView(favBtn, favLp);

        copyBtn = makeActionBtn("复制", accentBgSoft(), 0xFF377EF7);
        copyBtn.setOnClickListener(v -> copyCurrentCode());
        header.addView(copyBtn);

        root.addView(header);

        // Mi-zi-ge canvas
        int canvasDp = compact ? 152 : 194;
        canvasView = new StrokeCanvasView(context);
        canvasView.setDarkTheme(darkTheme);
        canvasView.setListener((stepIndex, totalStrokes, playing) -> updateStepUi(stepIndex, totalStrokes, playing));
        LinearLayout.LayoutParams canvasLp = new LinearLayout.LayoutParams(dp(canvasDp), dp(canvasDp));
        canvasLp.gravity = Gravity.CENTER_HORIZONTAL;
        canvasLp.topMargin = dp(10);
        canvasLp.bottomMargin = dp(8);
        root.addView(canvasView, canvasLp);

        // Playback controls row
        LinearLayout ctrlRow = new LinearLayout(context);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        ctrlRow.setGravity(Gravity.CENTER);

        replayBtn = makeCtrlBtn("重播");
        replayBtn.setOnClickListener(v -> canvasView.replay());
        prevBtn = makeCtrlBtn("◀");
        prevBtn.setOnClickListener(v -> canvasView.stepPrev());
        playPauseBtn = makeCtrlBtn("播放");
        playPauseBtn.setOnClickListener(v -> {
            if (canvasView.isPlaying()) {
                canvasView.pause();
            } else {
                if (canvasView.getCurrentStep() >= canvasView.getTotalStrokes() - 1) {
                    canvasView.replay();
                } else {
                    canvasView.play();
                }
            }
        });
        nextBtn = makeCtrlBtn("▶");
        nextBtn.setOnClickListener(v -> canvasView.stepNext());
        numToggleBtn = makeCtrlBtn("序号");
        numToggleBtn.setOnClickListener(v -> {
            boolean next = !canvasView.isShowNumbers();
            canvasView.setShowNumbers(next);
            styleCtrlBtn(numToggleBtn, next);
        });
        speedBtn = makeCtrlBtn(SPEED_LABELS[speedIdx]);
        speedBtn.setOnClickListener(v -> {
            speedIdx = (speedIdx + 1) % SPEEDS.length;
            canvasView.setSpeedMultiplier(SPEEDS[speedIdx]);
            speedBtn.setText(SPEED_LABELS[speedIdx]);
        });

        TextView[] ctrls = {replayBtn, prevBtn, playPauseBtn, nextBtn, numToggleBtn, speedBtn};
        for (int i = 0; i < ctrls.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i < ctrls.length - 1) {
                lp.rightMargin = dp(5);
            }
            ctrlRow.addView(ctrls[i], lp);
        }
        LinearLayout.LayoutParams ctrlRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ctrlRowLp.bottomMargin = dp(8);
        root.addView(ctrlRow, ctrlRowLp);

        // Step callout
        stepCallout = new TextView(context);
        stepCallout.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        stepCallout.setTextColor(textPrimary());
        stepCallout.setGravity(Gravity.CENTER);
        stepCallout.setPadding(dp(10), dp(7), dp(10), dp(7));
        stepCallout.setBackground(roundedBg(chipBg(), dp(10), 0, 0));
        LinearLayout.LayoutParams callLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        callLp.bottomMargin = dp(8);
        root.addView(stepCallout, callLp);

        // Tricky banner
        trickyBanner = new TextView(context);
        trickyBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        trickyBanner.setTextColor(darkTheme ? 0xFFFDE68A : 0xFF92400E);
        trickyBanner.setPadding(dp(10), dp(7), dp(10), dp(7));
        trickyBanner.setBackground(roundedBg(darkTheme ? 0xFF332914 : 0xFFFEF3C7, dp(10), 0, 0));
        trickyBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams trickyLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        trickyLp.bottomMargin = dp(8);
        root.addView(trickyBanner, trickyLp);

        // Stroke pills wrapping grid
        pillsContainer = new LinearLayout(context);
        pillsContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams pillsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pillsLp.bottomMargin = dp(10);
        root.addView(pillsContainer, pillsLp);

        // Interactive Baidu 9-key drill bar
        drillStatus = new TextView(context);
        drillStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        drillStatus.setTextColor(textSecondary());
        drillStatus.setPadding(0, 0, 0, dp(5));
        root.addView(drillStatus);

        drillRow = new LinearLayout(context);
        drillRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 5; i++) {
            final int keyIdx = i;
            TextView btn = new TextView(context);
            btn.setText(DRILL_LABELS[i]);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            btn.setTypeface(Typeface.DEFAULT_BOLD);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(4), dp(9), dp(4), dp(9));
            btn.setOnClickListener(v -> onDrillKeyTapped(keyIdx));
            drillButtons[i] = btn;
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 4) {
                blp.rightMargin = dp(5);
            }
            drillRow.addView(btn, blp);
        }
        LinearLayout.LayoutParams drillLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        drillLp.bottomMargin = dp(8);
        root.addView(drillRow, drillLp);

        // Footer rule reminder
        footerRule = new TextView(context);
        footerRule.setText("1一(含提) · 2丨(含竖钩) · 3丿(撇) · 4丶(含点捺) · 5乙(含折弯钩)");
        footerRule.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        footerRule.setTextColor(textSecondary());
        footerRule.setGravity(Gravity.CENTER);
        root.addView(footerRule);
    }

    public View getView() {
        return root;
    }

    public StrokeDict.Entry getCurrentEntry() {
        return currentEntry;
    }

    public void showEntries(List<StrokeDict.Entry> list, int initialIdx, boolean recordHistory) {
        this.entries = list == null ? new ArrayList<>() : new ArrayList<>(list);
        if (this.entries.isEmpty()) {
            root.setVisibility(View.GONE);
            return;
        }
        root.setVisibility(View.VISIBLE);
        int idx = Math.max(0, Math.min(this.entries.size() - 1, initialIdx));
        rebuildCharStrip();
        selectEntry(idx, recordHistory);
    }

    private void rebuildCharStrip() {
        charStripRow.removeAllViews();
        if (entries.size() <= 1) {
            charStripScroll.setVisibility(View.GONE);
            return;
        }
        charStripScroll.setVisibility(View.VISIBLE);
        for (int i = 0; i < entries.size(); i++) {
            final int idx = i;
            StrokeDict.Entry e = entries.get(i);
            TextView chip = new TextView(context);
            chip.setText(e.getCharString());
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            chip.setPadding(dp(12), dp(6), dp(12), dp(6));
            chip.setOnClickListener(v -> selectEntry(idx, true));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            charStripRow.addView(chip, lp);
        }
    }

    private void selectEntry(int idx, boolean recordHistory) {
        activeEntryIdx = idx;
        currentEntry = entries.get(idx);
        if (recordHistory) {
            historyStore.addHistory(currentEntry.codePoint);
        }
        updateCharStripHighlight();

        bigCharView.setText(currentEntry.getCharString());
        if (!TextUtils.isEmpty(currentEntry.pinyin)) {
            pinyinBadge.setText(currentEntry.pinyin);
            pinyinBadge.setVisibility(View.VISIBLE);
        } else {
            pinyinBadge.setVisibility(View.GONE);
        }
        countBadge.setText(currentEntry.strokes.length() + " 画");
        updateFavButton();

        String note = TrickyNotes.get(currentEntry.codePoint);
        if (note != null) {
            trickyBanner.setText("易错提示：" + note);
            trickyBanner.setVisibility(View.VISIBLE);
        } else {
            trickyBanner.setVisibility(View.GONE);
        }

        HanziGraphicsStore.GlyphData gd = graphicsStore != null ? graphicsStore.getGlyph(currentEntry.codePoint) : null;
        canvasView.setCharacter(currentEntry.getCharString(), currentEntry.strokes, gd, true);
        rebuildStrokePills();

        drillStep = 0;
        wrongFlashIdx = -1;
        updateDrillButtons();
    }

    private void updateCharStripHighlight() {
        int n = charStripRow.getChildCount();
        for (int i = 0; i < n; i++) {
            TextView chip = (TextView) charStripRow.getChildAt(i);
            boolean active = (i == activeEntryIdx);
            chip.setTextColor(active ? 0xFFFFFFFF : textPrimary());
            chip.setBackground(roundedBg(active ? 0xFF377EF7 : chipBg(), dp(10), 0, 0));
        }
    }

    private void updateFavButton() {
        boolean fav = currentEntry != null && historyStore.isFavorite(currentEntry.codePoint);
        favBtn.setText(fav ? "★ 已收藏" : "☆ 收藏");
        favBtn.setTextColor(fav ? 0xFFF59E0B : textPrimary());
    }

    private void rebuildStrokePills() {
        pillsContainer.removeAllViews();
        pillViews.clear();
        if (currentEntry == null) {
            return;
        }
        String s = currentEntry.strokes;
        int perRow = compact ? 5 : 6;
        LinearLayout row = null;
        for (int i = 0; i < s.length(); i++) {
            if (i % perRow == 0) {
                row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(5);
                pillsContainer.addView(row, rlp);
            }
            final int step = i;
            char c = s.charAt(i);
            TextView pill = new TextView(context);
            pill.setText((i + 1) + " " + StrokeDict.toGlyph(c) + " " + StrokeDict.toDigit(c));
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(4), dp(6), dp(4), dp(6));
            pill.setOnClickListener(v -> canvasView.jumpToStep(step));
            pillViews.add(pill);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if ((i % perRow) < perRow - 1) {
                plp.rightMargin = dp(4);
            }
            row.addView(pill, plp);
        }
        // Pad last row with invisible spacers for uniform pill widths
        int rem = s.length() % perRow;
        if (rem != 0 && row != null) {
            for (int k = rem; k < perRow; k++) {
                View spacer = new View(context);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, 1, 1f);
                if (k < perRow - 1) {
                    slp.rightMargin = dp(4);
                }
                row.addView(spacer, slp);
            }
        }
        updateStepUi(canvasView.getCurrentStep(), s.length(), canvasView.isPlaying());
    }

    private void updateStepUi(int stepIndex, int totalStrokes, boolean playing) {
        playPauseBtn.setText(playing ? "暂停" : "播放");
        if (currentEntry == null || totalStrokes <= 0) {
            return;
        }
        int safeStep = Math.max(0, Math.min(totalStrokes - 1, stepIndex));
        char sc = currentEntry.strokes.charAt(safeStep);
        String extra = canvasView.hasVectorAnimation() ? "" : "（暂无矢量动画，按笔顺提示输入）";
        stepCallout.setText("第 " + (safeStep + 1) + " / " + totalStrokes + " 笔："
                + StrokeDict.toGlyph(sc) + " " + StrokeDict.toName(sc)
                + " · 百度9键按 " + StrokeDict.toDigit(sc) + extra);

        for (int i = 0; i < pillViews.size(); i++) {
            TextView pill = pillViews.get(i);
            boolean active = (i == safeStep);
            boolean done = (i < safeStep);
            pill.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            if (active) {
                pill.setTextColor(0xFFFFFFFF);
                pill.setBackground(roundedBg(0xFF377EF7, dp(8), 0, 0));
            } else if (done) {
                pill.setTextColor(textPrimary());
                pill.setBackground(roundedBg(chipBg(), dp(8), 0, 0));
            } else {
                pill.setTextColor(textSecondary());
                pill.setBackground(roundedBg(chipBgSoft(), dp(8), 0, 0));
            }
        }
    }

    private void onDrillKeyTapped(int keyIdx) {
        if (currentEntry == null || currentEntry.strokes.isEmpty()) {
            return;
        }
        if (drillStep >= currentEntry.strokes.length()) {
            drillStep = 0;
        }
        char expected = currentEntry.strokes.charAt(drillStep);
        char pressed = DRILL_CODES[keyIdx];
        if (pressed == expected) {
            wrongFlashIdx = -1;
            canvasView.jumpToStep(drillStep);
            drillStep++;
            updateDrillButtons();
        } else {
            wrongFlashIdx = keyIdx;
            updateDrillButtons();
            drillRow.postDelayed(() -> {
                if (wrongFlashIdx == keyIdx) {
                    wrongFlashIdx = -1;
                    updateDrillButtons();
                }
            }, 280L);
        }
    }

    private void updateDrillButtons() {
        if (currentEntry == null) {
            return;
        }
        int total = currentEntry.strokes.length();
        boolean completed = drillStep >= total;
        if (completed) {
            drillStatus.setText("练习完成！共 " + total + " 笔，再按任意键可重新练习");
            drillStatus.setTextColor(0xFF10B981);
        } else {
            char exp = currentEntry.strokes.charAt(drillStep);
            drillStatus.setText("9键跟练（" + (drillStep + 1) + "/" + total + "）：请按「"
                    + StrokeDict.toDigit(exp) + " " + StrokeDict.toGlyph(exp) + "」");
            drillStatus.setTextColor(textSecondary());
        }

        char targetCode = completed ? '\0' : currentEntry.strokes.charAt(drillStep);
        for (int i = 0; i < 5; i++) {
            TextView btn = drillButtons[i];
            if (i == wrongFlashIdx) {
                btn.setTextColor(0xFFFFFFFF);
                btn.setBackground(roundedBg(0xFFEF4444, dp(9), 0, 0));
            } else if (!completed && DRILL_CODES[i] == targetCode) {
                btn.setTextColor(0xFFFFFFFF);
                btn.setBackground(roundedBg(0xFF377EF7, dp(9), 0, 0));
            } else {
                btn.setTextColor(textPrimary());
                btn.setBackground(roundedBg(chipBg(), dp(9), cardBorder(), dp(1)));
            }
        }
    }

    private void copyCurrentCode() {
        if (currentEntry == null) {
            return;
        }
        String text = currentEntry.getCharString() + ": "
                + StrokeDict.toDigits(currentEntry.strokes)
                + " (" + StrokeDict.toGroupedGlyphs(currentEntry.strokes) + ")";
        ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("笔顺编码", text));
            Toast.makeText(context, "已复制：" + text, Toast.LENGTH_SHORT).show();
        }
    }

    private TextView makeTagView(String text, int bg, int fg) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(fg);
        tv.setPadding(dp(8), dp(3), dp(8), dp(3));
        tv.setBackground(roundedBg(bg, dp(8), 0, 0));
        return tv;
    }

    private TextView makeActionBtn(String text, int bg, int fg) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(fg);
        tv.setPadding(dp(10), dp(6), dp(10), dp(6));
        tv.setBackground(roundedBg(bg, dp(9), 0, 0));
        return tv;
    }

    private TextView makeCtrlBtn(String text) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(9), dp(6), dp(9), dp(6));
        styleCtrlBtn(tv, false);
        return tv;
    }

    private void styleCtrlBtn(TextView tv, boolean active) {
        tv.setTextColor(active ? 0xFFFFFFFF : textPrimary());
        tv.setBackground(roundedBg(active ? 0xFF377EF7 : chipBg(), dp(8), 0, 0));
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
    private int chipBg() { return darkTheme ? 0xFF313744 : 0xFFEEF1F6; }
    private int chipBgSoft() { return darkTheme ? 0xFF292E39 : 0xFFF5F7FA; }
    private int accentBgSoft() { return darkTheme ? 0xFF1F3354 : 0xFFE8F1FF; }
    private int textPrimary() { return darkTheme ? 0xFFF2F4F8 : 0xFF1E242E; }
    private int textSecondary() { return darkTheme ? 0xFFA2AAB8 : 0xFF667085; }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.getResources().getDisplayMetrics()));
    }
}
