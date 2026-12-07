package app.moli.baidutoolbar;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.graphics.Region;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Temporary floating stroke-order hint bar attached to android.R.id.content inside Baidu IME's window.
 * Occupies ZERO permanent vertical height when hidden (View.GONE), never shifts contentTopInsets,
 * and unions its touchable area only while visible.
 */
final class StrokeHintOverlay {
    private static final String STANDALONE_PKG = "app.moli.strokelookup";
    private static final String STANDALONE_QUICK_ACT = "app.moli.strokelookup.ProcessTextActivity";
    private static final String ACTION_LOOKUP = "app.moli.strokelookup.ACTION_LOOKUP";

    private static final long AUTO_HIDE_MS = 6000L;
    private static final long PINNED_HIDE_MS = 15000L;

    private static final Handler sHandler = new Handler(Looper.getMainLooper());
    private static LinearLayout sHintView;
    private static LinearLayout sCharChipsRow;
    private static TextView sMetaView;
    private static HorizontalScrollView sScrollView;
    private static LinearLayout sPillsRow;
    private static TextView sDetailBtn;
    private static TextView sCloseBtn;

    private static int[] sCodePoints = new int[0];
    private static int sSelectedIdx = 0;
    private static boolean sDarkTheme = false;
    private static boolean sPinned = false;
    private static long sShownAtMs = 0L;
    private static Runnable sVisibilityCallback;

    private static final Runnable sAutoHideTask = StrokeHintOverlay::dismiss;

    private StrokeHintOverlay() {}

    static void setVisibilityCallback(Runnable cb) {
        sVisibilityCallback = cb;
    }

    static boolean isVisible() {
        return sHintView != null && sHintView.getVisibility() == View.VISIBLE;
    }

    static void show(InputMethodService service, int[] codePoints, int initialIdx, boolean darkTheme, boolean pinned) {
        if (service == null || codePoints == null || codePoints.length == 0) {
            return;
        }
        StrokeDict dict = StrokeDict.get();
        if (dict == null) {
            return;
        }
        if (service.getWindow() == null || service.getWindow().getWindow() == null) {
            return;
        }
        View decor = service.getWindow().getWindow().getDecorView();
        if (decor == null) {
            return;
        }
        View content = decor.findViewById(android.R.id.content);
        if (!(content instanceof FrameLayout)) {
            return;
        }
        FrameLayout parent = (FrameLayout) content;
        ensureView(service, parent);

        sCodePoints = codePoints.clone();
        sSelectedIdx = Math.max(0, Math.min(sCodePoints.length - 1, initialIdx));
        sDarkTheme = darkTheme;
        sPinned = pinned;
        sShownAtMs = SystemClock.uptimeMillis();

        applyTheme(service);
        rebuildChips(service, dict);
        renderSelectedEntry(service, dict);

        updateCardWidth(service, parent);
        sHintView.setVisibility(View.VISIBLE);
        sHintView.requestLayout();
        parent.requestLayout();

        sHandler.removeCallbacks(sAutoHideTask);
        sHandler.postDelayed(sAutoHideTask, pinned ? PINNED_HIDE_MS : AUTO_HIDE_MS);
        notifyVisibilityChanged();
    }

    static void onCandidatesShown() {
        if (!isVisible() || sPinned) {
            return;
        }
        if (SystemClock.uptimeMillis() - sShownAtMs > 500L) {
            dismiss();
        }
    }

    static void dismiss() {
        sHandler.removeCallbacks(sAutoHideTask);
        if (sHintView != null && sHintView.getVisibility() != View.GONE) {
            sHintView.setVisibility(View.GONE);
            if (sHintView.getParent() instanceof View) {
                ((View) sHintView.getParent()).requestLayout();
            }
            notifyVisibilityChanged();
        }
    }

    static void release() {
        sHandler.removeCallbacks(sAutoHideTask);
        if (sHintView != null && sHintView.getParent() instanceof ViewGroup) {
            ((ViewGroup) sHintView.getParent()).removeView(sHintView);
        }
        sHintView = null;
        sCharChipsRow = null;
        sMetaView = null;
        sScrollView = null;
        sPillsRow = null;
        sDetailBtn = null;
        sCloseBtn = null;
        sPinned = false;
    }

    static void applyInsets(InputMethodService service, InputMethodService.Insets outInsets) {
        if (service == null || outInsets == null || sHintView == null || sHintView.getVisibility() != View.VISIBLE) {
            return;
        }
        if (!(sHintView.getParent() instanceof FrameLayout)) {
            return;
        }
        FrameLayout parent = (FrameLayout) sHintView.getParent();
        int parentW = parent.getWidth();
        if (parentW <= 0) {
            return;
        }

        int baiduTop = outInsets.visibleTopInsets;
        if (outInsets.touchableInsets == InputMethodService.Insets.TOUCHABLE_INSETS_REGION
                && outInsets.touchableRegion != null) {
            Rect tb = outInsets.touchableRegion.getBounds();
            if (!tb.isEmpty() && tb.top > 0) {
                baiduTop = baiduTop > 0 ? Math.min(baiduTop, tb.top) : tb.top;
            }
        }
        if (baiduTop <= 0) {
            baiduTop = outInsets.contentTopInsets;
        }
        if (baiduTop <= 0) {
            return;
        }

        updateCardWidth(service, parent);
        int barH = sHintView.getHeight();
        if (barH <= 0) {
            int maxW = Math.min(parentW - dp(service, 16), dp(service, 560));
            sHintView.measure(
                    View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(dp(service, 64), View.MeasureSpec.AT_MOST));
            barH = sHintView.getMeasuredHeight();
        }
        if (barH <= 0) {
            barH = dp(service, 46);
        }

        int[] loc = new int[2];
        parent.getLocationInWindow(loc);
        int parentTop = loc[1];

        int desiredTop = Math.max(0, baiduTop - barH - dp(service, 4));
        sHintView.setTranslationY(desiredTop - parentTop);

        int barW = sHintView.getWidth() > 0 ? sHintView.getWidth() : Math.min(parentW - dp(service, 16), dp(service, 560));
        int barLeft = Math.max(0, (parentW - barW) / 2);
        int barRight = Math.min(parentW, barLeft + barW);

        // Make ONLY the floating pill bar touchable without shifting contentTopInsets
        if (outInsets.touchableInsets == InputMethodService.Insets.TOUCHABLE_INSETS_REGION
                && outInsets.touchableRegion != null) {
            outInsets.touchableRegion.op(barLeft, desiredTop, barRight, baiduTop, Region.Op.UNION);
        } else if (outInsets.touchableInsets == InputMethodService.Insets.TOUCHABLE_INSETS_VISIBLE
                || outInsets.touchableInsets == InputMethodService.Insets.TOUCHABLE_INSETS_CONTENT) {
            outInsets.visibleTopInsets = Math.min(outInsets.visibleTopInsets, desiredTop);
            outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_VISIBLE;
        }
    }

    private static void ensureView(Context ctx, FrameLayout parent) {
        if (sHintView != null && sHintView.getParent() == parent) {
            return;
        }
        if (sHintView != null && sHintView.getParent() instanceof ViewGroup) {
            ((ViewGroup) sHintView.getParent()).removeView(sHintView);
        }

        sHintView = new LinearLayout(ctx);
        sHintView.setOrientation(LinearLayout.HORIZONTAL);
        sHintView.setGravity(Gravity.CENTER_VERTICAL);
        sHintView.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 8), dp(ctx, 5));
        sHintView.setElevation(dp(ctx, 4));
        sHintView.setVisibility(View.GONE);
        sHintView.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                promotePinned();
            }
            return false;
        });

        sCharChipsRow = new LinearLayout(ctx);
        sCharChipsRow.setOrientation(LinearLayout.HORIZONTAL);
        sCharChipsRow.setGravity(Gravity.CENTER_VERTICAL);
        sHintView.addView(sCharChipsRow);

        sMetaView = new TextView(ctx);
        sMetaView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        sMetaView.setPadding(dp(ctx, 5), 0, dp(ctx, 6), 0);
        sHintView.addView(sMetaView);

        sScrollView = new HorizontalScrollView(ctx);
        sScrollView.setHorizontalScrollBarEnabled(false);
        sScrollView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sScrollView.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                promotePinned();
            }
            return false;
        });
        sPillsRow = new LinearLayout(ctx);
        sPillsRow.setOrientation(LinearLayout.HORIZONTAL);
        sPillsRow.setGravity(Gravity.CENTER_VERTICAL);
        sScrollView.addView(sPillsRow);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        svLp.rightMargin = dp(ctx, 6);
        sHintView.addView(sScrollView, svLp);

        sDetailBtn = new TextView(ctx);
        sDetailBtn.setText("详");
        sDetailBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sDetailBtn.setTypeface(Typeface.DEFAULT_BOLD);
        sDetailBtn.setPadding(dp(ctx, 8), dp(ctx, 5), dp(ctx, 8), dp(ctx, 5));
        sDetailBtn.setOnClickListener(v -> openStandaloneDetails(ctx));
        LinearLayout.LayoutParams detLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        detLp.rightMargin = dp(ctx, 4);
        sHintView.addView(sDetailBtn, detLp);

        sCloseBtn = new TextView(ctx);
        sCloseBtn.setText("×");
        sCloseBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        sCloseBtn.setTypeface(Typeface.DEFAULT_BOLD);
        sCloseBtn.setPadding(dp(ctx, 7), dp(ctx, 4), dp(ctx, 7), dp(ctx, 4));
        sCloseBtn.setOnClickListener(v -> dismiss());
        sHintView.addView(sCloseBtn);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        parent.addView(sHintView, lp);
    }

    private static void updateCardWidth(Context ctx, FrameLayout parent) {
        if (sHintView == null || parent == null) {
            return;
        }
        int parentW = parent.getWidth();
        if (parentW <= 0) {
            parentW = ctx.getResources().getDisplayMetrics().widthPixels;
        }
        int targetW = Math.min(parentW - dp(ctx, 16), dp(ctx, 560));
        ViewGroup.LayoutParams lp = sHintView.getLayoutParams();
        if (lp != null && lp.width != targetW) {
            lp.width = targetW;
            sHintView.setLayoutParams(lp);
        }
    }

    private static void promotePinned() {
        if (!sPinned) {
            sPinned = true;
        }
        sHandler.removeCallbacks(sAutoHideTask);
        sHandler.postDelayed(sAutoHideTask, PINNED_HIDE_MS);
    }

    private static void applyTheme(Context ctx) {
        if (sHintView == null) {
            return;
        }
        int bg = sDarkTheme ? 0xF5262A33 : 0xF5FFFFFF;
        int stroke = sDarkTheme ? 0xFF3D4452 : 0xFFD9E1EE;
        sHintView.setBackground(roundedBg(bg, dp(ctx, 14), stroke, dp(ctx, 1)));
        sMetaView.setTextColor(sDarkTheme ? 0xFFA2AAB8 : 0xFF667085);
        sDetailBtn.setTextColor(0xFF377EF7);
        sDetailBtn.setBackground(roundedBg(sDarkTheme ? 0xFF1F3354 : 0xFFE8F1FF, dp(ctx, 8), 0, 0));
        sCloseBtn.setTextColor(sDarkTheme ? 0xFFA2AAB8 : 0xFF667085);
        sCloseBtn.setBackground(roundedBg(sDarkTheme ? 0xFF343A46 : 0xFFEEF1F6, dp(ctx, 8), 0, 0));
    }

    private static void rebuildChips(Context ctx, StrokeDict dict) {
        sCharChipsRow.removeAllViews();
        for (int i = 0; i < sCodePoints.length; i++) {
            final int idx = i;
            String ch = new String(Character.toChars(sCodePoints[i]));
            TextView chip = new TextView(ctx);
            chip.setText(ch);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            chip.setPadding(dp(ctx, 7), dp(ctx, 3), dp(ctx, 7), dp(ctx, 3));
            chip.setOnClickListener(v -> {
                promotePinned();
                sSelectedIdx = idx;
                updateChipStyles(ctx);
                renderSelectedEntry(ctx, dict);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < sCodePoints.length - 1) {
                lp.rightMargin = dp(ctx, 3);
            }
            sCharChipsRow.addView(chip, lp);
        }
        updateChipStyles(ctx);
    }

    private static void updateChipStyles(Context ctx) {
        int n = sCharChipsRow.getChildCount();
        for (int i = 0; i < n; i++) {
            TextView chip = (TextView) sCharChipsRow.getChildAt(i);
            boolean active = (i == sSelectedIdx);
            chip.setTextColor(active ? 0xFFFFFFFF : (sDarkTheme ? 0xFFF2F4F8 : 0xFF1E242E));
            chip.setBackground(roundedBg(
                    active ? 0xFF377EF7 : (sDarkTheme ? 0xFF343A46 : 0xFFEEF1F6),
                    dp(ctx, 8), 0, 0));
        }
    }

    private static void renderSelectedEntry(Context ctx, StrokeDict dict) {
        int cp = sCodePoints[sSelectedIdx];
        StrokeDict.Entry entry = dict.lookup(cp);
        sPillsRow.removeAllViews();
        if (entry == null) {
            sMetaView.setText("");
            return;
        }
        StringBuilder meta = new StringBuilder();
        if (!TextUtils.isEmpty(entry.pinyin)) {
            meta.append(entry.pinyin).append(" · ");
        }
        meta.append(entry.strokes.length()).append("画");
        sMetaView.setText(meta.toString());

        int pillBg = sDarkTheme ? 0xFF343A46 : 0xFFF1F4F9;
        int glyphCol = sDarkTheme ? 0xFFF2F4F8 : 0xFF1E242E;
        int digitCol = sDarkTheme ? 0xFF9AA4B5 : 0xFF667085;

        String s = entry.strokes;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            LinearLayout pill = new LinearLayout(ctx);
            pill.setOrientation(LinearLayout.VERTICAL);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(ctx, 5), dp(ctx, 2), dp(ctx, 5), dp(ctx, 2));
            pill.setBackground(roundedBg(pillBg, dp(ctx, 6), 0, 0));

            TextView g = new TextView(ctx);
            g.setText(String.valueOf(StrokeDict.toGlyph(c)));
            g.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            g.setTypeface(Typeface.DEFAULT_BOLD);
            g.setTextColor(glyphCol);
            g.setIncludeFontPadding(false);
            pill.addView(g);

            TextView d = new TextView(ctx);
            d.setText(String.valueOf(StrokeDict.toDigit(c)));
            d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
            d.setTextColor(digitCol);
            d.setIncludeFontPadding(false);
            pill.addView(d);

            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            boolean groupEnd = ((i + 1) % 4 == 0) && (i + 1 < s.length());
            plp.rightMargin = dp(ctx, groupEnd ? 7 : 3);
            sPillsRow.addView(pill, plp);
        }
        sScrollView.scrollTo(0, 0);
    }

    private static void openStandaloneDetails(Context ctx) {
        if (sCodePoints.length == 0) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(new String(Character.toChars(sCodePoints[sSelectedIdx])));
        for (int i = 0; i < sCodePoints.length; i++) {
            if (i != sSelectedIdx) {
                sb.append(new String(Character.toChars(sCodePoints[i])));
            }
        }
        try {
            Intent intent = new Intent(ACTION_LOOKUP);
            intent.setClassName(STANDALONE_PKG, STANDALONE_QUICK_ACT);
            intent.putExtra("text", sb.toString());
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(ctx, "请先安装「查笔顺」APP 查看逐笔动画", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(ctx, "打开「查笔顺」失败", Toast.LENGTH_SHORT).show();
        }
    }

    private static void notifyVisibilityChanged() {
        if (sVisibilityCallback != null) {
            sVisibilityCallback.run();
        }
    }

    private static GradientDrawable roundedBg(int fill, int radiusPx, int strokeColor, int strokeW) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(radiusPx);
        if (strokeW > 0) {
            gd.setStroke(strokeW, strokeColor);
        }
        return gd;
    }

    private static int dp(Context ctx, int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }
}
