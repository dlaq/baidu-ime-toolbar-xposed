package app.moli.strokelookup;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Renders a Mi-zi-ge (米字格) character grid with step-by-step animated brush strokes
 * when vector data is available, or a clean fallback directional stroke badge otherwise.
 */
public final class StrokeCanvasView extends View {
    public interface Listener {
        void onStepChanged(int stepIndex, int totalStrokes, boolean playing);
    }

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ghostPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint donePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeBrushPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint numPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackBadgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF boxRect = new RectF();
    private final Path medianPath = new Path();
    private final Path partialMedianPath = new Path();
    private final PathMeasure pathMeasure = new PathMeasure();

    private String charStr = "";
    private String strokes = "";
    private HanziGraphicsStore.GlyphData glyph;
    private boolean darkTheme = false;
    private boolean showNumbers = false;
    private float speedMultiplier = 1.0f;

    private int curStep = 0;
    private float animProgress = 1.0f;
    private boolean playing = false;
    private ValueAnimator animator;
    private Listener listener;

    public StrokeCanvasView(Context context) {
        super(context);
        bgPaint.setStyle(Paint.Style.FILL);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(dp(1.5f));
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(dp(1f));
        gridPaint.setPathEffect(new DashPathEffect(new float[]{dp(4f), dp(4f)}, 0f));

        ghostPaint.setStyle(Paint.Style.FILL);
        donePaint.setStyle(Paint.Style.FILL);
        activeFillPaint.setStyle(Paint.Style.FILL);
        activeFillPaint.setColor(0xFF377EF7);

        activeBrushPaint.setStyle(Paint.Style.STROKE);
        activeBrushPaint.setColor(0xFF377EF7);
        activeBrushPaint.setStrokeCap(Paint.Cap.ROUND);
        activeBrushPaint.setStrokeJoin(Paint.Join.ROUND);
        activeBrushPaint.setStrokeWidth(175f);

        numPaint.setTextAlign(Paint.Align.CENTER);
        numPaint.setTextSize(36f);
        numPaint.setFakeBoldText(true);

        fallbackTextPaint.setTextAlign(Paint.Align.CENTER);
        fallbackBadgePaint.setStyle(Paint.Style.STROKE);
        fallbackBadgePaint.setStrokeCap(Paint.Cap.ROUND);
        fallbackBadgePaint.setStrokeJoin(Paint.Join.ROUND);
        fallbackBadgePaint.setColor(0xFF377EF7);

        setOnClickListener(v -> {
            if (playing) {
                pause();
            } else {
                if (curStep >= getTotalStrokes() - 1 && animProgress >= 0.99f) {
                    curStep = 0;
                }
                play();
            }
        });
        applyThemeColors();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setDarkTheme(boolean dark) {
        this.darkTheme = dark;
        applyThemeColors();
        invalidate();
    }

    private void applyThemeColors() {
        if (darkTheme) {
            bgPaint.setColor(0xFF1D2026);
            borderPaint.setColor(0xFF343A46);
            gridPaint.setColor(0xFF2E3440);
            ghostPaint.setColor(0xFF323741);
            donePaint.setColor(0xFFF1F3F8);
            numPaint.setColor(0xFF93C5FD);
            fallbackTextPaint.setColor(0xFFF1F3F8);
        } else {
            bgPaint.setColor(0xFFF9FAFC);
            borderPaint.setColor(0xFFD9E0EA);
            gridPaint.setColor(0xFFE5EAF2);
            ghostPaint.setColor(0xFFE4E8F0);
            donePaint.setColor(0xFF1E242E);
            numPaint.setColor(0xFF2563EB);
            fallbackTextPaint.setColor(0xFF1E242E);
        }
    }

    public void setCharacter(String charStr, String strokes, HanziGraphicsStore.GlyphData glyph, boolean autoPlay) {
        cancelAnim();
        this.charStr = charStr == null ? "" : charStr;
        this.strokes = strokes == null ? "" : strokes;
        this.glyph = glyph;
        this.curStep = 0;
        this.animProgress = autoPlay ? 0f : 1f;
        this.playing = false;
        notifyListener();
        if (autoPlay && getTotalStrokes() > 0) {
            play();
        } else {
            invalidate();
        }
    }

    public int getTotalStrokes() {
        return strokes.length();
    }

    public int getCurrentStep() {
        return curStep;
    }

    public boolean isPlaying() {
        return playing;
    }

    public boolean hasVectorAnimation() {
        return glyph != null && glyph.strokes != null && glyph.strokes.length == strokes.length() && strokes.length() > 0;
    }

    public void setShowNumbers(boolean show) {
        this.showNumbers = show;
        invalidate();
    }

    public boolean isShowNumbers() {
        return showNumbers;
    }

    public void setSpeedMultiplier(float mult) {
        this.speedMultiplier = mult;
    }

    public void play() {
        if (getTotalStrokes() == 0) {
            return;
        }
        playing = true;
        startStepAnimation(curStep);
    }

    public void pause() {
        playing = false;
        cancelAnim();
        animProgress = 1.0f;
        notifyListener();
        invalidate();
    }

    public void replay() {
        cancelAnim();
        curStep = 0;
        animProgress = 0f;
        playing = true;
        startStepAnimation(0);
    }

    public void stepPrev() {
        if (getTotalStrokes() == 0) {
            return;
        }
        cancelAnim();
        playing = false;
        curStep = Math.max(0, curStep - 1);
        animProgress = 1.0f;
        notifyListener();
        invalidate();
    }

    public void stepNext() {
        int n = getTotalStrokes();
        if (n == 0) {
            return;
        }
        cancelAnim();
        playing = false;
        curStep = Math.min(n - 1, curStep + 1);
        animProgress = 1.0f;
        notifyListener();
        invalidate();
    }

    public void jumpToStep(int step) {
        int n = getTotalStrokes();
        if (n == 0) {
            return;
        }
        cancelAnim();
        playing = false;
        curStep = Math.max(0, Math.min(n - 1, step));
        animProgress = 1.0f;
        notifyListener();
        invalidate();
    }

    private void startStepAnimation(int step) {
        cancelAnim();
        int n = getTotalStrokes();
        if (n == 0) {
            playing = false;
            notifyListener();
            return;
        }
        curStep = Math.max(0, Math.min(n - 1, step));
        animProgress = 0f;
        notifyListener();

        long baseMs = hasVectorAnimation() ? 680L : 540L;
        long dur = Math.max(180L, Math.round(baseMs / speedMultiplier));
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(dur);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            animProgress = (Float) a.getAnimatedValue();
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled = false;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (cancelled || !playing) {
                    return;
                }
                if (curStep + 1 < getTotalStrokes()) {
                    postDelayed(() -> {
                        if (playing) {
                            startStepAnimation(curStep + 1);
                        }
                    }, Math.max(80L, Math.round(140L / speedMultiplier)));
                } else {
                    playing = false;
                    animProgress = 1.0f;
                    notifyListener();
                    invalidate();
                }
            }
        });
        animator.start();
    }

    private void cancelAnim() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    private void notifyListener() {
        if (listener != null) {
            listener.onStepChanged(curStep, getTotalStrokes(), playing);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        playing = false;
        cancelAnim();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float size = Math.min(w, h) - dp(4f);
        if (size <= 0f) {
            return;
        }
        float left = (w - size) * 0.5f;
        float top = (h - size) * 0.5f;
        boxRect.set(left, top, left + size, top + size);
        float radius = dp(14f);

        canvas.drawRoundRect(boxRect, radius, radius, bgPaint);
        // Mi-zi-ge guide lines
        float midX = boxRect.centerX();
        float midY = boxRect.centerY();
        canvas.drawLine(boxRect.left, midY, boxRect.right, midY, gridPaint);
        canvas.drawLine(midX, boxRect.top, midX, boxRect.bottom, gridPaint);
        canvas.drawLine(boxRect.left, boxRect.top, boxRect.right, boxRect.bottom, gridPaint);
        canvas.drawLine(boxRect.right, boxRect.top, boxRect.left, boxRect.bottom, gridPaint);
        canvas.drawRoundRect(boxRect, radius, radius, borderPaint);

        if (hasVectorAnimation()) {
            drawVectorGlyph(canvas, size, left, top);
        } else {
            drawFallbackGlyph(canvas, size, midX, midY);
        }
    }

    private void drawVectorGlyph(Canvas canvas, float size, float left, float top) {
        float scale = size / 1024f;
        canvas.save();
        canvas.translate(left, top);
        canvas.scale(scale, scale);

        int n = glyph.strokes.length;
        // 1. Ghost outline of all strokes
        for (int i = 0; i < n; i++) {
            canvas.drawPath(glyph.strokes[i], ghostPaint);
        }
        // 2. Completed strokes
        for (int i = 0; i < curStep && i < n; i++) {
            canvas.drawPath(glyph.strokes[i], donePaint);
        }
        // 3. Active stroke
        if (curStep >= 0 && curStep < n) {
            if (animProgress >= 0.99f || glyph.medians[curStep] == null || glyph.medians[curStep].length == 0) {
                canvas.drawPath(glyph.strokes[curStep], activeFillPaint);
            } else {
                float[][] pts = glyph.medians[curStep];
                medianPath.reset();
                medianPath.moveTo(pts[0][0], pts[0][1]);
                for (int j = 1; j < pts.length; j++) {
                    medianPath.lineTo(pts[j][0], pts[j][1]);
                }
                pathMeasure.setPath(medianPath, false);
                float totalLen = pathMeasure.getLength();
                partialMedianPath.reset();
                if (totalLen > 1f) {
                    pathMeasure.getSegment(0f, totalLen * Math.max(0.05f, animProgress), partialMedianPath, true);
                } else {
                    partialMedianPath.addCircle(pts[0][0], pts[0][1], 12f, Path.Direction.CW);
                }
                canvas.save();
                canvas.clipPath(glyph.strokes[curStep]);
                canvas.drawPath(partialMedianPath, activeBrushPaint);
                canvas.restore();
            }
        }
        // 4. Optional stroke-order numbers
        if (showNumbers) {
            for (int i = 0; i < n; i++) {
                float[][] pts = glyph.medians[i];
                if (pts != null && pts.length > 0) {
                    float nx = Math.max(48f, Math.min(976f, pts[0][0]));
                    float ny = Math.max(54f, Math.min(990f, pts[0][1] + 12f));
                    canvas.drawText(String.valueOf(i + 1), nx, ny, numPaint);
                }
            }
        }
        canvas.restore();
    }

    private void drawFallbackGlyph(Canvas canvas, float size, float midX, float midY) {
        if (!charStr.isEmpty()) {
            fallbackTextPaint.setTextSize(size * 0.62f);
            Paint.FontMetrics fm = fallbackTextPaint.getFontMetrics();
            float base = midY - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(charStr, midX, base, fallbackTextPaint);
        }
        if (curStep >= 0 && curStep < strokes.length()) {
            char s = strokes.charAt(curStep);
            float bw = dp(34f);
            float bx = boxRect.right - dp(26f);
            float by = boxRect.bottom - dp(26f);
            fallbackBadgePaint.setStrokeWidth(dp(3.2f));
            Path p = new Path();
            switch (s) {
                case 'h':
                    p.moveTo(bx - bw * 0.45f, by);
                    p.lineTo(bx + bw * 0.45f, by);
                    break;
                case 's':
                    p.moveTo(bx, by - bw * 0.45f);
                    p.lineTo(bx, by + bw * 0.45f);
                    break;
                case 'p':
                    p.moveTo(bx + bw * 0.35f, by - bw * 0.4f);
                    p.lineTo(bx - bw * 0.35f, by + bw * 0.4f);
                    break;
                case 'n':
                    p.moveTo(bx - bw * 0.35f, by - bw * 0.4f);
                    p.lineTo(bx + bw * 0.35f, by + bw * 0.4f);
                    break;
                case 'z':
                    p.moveTo(bx - bw * 0.38f, by - bw * 0.35f);
                    p.lineTo(bx + bw * 0.35f, by - bw * 0.35f);
                    p.lineTo(bx + bw * 0.15f, by + bw * 0.4f);
                    break;
                default:
                    break;
            }
            canvas.drawPath(p, fallbackBadgePaint);
        }
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
