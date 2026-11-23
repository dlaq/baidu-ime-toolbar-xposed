package app.moli.baidutoolbar;

import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "BaiduToolbarHook";
    private static final String TARGET_PKG = "com.baidu.input";

    // Baidu IME language/input type IDs verified from com.baidu.input v13.2.22.37 (LanguageFactory.a)
    private static final int MASK_INPUT_TYPE = 0xFFFF0000;
    private static final int TYPE_PINYIN_CAT = 0x02010000;
    private static final int TYPE_PINYIN_26 = 0x02010200;
    private static final int TYPE_ENGLISH_CAT = 0x02020000;
    private static final int TYPE_ENGLISH_9 = 0x02020100;
    private static final int TYPE_ENGLISH_26 = 0x02020200;
    private static final int TYPE_HANDWRITE_CAT = 0x02030000;
    private static final int TYPE_WUBI_CAT = 0x02040000;
    private static final int TYPE_STROKE = 0x02050000;

    // InputStatMac.b mode bytes verified from LanguageCompat.w(int)
    private static final byte MODE_ENGLISH = 0x11;   // 17
    private static final byte MODE_PINYIN = 0x21;    // 33
    private static final byte MODE_STROKE = 0x22;    // 34
    private static final byte MODE_HANDWRITE = 0x23; // 35
    private static final byte MODE_WUBI = 0x25;      // 37

    private static volatile boolean sHooked = false;
    private static volatile ClassLoader sClassLoader;
    private static volatile WeakReference<InputMethodService> sServiceRef = new WeakReference<>(null);
    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());

    // Inline toolbar button state (drawn on the exact same row inside Baidu's CandHandler)
    private static final Rect sEnHitRect = new Rect();
    private static volatile boolean sEnVisible = false;
    private static volatile boolean sEnPressed = false;
    private static volatile boolean sDownOnEn = false;
    private static volatile boolean sLongPressed = false;
    private static volatile long sLastDrawnUptimeMs = 0L;
    private static volatile boolean sLoggedGeometry = false;

    private static volatile int sLastEnglishLayout = TYPE_ENGLISH_26;
    private static volatile boolean sProtectBaiduSlots = false;

    private static final Paint sCirclePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint sTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private static final Runnable sLongPressTask = () -> {
        if (sDownOnEn && sEnPressed) {
            sLongPressed = true;
            sEnPressed = false;
            performHaptic(HapticFeedbackConstants.LONG_PRESS);
            toggleEnglishLayout();
            invalidateToolbarViews();
        }
    };

    static {
        sCirclePaint.setStyle(Paint.Style.FILL);
        sTextPaint.setTextAlign(Paint.Align.CENTER);
        sTextPaint.setTypeface(Typeface.DEFAULT);
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        if (lpparam.processName != null && !TARGET_PKG.equals(lpparam.processName)) {
            return;
        }
        if (sHooked) {
            return;
        }
        sHooked = true;
        sClassLoader = lpparam.classLoader;
        log("Initializing inline Baidu IME toolbar '英' button hook in process: " + lpparam.processName);

        // 1. Track ImeService instance for theme detection, Toast context, and view invalidation
        Class<?> imeServiceCls = XposedHelpers.findClassIfExists("com.baidu.input.ImeService", sClassLoader);
        if (imeServiceCls != null) {
            try {
                XposedHelpers.findAndHookMethod(imeServiceCls, "setInputView", View.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof InputMethodService) {
                            sServiceRef = new WeakReference<>((InputMethodService) param.thisObject);
                        }
                    }
                });
                XposedHelpers.findAndHookMethod(imeServiceCls, "onWindowShown", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof InputMethodService) {
                            sServiceRef = new WeakReference<>((InputMethodService) param.thisObject);
                        }
                    }
                });
                log("Hooked ImeService lifecycle");
            } catch (Throwable t) {
                logError("Failed hooking ImeService", t);
            }
        }

        // 2. Hook AbsCandHandler.b2(Canvas, ThemeLoader, byte) to draw '英' on the exact same toolbar row
        Class<?> absCandCls = XposedHelpers.findClassIfExists(
                "com.baidu.input.panel.render.cand.AbsCandHandler", sClassLoader);
        Class<?> themeLoaderCls = XposedHelpers.findClassIfExists(
                "com.baidu.input.ime.params.ThemeLoader", sClassLoader);
        if (absCandCls != null && themeLoaderCls != null) {
            try {
                XposedHelpers.findAndHookMethod(absCandCls, "b2",
                        Canvas.class, themeLoaderCls, byte.class, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                Canvas canvas = (Canvas) param.args[0];
                                if (canvas != null && param.thisObject != null) {
                                    drawInlineEnglishButton(param.thisObject, canvas);
                                }
                            }
                        });
                log("Hooked AbsCandHandler.b2(Canvas, ThemeLoader, byte)");
            } catch (Throwable t) {
                logError("Failed hooking AbsCandHandler.b2", t);
            }

            // Clear visibility flag whenever Baidu draws candidate words instead of the toolbar row
            try {
                XposedHelpers.findAndHookMethod(absCandCls, "F1",
                        Canvas.class, int.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                sEnVisible = false;
                                sEnPressed = false;
                                sDownOnEn = false;
                            }
                        });
                log("Hooked AbsCandHandler.F1(Canvas, int)");
            } catch (Throwable t) {
                logError("Failed hooking AbsCandHandler.F1", t);
            }
        } else {
            log("AbsCandHandler or ThemeLoader class not found");
        }

        // 3. Hook CandHandler.I4(MotionEvent) to handle taps & long-presses on our inline '英' button
        Class<?> candHandlerCls = XposedHelpers.findClassIfExists(
                "com.baidu.input.ime.cand.CandHandler", sClassLoader);
        Class<?> touchTargetCls = candHandlerCls != null ? candHandlerCls : absCandCls;
        if (touchTargetCls != null) {
            try {
                XposedHelpers.findAndHookMethod(touchTargetCls, "I4",
                        MotionEvent.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                MotionEvent ev = (MotionEvent) param.args[0];
                                if (ev != null && handleInlineTouch(param.thisObject, ev)) {
                                    param.setResult(Boolean.TRUE);
                                }
                            }
                        });
                log("Hooked " + touchTargetCls.getSimpleName() + ".I4(MotionEvent)");
            } catch (Throwable t) {
                logError("Failed hooking I4(MotionEvent)", t);
            }
        }

        // 4. Hook KeyMapSwitcher.o(InputType) so switching to English NEVER overwrites Baidu's two native toolbar buttons (e.g. 笔划 & 全拼)
        try {
            Class<?> keyMapSwitcherCls = XposedHelpers.findClassIfExists(
                    "com.baidu.input.ime.KeyMapSwitcher", sClassLoader);
            Class<?> inputTypeCls = XposedHelpers.findClassIfExists(
                    "com.baidu.input.ime.international.bean.InputType", sClassLoader);
            if (keyMapSwitcherCls != null && inputTypeCls != null) {
                XposedHelpers.findAndHookMethod(keyMapSwitcherCls, "o", inputTypeCls, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (sProtectBaiduSlots) {
                            log("Blocked KeyMapSwitcher.o() to preserve Baidu native toolbar slots");
                            param.setResult(null);
                            return;
                        }
                        Object targetTypeObj = param.args[0];
                        if (targetTypeObj != null) {
                            try {
                                int typeId = (Integer) XposedHelpers.callMethod(targetTypeObj, "f");
                                if (typeId == TYPE_ENGLISH_CAT) {
                                    // Preserve user's 2 native toolbar slots (e.g. 笔划 & 全拼) whenever switching to English
                                    Object slot0 = XposedHelpers.callStaticMethod(keyMapSwitcherCls, "a");
                                    Object slot1 = XposedHelpers.callStaticMethod(keyMapSwitcherCls, "b");
                                    int id0 = slot0 != null ? (Integer) XposedHelpers.callMethod(slot0, "f") : 0;
                                    int id1 = slot1 != null ? (Integer) XposedHelpers.callMethod(slot1, "f") : 0;
                                    if (id0 != TYPE_ENGLISH_CAT && id1 != TYPE_ENGLISH_CAT) {
                                        log("Blocked English overwrite of native toolbar slots (" + Integer.toHexString(id0) + ", " + Integer.toHexString(id1) + ")");
                                        param.setResult(null);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                });
                log("Hooked KeyMapSwitcher.o(InputType)");
            }
        } catch (Throwable t) {
            logError("Failed hooking KeyMapSwitcher.o", t);
        }

        // 5. Hook InputStatMac.U(byte, boolean) to refresh toolbar highlight on mode change
        try {
            Class<?> statMacCls = XposedHelpers.findClassIfExists("com.baidu.input.ime.InputStatMac", sClassLoader);
            if (statMacCls != null) {
                XposedHelpers.findAndHookMethod(statMacCls, "U", byte.class, boolean.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sMainHandler.post(MainHook::invalidateToolbarViews);
                    }
                });
                log("Hooked InputStatMac.U(byte, boolean)");
            }
        } catch (Throwable t) {
            logError("Failed hooking InputStatMac.U", t);
        }
    }

    private static void drawInlineEnglishButton(Object candHandler, Canvas canvas) {
        try {
            Object candRender = XposedHelpers.getObjectField(candHandler, "E0");
            if (candRender == null) {
                sEnVisible = false;
                return;
            }
            Rect[] iconRects = (Rect[]) XposedHelpers.callMethod(candRender, "R");
            boolean[] iconVisible = (boolean[]) XposedHelpers.callMethod(candRender, "S");
            Rect barRect = (Rect) XposedHelpers.callMethod(candRender, "U");
            if (iconRects == null || iconRects.length < 2 || barRect == null || barRect.height() <= 0) {
                sEnVisible = false;
                return;
            }

            List<Rect> visibleRects = new ArrayList<>();
            for (int i = 0; i < iconRects.length; i++) {
                Rect r = iconRects[i];
                if (r == null || r.width() <= 0 || r.height() <= 0) {
                    continue;
                }
                if (iconVisible != null && i < iconVisible.length && !iconVisible[i]) {
                    continue;
                }
                // Deduplicate overlapping rects
                boolean dup = false;
                for (Rect existing : visibleRects) {
                    if (Math.abs(existing.centerX() - r.centerX()) < 12) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    visibleRects.add(r);
                }
            }

            if (visibleRects.size() < 2) {
                sEnVisible = false;
                return;
            }

            Collections.sort(visibleRects, Comparator.comparingInt(Rect::centerX));

            // Find the largest center-to-center horizontal gap (on Baidu IME this is between [du] and [emoji])
            int bestIdx = -1;
            int maxCenterGap = 0;
            for (int i = 0; i < visibleRects.size() - 1; i++) {
                int gap = visibleRects.get(i + 1).centerX() - visibleRects.get(i).centerX();
                if (gap > maxCenterGap) {
                    maxCenterGap = gap;
                    bestIdx = i;
                }
            }

            if (bestIdx < 0) {
                sEnVisible = false;
                return;
            }

            Rect leftNeighbor = visibleRects.get(bestIdx);
            Rect rightNeighbor = visibleRects.get(bestIdx + 1);

            // Estimate native icon-to-icon step from adjacent cluster icons (never narrower than 1.40 * diameter)
            float diameter = barRect.height() * 0.516f;
            float step = Float.MAX_VALUE;
            for (int i = 0; i < visibleRects.size() - 1; i++) {
                if (i == bestIdx) {
                    continue;
                }
                int diff = visibleRects.get(i + 1).centerX() - visibleRects.get(i).centerX();
                if (diff >= diameter * 1.28f && diff <= diameter * 1.75f && diff < step) {
                    step = diff;
                }
            }
            if (step == Float.MAX_VALUE) {
                step = diameter * 1.40f;
            }
            diameter = Math.min(diameter, step * 0.715f);
            float radius = diameter * 0.5f;

            // Ensure there is enough room between leftNeighbor and rightNeighbor without colliding
            if (maxCenterGap < diameter * 2.15f) {
                sEnVisible = false;
                return;
            }

            // Align exactly one native step (1.40x diameter) to the left of rightNeighbor (e.g. [emoji])
            float cx = rightNeighbor.centerX() - step;
            float minCx = leftNeighbor.centerX() + diameter * 1.15f;
            if (cx < minCx) {
                cx = (leftNeighbor.centerX() + rightNeighbor.centerX()) * 0.5f;
            }
            float cy = rightNeighbor.centerY();

            // Update hit target rect
            int hitHalfW = Math.round(Math.min(step * 0.48f, radius * 1.25f));
            sEnHitRect.set(
                    Math.round(cx) - hitHalfW,
                    barRect.top,
                    Math.round(cx) + hitHalfW,
                    barRect.bottom);
            sEnVisible = true;
            sLastDrawnUptimeMs = SystemClock.uptimeMillis();

            boolean dark = isDarkTheme(candRender);
            boolean active = (getCurrentModeByte() == MODE_ENGLISH);

            // Match Baidu's exact native circular badge color (#424242 on dark skin, #ECEEF2 on light skin)
            int circleColor;
            if (dark) {
                circleColor = sEnPressed ? 0xFF5A5A5A : 0xFF424242;
            } else {
                circleColor = sEnPressed ? 0xFFD6DAE2 : 0xFFECEEF2;
            }
            sCirclePaint.setColor(circleColor);
            canvas.drawCircle(cx, cy, radius, sCirclePaint);

            // Match Baidu's exact native text color: #377EF7 blue when active, #F1F1F1 (dark) / #333333 (light)
            int textColor;
            if (active) {
                textColor = 0xFF377EF7;
            } else {
                textColor = dark ? 0xFFF1F1F1 : 0xFF333333;
            }
            sTextPaint.setColor(textColor);
            sTextPaint.setTextSize(diameter * 0.50f);
            sTextPaint.setFakeBoldText(false);
            Paint.FontMetrics fm = sTextPaint.getFontMetrics();
            float textBaselineY = cy - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText("英", cx, textBaselineY, sTextPaint);
        } catch (Throwable t) {
            logError("drawInlineEnglishButton failed", t);
        }
    }

    private static boolean handleInlineTouch(Object candHandler, MotionEvent ev) {
        try {
            if (!sEnVisible && !sDownOnEn) {
                return false;
            }
            // Verify toolbar mode is actually active (no candidates showing)
            if (!sDownOnEn) {
                if (SystemClock.uptimeMillis() - sLastDrawnUptimeMs > 15000L) {
                    // Still allow if ICandStatus.C() confirms toolbar mode
                    if (!isToolbarModeActive(candHandler)) {
                        sEnVisible = false;
                        return false;
                    }
                } else if (!isToolbarModeActive(candHandler)) {
                    sEnVisible = false;
                    return false;
                }
            }

            int x = Math.round(ev.getX());
            int y = Math.round(ev.getY());
            int action = ev.getActionMasked();

            if (action == MotionEvent.ACTION_DOWN) {
                if (sEnVisible && sEnHitRect.contains(x, y)) {
                    sDownOnEn = true;
                    sEnPressed = true;
                    sLongPressed = false;
                    sMainHandler.removeCallbacks(sLongPressTask);
                    sMainHandler.postDelayed(sLongPressTask, 500L);
                    invalidateToolbarViews();
                    return true;
                }
                return false;
            }

            if (!sDownOnEn) {
                return false;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                boolean inside = sEnHitRect.contains(x, y);
                if (!inside && sEnPressed) {
                    sEnPressed = false;
                    sMainHandler.removeCallbacks(sLongPressTask);
                    invalidateToolbarViews();
                } else if (inside && !sEnPressed && !sLongPressed) {
                    sEnPressed = true;
                    invalidateToolbarViews();
                }
                return true;
            }

            if (action == MotionEvent.ACTION_UP) {
                sMainHandler.removeCallbacks(sLongPressTask);
                boolean shouldTrigger = !sLongPressed && sEnHitRect.contains(x, y);
                sDownOnEn = false;
                sEnPressed = false;
                sLongPressed = false;
                invalidateToolbarViews();
                if (shouldTrigger) {
                    performHaptic(HapticFeedbackConstants.KEYBOARD_TAP);
                    onEnglishButtonTapped();
                }
                return true;
            }

            if (action == MotionEvent.ACTION_CANCEL) {
                sMainHandler.removeCallbacks(sLongPressTask);
                sDownOnEn = false;
                sEnPressed = false;
                sLongPressed = false;
                invalidateToolbarViews();
                return true;
            }
        } catch (Throwable t) {
            logError("handleInlineTouch failed", t);
        }
        return false;
    }

    private static boolean isToolbarModeActive(Object candHandler) {
        try {
            if (candHandler == null) {
                return false;
            }
            // Verified from AbsCandHandler.q0(Canvas): ICandStatus.C() == true means candidates are showing (F1),
            // ICandStatus.C() == false means idle toolbar row is showing (a2 -> b2)!
            Object candStatus = XposedHelpers.getObjectField(candHandler, "N");
            if (candStatus != null) {
                Object res = XposedHelpers.callMethod(candStatus, "C");
                if (res instanceof Boolean) {
                    return !((Boolean) res);
                }
            }
        } catch (Throwable ignored) {
        }
        return sEnVisible;
    }

    private static void onEnglishButtonTapped() {
        sProtectBaiduSlots = true;
        try {
            switchToMode(TYPE_ENGLISH_CAT, sLastEnglishLayout, false);
            syncKeyMapSwitcherForEnglish();
        } finally {
            sProtectBaiduSlots = false;
        }
        sMainHandler.postDelayed(() -> {
            syncKeyMapSwitcherForEnglish();
            invalidateToolbarViews();
        }, 100);
    }

    private static void toggleEnglishLayout() {
        int current = TYPE_ENGLISH_26;
        try {
            Object ls = getLanguageSetting(sClassLoader);
            if (ls != null) {
                current = resolveSavedLayout(ls, TYPE_ENGLISH_CAT, sLastEnglishLayout);
            }
        } catch (Throwable ignored) {
        }
        int next = (current == TYPE_ENGLISH_26) ? TYPE_ENGLISH_9 : TYPE_ENGLISH_26;
        boolean ok;
        sProtectBaiduSlots = true;
        try {
            ok = switchToMode(TYPE_ENGLISH_CAT, next, true);
            syncKeyMapSwitcherForEnglish();
        } finally {
            sProtectBaiduSlots = false;
        }
        if (ok) {
            InputMethodService service = sServiceRef.get();
            if (service != null) {
                Toast.makeText(service,
                        next == TYPE_ENGLISH_9 ? "已切换：英文9键" : "已切换：英文26键",
                        Toast.LENGTH_SHORT).show();
            }
        }
    }

    private static void syncKeyMapSwitcherForEnglish() {
        try {
            if (getCurrentModeByte() != MODE_ENGLISH || sClassLoader == null) {
                return;
            }
            Class<?> kmsCls = XposedHelpers.findClassIfExists("com.baidu.input.ime.KeyMapSwitcher", sClassLoader);
            if (kmsCls != null) {
                // Re-evaluate active slot against current mode (0x11): sets KeyMapSwitcher.b = 2
                // so neither [笔] nor [拼] is marked active, and 1 tap on either switches immediately!
                XposedHelpers.callStaticMethod(kmsCls, "l", MODE_ENGLISH);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void performHaptic(int feedbackConstant) {
        try {
            InputMethodService service = sServiceRef.get();
            if (service != null && service.getWindow() != null && service.getWindow().getWindow() != null) {
                View decor = service.getWindow().getWindow().getDecorView();
                if (decor != null) {
                    decor.performHapticFeedback(feedbackConstant);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void invalidateToolbarViews() {
        try {
            InputMethodService service = sServiceRef.get();
            if (service == null || service.getWindow() == null || service.getWindow().getWindow() == null) {
                return;
            }
            View decor = service.getWindow().getWindow().getDecorView();
            if (decor == null) {
                return;
            }
            View candArea = decor.findViewById(android.R.id.candidatesArea);
            if (candArea != null) {
                invalidateTree(candArea, 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void invalidateTree(View view, int depth) {
        if (view == null || depth > 4) {
            return;
        }
        view.invalidate();
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                invalidateTree(vg.getChildAt(i), depth + 1);
            }
        }
    }

    private static byte getCurrentModeByte() {
        try {
            ClassLoader cl = sClassLoader;
            if (cl == null) {
                return 0;
            }
            Class<?> sessionCls = XposedHelpers.findClassIfExists("com.baidu.input.panel.session.PanelSession", cl);
            if (sessionCls == null) {
                return 0;
            }
            Object session = XposedHelpers.callStaticMethod(sessionCls, "a");
            if (session == null) {
                return 0;
            }
            Object statMac = XposedHelpers.callMethod(session, "d");
            if (statMac == null) {
                return 0;
            }
            return XposedHelpers.getByteField(statMac, "b");
        } catch (Throwable t) {
            return 0;
        }
    }

    private static Object getLanguageSetting(ClassLoader cl) {
        boolean isLandscape = false;
        try {
            Class<?> imeBaseGlobalCls = XposedHelpers.findClassIfExists("com.baidu.input.pub.ImeBaseGlobal", cl);
            if (imeBaseGlobalCls != null) {
                isLandscape = XposedHelpers.getStaticBooleanField(imeBaseGlobalCls, "n");
            }
        } catch (Throwable ignored) {
        }
        Class<?> langMgrCls = XposedHelpers.findClass("com.baidu.input.ime.international.model.LanguageManager", cl);
        Object langMgr = XposedHelpers.callStaticMethod(langMgrCls, "k");
        if (langMgr == null) {
            return null;
        }
        Object langSetting = XposedHelpers.callMethod(langMgr, "o", isLandscape);
        if (langSetting == null) {
            langSetting = XposedHelpers.callMethod(langMgr, "p");
        }
        return langSetting;
    }

    private static int resolveSavedLayout(Object langSetting, int categoryMask, int fallbackType) {
        try {
            Object inputType = XposedHelpers.callMethod(langSetting, "b", categoryMask);
            if (inputType != null) {
                Object curLayout = XposedHelpers.callMethod(langSetting, "c", inputType);
                if (curLayout != null) {
                    int lid = (Integer) XposedHelpers.callMethod(curLayout, "d");
                    if ((lid & MASK_INPUT_TYPE) == categoryMask) {
                        return lid;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return fallbackType;
    }

    private static boolean switchToMode(int categoryMask, int preferredType, boolean forceExact) {
        try {
            ClassLoader cl = sClassLoader;
            if (cl == null) {
                return false;
            }
            Object langSetting = getLanguageSetting(cl);
            if (langSetting == null) {
                return false;
            }

            int targetType;
            if (categoryMask == TYPE_STROKE) {
                targetType = TYPE_STROKE;
            } else if (forceExact) {
                targetType = preferredType;
            } else {
                targetType = resolveSavedLayout(langSetting, categoryMask, preferredType);
            }

            if (categoryMask == TYPE_ENGLISH_CAT) {
                sLastEnglishLayout = targetType;
            }

            // Primary path: Baidu's own CnInputTypeSwitchPresenter
            try {
                Class<?> presenterCls = XposedHelpers.findClass(
                        "com.baidu.input.ime.international.presenter.CnInputTypeSwitchPresenter", cl);
                Object presenter = XposedHelpers.newInstance(presenterCls, langSetting);
                List<?> nodes = (List<?>) XposedHelpers.callMethod(presenter, "o");
                if (nodes != null) {
                    Object exactNode = null;
                    Object catNode = null;
                    for (Object node : nodes) {
                        if (node == null) {
                            continue;
                        }
                        int nodeType = (Integer) XposedHelpers.callMethod(node, "getType");
                        if (nodeType == targetType) {
                            exactNode = node;
                            break;
                        }
                        if (!forceExact && (nodeType & MASK_INPUT_TYPE) == categoryMask && catNode == null) {
                            catNode = node;
                        }
                    }
                    Object chosen = exactNode != null ? exactNode : catNode;
                    if (chosen != null) {
                        XposedHelpers.callMethod(chosen, "e", true);
                        log("Inline button switched via CnInputTypeSwitchPresenter to 0x" + Integer.toHexString(targetType));
                        return true;
                    }
                }
            } catch (Throwable t) {
                logError("CnInputTypeSwitchPresenter switch failed, trying adapter fallback", t);
            }

            // Fallback path: auto-enable and switch via LeafNodeAdapter
            Object inputType = XposedHelpers.callMethod(langSetting, "b", categoryMask);
            if (inputType == null) {
                return false;
            }
            List<?> layouts = (List<?>) XposedHelpers.callMethod(inputType, "b");
            if (layouts != null && !layouts.isEmpty()) {
                Object chosenLayout = null;
                for (Object layout : layouts) {
                    if (layout == null) {
                        continue;
                    }
                    int lid = (Integer) XposedHelpers.callMethod(layout, "d");
                    if (lid == targetType) {
                        chosenLayout = layout;
                        break;
                    }
                }
                if (chosenLayout == null) {
                    chosenLayout = layouts.get(0);
                }
                Class<?> layoutAdapterCls = XposedHelpers.findClass(
                        "com.baidu.input.ime.international.adapter.LayoutLeafNodeAdapter", cl);
                Object adapter = XposedHelpers.newInstance(layoutAdapterCls, chosenLayout, langSetting);
                XposedHelpers.callMethod(adapter, "e", true);
                log("Inline button switched via LayoutLeafNodeAdapter to 0x" + Integer.toHexString(targetType));
                return true;
            } else {
                Class<?> inputAdapterCls = XposedHelpers.findClass(
                        "com.baidu.input.ime.international.adapter.InputTypeLeafNodeAdapter", cl);
                Object adapter = XposedHelpers.newInstance(inputAdapterCls, inputType, langSetting);
                XposedHelpers.callMethod(adapter, "e", true);
                log("Inline button switched via InputTypeLeafNodeAdapter to 0x" + Integer.toHexString(targetType));
                return true;
            }
        } catch (Throwable t) {
            logError("switchToMode failed for 0x" + Integer.toHexString(preferredType), t);
            return false;
        }
    }

    private static boolean isDarkTheme(Object candRender) {
        try {
            // 1. Check CandRender's own toolbar/candidate text color (light text = dark skin!)
            if (candRender != null) {
                Object textColObj = XposedHelpers.callMethod(candRender, "e");
                if (textColObj instanceof Integer) {
                    int c = (Integer) textColObj;
                    if (Color.alpha(c) > 128) {
                        double lum = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c);
                        if (lum > 140) {
                            return true;
                        }
                        if (lum < 110) {
                            return false;
                        }
                    }
                }
            }
            // 2. Fallback: check IME window navigation bar color/appearance
            InputMethodService service = sServiceRef.get();
            if (service != null && service.getWindow() != null && service.getWindow().getWindow() != null) {
                Window win = service.getWindow().getWindow();
                int navColor = win.getNavigationBarColor();
                if (Color.alpha(navColor) > 128) {
                    double lum = 0.299 * Color.red(navColor) + 0.587 * Color.green(navColor) + 0.114 * Color.blue(navColor);
                    return lum < 120;
                }
                if (Build.VERSION.SDK_INT >= 30) {
                    WindowInsetsController controller = win.getInsetsController();
                    if (controller != null) {
                        int appearance = controller.getSystemBarsAppearance();
                        return (appearance & WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS) == 0;
                    }
                }
            }
            if (service != null) {
                int uiMode = service.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                if (uiMode == Configuration.UI_MODE_NIGHT_YES) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void log(String msg) {
        Log.i(TAG, msg);
        try {
            XposedBridge.log(TAG + ": " + msg);
        } catch (Throwable ignored) {
        }
    }

    private static void logError(String msg, Throwable t) {
        Log.e(TAG, msg, t);
        try {
            XposedBridge.log(TAG + ": " + msg);
            XposedBridge.log(t);
        } catch (Throwable ignored) {
        }
    }
}
