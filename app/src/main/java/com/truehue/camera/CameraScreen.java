package com.truehue.camera;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.Consumer;

/** Sculpted 3D Hasselblad-inspired Dark Gunmetal Titanium optical instrument UI. */
final class CameraScreen extends LinearLayout {
    static final int BG = 0xff0b0b0c, TITANIUM_BG = 0xff11100f, PANEL = 0xff181614, ELEVATED = 0xff221f1c;
    static final int INK = 0xfff4f1ea, MUTED = 0xff8d877f, ACCENT = 0xffe89b3c, LINE = 0xff2f2b26;
    private static final int FINDER = 0xff060607;
    private static final int SELECTED = 0x33e89b3c;
    private static final int ACCENT_PILL = 0x24e89b3c;
    private static final PathInterpolator EASE_OUT = new PathInterpolator(.16f, 1f, .3f, 1f);

    static final int TRAY_LENS = 0, TRAY_FILTER = 1, TRAY_EV = 2, TRAY_WB = 3, TRAY_ZOOM = 4;

    final FrameLayout viewport, surfaceHost;
    final FinderOverlay overlay;
    final TextView prompt, action, status, dimensions, telemetry, evBadge;
    final TextView modeBadge, hdrToggle, dngToggle;
    final FrameLayout gallery;
    final Mark helpButton, mode, gridButton;
    final OpticalFilterButton filterButton;
    final ShutterButton shutter;
    final LensRail lensBar, filterBar;
    final OpticalControlKey evChip, wbChip;
    final TextView evReadout, wbReadout, filterDesc, filterCaption, filterCompareBtn;
    final TextView evResetBtn, evCloseBtn, wbCloseBtn;
    final LinearLayout wbPresetRow;
    final DialWheel evWheel, wbWheel;
    final ZoomRulerView zoomRuler;
    final TextView zoomReadout, zoomResetBtn, zoomCloseBtn;
    final ImageView thumbnail, rawPreview;

    private final LinearLayout header, deck, metaStrip, quickCapsule;
    private final FrameLayout stageFrame, printCard;
    private final LinearLayout lensRow, zoomTray, filterTray, evTray, wbTray;
    private final View hdrDivider;
    private final Mark galleryMark;
    private final DarkroomWellView darkroomWell;
    private final SafelightJewel safelightJewel;
    private final LiveLightBadge liveLightBadge;
    private final FinderFrame finderFrame;
    private final View curtain;
    private final ImageView transitionCover;
    private final LeafShutterBlink exposureBlink;
    private TactileEngine tactile;
    private Bitmap transitionBitmap;
    private boolean titaniumChassis = true;
    private boolean hasLenses, proInfoVisible, galleryHasPhoto, galleryProcessing;
    private int activeTray = TRAY_LENS;
    private float aspect = 0.75f;
    private float tiltX, tiltY;
    private long lastTiltMs;
    private float liveZoomFactor = 1f, transitionAnchorZoom = 1f;
    private int liveZoomMm;
    private java.util.List<CameraInput.Lens> currentLenses = java.util.Collections.emptyList();
    private int currentMainMm = 23;
    private int sceneAmbientColor = 0xffe89b3c;
    private int liveKelvin;
    private float lastUserEv, lastManualKelvin;
    private final Runnable clearTransitionTimeout = () -> clearTransitionSnapshot(false);
    private final Runnable collapseZoomTask = () -> {
        if (activeTray == TRAY_ZOOM) {
            showTray(TRAY_LENS);
        }
    };

    CameraScreen(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setBackgroundColor(TITANIUM_BG);
        useSystemInsets(this);

        // 1. Minimal Sculpted Dark Gunmetal Top Plate
        LinearLayout quickChips = new LinearLayout(context);
        quickChips.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout headerTools = new LinearLayout(context);
        headerTools.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        header = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int unconstrained = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                quickChips.measure(unconstrained, unconstrained);
                headerTools.measure(unconstrained, unconstrained);
                int available = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
                boolean stack = MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED
                        && quickChips.getMeasuredWidth() + headerTools.getMeasuredWidth() > available;
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                LayoutParams chipsSize = (LayoutParams) quickChips.getLayoutParams();
                chipsSize.width = stack ? LayoutParams.MATCH_PARENT : 0;
                chipsSize.weight = stack ? 0 : 1;
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(2), dp(8), dp(2));
        addView(header, row(-2));
        header.addView(quickChips, new LayoutParams(0, -2, 1));
        LayoutParams toolsSize = new LayoutParams(-2, -2);
        toolsSize.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        header.addView(headerTools, toolsSize);

        quickCapsule = new LinearLayout(context);
        quickCapsule.setOrientation(HORIZONTAL);
        quickCapsule.setGravity(Gravity.CENTER_VERTICAL);
        quickCapsule.setPadding(dp(3), dp(3), dp(3), dp(3));
        quickCapsule.setBackground(rounded(0xff0f0e0d, 16, 0xff26231f));
        quickChips.addView(quickCapsule, new LayoutParams(-2, -2));

        modeBadge = pill("原彩", 11, INK, 0xff1e1c19, 0);
        modeBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        modeBadge.setLetterSpacing(0.04f);
        quickCapsule.addView(modeBadge, new LayoutParams(-2, -2));

        hdrDivider = headerDivider(context);
        quickCapsule.addView(hdrDivider, dividerLp());

        hdrToggle = pill("亮彩", 11, MUTED, 0, 0);
        hdrToggle.setContentDescription("高光亮彩开关，原 ProXDR");
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            hdrToggle.setVisibility(GONE);
            hdrDivider.setVisibility(GONE);
        }
        quickCapsule.addView(hdrToggle, new LayoutParams(-2, -2));

        quickCapsule.addView(headerDivider(context), dividerLp());

        dngToggle = pill("底片", 11, MUTED, 0, 0);
        dngToggle.setContentDescription("同时保存专业底片（DNG）开关");
        quickCapsule.addView(dngToggle, new LayoutParams(-2, -2));

        helpButton = headerButton(headerTools, Mark.HELP, 7, "新手指南与名词说明", "使用指南");
        gridButton = headerButton(headerTools, Mark.GRID, 7, "构图辅助线与水平仪", "辅助线与水平仪");
        mode = headerButton(headerTools, Mark.SETTINGS, 7, "拍摄设置", "拍摄设置");

        // 2. 3D Recessed Waist-Level Medium-Format Optical Hood & Viewfinder Stage
        stageFrame = new FrameLayout(context) {
            @Override protected void onMeasure(int w, int h) {
                int width = Math.max(0, View.MeasureSpec.getSize(w) - getPaddingLeft() - getPaddingRight());
                int height = Math.max(0, View.MeasureSpec.getSize(h) - getPaddingTop() - getPaddingBottom());
                int fittedWidth = Math.min(width, Math.round(height * aspect));
                FrameLayout.LayoutParams box = (FrameLayout.LayoutParams) viewport.getLayoutParams();
                box.width = fittedWidth;
                box.height = Math.min(height, Math.round(fittedWidth / aspect));
                super.onMeasure(w, h);
            }
        };
        stageFrame.setPadding(dp(6), dp(3), dp(6), dp(3));
        addView(stageFrame, new LayoutParams(-1, 0, 1));

        viewport = new FrameLayout(context);
        viewport.setBackgroundColor(FINDER);
        stageFrame.addView(viewport, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        surfaceHost = new FrameLayout(context);
        viewport.addView(surfaceHost, new FrameLayout.LayoutParams(-1, -1));
        rawPreview = new ImageView(context);
        rawPreview.setBackgroundColor(FINDER);
        rawPreview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        rawPreview.setVisibility(GONE);
        viewport.addView(rawPreview, new FrameLayout.LayoutParams(-1, -1));
        transitionCover = new ImageView(context);
        transitionCover.setBackgroundColor(FINDER);
        transitionCover.setScaleType(ImageView.ScaleType.FIT_CENTER);
        transitionCover.setVisibility(GONE);
        viewport.addView(transitionCover, new FrameLayout.LayoutParams(-1, -1));
        overlay = new FinderOverlay(context);
        viewport.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        curtain = new View(context);
        curtain.setBackgroundColor(FINDER);
        viewport.addView(curtain, new FrameLayout.LayoutParams(-1, -1));
        exposureBlink = new LeafShutterBlink(context);
        viewport.addView(exposureBlink, new FrameLayout.LayoutParams(-1, -1));
        finderFrame = new FinderFrame(context);
        viewport.addView(finderFrame, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout message = column();
        viewport.addView(message, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        prompt = label("", 15, INK);
        prompt.setGravity(Gravity.CENTER);
        prompt.setPadding(dp(20), dp(10), dp(20), dp(10));
        message.addView(prompt);
        action = label("", 14, BG);
        action.setGravity(Gravity.CENTER);
        action.setPadding(dp(20), 0, dp(20), 0);
        action.setMinHeight(dp(48));
        action.setBackground(rounded(ACCENT, 24, 0));
        action.setForeground(ripple(24));
        message.addView(action, new LayoutParams(-2, -2));
        action.setVisibility(GONE);

        // 3. Embedded Top-Plate OLED Light & Telemetry Readout Window
        metaStrip = new LinearLayout(context);
        metaStrip.setPadding(dp(9), dp(3), dp(11), dp(3));
        metaStrip.setGravity(Gravity.CENTER_VERTICAL);
        metaStrip.setMinimumHeight(dp(26));
        metaStrip.setBackground(rounded(0xff0c0b0a, 10, 0xff221f1c));
        LayoutParams metaLp = row(-2);
        metaLp.setMargins(dp(8), dp(2), dp(8), dp(3));
        addView(metaStrip, metaLp);

        liveLightBadge = new LiveLightBadge(context);
        LayoutParams lightLp = new LayoutParams(dp(32), dp(16));
        lightLp.setMarginEnd(dp(8));
        metaStrip.addView(liveLightBadge, lightLp);

        telemetry = label("", 11, MUTED);
        telemetry.setFontFeatureSettings("tnum");
        telemetry.setMaxLines(1);
        metaStrip.addView(telemetry, new LayoutParams(-2, -2));

        evBadge = pill("", 10, ACCENT, ACCENT_PILL, ACCENT);
        evBadge.setVisibility(GONE);
        LayoutParams evBadgeLp = new LayoutParams(-2, -2);
        evBadgeLp.setMarginEnd(dp(8));
        metaStrip.addView(evBadge, evBadgeLp);

        status = label("启动中", 11, MUTED);
        status.setFontFeatureSettings("tnum");
        status.setGravity(Gravity.START);
        status.setMaxLines(1);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        metaStrip.addView(status, stretch());

        dimensions = label("", 11, MUTED);
        dimensions.setFontFeatureSettings("tnum");
        dimensions.setPaddingRelative(dp(8), 0, 0, 0);
        metaStrip.addView(dimensions, new LayoutParams(-2, -2));

        // 4. Sculpted 3D Dark Gunmetal Titanium + Vulcanite Handgrip Deck
        deck = new LinearLayout(context);
        deck.setOrientation(VERTICAL);
        deck.setPadding(0, dp(10), 0, dp(8));
        addView(deck, row(-2));

        // 4a. Contextual 3D Control Tray
        FrameLayout trayHost = new FrameLayout(context);
        LayoutParams trayLp = row(-2);
        trayLp.setMargins(dp(14), dp(2), dp(14), dp(6));
        deck.addView(trayHost, trayLp);

        // Default Clean Optical Zoom Stops + EV/WB Pro Chips Row
        lensRow = new LinearLayout(context);
        lensRow.setOrientation(HORIZONTAL);
        lensRow.setGravity(Gravity.CENTER_VERTICAL);
        trayHost.addView(lensRow, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));

        evChip = new OpticalControlKey(context, OpticalControlKey.KIND_EV);
        evChip.setContentDescription("调节画面亮度，当前标准");
        evChip.setTooltipText("亮度");
        lensRow.addView(evChip, new LayoutParams(dp(52), dp(48)));

        FrameLayout lensCenter = new FrameLayout(context);
        lensRow.addView(lensCenter, new LayoutParams(0, -2, 1));
        lensBar = new LensRail(context, true);
        lensBar.setPadding(dp(4), dp(3), dp(4), dp(3));
        lensBar.setVisibility(GONE);
        lensCenter.addView(lensBar, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        wbChip = new OpticalControlKey(context, OpticalControlKey.KIND_WB);
        wbChip.setContentDescription("调节画面冷暖色调，当前自动");
        wbChip.setTooltipText("色调");
        lensRow.addView(wbChip, new LayoutParams(dp(52), dp(48)));

        // Continuous Optical Focal-Length Zoom Ruler Drawer
        zoomTray = new LinearLayout(context);
        zoomTray.setOrientation(VERTICAL);
        zoomTray.setBackground(rounded(0xff131210, 18, 0xff2b2722));
        zoomTray.setPadding(dp(12), dp(8), dp(12), dp(8));
        zoomTray.setVisibility(GONE);
        trayHost.addView(zoomTray, new FrameLayout.LayoutParams(-1, -2));

        LinearLayout zoomHead = new LinearLayout(context);
        zoomHead.setGravity(Gravity.CENTER_VERTICAL);
        zoomTray.addView(zoomHead, row(-2));
        zoomHead.addView(label("连续变焦", 12, MUTED), new LayoutParams(-2, -2));
        zoomReadout = label("23mm · 1.0×", 12, ACCENT);
        zoomReadout.setFontFeatureSettings("tnum");
        zoomReadout.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        zoomReadout.setPaddingRelative(dp(8), 0, 0, 0);
        zoomHead.addView(zoomReadout, stretch());
        zoomResetBtn = pill("1× 还原", 11, INK, ELEVATED, LINE);
        zoomHead.addView(zoomResetBtn, pillLp(6));
        zoomCloseBtn = pill("收起", 11, BG, ACCENT, 0);
        zoomHead.addView(zoomCloseBtn, new LayoutParams(-2, -2));

        zoomRuler = new ZoomRulerView(context);
        LayoutParams zoomLp = new LayoutParams(-1, dp(48));
        zoomLp.topMargin = dp(4);
        zoomTray.addView(zoomRuler, zoomLp);

        // Optical Tone-Curve Signature Carousel + Press-Hold Split Comparison
        filterTray = new LinearLayout(context);
        filterTray.setOrientation(VERTICAL);
        filterTray.setGravity(Gravity.CENTER_HORIZONTAL);
        filterTray.setVisibility(GONE);
        trayHost.addView(filterTray, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));

        LinearLayout filterHead = new LinearLayout(context);
        filterHead.setGravity(Gravity.CENTER_VERTICAL);
        filterHead.setPadding(dp(4), 0, dp(4), dp(5));
        filterTray.addView(filterHead, row(-2));

        filterDesc = label("", 11, MUTED);
        filterDesc.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        filterDesc.setMaxLines(1);
        filterDesc.setEllipsize(TextUtils.TruncateAt.END);
        filterHead.addView(filterDesc, stretch());

        filterCompareBtn = pill("按住对比原彩", 10, INK, ELEVATED, LINE);
        filterCompareBtn.setContentDescription("按住对比原彩与当前风格效果");
        filterCompareBtn.setVisibility(GONE);
        LayoutParams cmpLp = new LayoutParams(-2, -2);
        cmpLp.setMarginStart(dp(8));
        filterHead.addView(filterCompareBtn, cmpLp);

        filterBar = new LensRail(context, false);
        filterBar.setPadding(dp(6), dp(6), dp(6), dp(6));
        filterBar.setBackground(rounded(0xff131210, 16, 0xff2b2722));
        filterTray.addView(filterBar, new LayoutParams(-1, -2));

        // EV Analog Instrument Drawer
        evTray = new LinearLayout(context);
        evTray.setOrientation(VERTICAL);
        evTray.setBackground(rounded(0xff131210, 18, 0xff2b2722));
        evTray.setPadding(dp(12), dp(8), dp(12), dp(8));
        evTray.setVisibility(GONE);
        trayHost.addView(evTray, new FrameLayout.LayoutParams(-1, -2));

        LinearLayout evHead = new LinearLayout(context);
        evHead.setGravity(Gravity.CENTER_VERTICAL);
        evTray.addView(evHead, row(-2));
        evHead.addView(label("曝光表", 12, MUTED), new LayoutParams(-2, -2));
        evReadout = label("标准", 12, ACCENT);
        evReadout.setFontFeatureSettings("tnum");
        evReadout.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        evReadout.setPaddingRelative(dp(8), 0, 0, 0);
        evHead.addView(evReadout, stretch());
        evResetBtn = pill("归零", 11, INK, ELEVATED, LINE);
        evHead.addView(evResetBtn, pillLp(6));
        evCloseBtn = pill("收起", 11, BG, ACCENT, 0);
        evHead.addView(evCloseBtn, new LayoutParams(-2, -2));

        evWheel = new DialWheel(context, -2.0f, 2.0f, 0.1f, 0f, false);
        LayoutParams wheelLp = new LayoutParams(-1, dp(48));
        wheelLp.topMargin = dp(4);
        evTray.addView(evWheel, wheelLp);

        LinearLayout evHints = new LinearLayout(context);
        evHints.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams evHintsLp = row(-2);
        evHintsLp.topMargin = dp(2);
        evTray.addView(evHints, evHintsLp);
        evHints.addView(label("← 压暗", 10, MUTED), new LayoutParams(-2, -2));
        TextView evHintMid = label("拨动转盘调曝光 · 也可在画面上下滑", 10, MUTED);
        evHintMid.setGravity(Gravity.CENTER);
        evHints.addView(evHintMid, stretch());
        evHints.addView(label("提亮 →", 10, MUTED), new LayoutParams(-2, -2));

        // WB Luminous Kelvin Prism Drawer
        wbTray = new LinearLayout(context);
        wbTray.setOrientation(VERTICAL);
        wbTray.setBackground(rounded(0xff131210, 18, 0xff2b2722));
        wbTray.setPadding(dp(12), dp(8), dp(12), dp(8));
        wbTray.setVisibility(GONE);
        trayHost.addView(wbTray, new FrameLayout.LayoutParams(-1, -2));

        LinearLayout wbHead = new LinearLayout(context);
        wbHead.setGravity(Gravity.CENTER_VERTICAL);
        wbTray.addView(wbHead, row(-2));
        wbReadout = label("自动色调", 12, ACCENT);
        wbReadout.setFontFeatureSettings("tnum");
        wbReadout.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        wbHead.addView(wbReadout, new LayoutParams(-2, -2));

        wbPresetRow = new LinearLayout(context);
        wbPresetRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        wbHead.addView(wbPresetRow, stretch());
        wbCloseBtn = pill("收起", 11, BG, ACCENT, 0);
        wbHead.addView(wbCloseBtn, new LayoutParams(-2, -2));

        wbWheel = new DialWheel(context, 2800f, 8000f, 100f, 5500f, true);
        LayoutParams wbWheelLp = new LayoutParams(-1, dp(48));
        wbWheelLp.topMargin = dp(4);
        wbTray.addView(wbWheel, wbWheelLp);

        LinearLayout wbHints = new LinearLayout(context);
        wbHints.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams wbHintsLp = row(-2);
        wbHintsLp.topMargin = dp(2);
        wbTray.addView(wbHints, wbHintsLp);
        wbHints.addView(label("← 清冷去黄", 10, MUTED), new LayoutParams(-2, -2));
        TextView wbHintMid = label("滑动光学色温棱镜", 10, MUTED);
        wbHintMid.setGravity(Gravity.CENTER);
        wbHints.addView(wbHintMid, stretch());
        wbHints.addView(label("暖调氛围 →", 10, MUTED), new LayoutParams(-2, -2));

        // 5. Asymmetric 3D Primary Shutter & Film-Back Ejection Deck
        FrameLayout controls = new FrameLayout(context);
        controls.setClipChildren(false);
        controls.setPadding(dp(22), dp(2), dp(22), dp(6));
        deck.addView(controls, row(-2));

        // Left: 3D Film-Back Ejection Magazine + Tilted Physical Print
        LinearLayout galleryWrap = column();
        controls.addView(galleryWrap, new FrameLayout.LayoutParams(dp(64), -2, Gravity.START | Gravity.CENTER_VERTICAL));
        gallery = new FrameLayout(context);
        gallery.setClipChildren(false);
        galleryWrap.addView(gallery, new LayoutParams(dp(64), dp(68)));

        printCard = new FrameLayout(context);
        printCard.setBackground(rounded(0xfff4f1ea, 4, 0xff2b2722));
        int cardPad = dp(2.5f);
        printCard.setPadding(cardPad, cardPad, cardPad, dp(5));
        printCard.setRotation(-3.5f);
        printCard.setElevation(dp(4));
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(dp(48), dp(52), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cardLp.bottomMargin = dp(3);
        gallery.addView(printCard, cardLp);

        FrameLayout printInner = new FrameLayout(context);
        printInner.setBackgroundColor(FINDER);
        printInner.setClipToOutline(true);
        printCard.addView(printInner, new FrameLayout.LayoutParams(-1, -1));

        galleryMark = new Mark(context, Mark.GALLERY);
        printInner.addView(galleryMark, new FrameLayout.LayoutParams(-1, -1));
        thumbnail = new ImageView(context);
        thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbnail.setVisibility(GONE);
        printInner.addView(thumbnail, new FrameLayout.LayoutParams(-1, -1));
        darkroomWell = new DarkroomWellView(context);
        darkroomWell.setVisibility(GONE);
        printInner.addView(darkroomWell, new FrameLayout.LayoutParams(-1, -1));

        // 3D Blender titanium film-magazine overhang lip sitting ABOVE the emerging print
        Bitmap slotBmp = OpticalMaterials.filmSlot(context);
        if (slotBmp != null) {
            ImageView slotLip = new ImageView(context);
            slotLip.setImageBitmap(slotBmp);
            slotLip.setScaleType(ImageView.ScaleType.FIT_XY);
            slotLip.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            gallery.addView(slotLip, new FrameLayout.LayoutParams(dp(64), dp(25), Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        }
        safelightJewel = new SafelightJewel(context);
        FrameLayout.LayoutParams jewelLp = new FrameLayout.LayoutParams(dp(8), dp(8), Gravity.TOP | Gravity.END);
        jewelLp.topMargin = dp(4);
        jewelLp.rightMargin = dp(6);
        gallery.addView(safelightJewel, jewelLp);

        gallery.setContentDescription("查看本色相册");
        gallery.setTooltipText("暗房与相册");
        gallery.setFocusable(true);
        TextView galleryCaption = label("底片盒", 10, MUTED);
        galleryCaption.setOnClickListener(v -> gallery.performClick());
        LayoutParams capLp = new LayoutParams(-2, -2);
        capLp.topMargin = dp(2);
        galleryWrap.addView(galleryCaption, capLp);

        // Center: 86dp 3D Perspective Plunging Shutter Assembly
        shutter = new ShutterButton(context);
        controls.addView(shutter, squareAt(86, Gravity.CENTER));
        shutter.setFocusable(true);
        shutter.setClickable(true);
        shutter.setContentDescription("拍照");

        // Right: Sculpted Fanned Optical Style Swatch Deck (distinct from central shutter, symmetric 64dp column)
        LinearLayout filterWrap = column();
        filterWrap.setClipChildren(false);
        controls.addView(filterWrap, new FrameLayout.LayoutParams(dp(64), -2, Gravity.END | Gravity.CENTER_VERTICAL));
        filterButton = new OpticalFilterButton(context);
        filterButton.setForeground(ripple(14));
        filterWrap.addView(filterButton, new LayoutParams(dp(64), dp(68)));
        filterButton.setFocusable(true);
        filterButton.setClickable(true);
        filterCaption = label("风格", 10, MUTED);
        filterCaption.setOnClickListener(v -> filterButton.performClick());
        LayoutParams fCapLp = new LayoutParams(-2, -2);
        fCapLp.topMargin = dp(2);
        filterWrap.addView(filterCaption, fCapLp);

        setTitaniumChassis(true);
        setProInfoVisible(false);
    }

    void setTitaniumChassis(boolean titanium) {
        this.titaniumChassis = titanium;
        setBackgroundColor(titanium ? TITANIUM_BG : BG);
        header.setBackground(OpticalMaterials.topPlateDrawable(getContext(), titanium));
        stageFrame.setBackgroundColor(titanium ? 0xff0b0a0a : BG);
        deck.setBackground(OpticalMaterials.sculptedDeckDrawable(getContext(), titanium));
        quickCapsule.setBackground(rounded(titanium ? 0xff0f0e0d : 0xff121213, 16,
                titanium ? 0xff26231f : 0xff201f1e));
        helpButton.setTintOverride(0xffddd7cd);
        mode.setTintOverride(0xffddd7cd);
        gridButton.setTintOverride(0xffddd7cd);
        styleHeaderPill(modeBadge, true);
        updateHeaderPillsForTheme();
        finderFrame.invalidate();
        filterButton.invalidate();
        evChip.invalidate();
        wbChip.invalidate();
    }

    private void updateHeaderPillsForTheme() {
        styleHeaderPill(hdrToggle, hdrToggle.isSelected());
        styleHeaderPill(dngToggle, dngToggle.isSelected());
    }

    private void styleHeaderPill(TextView pill, boolean active) {
        if (pill == modeBadge) {
            pill.setTextColor(INK);
            pill.setBackground(rounded(titaniumChassis ? 0xff1e1c19 : 0xff19191b, 12, 0));
        } else if (active) {
            pill.setTextColor(ACCENT);
            pill.setBackground(rounded(0x1ee89b3c, 12, 0));
        } else {
            pill.setTextColor(0xff7e7870);
            pill.setBackground(null);
        }
    }

    private View headerDivider(Context context) {
        View divider = new View(context);
        divider.setBackgroundColor(0xff2c2823);
        return divider;
    }

    private LayoutParams dividerLp() {
        LayoutParams lp = new LayoutParams(Math.max(1, dp(0.75f)), dp(10));
        lp.setMarginStart(dp(2));
        lp.setMarginEnd(dp(2));
        return lp;
    }

    void setTactileEngine(TactileEngine engine) {
        this.tactile = engine;
    }

    void setDeviceTilt(float tx, float ty) {
        if (Math.abs(tx - tiltX) < 0.05f && Math.abs(ty - tiltY) < 0.05f) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastTiltMs < 85) return;
        lastTiltMs = now;
        tiltX = tx;
        tiltY = ty;
        if (shutter.isShown()) shutter.invalidate();
    }

    void setSceneLight(int ambientColor, int[] swatches) {
        sceneAmbientColor = ambientColor;
        shutter.invalidate();
        liveLightBadge.setSwatches(swatches);
    }

    void startDarkroomDevelop(Bitmap latentPreview) {
        if (latentPreview == null) return;
        darkroomWell.setLatent(latentPreview);
        safelightJewel.setActive(true);
        if (ValueAnimator.areAnimatorsEnabled()) {
            printCard.animate().cancel();
            printCard.setTranslationY(-dp(26));
            printCard.animate().translationY(0f).setDuration(420).setInterpolator(EASE_OUT).start();
        }
    }

    private Mark headerButton(LinearLayout tools, int kind, int insetDp, String description, String tooltip) {
        Mark button = new Mark(getContext(), kind);
        int inset = dp(insetDp);
        button.setPadding(inset, inset, inset, inset);
        button.setContentDescription(description);
        button.setTooltipText(tooltip);
        button.setFocusable(true);
        button.setForeground(ripple(16));
        tools.addView(button, square(48));
        return button;
    }

    private TextView pill(String text, int sp, int color, int bg, int stroke) {
        TextView view = label(text, sp, color);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(8), dp(4), dp(8), dp(4));
        view.setMinHeight(dp(24));
        if (bg != 0 || stroke != 0) view.setBackground(rounded(bg, 12, stroke));
        view.setForeground(ripple(12));
        view.setFocusable(true);
        return view;
    }

    private LayoutParams pillLp(int marginEndDp) {
        LayoutParams lp = new LayoutParams(-2, -2);
        lp.setMarginEnd(dp(marginEndDp));
        return lp;
    }

    void setShowGrid(boolean show) {
        overlay.setShowGrid(show);
        gridButton.setSelected(show);
        gridButton.invalidate();
    }

    void updateQuickToggle(TextView pill, boolean available, boolean checked, boolean controlsEnabled) {
        boolean active = available && checked;
        boolean enabled = available && controlsEnabled;
        if (pill.isSelected() != active) {
            pill.setSelected(active);
            styleHeaderPill(pill, active);
        }
        pill.setEnabled(enabled);
        pill.setAlpha(enabled ? 1f : .48f);
        pill.setStateDescription(!available ? "当前拍摄模式下不可用" : active ? "已开启" : "已关闭");
    }

    void setProInfoVisible(boolean visible) {
        proInfoVisible = visible;
        telemetry.setVisibility(visible ? VISIBLE : GONE);
        LayoutParams lp = (LayoutParams) evBadge.getLayoutParams();
        lp.setMarginStart(visible ? dp(6) : 0);
        lp.setMarginEnd(visible ? 0 : dp(8));
        evBadge.setLayoutParams(lp);
        status.setGravity(visible ? Gravity.END : Gravity.START);
        status.setPaddingRelative(visible ? dp(8) : 0, 0, 0, 0);
        evChip.setProLabels(visible);
        wbChip.setProLabels(visible);
        updateProChips(lastUserEv, lastManualKelvin);
        refreshMetaVisibility();
    }

    void refreshMetaVisibility() {
        boolean hasStatus = !TextUtils.isEmpty(status.getText());
        status.setVisibility(proInfoVisible && !hasStatus ? INVISIBLE : VISIBLE);
        dimensions.setVisibility(proInfoVisible && activeTray == TRAY_LENS && !hasStatus ? VISIBLE : GONE);
    }

    void updateProChips(float userEv, float manualKelvin) {
        this.lastUserEv = userEv;
        this.lastManualKelvin = manualKelvin;
        evChip.setEvState(userEv, activeTray == TRAY_EV);
        wbChip.setWbState(manualKelvin, activeTray == TRAY_WB);
    }

    String poeticLightMood() {
        if (liveKelvin <= 0) return "轻点对焦 · 长按锁光";
        if (liveKelvin < 3500) return "暖灯夜色 · " + liveKelvin + "K";
        if (liveKelvin < 4600) return "室内柔暖 · " + liveKelvin + "K";
        if (liveKelvin <= 5900) return "自然光色 · " + liveKelvin + "K";
        return "清冷暮蓝 · " + liveKelvin + "K";
    }

    void updateTelemetry(CameraInput.Telemetry t, boolean highlightProtect, float userEv) {
        if (t == null) {
            if (proInfoVisible) telemetry.setText("");
            liveKelvin = 0;
        } else {
            liveKelvin = t.kelvin;
            if (proInfoVisible) {
                StringBuilder sb = new StringBuilder();
                if (t.aperture > 0) sb.append(String.format(Locale.ROOT, "f/%.2f", t.aperture));
                if (t.exposureNs > 0) {
                    if (sb.length() > 0) sb.append(" · ");
                    double sec = t.exposureNs * 1e-9;
                    if (sec >= 0.5) sb.append(String.format(Locale.ROOT, "%.1fs", sec));
                    else sb.append("1/").append(Math.max(1, Math.round(1.0 / sec))).append("s");
                }
                if (t.iso > 0) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append("ISO ").append(t.iso);
                }
                if (t.kelvin > 0) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append(t.kelvin).append("K");
                }
                telemetry.setText(sb.toString());
            }
        }

        if (Math.abs(userEv) >= 0.05f) {
            evBadge.setText(String.format(Locale.ROOT, "亮度 %+.1f", userEv));
            evBadge.setVisibility(VISIBLE);
        } else if (highlightProtect && t != null) {
            evBadge.setText("自动防过曝");
            evBadge.setVisibility(VISIBLE);
        } else {
            evBadge.setVisibility(GONE);
        }
    }

    void setFilterOptions(PhotoFilter selected, Consumer<PhotoFilter> onSelect) {
        filterBar.removeAllViews();
        for (PhotoFilter option : PhotoFilter.values()) {
            OpticalFilterChip choice = new OpticalFilterChip(getContext(), option);
            choice.setText(option.label);
            choice.setTextSize(11);
            choice.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            choice.setTextColor(INK);
            choice.setIncludeFontPadding(false);
            choice.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            choice.setMinHeight(dp(70));
            choice.setPadding(dp(2), dp(49), dp(2), dp(5));
            choice.setFocusable(true);
            choice.setClickable(true);
            choice.setContentDescription(option.label + "，" + option.description);
            choice.setBackground(ripple(12));
            filterBar.addView(choice, stretch());
            choice.setOnClickListener(v -> {
                if (tactile != null) tactile.filterSnap(v);
                onSelect.accept(option);
            });
        }
        updateFilter(selected);
    }

    void updateFilter(PhotoFilter selected) {
        String name = getResources().getString(R.string.current_filter, selected.label);
        filterButton.setContentDescription(name);
        filterButton.setTooltipText(name);
        filterButton.setFilter(selected, true);
        filterCaption.setText(selected == PhotoFilter.ORIGINAL ? "风格" : selected.label);
        filterCaption.setTextColor(selected == PhotoFilter.ORIGINAL ? MUTED : ACCENT);
        filterDesc.setText(selected.description);
        filterCompareBtn.setVisibility(selected != PhotoFilter.ORIGINAL ? VISIBLE : GONE);
        for (int i = 0; i < filterBar.getChildCount(); i++) {
            OpticalFilterChip choice = (OpticalFilterChip) filterBar.getChildAt(i);
            boolean active = i == selected.ordinal();
            choice.setSelected(active);
            choice.setTextColor(active ? ACCENT : INK);
            choice.animateLift(active);
            if (active) filterBar.select(i);
        }
    }

    void showTray(int tray) {
        removeCallbacks(collapseZoomTask);
        int prevTray = activeTray;
        activeTray = tray;
        lensRow.setVisibility(tray == TRAY_LENS ? VISIBLE : (tray == TRAY_ZOOM ? INVISIBLE : GONE));
        lensBar.setVisibility(hasLenses ? (tray == TRAY_LENS ? VISIBLE : (tray == TRAY_ZOOM ? INVISIBLE : GONE)) : GONE);
        View target = switch (tray) {
            case TRAY_ZOOM -> zoomTray;
            case TRAY_FILTER -> filterTray;
            case TRAY_EV -> evTray;
            case TRAY_WB -> wbTray;
            default -> lensRow;
        };
        for (View drawer : new View[]{lensRow, zoomTray, filterTray, evTray, wbTray}) {
            if (drawer != target) {
                drawer.animate().cancel();
                drawer.setAlpha(1f);
                drawer.setTranslationY(0f);
                if (drawer != lensRow) drawer.setVisibility(GONE);
            }
        }
        target.setVisibility(VISIBLE);
        if (isLaidOut() && tray != prevTray && tray != TRAY_LENS && ValueAnimator.areAnimatorsEnabled()) {
            target.animate().cancel();
            target.setAlpha(0f);
            target.setTranslationY(dp(5));
            target.animate().alpha(1f).translationY(0f).setDuration(170).setInterpolator(EASE_OUT).start();
        } else {
            target.animate().cancel();
            target.setAlpha(1f);
            target.setTranslationY(0f);
        }
        refreshMetaVisibility();
        if (tray == TRAY_LENS) {
            lensBar.invalidate();
        }
        filterButton.setSelected(tray == TRAY_FILTER);
        filterButton.invalidate();
    }

    void scheduleZoomAutoCollapse() {
        removeCallbacks(collapseZoomTask);
        postDelayed(collapseZoomTask, 1500);
    }

    void cancelZoomAutoCollapse() {
        removeCallbacks(collapseZoomTask);
    }

    void updateZoomReadout(float zoomFactor, int eqMm, boolean showOverlayBadge) {
        liveZoomFactor = zoomFactor;
        liveZoomMm = eqMm;
        String text = String.format(Locale.ROOT, "%dmm · %.1f×", Math.max(1, eqMm), zoomFactor);
        zoomReadout.setText(text);
        if (showOverlayBadge) {
            overlay.showZoomBadge(text);
        }
    }

    void openContinuousZoom(float currentFactor, int currentMm) {
        updateZoomReadout(currentFactor, currentMm, false);
        zoomRuler.setValue(currentFactor);
        showTray(TRAY_ZOOM);
    }

    void showFilters(boolean open) {
        showTray(open ? TRAY_FILTER : TRAY_LENS);
    }

    int activeTray() {
        return activeTray;
    }

    static void useSystemInsets(View root) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
    }

    void setMode(String badge, String name, String format, int width, int height) {
        modeBadge.setText(badge);
        mode.setContentDescription("拍摄设置，当前" + name);
        dimensions.setText(width > 0 && height > 0 ? format + " · " + width + "×" + height : "");
    }

    void setAspect(int width, int height) {
        aspect = (float) width / height;
        ((View) viewport.getParent()).requestLayout();
    }

    void showTransitionSnapshot(Bitmap snapshot, float anchorZoom) {
        removeCallbacks(clearTransitionTimeout);
        transitionCover.animate().cancel();
        Bitmap prev = transitionBitmap;
        transitionBitmap = snapshot;
        transitionCover.setImageBitmap(snapshot);
        if (prev != null && prev != snapshot && !prev.isRecycled()) {
            prev.recycle();
        }
        transitionAnchorZoom = Math.max(0.1f, anchorZoom);
        transitionCover.setScaleX(1f);
        transitionCover.setScaleY(1f);
        transitionCover.setAlpha(1f);
        transitionCover.setVisibility(VISIBLE);
        curtain.animate().cancel();
        curtain.setAlpha(0f);
        postDelayed(clearTransitionTimeout, 1500);
    }

    void scaleTransitionSnapshot(float currentZoom) {
        if (transitionCover.getVisibility() != VISIBLE) return;
        float s = Math.max(1f, Math.min(2.4f, currentZoom / Math.max(0.1f, transitionAnchorZoom)));
        transitionCover.setScaleX(s);
        transitionCover.setScaleY(s);
    }

    void clearTransitionSnapshot(boolean animate) {
        removeCallbacks(clearTransitionTimeout);
        transitionCover.animate().cancel();
        if (transitionCover.getVisibility() != VISIBLE) {
            if (transitionBitmap != null && !transitionBitmap.isRecycled()) {
                transitionBitmap.recycle();
            }
            transitionBitmap = null;
            return;
        }
        if (animate && ValueAnimator.areAnimatorsEnabled()) {
            transitionCover.animate().alpha(0f).setDuration(140).setInterpolator(EASE_OUT)
                    .withEndAction(() -> clearTransitionSnapshot(false)).start();
        } else {
            transitionCover.setVisibility(GONE);
            transitionCover.setAlpha(1f);
            transitionCover.setScaleX(1f);
            transitionCover.setScaleY(1f);
            transitionCover.setImageDrawable(null);
            if (transitionBitmap != null && !transitionBitmap.isRecycled()) {
                transitionBitmap.recycle();
            }
            transitionBitmap = null;
        }
    }

    void coverFinder() {
        clearTransitionSnapshot(false);
        curtain.animate().cancel();
        curtain.setAlpha(1f);
        exposureBlink.cancel();
    }

    void revealFinder() {
        clearTransitionSnapshot(true);
        curtain.animate().cancel();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            curtain.setAlpha(0f);
        } else {
            curtain.animate().alpha(0f).setDuration(170).setInterpolator(EASE_OUT).start();
        }
    }

    void shutterFeedback() {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        shutter.triggerReleaseAnim();
        exposureBlink.play();
    }

    interface LensSelection { void select(CameraInput.Lens lens); }

    private int resolveMainLensMm(java.util.List<CameraInput.Lens> lenses) {
        for (CameraInput.Lens l : lenses) {
            if ("主摄".equals(l.label) && l.equivalentMm > 0) return l.equivalentMm;
        }
        return !lenses.isEmpty() && lenses.get(0).equivalentMm > 0 ? lenses.get(0).equivalentMm : 23;
    }

    private static String formatZoomBadge(float factor) {
        if (Math.abs(factor - Math.round(factor)) < 0.04f) {
            return Math.round(factor) + "×";
        }
        return String.format(Locale.ROOT, "%.1f×", factor);
    }

    private void applyLensButtonLabel(TextView button, float factor, int eqMm, boolean active) {
        SpannableStringBuilder lensText = new SpannableStringBuilder(formatZoomBadge(factor));
        if (eqMm > 0) {
            int subStart = lensText.length();
            lensText.append('\n').append(Integer.toString(eqMm)).append("mm");
            lensText.setSpan(new AbsoluteSizeSpan(9, true), subStart, lensText.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            lensText.setSpan(new ForegroundColorSpan(active ? ACCENT : MUTED), subStart, lensText.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        button.setText(lensText);
    }

    void updateActiveLensZoomLabel(String selectedId, float zoomFactor, int eqMm) {
        liveZoomFactor = zoomFactor;
        liveZoomMm = eqMm;
        int mainMm = Math.max(1, currentMainMm);
        for (int i = 0; i < lensBar.getChildCount(); i++) {
            View v = lensBar.getChildAt(i);
            if (!(v instanceof TextView)) continue;
            TextView btn = (TextView) v;
            CameraInput.Lens lens = i < currentLenses.size() ? currentLenses.get(i) : null;
            boolean active = selectedId != null && selectedId.equals(v.getTag());
            if (active) {
                applyLensButtonLabel(btn, zoomFactor, eqMm, true);
                btn.setSelected(true);
                btn.setTextColor(ACCENT);
                lensBar.select(i);
            } else if (lens != null) {
                float baseFactor = (lens.equivalentMm > 0) ? (float) lens.equivalentMm / mainMm : 1f;
                applyLensButtonLabel(btn, baseFactor, lens.equivalentMm, false);
                btn.setSelected(false);
                btn.setTextColor(INK);
            }
        }
    }

    void setLenses(java.util.List<CameraInput.Lens> lenses, String selected, LensSelection selection) {
        currentLenses = lenses;
        hasLenses = lenses.size() > 1;
        lensBar.setVisibility(hasLenses ? (activeTray == TRAY_LENS ? VISIBLE : (activeTray == TRAY_ZOOM ? INVISIBLE : GONE)) : GONE);
        int mainMm = resolveMainLensMm(lenses);
        currentMainMm = mainMm;
        zoomRuler.configure(lenses, mainMm);
        boolean reuse = lensBar.getChildCount() == lenses.size();
        for (int i = 0; reuse && i < lenses.size(); i++) {
            reuse = lenses.get(i).id.equals(lensBar.getChildAt(i).getTag());
        }
        if (!reuse) lensBar.removeAllViews();
        for (int i = 0; i < lenses.size(); i++) {
            CameraInput.Lens lens = lenses.get(i);
            TextView button;
            if (reuse) {
                button = (TextView) lensBar.getChildAt(i);
            } else {
                button = label("", 12, INK);
                button.setFontFeatureSettings("tnum");
                button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                button.setGravity(Gravity.CENTER);
                button.setMinHeight(dp(42));
                button.setLineSpacing(dp(1), 1f);
                button.setPadding(dp(2), dp(4), dp(2), dp(4));
                button.setFocusable(true);
                button.setTag(lens.id);
                button.setBackground(ripple(16));
                lensBar.addView(button, stretch());
            }
            float baseFactor = (lens.equivalentMm > 0 && mainMm > 0)
                    ? (float) lens.equivalentMm / mainMm : 1f;
            String focal = lens.equivalentMm > 0 ? lens.equivalentMm + " mm" : "";
            button.setContentDescription(lens.label + " " + formatZoomBadge(baseFactor)
                    + (focal.isEmpty() ? "" : " · 约 " + focal));
            int index = i;
            button.setOnClickListener(v -> {
                if (tactile != null) tactile.dialTick(v);
                lensBar.select(index);
                selection.select(lens);
            });
            boolean active = lens.id.equals(selected);
            float shownFactor = (active && liveZoomMm > 0) ? liveZoomFactor : baseFactor;
            int shownMm = (active && liveZoomMm > 0) ? liveZoomMm : lens.equivalentMm;
            applyLensButtonLabel(button, shownFactor, shownMm, active);
            button.setSelected(active);
            button.setTextColor(active ? ACCENT : INK);
            if (active) lensBar.select(i);
        }
    }

    void showMessage(String message, String button, OnClickListener handler) {
        prompt.setText(message);
        prompt.setVisibility(message.isEmpty() ? GONE : VISIBLE);
        action.setText(button);
        action.setVisibility(button.isEmpty() ? GONE : VISIBLE);
        action.setOnClickListener(handler);
    }

    void controls(boolean ready, boolean busy) {
        controls(ready, busy, false);
    }

    void controls(boolean ready, boolean busy, boolean keepZoomActive) {
        shutter.setEnabled(ready && !busy);
        shutter.setCaptureActive(busy);
        shutter.setAlpha(ready ? 1f : .36f);
        filterButton.setEnabled(ready && !busy);
        filterButton.setAlpha(ready && !busy ? 1f : .45f);
        helpButton.setEnabled(!busy);
        helpButton.setAlpha(!busy ? 1f : .55f);
        mode.setEnabled(ready && !busy);
        mode.setAlpha(ready && !busy ? 1f : .55f);
        modeBadge.setEnabled(ready && !busy);
        evChip.setEnabled(ready && !busy);
        evChip.setAlpha(ready && !busy ? 1f : .48f);
        wbChip.setEnabled(ready && !busy);
        wbChip.setAlpha(ready && !busy ? 1f : .48f);
        zoomRuler.setEnabled((ready || keepZoomActive) && !busy);
        for (LensRail bar : new LensRail[]{lensBar, filterBar}) {
            bar.setAlpha(busy ? .55f : 1f);
            for (int i = 0; i < bar.getChildCount(); i++) bar.getChildAt(i).setEnabled(!busy);
        }
    }

    void showThumbnail(Bitmap image, boolean animate) {
        galleryHasPhoto = image != null;
        thumbnail.animate().cancel();
        thumbnail.setImageBitmap(image);
        thumbnail.setVisibility(galleryHasPhoto ? VISIBLE : GONE);
        galleryMark.setVisibility(galleryHasPhoto ? GONE : VISIBLE);
        if (!galleryProcessing) {
            darkroomWell.clearLatent();
            safelightJewel.setActive(false);
        }
        updateGalleryInteractiveState();
        thumbnail.setAlpha(1f);
        thumbnail.setScaleX(1f);
        thumbnail.setScaleY(1f);
        if (galleryHasPhoto && animate && ValueAnimator.areAnimatorsEnabled()) {
            thumbnail.setAlpha(.45f);
            thumbnail.setScaleX(.92f);
            thumbnail.setScaleY(.92f);
            thumbnail.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(EASE_OUT).start();
        }
    }

    void setGalleryProcessing(boolean processing) {
        if (galleryProcessing == processing) return;
        galleryProcessing = processing;
        darkroomWell.setActive(processing);
        safelightJewel.setActive(processing);
        updateGalleryInteractiveState();
    }

    void setGalleryHasPhoto(boolean hasPhoto) {
        galleryHasPhoto = hasPhoto;
        updateGalleryInteractiveState();
    }

    private void updateGalleryInteractiveState() {
        boolean interactive = galleryHasPhoto || galleryProcessing;
        gallery.setEnabled(interactive);
        gallery.setAlpha(interactive ? 1f : 0.52f);
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(getContext());
        view.setOrientation(VERTICAL);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    TextView label(String text, int size, int color) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        return view;
    }

    GradientDrawable rounded(int color, int radius, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (stroke != 0) drawable.setStroke(Math.max(1, dp(1)), stroke);
        return drawable;
    }

    RippleDrawable ripple(int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x36e89b3c), null, rounded(-1, radius, 0));
    }

    int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LayoutParams row(int height) { return new LayoutParams(-1, height < 0 ? height : dp(height)); }
    private LayoutParams square(int size) { return new LayoutParams(dp(size), dp(size)); }
    private LayoutParams stretch() { return new LayoutParams(0, -2, 1); }
    private FrameLayout.LayoutParams squareAt(int size, int gravity) {
        return new FrameLayout.LayoutParams(dp(size), dp(size), gravity);
    }

    /** Fanned optical color-gel & tone-curve card deck, distinct from the central round shutter. */
    final class OpticalFilterButton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF cardRect = new RectF();
        private final RectF gelRect = new RectF();
        private final RectF swatchRect = new RectF();
        private final Path curvePath = new Path();
        private final Path clipPath = new Path();
        private final float[] nodes = new float[5];
        private final int[] swatches = new int[3];
        private PhotoFilter currentFilter = PhotoFilter.ORIGINAL;
        private int curveColor = 0xffddd7cd;
        private float switchProgress = 1f, pressFraction, fanFraction;
        private ValueAnimator switchAnim, pressAnim, fanAnim;
        private LinearGradient gelLeftGrad, gelRightGrad, bodyGrad, claspGrad, sheenGrad;
        private PhotoFilter cachedFilter;
        private boolean cachedTitanium;
        private float cachedW = -1f, cachedH = -1f;

        OpticalFilterButton(Context context) {
            super(context);
            applyProfile(PhotoFilter.ORIGINAL);
        }

        private void applyProfile(PhotoFilter filter) {
            switch (filter) {
                case MASTER -> {
                    nodes[0] = 0.02f; nodes[1] = 0.17f; nodes[2] = 0.50f; nodes[3] = 0.85f; nodes[4] = 0.98f;
                    curveColor = 0xffe89b3c;
                    swatches[0] = 0xff21334d; swatches[1] = 0xffd4873a; swatches[2] = 0xfff5e0b8;
                }
                case SOFT -> {
                    nodes[0] = 0.06f; nodes[1] = 0.30f; nodes[2] = 0.57f; nodes[3] = 0.77f; nodes[4] = 0.93f;
                    curveColor = 0xffe8ccb0;
                    swatches[0] = 0xff524b44; swatches[1] = 0xffb8a797; swatches[2] = 0xfff4ece0;
                }
                case DETAIL -> {
                    nodes[0] = 0.02f; nodes[1] = 0.13f; nodes[2] = 0.45f; nodes[3] = 0.81f; nodes[4] = 0.98f;
                    curveColor = 0xff9ec2de;
                    swatches[0] = 0xff1b2126; swatches[1] = 0xff70818e; swatches[2] = 0xffece8df;
                }
                case MONO -> {
                    nodes[0] = 0.02f; nodes[1] = 0.15f; nodes[2] = 0.48f; nodes[3] = 0.85f; nodes[4] = 0.98f;
                    curveColor = 0xfff4f1ea;
                    swatches[0] = 0xff181818; swatches[1] = 0xff7d7d7d; swatches[2] = 0xffefefef;
                }
                default -> {
                    nodes[0] = 0.04f; nodes[1] = 0.27f; nodes[2] = 0.50f; nodes[3] = 0.73f; nodes[4] = 0.96f;
                    curveColor = 0xffddd7cd;
                    swatches[0] = 0xff34302b; swatches[1] = 0xff8b7e6d; swatches[2] = 0xffe6ded1;
                }
            }
        }

        @Override public CharSequence getAccessibilityClassName() {
            return android.widget.Button.class.getName();
        }

        @Override public void setSelected(boolean selected) {
            boolean was = isSelected();
            super.setSelected(selected);
            if (was != selected) animateFan(selected ? 1f : 0f);
        }

        void setFilter(PhotoFilter next, boolean animate) {
            PhotoFilter resolved = next == null ? PhotoFilter.ORIGINAL : next;
            if (resolved == currentFilter) {
                invalidate();
                return;
            }
            currentFilter = resolved;
            applyProfile(resolved);
            cachedFilter = null;
            if (switchAnim != null) {
                switchAnim.cancel();
                switchAnim = null;
            }
            if (animate && isLaidOut() && ValueAnimator.areAnimatorsEnabled()) {
                switchProgress = 0f;
                switchAnim = ValueAnimator.ofFloat(0f, 1f);
                switchAnim.setDuration(220);
                switchAnim.setInterpolator(EASE_OUT);
                switchAnim.addUpdateListener(a -> {
                    switchProgress = (float) a.getAnimatedValue();
                    invalidate();
                });
                switchAnim.start();
            } else {
                switchProgress = 1f;
                invalidate();
            }
        }

        private void animateFan(float target) {
            if (fanAnim != null) fanAnim.cancel();
            if (!isLaidOut() || !ValueAnimator.areAnimatorsEnabled()) {
                fanFraction = target;
                invalidate();
                return;
            }
            fanAnim = ValueAnimator.ofFloat(fanFraction, target);
            fanAnim.setDuration(200);
            fanAnim.setInterpolator(EASE_OUT);
            fanAnim.addUpdateListener(a -> {
                fanFraction = (float) a.getAnimatedValue();
                invalidate();
            });
            fanAnim.start();
        }

        @Override public boolean performClick() {
            return super.performClick();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!isEnabled()) return super.onTouchEvent(event);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    animatePress(1f, 70);
                    if (tactile != null) tactile.dialTick(this);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    animatePress(0f, 165);
                    break;
            }
            return super.onTouchEvent(event);
        }

        private void animatePress(float target, long durationMs) {
            if (pressAnim != null) pressAnim.cancel();
            if (!ValueAnimator.areAnimatorsEnabled()) {
                pressFraction = target;
                invalidate();
                return;
            }
            pressAnim = ValueAnimator.ofFloat(pressFraction, target);
            pressAnim.setDuration(durationMs);
            pressAnim.setInterpolator(EASE_OUT);
            pressAnim.addUpdateListener(a -> {
                pressFraction = (float) a.getAnimatedValue();
                invalidate();
            });
            pressAnim.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (switchAnim != null) {
                switchAnim.cancel();
                switchAnim = null;
            }
            if (pressAnim != null) {
                pressAnim.cancel();
                pressAnim = null;
            }
            if (fanAnim != null) {
                fanAnim.cancel();
                fanAnim = null;
            }
            super.onDetachedFromWindow();
        }

        private void ensureShaders(float w, float h) {
            if (cachedFilter == currentFilter && cachedTitanium == titaniumChassis
                    && cachedW == w && cachedH == h && bodyGrad != null) {
                return;
            }
            cachedFilter = currentFilter;
            cachedTitanium = titaniumChassis;
            cachedW = w;
            cachedH = h;

            float gelW = dp(35f), gelH = dp(42f);
            float cardW = dp(43f), cardH = dp(47f);
            boolean mono = currentFilter == PhotoFilter.MONO;
            gelLeftGrad = new LinearGradient(0f, -gelH, 0f, 0f,
                    mono ? 0xff5a5d62 : 0xff4a84bf, mono ? 0xff232528 : 0xff1b334e, Shader.TileMode.CLAMP);
            gelRightGrad = new LinearGradient(0f, -gelH, 0f, 0f,
                    mono ? 0xff9a9690 : 0xffe3943c, mono ? 0xff3a3835 : 0xff5e3410, Shader.TileMode.CLAMP);

            int bodyTop, bodyBot;
            switch (currentFilter) {
                case MASTER -> { bodyTop = 0xff342516; bodyBot = 0xff18130e; }
                case SOFT -> { bodyTop = 0xff332e28; bodyBot = 0xff1c1814; }
                case DETAIL -> { bodyTop = 0xff1c2734; bodyBot = 0xff11171d; }
                case MONO -> { bodyTop = 0xff272729; bodyBot = 0xff121214; }
                default -> { bodyTop = 0xff252928; bodyBot = 0xff141716; }
            }
            bodyGrad = new LinearGradient(0f, -cardH * 0.5f, 0f, cardH * 0.5f,
                    bodyTop, bodyBot, Shader.TileMode.CLAMP);

            claspGrad = new LinearGradient(-cardW * 0.5f, 0f, cardW * 0.5f, 0f,
                    titaniumChassis ? new int[]{0xff8b847b, 0xff524d46, 0xff736c63}
                            : new int[]{0xff383634, 0xff242322, 0xff302e2c},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);

            sheenGrad = new LinearGradient(-cardW * 0.5f, -cardH * 0.5f, cardW * 0.2f, cardH * 0.1f,
                    0x1effffff, 0x00ffffff, Shader.TileMode.CLAMP);
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            ensureShaders(w, h);

            float cx = w * 0.5f;
            float cy = h * 0.54f - dp(2f) * fanFraction + dp(1.4f) * pressFraction;
            float scale = 1f - 0.05f * pressFraction;
            float pivotY = cy + dp(17f) * scale;
            boolean mono = currentFilter == PhotoFilter.MONO;

            // 1. Fanned translucent color-gel backing cards
            float gelW = dp(35f) * scale;
            float gelH = dp(42f) * scale;
            float gelR = dp(5f) * scale;
            gelRect.set(-gelW * 0.5f, -gelH, gelW * 0.5f, 0f);

            canvas.save();
            canvas.translate(cx - dp(2.5f) * scale, pivotY);
            canvas.rotate(-(13f + 5f * fanFraction));
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(gelLeftGrad);
            canvas.drawRoundRect(gelRect, gelR, gelR, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, dp(0.8f)));
            paint.setColor(mono ? 0x44e8ecf2 : 0x66b8deff);
            canvas.drawRoundRect(gelRect, gelR, gelR, paint);
            canvas.restore();

            canvas.save();
            canvas.translate(cx + dp(2.5f) * scale, pivotY);
            canvas.rotate(14f + 5f * fanFraction);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(gelRightGrad);
            canvas.drawRoundRect(gelRect, gelR, gelR, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, dp(0.8f)));
            paint.setColor(mono ? 0x44f4f1ea : 0x77ffd69c);
            canvas.drawRoundRect(gelRect, gelR, gelR, paint);
            canvas.restore();

            // 2. Front sculpted optical tone-curve & swatch card (counter-tilted +3.5° vs left printCard)
            float cardW = dp(43f) * scale;
            float cardH = dp(47f) * scale;
            float cardR = dp(6f) * scale;
            float switchTilt = switchProgress < 1f ? -10f * (1f - switchProgress) : 0f;

            canvas.save();
            canvas.translate(cx, cy);
            canvas.rotate(3.5f + switchTilt);

            // Soft drop shadow beneath front card
            cardRect.set(-cardW * 0.5f + dp(0.8f), -cardH * 0.5f + dp(2.2f),
                    cardW * 0.5f + dp(0.8f), cardH * 0.5f + dp(2.2f));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x6e000000);
            canvas.drawRoundRect(cardRect, cardR, cardR, paint);

            cardRect.set(-cardW * 0.5f, -cardH * 0.5f, cardW * 0.5f, cardH * 0.5f);
            clipPath.reset();
            clipPath.addRoundRect(cardRect, cardR, cardR, Path.Direction.CW);

            canvas.save();
            canvas.clipPath(clipPath);

            // Smoked optical glass body
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(bodyGrad);
            canvas.drawRect(cardRect, paint);
            paint.setShader(null);

            // Brushed titanium top bezel clasp echoing left film slot & center shutter collar
            float claspH = dp(4.2f) * scale;
            gelRect.set(cardRect.left, cardRect.top, cardRect.right, cardRect.top + claspH);
            paint.setShader(claspGrad);
            canvas.drawRect(gelRect, paint);
            paint.setShader(null);
            paint.setColor(0x66000000);
            canvas.drawRect(cardRect.left, cardRect.top + claspH, cardRect.right, cardRect.top + claspH + dp(0.7f), paint);

            // Delicate diagonal glass sheen
            paint.setShader(sheenGrad);
            canvas.drawRect(cardRect, paint);
            paint.setShader(null);
            canvas.restore();

            // Mini 2x2 darkroom grid + neutral diagonal + active cubic tone curve
            float gx0 = cardRect.left + dp(6.5f) * scale;
            float gx1 = cardRect.right - dp(6.5f) * scale;
            float gy0 = cardRect.top + dp(9.5f) * scale;
            float gy1 = cardRect.bottom - dp(12.5f) * scale;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, dp(0.6f)));
            paint.setColor(0x22f4f1ea);
            float mx = (gx0 + gx1) * 0.5f, my = (gy0 + gy1) * 0.5f;
            canvas.drawLine(mx, gy0, mx, gy1, paint);
            canvas.drawLine(gx0, my, gx1, my, paint);
            if (currentFilter != PhotoFilter.ORIGINAL) {
                paint.setColor(0x2af4f1ea);
                canvas.drawLine(gx0, gy1, gx1, gy0, paint);
            }

            curvePath.reset();
            float stepW = (gx1 - gx0) / (nodes.length - 1);
            float plotH = gy1 - gy0;
            float prevX = gx0, prevY = gy1 - nodes[0] * plotH;
            curvePath.moveTo(prevX, prevY);
            for (int i = 1; i < nodes.length; i++) {
                float x = gx0 + i * stepW;
                float y = gy1 - nodes[i] * plotH;
                float midX = (prevX + x) * 0.5f;
                curvePath.cubicTo(midX, prevY, midX, y, x, y);
                prevX = x;
                prevY = y;
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(dp(1.85f) * scale);
            paint.setColor(curveColor);
            canvas.drawPath(curvePath, paint);

            // Midpoint node jewel on curve
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(curveColor);
            canvas.drawCircle(gx0 + 2f * stepW, gy1 - nodes[2] * plotH, dp(1.6f) * scale, paint);

            // Bottom 3-swatch optical palette strip
            float swW = (cardW - dp(12f) * scale) / 3f;
            float swTop = cardRect.bottom - dp(8.5f) * scale;
            float swBot = cardRect.bottom - dp(4.5f) * scale;
            float swGap = dp(0.9f) * scale;
            for (int i = 0; i < 3; i++) {
                swatchRect.set(cardRect.left + dp(6f) * scale + i * swW + (i > 0 ? swGap : 0f),
                        swTop, cardRect.left + dp(6f) * scale + (i + 1) * swW - (i < 2 ? swGap : 0f), swBot);
                paint.setColor(swatches[i]);
                canvas.drawRoundRect(swatchRect, dp(1.5f), dp(1.5f), paint);
            }

            // Machined outer rim & open-tray halo
            paint.setStyle(Paint.Style.STROKE);
            if (isSelected()) {
                paint.setStrokeWidth(dp(3.0f));
                paint.setColor(0x28e89b3c);
                canvas.drawRoundRect(cardRect, cardR, cardR, paint);
                paint.setStrokeWidth(dp(1.55f));
                paint.setColor(ACCENT);
                canvas.drawRoundRect(cardRect, cardR, cardR, paint);
            } else if (currentFilter != PhotoFilter.ORIGINAL) {
                paint.setStrokeWidth(dp(1.25f));
                paint.setColor(ACCENT);
                canvas.drawRoundRect(cardRect, cardR, cardR, paint);
            } else {
                paint.setStrokeWidth(Math.max(1f, dp(1.0f)));
                paint.setColor(titaniumChassis ? 0xff4a443d : 0xff32302d);
                canvas.drawRoundRect(cardRect, cardR, cardR, paint);
            }

            canvas.restore();
        }
    }

    /** Borderless floating optical icon key for Exposure Brightness (EV) and Color Temperature (WB). */
    final class OpticalControlKey extends View {
        static final int KIND_EV = 0, KIND_WB = 1;

        private final int kind;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF barRect = new RectF();
        private final Path clipPath = new Path();
        private final Path splitPath = new Path();
        private float evValue, kelvinValue, pressFraction;
        private boolean trayOpen, proLabels;
        private String labelText = "";
        private ValueAnimator pressAnim;

        OpticalControlKey(Context context, int kind) {
            super(context);
            this.kind = kind;
            setFocusable(true);
            setClickable(true);
            setForeground(ripple(24));
            textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            textPaint.setFontFeatureSettings("tnum");
            textPaint.setTextAlign(Paint.Align.CENTER);
        }

        @Override public CharSequence getAccessibilityClassName() {
            return android.widget.Button.class.getName();
        }

        void setProLabels(boolean proLabels) {
            this.proLabels = proLabels;
        }

        void setEvState(float ev, boolean open) {
            this.evValue = ev;
            this.trayOpen = open;
            boolean adjusted = Math.abs(ev) >= 0.05f;
            this.labelText = adjusted ? String.format(Locale.ROOT, "%+.1f", ev) : "";
            setContentDescription(adjusted ? "调节画面亮度，当前 " + labelText : "调节画面亮度，当前标准");
            setSelected(open);
            invalidate();
        }

        void setWbState(float kelvin, boolean open) {
            this.kelvinValue = kelvin;
            this.trayOpen = open;
            boolean adjusted = kelvin >= 2000f;
            if (adjusted) {
                String tone = kelvin < 4800f ? "偏冷" : (kelvin <= 5900f ? "自然" : "偏暖");
                this.labelText = proLabels ? (Math.round(kelvin) + "K") : tone;
                setContentDescription("调节画面冷暖色调，当前" + tone + " " + Math.round(kelvin) + "K");
            } else {
                this.labelText = "";
                setContentDescription("调节画面冷暖色调，当前自动");
            }
            setSelected(open);
            invalidate();
        }

        @Override public boolean performClick() {
            return super.performClick();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!isEnabled()) return super.onTouchEvent(event);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    animatePress(1f, 65);
                    if (tactile != null) tactile.dialTick(this);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    animatePress(0f, 150);
                    break;
            }
            return super.onTouchEvent(event);
        }

        private void animatePress(float target, long durationMs) {
            if (pressAnim != null) pressAnim.cancel();
            if (!ValueAnimator.areAnimatorsEnabled()) {
                pressFraction = target;
                invalidate();
                return;
            }
            pressAnim = ValueAnimator.ofFloat(pressFraction, target);
            pressAnim.setDuration(durationMs);
            pressAnim.setInterpolator(EASE_OUT);
            pressAnim.addUpdateListener(a -> {
                pressFraction = (float) a.getAnimatedValue();
                invalidate();
            });
            pressAnim.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (pressAnim != null) {
                pressAnim.cancel();
                pressAnim = null;
            }
            super.onDetachedFromWindow();
        }

        private int kelvinColor(float k) {
            if (k <= 5500f) {
                float t = Math.max(0f, Math.min(1f, (k - 2800f) / 2700f));
                return lerpRgb(0xff74a9ff, 0xfff4f1ea, t);
            }
            float t = Math.max(0f, Math.min(1f, (k - 5500f) / 2500f));
            return lerpRgb(0xfff4f1ea, 0xffffb14a, t);
        }

        private int lerpRgb(int a, int b, float t) {
            int r = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t);
            int g = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t);
            int bl = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
            return Color.rgb(r, g, bl);
        }

        private void drawSunGlyph(Canvas canvas, float cx, float cy, float coreR,
                                  float rayIn, float rayOut, float strokePx, int color) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(strokePx);
            paint.setColor(color);
            canvas.drawCircle(cx, cy, coreR, paint);
            for (int i = 0; i < 8; i++) {
                double rad = i * (Math.PI * 0.25);
                float cos = (float) Math.cos(rad), sin = (float) Math.sin(rad);
                canvas.drawLine(cx + cos * rayIn, cy + sin * rayIn,
                        cx + cos * rayOut, cy + sin * rayOut, paint);
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            float cx = w * 0.5f, cy = h * 0.5f;
            float scale = 1f - 0.08f * pressFraction;
            boolean adjusted = !labelText.isEmpty();

            canvas.save();
            canvas.scale(scale, scale, cx, cy);

            if (kind == KIND_EV) {
                if (!adjusted) {
                    drawSunGlyph(canvas, cx, cy, dp(3.8f), dp(6.0f), dp(8.4f),
                            dp(1.55f), trayOpen ? ACCENT : 0xffdfd9cf);
                } else {
                    drawSunGlyph(canvas, cx, h * 0.30f,
                            dp(2.6f), dp(4.1f), dp(5.6f), dp(1.25f), ACCENT);
                    textPaint.setTextSize(dp(11f));
                    textPaint.setColor(ACCENT);
                    Paint.FontMetrics fm = textPaint.getFontMetrics();
                    float textY = h * 0.64f - (fm.ascent + fm.descent) * 0.5f;
                    canvas.drawText(labelText, cx, textY, textPaint);

                    // Delicate centered directional gauge bar
                    float halfTrack = dp(11f);
                    float gy = h - dp(6.5f);
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(0x2cf4f1ea);
                    barRect.set(cx - halfTrack, gy - dp(1f), cx + halfTrack, gy + dp(1f));
                    canvas.drawRoundRect(barRect, dp(1f), dp(1f), paint);

                    float frac = Math.max(-1f, Math.min(1f, evValue / 2.0f));
                    float fillLeft = frac >= 0 ? cx : cx + frac * halfTrack;
                    float fillRight = frac >= 0 ? cx + frac * halfTrack : cx;
                    barRect.set(fillLeft, gy - dp(1f), fillRight, gy + dp(1f));
                    paint.setColor(ACCENT);
                    canvas.drawRoundRect(barRect, dp(1f), dp(1f), paint);
                }
            } else {
                if (!adjusted) {
                    float orbR = dp(8.0f);
                    clipPath.reset();
                    clipPath.addCircle(cx, cy, orbR, Path.Direction.CW);
                    canvas.save();
                    canvas.clipPath(clipPath);
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(0xc474a9ff);
                    canvas.drawRect(cx - orbR, cy - orbR, cx + orbR, cy + orbR, paint);

                    splitPath.reset();
                    splitPath.moveTo(cx + dp(1.3f), cy - orbR);
                    splitPath.cubicTo(cx - dp(2.6f), cy - orbR * 0.25f,
                            cx + dp(2.6f), cy + orbR * 0.25f, cx - dp(1.3f), cy + orbR);
                    splitPath.lineTo(cx + orbR, cy + orbR);
                    splitPath.lineTo(cx + orbR, cy - orbR);
                    splitPath.close();
                    paint.setColor(0xd4ffb14a);
                    canvas.drawPath(splitPath, paint);
                    canvas.restore();

                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(dp(1.35f));
                    paint.setColor(trayOpen ? ACCENT : 0xffdfd9cf);
                    canvas.drawCircle(cx, cy, orbR, paint);

                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(0x88ffffff);
                    canvas.drawCircle(cx - orbR * 0.36f, cy - orbR * 0.36f, dp(1.15f), paint);
                } else {
                    int kCol = kelvinColor(kelvinValue);
                    float orbCy = h * 0.30f;
                    float orbR = dp(5.2f);
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(Color.argb(68, Color.red(kCol), Color.green(kCol), Color.blue(kCol)));
                    canvas.drawCircle(cx, orbCy, orbR + dp(2.4f), paint);
                    paint.setColor(kCol);
                    canvas.drawCircle(cx, orbCy, orbR, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(Math.max(1f, dp(0.85f)));
                    paint.setColor(trayOpen ? ACCENT : 0x99ffffff);
                    canvas.drawCircle(cx, orbCy, orbR, paint);
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(0xaaffffff);
                    canvas.drawCircle(cx - orbR * 0.34f, orbCy - orbR * 0.34f, dp(1.0f), paint);

                    textPaint.setTextSize(dp(10.5f));
                    textPaint.setColor(trayOpen ? ACCENT : INK);
                    Paint.FontMetrics fm = textPaint.getFontMetrics();
                    float textY = h * 0.68f - (fm.ascent + fm.descent) * 0.5f;
                    canvas.drawText(labelText, cx, textY, textPaint);
                }
            }
            canvas.restore();
        }
    }

    /** 6-frame Blender 3D angled plunging shutter release with AGSL scene-light relighting. */
    final class ShutterButton extends View {
        private final OpticalMaterials.ShutterRenderer renderer;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcBounds = new RectF();
        private ValueAnimator sweepAnim, pressAnim;
        private boolean captureActive;
        private float sweepPhase, pressFraction;

        ShutterButton(Context context) {
            super(context);
            renderer = new OpticalMaterials.ShutterRenderer(context);
        }

        @Override public CharSequence getAccessibilityClassName() {
            return android.widget.Button.class.getName();
        }

        void setCaptureActive(boolean active) {
            if (captureActive == active) return;
            captureActive = active;
            if (sweepAnim != null) {
                sweepAnim.cancel();
                sweepAnim = null;
            }
            if (active && ValueAnimator.areAnimatorsEnabled()) {
                sweepAnim = ValueAnimator.ofFloat(0f, 360f);
                sweepAnim.setDuration(900);
                sweepAnim.setRepeatCount(ValueAnimator.INFINITE);
                sweepAnim.setInterpolator(new LinearInterpolator());
                sweepAnim.addUpdateListener(a -> {
                    sweepPhase = (float) a.getAnimatedValue();
                    invalidate();
                });
                sweepAnim.start();
            } else {
                invalidate();
            }
        }

        void triggerReleaseAnim() {
            if (!ValueAnimator.areAnimatorsEnabled()) return;
            animate().cancel();
            setScaleX(0.96f);
            setScaleY(0.96f);
            animate().scaleX(1f).scaleY(1f).setDuration(190).setInterpolator(EASE_OUT).start();
        }

        @Override public boolean performClick() {
            return super.performClick();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!isEnabled()) return super.onTouchEvent(event);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    animatePress(1f, 70);
                    if (tactile != null) tactile.shutterHalfPress(this);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    animatePress(0f, 165);
                    break;
            }
            return super.onTouchEvent(event);
        }

        private void animatePress(float target, long durationMs) {
            if (pressAnim != null) pressAnim.cancel();
            if (!ValueAnimator.areAnimatorsEnabled()) {
                pressFraction = target;
                invalidate();
                return;
            }
            pressAnim = ValueAnimator.ofFloat(pressFraction, target);
            pressAnim.setDuration(durationMs);
            pressAnim.setInterpolator(EASE_OUT);
            pressAnim.addUpdateListener(a -> {
                pressFraction = (float) a.getAnimatedValue();
                invalidate();
            });
            pressAnim.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (sweepAnim != null) {
                sweepAnim.cancel();
                sweepAnim = null;
            }
            if (pressAnim != null) {
                pressAnim.cancel();
                pressAnim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            renderer.draw(canvas, w, h, tiltX, tiltY, sceneAmbientColor, pressFraction);
            if (captureActive) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2.2f));
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setColor(ACCENT);
                float pad = dp(4);
                arcBounds.set(pad, pad, w - pad, h - pad);
                canvas.drawArc(arcBounds, sweepPhase, 105f, false, paint);
            }
        }
    }

    /** Subtle 3-drop live scene light indicator ("此刻的光"). */
    private final class LiveLightBadge extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] current = new int[]{0xff2a2826, 0xff706a62, 0xffd8c2a0};
        private final int[] target = new int[]{0xff2a2826, 0xff706a62, 0xffd8c2a0};
        private ValueAnimator blendAnim;

        LiveLightBadge(Context context) { super(context); }

        void setSwatches(int[] swatches) {
            if (swatches == null || swatches.length < 3) return;
            boolean changed = false;
            for (int i = 0; i < 3; i++) {
                if (target[i] != swatches[i]) {
                    target[i] = swatches[i];
                    changed = true;
                }
            }
            if (!changed) return;
            if (!ValueAnimator.areAnimatorsEnabled()) {
                System.arraycopy(target, 0, current, 0, 3);
                invalidate();
                return;
            }
            final int[] start = current.clone();
            if (blendAnim != null) blendAnim.cancel();
            blendAnim = ValueAnimator.ofFloat(0f, 1f);
            blendAnim.setDuration(320);
            blendAnim.setInterpolator(EASE_OUT);
            blendAnim.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                for (int i = 0; i < 3; i++) current[i] = lerpColor(start[i], target[i], f);
                invalidate();
            });
            blendAnim.start();
        }

        private int lerpColor(int a, int b, float t) {
            int r = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t);
            int g = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t);
            int bl = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
            return Color.rgb(r, g, bl);
        }

        @Override protected void onDetachedFromWindow() {
            if (blendAnim != null) {
                blendAnim.cancel();
                blendAnim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            float cy = h * 0.5f;
            float r = dp(3.4f);
            float spacing = (w - dp(10)) / 2f;
            float x0 = dp(5);
            for (int i = 0; i < 3; i++) {
                float cx = x0 + i * spacing;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(current[i]);
                canvas.drawCircle(cx, cy, r, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, dp(0.6f)));
                paint.setColor(0x44ffffff);
                canvas.drawCircle(cx, cy, r, paint);
            }
        }
    }

    /** Optical tone-curve & color signature card chip that physically lifts when selected. */
    private final class OpticalFilterChip extends TextView {
        private final PhotoFilter option;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path curvePath = new Path();
        private final RectF cardRect = new RectF();
        private final RectF swatchRect = new RectF();
        private final float[] nodes;
        private final int curveColor;
        private final int[] swatches;
        private ValueAnimator liftAnim;
        private float liftDp;

        OpticalFilterChip(Context context, PhotoFilter option) {
            super(context);
            this.option = option;
            switch (option) {
                case MASTER -> {
                    nodes = new float[]{0.02f, 0.17f, 0.50f, 0.85f, 0.98f};
                    curveColor = 0xffe89b3c;
                    swatches = new int[]{0xff21334d, 0xffd4873a, 0xfff5e0b8};
                }
                case SOFT -> {
                    nodes = new float[]{0.06f, 0.30f, 0.57f, 0.77f, 0.93f};
                    curveColor = 0xffe8ccb0;
                    swatches = new int[]{0xff524b44, 0xffb8a797, 0xfff4ece0};
                }
                case DETAIL -> {
                    nodes = new float[]{0.02f, 0.13f, 0.45f, 0.81f, 0.98f};
                    curveColor = 0xff9ec2de;
                    swatches = new int[]{0xff1b2126, 0xff70818e, 0xffece8df};
                }
                case MONO -> {
                    nodes = new float[]{0.02f, 0.15f, 0.48f, 0.85f, 0.98f};
                    curveColor = 0xfff4f1ea;
                    swatches = new int[]{0xff181818, 0xff7d7d7d, 0xffefefef};
                }
                default -> {
                    nodes = new float[]{0.04f, 0.27f, 0.50f, 0.73f, 0.96f};
                    curveColor = 0xffddd7cd;
                    swatches = new int[]{0xff34302b, 0xff8b7e6d, 0xffe6ded1};
                }
            }
        }

        void animateLift(boolean selected) {
            float target = selected ? dp(3f) : 0f;
            if (!isLaidOut() || !ValueAnimator.areAnimatorsEnabled()) {
                liftDp = target;
                invalidate();
                return;
            }
            if (liftAnim != null) liftAnim.cancel();
            liftAnim = ValueAnimator.ofFloat(liftDp, target);
            liftAnim.setDuration(200);
            liftAnim.setInterpolator(EASE_OUT);
            liftAnim.addUpdateListener(a -> {
                liftDp = (float) a.getAnimatedValue();
                invalidate();
            });
            liftAnim.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (liftAnim != null) {
                liftAnim.cancel();
                liftAnim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth();
            float cardW = Math.min(w - dp(6), dp(48));
            float cardH = dp(38);
            float left = (w - cardW) * 0.5f;
            float top = dp(6) - liftDp;
            cardRect.set(left, top, left + cardW, top + cardH);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xff181614);
            canvas.drawRoundRect(cardRect, dp(8), dp(8), paint);

            // Subtle darkroom 3x3 curve plate grid + reference neutral diagonal
            float gx0 = left + dp(5), gx1 = left + cardW - dp(5);
            float gy0 = top + dp(4.5f), gy1 = top + cardH - dp(10.5f);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, dp(0.6f)));
            paint.setColor(0x1cf4f1ea);
            for (int i = 1; i <= 2; i++) {
                float lx = gx0 + (gx1 - gx0) * (i / 3f);
                float ly = gy0 + (gy1 - gy0) * (i / 3f);
                canvas.drawLine(lx, gy0, lx, gy1, paint);
                canvas.drawLine(gx0, ly, gx1, ly, paint);
            }
            if (option != PhotoFilter.ORIGINAL) {
                paint.setColor(0x28f4f1ea);
                canvas.drawLine(gx0, gy1, gx1, gy0, paint);
            }

            // Smooth optical tone-response curve
            curvePath.reset();
            float stepW = (gx1 - gx0) / (nodes.length - 1);
            float plotH = gy1 - gy0;
            float prevX = gx0, prevY = gy1 - nodes[0] * plotH;
            curvePath.moveTo(prevX, prevY);
            for (int i = 1; i < nodes.length; i++) {
                float x = gx0 + i * stepW;
                float y = gy1 - nodes[i] * plotH;
                float midX = (prevX + x) * 0.5f;
                curvePath.cubicTo(midX, prevY, midX, y, x, y);
                prevX = x;
                prevY = y;
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(dp(1.75f));
            paint.setColor(curveColor);
            canvas.drawPath(curvePath, paint);

            // 3-tone optical palette strip along card base
            float swW = (cardW - dp(10)) / 3f;
            float swTop = top + cardH - dp(7);
            float swBot = top + cardH - dp(3.5f);
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 3; i++) {
                swatchRect.set(left + dp(5) + i * swW + (i > 0 ? dp(1) : 0f),
                        swTop, left + dp(5) + (i + 1) * swW - (i < 2 ? dp(1) : 0f), swBot);
                paint.setColor(swatches[i]);
                canvas.drawRoundRect(swatchRect, dp(1.5f), dp(1.5f), paint);
            }

            // Outer frame
            paint.setStyle(Paint.Style.STROKE);
            if (isSelected()) {
                paint.setStrokeWidth(dp(1.5f));
                paint.setColor(ACCENT);
            } else {
                paint.setStrokeWidth(Math.max(1f, dp(0.8f)));
                paint.setColor(0xff322d27);
            }
            canvas.drawRoundRect(cardRect, dp(8), dp(8), paint);
            super.onDraw(canvas);
        }
    }

    /** Sleek Dark Titanium Optical Zoom & Filter Rail (supports horizontal slide into continuous zoom). */
    final class LensRail extends LinearLayout {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bgRect = new RectF();
        private final RectF selection = new RectF();
        private final boolean isZoomDock;
        private ValueAnimator animation;
        private float position = -1;
        private int selected = -1;
        private float downX, downY;
        private boolean draggingZoom;
        private Consumer<Boolean> onDragState;
        private Consumer<Float> onDragDelta;

        LensRail(Context context, boolean isZoomDock) {
            super(context);
            this.isZoomDock = isZoomDock;
        }

        void setHorizontalSlideCallbacks(Consumer<Boolean> onDragState, Consumer<Float> onDragDelta) {
            this.onDragState = onDragState;
            this.onDragDelta = onDragDelta;
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int perItem = isZoomDock ? (getChildCount() > 3 ? 52 : 56) : 64;
            int width = Math.min(MeasureSpec.getSize(widthSpec), dp(12 + perItem * getChildCount()));
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightSpec);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (!isZoomDock || !isEnabled()) return super.onInterceptTouchEvent(ev);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getX();
                    downY = ev.getY();
                    draggingZoom = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    float dx = ev.getX() - downX;
                    float dy = ev.getY() - downY;
                    if (Math.abs(dx) > dp(10) && Math.abs(dx) > Math.abs(dy)) {
                        draggingZoom = true;
                        getParent().requestDisallowInterceptTouchEvent(true);
                        if (onDragState != null) onDragState.accept(true);
                        return true;
                    }
                    break;
            }
            return super.onInterceptTouchEvent(ev);
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            if (!isZoomDock || !isEnabled()) return super.onTouchEvent(ev);
            if (draggingZoom) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_MOVE:
                        if (onDragDelta != null) onDragDelta.accept(ev.getX() - downX);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        draggingZoom = false;
                        getParent().requestDisallowInterceptTouchEvent(false);
                        if (onDragState != null) onDragState.accept(false);
                        return true;
                }
            }
            return super.onTouchEvent(ev);
        }

        void select(int index) {
            if (selected == index) return;
            if (animation != null) animation.cancel();
            selected = index;
            if (position < 0 || !isLaidOut() || !isShown() || !ValueAnimator.areAnimatorsEnabled()) {
                position = index;
                invalidate();
                return;
            }
            final float startPos = position;
            animation = ValueAnimator.ofFloat(0f, 1f);
            animation.setDuration(240);
            animation.setInterpolator(EASE_OUT);
            animation.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                position = startPos + (index - startPos) * t;
                invalidate();
            });
            animation.start();
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (isZoomDock && w > 0 && h > 0) {
                bgRect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xff131211);
                canvas.drawRoundRect(bgRect, dp(22), dp(22), paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, dp(0.9f)));
                paint.setColor(0xff2c2823);
                canvas.drawRoundRect(bgRect, dp(22), dp(22), paint);
            }
            if (position >= 0 && getChildCount() > 0) {
                int from = Math.min((int) position, getChildCount() - 1);
                View a = getChildAt(from), b = getChildAt(Math.min(from + 1, getChildCount() - 1));
                float t = Math.min(1, position - from);
                float left = a.getLeft() + (b.getLeft() - a.getLeft()) * t;
                float right = a.getRight() + (b.getRight() - a.getRight()) * t;
                selection.set(left + dp(1), getPaddingTop() + dp(1),
                        right - dp(1), getHeight() - getPaddingBottom() - dp(1));
                paint.setColor(isZoomDock ? 0xff241f18 : SELECTED);
                paint.setStyle(Paint.Style.FILL);
                float radius = isZoomDock ? dp(18) : dp(12);
                canvas.drawRoundRect(selection, radius, radius, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, dp(1f)));
                paint.setColor(isZoomDock ? 0xaaE89B3C : 0x55e89b3c);
                canvas.drawRoundRect(selection, radius, radius, paint);
                if (isZoomDock) {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(ACCENT);
                    canvas.drawCircle(selection.centerX(), selection.top + dp(3.5f), dp(1.5f), paint);
                }
            }
            super.dispatchDraw(canvas);
        }
    }

    /** Precision logarithmic continuous focal-length zoom ruler with haptic optical detents. */
    final class ZoomRulerView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path needlePath = new Path();
        private float minFactor = 0.78f, maxFactor = 6.0f, value = 1.0f;
        private int mainMm = 23;
        private float[] opticalStops = new float[]{0.78f, 1.0f, 2.57f};
        private int lastTickBin = Integer.MIN_VALUE;
        private float downX, startValue;
        private Consumer<Float> onZoomChange;
        private Runnable onInteractionEnd;

        ZoomRulerView(Context context) { super(context); }

        void configure(java.util.List<CameraInput.Lens> lenses, int mainMm) {
            this.mainMm = Math.max(15, mainMm);
            if (lenses != null && !lenses.isEmpty()) {
                opticalStops = new float[lenses.size()];
                float min = 1f;
                float maxStop = 1f;
                for (int i = 0; i < lenses.size(); i++) {
                    int mm = lenses.get(i).equivalentMm > 0 ? lenses.get(i).equivalentMm : this.mainMm;
                    float f = (float) mm / this.mainMm;
                    opticalStops[i] = f;
                    if (i == 0 || f < min) min = f;
                    if (f > maxStop) maxStop = f;
                }
                minFactor = Math.min(1f, min);
                maxFactor = Math.max(5.0f, maxStop * 2.4f);
            }
            invalidate();
        }

        void setListeners(Consumer<Float> onZoomChange, Runnable onInteractionEnd) {
            this.onZoomChange = onZoomChange;
            this.onInteractionEnd = onInteractionEnd;
        }

        float minFactor() { return minFactor; }
        float maxFactor() { return maxFactor; }

        void setValue(float factor) {
            this.value = Math.max(minFactor, Math.min(maxFactor, factor));
            this.lastTickBin = Math.round(toLogNorm(this.value) * 48f);
            invalidate();
        }

        private float startExternalValue;

        void beginExternalDrag(float initialFactor) {
            startExternalValue = Math.max(minFactor, Math.min(maxFactor, initialFactor));
            setValue(startExternalValue);
        }

        void dragExternal(float deltaX) {
            float span = Math.max(dp(180), getWidth() > 0 ? getWidth() - dp(32) : dp(260));
            applyDrag(startExternalValue, deltaX / span);
        }

        private float toLogNorm(float factor) {
            double lo = Math.log(minFactor);
            double hi = Math.log(maxFactor);
            double cur = Math.log(Math.max(minFactor, Math.min(maxFactor, factor)));
            return (float) Math.max(0.0, Math.min(1.0, (cur - lo) / Math.max(1e-4, hi - lo)));
        }

        private float fromLogNorm(float norm) {
            double lo = Math.log(minFactor);
            double hi = Math.log(maxFactor);
            return (float) Math.exp(lo + Math.max(0f, Math.min(1f, norm)) * (hi - lo));
        }

        private void applyDrag(float anchorVal, float deltaNorm) {
            float targetNorm = Math.max(0f, Math.min(1f, toLogNorm(anchorVal) - deltaNorm * 0.95f));
            float next = fromLogNorm(targetNorm);
            for (float stop : opticalStops) {
                if (Math.abs(next - stop) < 0.032f) {
                    next = stop;
                    break;
                }
            }
            int bin = Math.round(targetNorm * 48f);
            if (bin != lastTickBin) {
                lastTickBin = bin;
                if (tactile != null) tactile.dialTick(this);
                else performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            if (Math.abs(next - value) >= 0.004f) {
                value = next;
                invalidate();
                if (onZoomChange != null) onZoomChange.accept(value);
            }
        }

        @Override public boolean performClick() { return super.performClick(); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    startValue = value;
                    cancelZoomAutoCollapse();
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float span = Math.max(1f, getWidth() - dp(32));
                    applyDrag(startValue, (e.getX() - downX) / span);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    getParent().requestDisallowInterceptTouchEvent(false);
                    if (onInteractionEnd != null) onInteractionEnd.run();
                    return true;
            }
            return super.onTouchEvent(e);
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float cx = w * 0.5f;
            float span = w - dp(24);
            float scaleSpread = span * 0.85f;
            float norm = toLogNorm(value);

            int ticks = 48;
            paint.setTextSize(dp(9.5f));
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            paint.setFontFeatureSettings("tnum");

            for (int i = 0; i <= ticks; i++) {
                float tn = i / (float) ticks;
                float x = cx + (tn - norm) * scaleSpread;
                if (x < dp(6) || x > w - dp(6)) continue;
                float dist = Math.abs(x - cx) / (span * 0.5f);
                if (dist > 1f) continue;
                int alpha = Math.round(220 * Math.max(0.08f, 1f - dist * dist));
                boolean major = (i % 6 == 0);
                float dip = dist * dist * dp(6f);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor((alpha << 24) | (major ? 0xf4f1ea : 0x8d877f));
                paint.setStrokeWidth(major ? dp(1.4f) : dp(0.9f));
                canvas.drawLine(x, dp(16) + dip, x, h - dp(8) + dip * 0.3f, paint);
            }

            // Optical focal-length markers above scale
            for (float stop : opticalStops) {
                float sn = toLogNorm(stop);
                float x = cx + (sn - norm) * scaleSpread;
                if (x < dp(12) || x > w - dp(12)) continue;
                boolean near = Math.abs(stop - value) < 0.04f;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(near ? ACCENT : 0xffb8b1a7);
                canvas.drawCircle(x, dp(10), dp(2f), paint);
                String lbl = formatZoomBadge(stop);
                float tw = paint.measureText(lbl);
                canvas.drawText(lbl, x - tw * 0.5f, dp(7), paint);
            }

            // Warm amber center needle
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ACCENT);
            needlePath.reset();
            needlePath.moveTo(cx - dp(3.5f), dp(2));
            needlePath.lineTo(cx + dp(3.5f), dp(2));
            needlePath.lineTo(cx, dp(7));
            needlePath.close();
            canvas.drawPath(needlePath, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(cx, dp(6.5f), cx, h - dp(4), paint);
        }
    }

    /** Curved analog Hasselblad exposure meter & luminous Kelvin prism with 3D rotary knob. */
    final class DialWheel extends View {
        private final float minVal, maxVal, step;
        private final boolean wbGradient;
        private final Bitmap knobBmp;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF knobDst = new RectF();
        private final RectF arcBounds = new RectF();
        private final Path needlePath = new Path();
        private float value, downX, startVal;
        private int lastTickIndex = Integer.MIN_VALUE;
        private Consumer<Float> listener;

        DialWheel(Context context, float minVal, float maxVal, float step, float initial, boolean wbGradient) {
            super(context);
            this.minVal = minVal;
            this.maxVal = maxVal;
            this.step = step;
            this.value = initial;
            this.wbGradient = wbGradient;
            this.knobBmp = OpticalMaterials.knob3d(context);
        }

        void setOnValueChangeListener(Consumer<Float> listener) {
            this.listener = listener;
        }

        void setValue(float v) {
            this.value = Math.max(minVal, Math.min(maxVal, v));
            this.lastTickIndex = Math.round((this.value - minVal) / step);
            invalidate();
        }

        @Override public boolean performClick() {
            return super.performClick();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    startVal = value;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float span = Math.max(1f, getWidth() - dp(48));
                    float deltaRatio = (e.getX() - downX) / (span * 0.8f);
                    float raw = Math.max(minVal, Math.min(maxVal, startVal - deltaRatio * (maxVal - minVal)));
                    int tick = Math.round((raw - minVal) / step);
                    float snapped = Math.max(minVal, Math.min(maxVal, minVal + tick * step));
                    if (tick != lastTickIndex) {
                        lastTickIndex = tick;
                        if (tactile != null) tactile.dialTick(this);
                        else performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        value = snapped;
                        invalidate();
                        if (listener != null) listener.accept(snapped);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    getParent().requestDisallowInterceptTouchEvent(false);
                    return true;
            }
            return super.onTouchEvent(e);
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            // Left 3D Blender machined knurled rotary dial indicator
            float knobSize = Math.min(dp(38), h - dp(4));
            float knobCx = dp(4) + knobSize * 0.5f;
            float knobCy = h * 0.5f;
            if (knobBmp != null) {
                knobDst.set(knobCx - knobSize * 0.5f, knobCy - knobSize * 0.5f,
                        knobCx + knobSize * 0.5f, knobCy + knobSize * 0.5f);
                canvas.drawBitmap(knobBmp, null, knobDst, paint);
            }

            // Curved analog scale + sweeping amber needle across the remaining instrument bay
            float scaleLeft = knobDst.right + dp(10);
            float scaleRight = w - dp(10);
            float cx = (scaleLeft + scaleRight) * 0.5f;
            float span = Math.max(1f, scaleRight - scaleLeft);
            float norm = (value - minVal) / Math.max(1e-4f, maxVal - minVal);

            // Subtle curved horizon arc
            float arcRadius = span * 1.45f;
            float arcCy = h * 0.28f + arcRadius;
            arcBounds.set(cx - arcRadius, arcCy - arcRadius, cx + arcRadius, arcCy + arcRadius);

            if (wbGradient) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(4));
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setShader(new LinearGradient(scaleLeft, 0, scaleRight, 0,
                        new int[]{0xff74a9ff, 0xfff4f1ea, 0xffffb14a}, null, Shader.TileMode.CLAMP));
                canvas.drawArc(arcBounds, 250f, 40f, false, paint);
                paint.setShader(null);
            }

            int totalSteps = Math.round((maxVal - minVal) / step);
            float currentStep = (value - minVal) / step;
            float tickSpacing = dp(9.5f);
            for (int i = 0; i <= totalSteps; i++) {
                float x = cx + (i - currentStep) * tickSpacing;
                if (x < scaleLeft || x > scaleRight) continue;
                float dist = Math.abs(x - cx) / (span * 0.5f);
                int alpha = Math.round(220 * Math.max(0.1f, 1f - dist * dist));
                boolean major = (i % 5 == 0);
                float curveDip = (dist * dist) * dp(7);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor((alpha << 24) | (major ? 0xf4f1ea : 0x9b968e));
                paint.setStrokeWidth(major ? dp(1.5f) : dp(1));
                canvas.drawLine(x, dp(12) + curveDip, x, h - dp(10) + curveDip * 0.3f, paint);
            }

            // Sweeping mechanical amber needle
            float needleX = cx;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ACCENT);
            needlePath.reset();
            needlePath.moveTo(needleX - dp(4), dp(2));
            needlePath.lineTo(needleX + dp(4), dp(2));
            needlePath.lineTo(needleX, dp(7.5f));
            needlePath.close();
            canvas.drawPath(needlePath, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2.2f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(needleX, dp(7), needleX, h - dp(5), paint);

            // Subtle rotating phase dot around the 3D knob rim
            double angle = Math.toRadians(-140.0 + norm * 280.0);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ACCENT);
            canvas.drawCircle(
                    knobCx + (float) (Math.sin(angle) * knobSize * 0.27f),
                    knobCy - (float) (Math.cos(angle) * knobSize * 0.27f),
                    dp(2f), paint);
        }
    }

    /** Optical viewfinder overlay: rule-of-thirds, spirit level, mini histogram, focus reticle. */
    final class FinderOverlay extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path histPath = new Path();
        private final RectF histBox = new RectF();
        private final RectF lockPill = new RectF();
        private boolean showGrid = true, showHistogram = true;
        private final float[] histBins = new float[HighlightMeter.BINS];
        private float clipFraction;
        private float rollDeg, pitchDeg;
        private float focusX = -1, focusY = -1, focusScale = 1f;
        private boolean focusVisible, focusLocked, draggingEv, zoomBadgeVisible, splitLabelsVisible;
        private float evDisplay;
        private String zoomBadgeText = "", splitRightLabel = "";
        private ValueAnimator reticleAnim;
        private final Runnable fadeZoomBadge = () -> {
            zoomBadgeVisible = false;
            invalidate();
        };
        private final Runnable fadeReticle = () -> {
            if (!focusLocked && !draggingEv) {
                focusVisible = false;
                invalidate();
            }
        };

        FinderOverlay(Context context) { super(context); }

        void setFilterSplitLabels(boolean visible, String rightLabel) {
            String nextRight = rightLabel == null ? "" : rightLabel;
            if (this.splitLabelsVisible == visible && nextRight.equals(this.splitRightLabel)) return;
            this.splitLabelsVisible = visible;
            this.splitRightLabel = nextRight;
            invalidate();
        }

        void showZoomBadge(String text) {
            removeCallbacks(fadeZoomBadge);
            zoomBadgeText = text;
            zoomBadgeVisible = true;
            invalidate();
            postDelayed(fadeZoomBadge, 1100);
        }

        void setShowGrid(boolean show) { this.showGrid = show; invalidate(); }
        void setShowHistogram(boolean show) { this.showHistogram = show; invalidate(); }

        void setHistogram(float[] bins, float clip) {
            if (bins != null && bins.length == histBins.length) {
                System.arraycopy(bins, 0, histBins, 0, histBins.length);
            }
            this.clipFraction = clip;
            if (showHistogram) invalidate();
        }

        void setHorizon(float roll, float pitch) {
            if (Math.abs(roll - rollDeg) < 0.45f && Math.abs(pitch - pitchDeg) < 0.7f) return;
            this.rollDeg = roll;
            this.pitchDeg = pitch;
            if (showGrid) invalidate();
        }

        void showFocus(float nx, float ny, boolean locked) {
            removeCallbacks(fadeReticle);
            focusX = nx;
            focusY = ny;
            focusLocked = locked;
            focusVisible = true;
            if (reticleAnim != null) reticleAnim.cancel();
            if (ValueAnimator.areAnimatorsEnabled()) {
                reticleAnim = ValueAnimator.ofFloat(1.24f, 1f);
                reticleAnim.setDuration(190);
                reticleAnim.setInterpolator(EASE_OUT);
                reticleAnim.addUpdateListener(a -> {
                    focusScale = (float) a.getAnimatedValue();
                    invalidate();
                });
                reticleAnim.start();
            } else {
                focusScale = 1f;
                invalidate();
            }
            if (!locked) postDelayed(fadeReticle, 3600);
        }

        void setDraggingEv(boolean dragging, float ev) {
            this.draggingEv = dragging;
            this.evDisplay = ev;
            if (dragging) removeCallbacks(fadeReticle);
            else if (!focusLocked && focusVisible) postDelayed(fadeReticle, 2200);
            invalidate();
        }

        void clearReticle() {
            removeCallbacks(fadeReticle);
            focusVisible = false;
            focusLocked = false;
            draggingEv = false;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            if (showGrid) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, dp(0.75f)));
                paint.setColor(0x2cffffff);
                canvas.drawLine(w / 3f, 0, w / 3f, h, paint);
                canvas.drawLine(2f * w / 3f, 0, 2f * w / 3f, h, paint);
                canvas.drawLine(0, h / 3f, w, h / 3f, paint);
                canvas.drawLine(0, 2f * h / 3f, w, 2f * h / 3f, paint);

                float pitchFade = 1f - Math.max(0f, Math.min(1f, (Math.abs(pitchDeg) - 54f) / 14f));
                if (pitchFade > 0.02f) {
                    float cx = w * 0.5f, cy = h * 0.5f;
                    float nearest90 = Math.round(rollDeg / 90f) * 90f;
                    float err = rollDeg - nearest90;
                    boolean level = Math.abs(err) < 1.3f;
                    int a = Math.round(pitchFade * (level ? 240 : 175));
                    paint.setColor((a << 24) | (level ? 0xe89b3c : 0xf4f1ea));
                    paint.setStrokeWidth(dp(1.25f));
                    paint.setStrokeCap(Paint.Cap.ROUND);
                    canvas.drawLine(cx - dp(38), cy, cx - dp(26), cy, paint);
                    canvas.drawLine(cx + dp(26), cy, cx + dp(38), cy, paint);
                    canvas.save();
                    canvas.rotate(-err, cx, cy);
                    canvas.drawLine(cx - dp(21), cy, cx - dp(6), cy, paint);
                    canvas.drawLine(cx + dp(6), cy, cx + dp(21), cy, paint);
                    canvas.restore();
                }
            }

            if (showHistogram) {
                float hw = dp(74), hh = dp(26);
                float right = w - dp(10), top = dp(10);
                histBox.set(right - hw, top, right, top + hh);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x9a0b0b0c);
                canvas.drawRoundRect(histBox, dp(6), dp(6), paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, dp(0.75f)));
                paint.setColor(0x36f4f1ea);
                canvas.drawRoundRect(histBox, dp(6), dp(6), paint);

                float padX = dp(4), padY = dp(4);
                float plotW = hw - 2 * padX, plotH = hh - 2 * padY;
                float baseY = histBox.bottom - padY;
                histPath.reset();
                histPath.moveTo(histBox.left + padX, baseY);
                for (int i = 0; i < histBins.length; i++) {
                    float px = histBox.left + padX + (i / (float) (histBins.length - 1)) * plotW;
                    float py = baseY - histBins[i] * plotH;
                    histPath.lineTo(px, py);
                }
                histPath.lineTo(histBox.left + padX + plotW, baseY);
                histPath.close();
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xc8f4f1ea);
                canvas.drawPath(histPath, paint);

                if (clipFraction > 0.015f) {
                    paint.setColor(ACCENT);
                    canvas.drawCircle(histBox.right - dp(4), histBox.top + dp(4), dp(2.2f), paint);
                }
            }

            if (focusLocked) {
                paint.setTextSize(dp(11));
                paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                String text = "已锁定对焦与亮度";
                float tw = paint.measureText(text);
                float pw = tw + dp(20), ph = dp(24);
                lockPill.set(w * 0.5f - pw * 0.5f, dp(10), w * 0.5f + pw * 0.5f, dp(10) + ph);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xc00b0b0c);
                canvas.drawRoundRect(lockPill, dp(12), dp(12), paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(1));
                paint.setColor(ACCENT);
                canvas.drawRoundRect(lockPill, dp(12), dp(12), paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(ACCENT);
                Paint.FontMetrics fm = paint.getFontMetrics();
                canvas.drawText(text, lockPill.centerX() - tw * 0.5f,
                        lockPill.centerY() - (fm.ascent + fm.descent) * 0.5f, paint);
            }

            if (focusVisible && focusX >= 0 && focusY >= 0) {
                float cx = focusX * w, cy = focusY * h;
                float half = dp(29) * focusScale;
                float arm = dp(10);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(1.5f));
                paint.setStrokeCap(Paint.Cap.SQUARE);
                paint.setColor(focusLocked || draggingEv ? ACCENT : INK);
                canvas.drawLine(cx - half, cy - half + arm, cx - half, cy - half, paint);
                canvas.drawLine(cx - half, cy - half, cx - half + arm, cy - half, paint);
                canvas.drawLine(cx + half - arm, cy - half, cx + half, cy - half, paint);
                canvas.drawLine(cx + half, cy - half, cx + half, cy - half + arm, paint);
                canvas.drawLine(cx - half, cy + half - arm, cx - half, cy + half, paint);
                canvas.drawLine(cx - half, cy + half, cx - half + arm, cy + half, paint);
                canvas.drawLine(cx + half - arm, cy + half, cx + half, cy + half, paint);
                canvas.drawLine(cx + half, cy + half, cx + half, cy + half - arm, paint);

                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy, dp(1.7f), paint);

                if (draggingEv) {
                    float barX = cx + half + dp(12) > w - dp(16) ? cx - half - dp(12) : cx + half + dp(12);
                    float barHalf = dp(24);
                    paint.setColor(0x66f4f1ea);
                    paint.setStrokeWidth(dp(1.2f));
                    canvas.drawLine(barX, cy - barHalf, barX, cy + barHalf, paint);
                    float t = Math.max(-1f, Math.min(1f, evDisplay / 2f));
                    float dotY = cy - t * barHalf;
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(ACCENT);
                    canvas.drawCircle(barX, dotY, dp(3.5f), paint);
                }
            }

            if (zoomBadgeVisible && !zoomBadgeText.isEmpty()) {
                paint.setTextSize(dp(12));
                paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                paint.setFontFeatureSettings("tnum");
                float tw = paint.measureText(zoomBadgeText);
                float pw = tw + dp(20), ph = dp(26);
                lockPill.set(w * 0.5f - pw * 0.5f, h - ph - dp(12), w * 0.5f + pw * 0.5f, h - dp(12));
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xc8121110);
                canvas.drawRoundRect(lockPill, dp(13), dp(13), paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, dp(0.9f)));
                paint.setColor(0x88e89b3c);
                canvas.drawRoundRect(lockPill, dp(13), dp(13), paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(INK);
                Paint.FontMetrics fm = paint.getFontMetrics();
                canvas.drawText(zoomBadgeText, lockPill.centerX() - tw * 0.5f,
                        lockPill.centerY() - (fm.ascent + fm.descent) * 0.5f, paint);
            }

            if (splitLabelsVisible && !splitRightLabel.isEmpty()) {
                drawSplitSideBadge(canvas, "原彩", w * 0.25f, h - dp(26), false);
                drawSplitSideBadge(canvas, splitRightLabel, w * 0.75f, h - dp(26), true);
            }
        }

        private void drawSplitSideBadge(Canvas canvas, String text, float cx, float cy, boolean accent) {
            paint.setTextSize(dp(11));
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            float tw = paint.measureText(text);
            float pw = tw + dp(16), ph = dp(22);
            lockPill.set(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xc40e0d0c);
            canvas.drawRoundRect(lockPill, dp(11), dp(11), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, dp(0.8f)));
            paint.setColor(accent ? ACCENT : 0x55f4f1ea);
            canvas.drawRoundRect(lockPill, dp(11), dp(11), paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(accent ? ACCENT : INK);
            Paint.FontMetrics fm = paint.getFontMetrics();
            canvas.drawText(text, lockPill.centerX() - tw * 0.5f,
                    lockPill.centerY() - (fm.ascent + fm.descent) * 0.5f, paint);
        }
    }

    /** Crisp mechanical iris pulse across the optical viewfinder on shutter release. */
    private final class LeafShutterBlink extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix shaderMatrix = new Matrix();
        private final RadialGradient radial = new RadialGradient(0f, 0f, 1f,
                new int[]{0x4e060607, 0xb0060607},
                new float[]{0.45f, 1f}, Shader.TileMode.CLAMP);
        private ValueAnimator anim;
        private float progress;
        private boolean playing;

        LeafShutterBlink(Context context) {
            super(context);
            setAlpha(1f);
        }

        void play() {
            if (!ValueAnimator.areAnimatorsEnabled()) return;
            if (anim != null) anim.cancel();
            playing = true;
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(175);
            anim.setInterpolator(EASE_OUT);
            anim.addUpdateListener(a -> {
                progress = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator animation) {
                    playing = false;
                    invalidate();
                }
            });
            anim.start();
        }

        void cancel() {
            if (anim != null) anim.cancel();
            playing = false;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (!playing) return;
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float pulse = (float) Math.sin(progress * Math.PI);
            float radius = (float) Math.hypot(w * 0.5f, h * 0.5f) * (1.05f - 0.30f * pulse);
            shaderMatrix.setScale(Math.max(1f, radius), Math.max(1f, radius));
            shaderMatrix.postTranslate(w * 0.5f, h * 0.5f);
            radial.setLocalMatrix(shaderMatrix);
            paint.setShader(radial);
            paint.setAlpha(Math.round(255 * pulse));
            canvas.drawRect(0f, 0f, w, h, paint);
        }
    }

    /** Recessed 3D medium-format optical hood frame with gyroscopic parallax shadows. */
    private final class FinderFrame extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mask = new Path();
        private final RectF bounds = new RectF();

        FinderFrame(Context context) { super(context); }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            bounds.set(0f, 0f, w, h);
            mask.reset();
            mask.setFillType(Path.FillType.EVEN_ODD);
            mask.addRect(0, 0, w, h, Path.Direction.CW);
            mask.addRoundRect(bounds, dp(6), dp(6), Path.Direction.CW);
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xff0f0e0d);
            canvas.drawPath(mask, paint);

            // Static recessed optical hood inner rim + machined outer chamfer
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2.2f));
            paint.setColor(0x88000000);
            bounds.set(dp(1), dp(1), w - dp(1), h - dp(1));
            canvas.drawRoundRect(bounds, dp(6), dp(6), paint);

            paint.setStrokeWidth(Math.max(1f, dp(0.9f)));
            paint.setColor(titaniumChassis ? 0x3ad2c6b4 : 0x20d2c6b4);
            bounds.set(dp(0.5f), dp(0.5f), w - dp(0.5f), h - dp(0.5f));
            canvas.drawRoundRect(bounds, dp(6), dp(6), paint);
        }
    }

    static final class Mark extends View {
        static final int SHUTTER = 0, GALLERY = 2, SETTINGS = 3, BACK = 4, GRID = 5, SHARE = 6, HELP = 7, DELETE = 8, ALBUM_GRID = 9;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF arcBounds = new RectF();
        private final int kind;
        private int tintOverride;
        private boolean captureActive;
        private float sweepPhase;
        private ValueAnimator sweepAnim;

        Mark(Context context, int kind) { super(context); this.kind = kind; }

        void setTintOverride(int color) {
            this.tintOverride = color;
            invalidate();
        }

        @Override public CharSequence getAccessibilityClassName() {
            return isClickable() ? android.widget.Button.class.getName() : super.getAccessibilityClassName();
        }

        void setCaptureActive(boolean active) {
            if (kind != SHUTTER || captureActive == active) return;
            captureActive = active;
            if (sweepAnim != null) {
                sweepAnim.cancel();
                sweepAnim = null;
            }
            if (active && ValueAnimator.areAnimatorsEnabled()) {
                sweepAnim = ValueAnimator.ofFloat(0f, 360f);
                sweepAnim.setDuration(900);
                sweepAnim.setRepeatCount(ValueAnimator.INFINITE);
                sweepAnim.setInterpolator(new LinearInterpolator());
                sweepAnim.addUpdateListener(a -> {
                    sweepPhase = (float) a.getAnimatedValue();
                    invalidate();
                });
                sweepAnim.start();
            } else {
                invalidate();
            }
        }

        @Override protected void onDetachedFromWindow() {
            if (sweepAnim != null) {
                sweepAnim.cancel();
                sweepAnim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.save();
            canvas.translate(getPaddingLeft(), getPaddingTop());
            canvas.scale((getWidth() - getPaddingLeft() - getPaddingRight()) / 48f,
                    (getHeight() - getPaddingTop() - getPaddingBottom()) / 48f);
            int baseInk = tintOverride != 0 ? tintOverride : INK;
            paint.setColor(isSelected() ? ACCENT : baseInk);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.5f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            switch (kind) {
                case SHUTTER:
                    paint.setStrokeWidth(1.4f);
                    paint.setColor(captureActive ? 0x44f4f1ea : baseInk);
                    canvas.drawCircle(24, 24, 22.0f, paint);
                    paint.setColor(captureActive ? 0xffd0cfc8 : 0xfff4f1ea);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(24, 24, captureActive ? 16.8f : 18.4f, paint);
                    if (captureActive) {
                        paint.setStyle(Paint.Style.STROKE);
                        paint.setStrokeWidth(1.9f);
                        paint.setColor(ACCENT);
                        arcBounds.set(2f, 2f, 46f, 46f);
                        canvas.drawArc(arcBounds, sweepPhase, 115f, false, paint);
                    }
                    break;
                case GALLERY:
                    canvas.drawRoundRect(12, 13, 36, 35, 4, 4, paint);
                    canvas.drawCircle(19, 19.5f, 1.75f, paint);
                    canvas.drawLine(13, 31, 21, 25, paint);
                    canvas.drawLine(21, 25, 26, 29, paint);
                    canvas.drawLine(26, 29, 34, 22, paint);
                    break;
                case SETTINGS:
                    canvas.drawLine(13, 19, 35, 19, paint);
                    canvas.drawLine(13, 29, 35, 29, paint);
                    canvas.drawLine(20, 15.5f, 20, 22.5f, paint);
                    canvas.drawLine(28, 25.5f, 28, 32.5f, paint);
                    break;
                case BACK:
                    paint.setStrokeWidth(2.1f);
                    canvas.drawLine(15, 24, 34, 24, paint);
                    canvas.drawLine(15, 24, 23, 16, paint);
                    canvas.drawLine(15, 24, 23, 32, paint);
                    break;
                case GRID:
                    paint.setStrokeWidth(1.55f);
                    canvas.drawRoundRect(12, 12, 36, 36, 3, 3, paint);
                    canvas.drawLine(20, 12.5f, 20, 35.5f, paint);
                    canvas.drawLine(28, 12.5f, 28, 35.5f, paint);
                    canvas.drawLine(12.5f, 20, 35.5f, 20, paint);
                    canvas.drawLine(12.5f, 28, 35.5f, 28, paint);
                    break;
                case SHARE:
                    paint.setStrokeWidth(1.85f);
                    canvas.drawLine(24, 13, 24, 28, paint);
                    canvas.drawLine(24, 13, 18.5f, 18.5f, paint);
                    canvas.drawLine(24, 13, 29.5f, 18.5f, paint);
                    canvas.drawLine(15, 25, 15, 34, paint);
                    canvas.drawLine(15, 34, 33, 34, paint);
                    canvas.drawLine(33, 34, 33, 25, paint);
                    break;
                case HELP:
                    paint.setStrokeWidth(1.55f);
                    canvas.drawCircle(24, 24, 12.2f, paint);
                    paint.setStrokeWidth(1.75f);
                    arcBounds.set(20.6f, 16.8f, 27.4f, 23.4f);
                    canvas.drawArc(arcBounds, 200f, 225f, false, paint);
                    canvas.drawLine(24, 23.4f, 24, 26.8f, paint);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(24, 30.6f, 1.15f, paint);
                    break;
                case DELETE:
                    paint.setStrokeWidth(1.65f);
                    canvas.drawLine(14, 17, 34, 17, paint);
                    canvas.drawLine(20.5f, 14, 27.5f, 14, paint);
                    canvas.drawLine(20.5f, 14, 20.5f, 17, paint);
                    canvas.drawLine(27.5f, 14, 27.5f, 17, paint);
                    canvas.drawLine(17, 17, 18.5f, 34, paint);
                    canvas.drawLine(18.5f, 34, 29.5f, 34, paint);
                    canvas.drawLine(29.5f, 34, 31, 17, paint);
                    canvas.drawLine(22, 21.5f, 22.3f, 29.5f, paint);
                    canvas.drawLine(26, 21.5f, 25.7f, 29.5f, paint);
                    break;
                case ALBUM_GRID:
                    paint.setStrokeWidth(1.65f);
                    canvas.drawRoundRect(13, 13, 22, 22, 2.5f, 2.5f, paint);
                    canvas.drawRoundRect(26, 13, 35, 22, 2.5f, 2.5f, paint);
                    canvas.drawRoundRect(13, 26, 22, 35, 2.5f, 2.5f, paint);
                    canvas.drawRoundRect(26, 26, 35, 35, 2.5f, 2.5f, paint);
                    break;
                default: break;
            }
            canvas.restore();
        }
    }

    /** 3D ruby-amber darkroom safelight pilot jewel next to the film ejection slot. */
    private final class SafelightJewel extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private ValueAnimator anim;
        private float pulse;
        private boolean active;

        SafelightJewel(Context context) { super(context); }

        void setActive(boolean active) {
            if (this.active == active) return;
            this.active = active;
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            if (active && ValueAnimator.areAnimatorsEnabled()) {
                anim = ValueAnimator.ofFloat(0f, 1f);
                anim.setDuration(1100);
                anim.setRepeatCount(ValueAnimator.INFINITE);
                anim.addUpdateListener(a -> {
                    pulse = (float) a.getAnimatedValue();
                    invalidate();
                });
                anim.start();
            } else {
                invalidate();
            }
        }

        @Override protected void onDetachedFromWindow() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f, cy = getHeight() * 0.5f;
            float r = Math.min(cx, cy) - dp(1.5f);
            if (r <= 0) return;
            paint.setStyle(Paint.Style.FILL);
            if (active) {
                float glow = 0.55f + 0.45f * (float) Math.sin(pulse * 2.0 * Math.PI);
                paint.setColor(Color.argb(Math.round(130 * glow), 232, 122, 36));
                canvas.drawCircle(cx, cy, r + dp(2), paint);
                paint.setColor(Color.argb(Math.round(255 * (0.75f + 0.25f * glow)), 255, 148, 56));
            } else {
                paint.setColor(0xff2a2520);
            }
            canvas.drawCircle(cx, cy, r, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, dp(0.75f)));
            paint.setColor(0x55ffffff);
            canvas.drawCircle(cx, cy, r, paint);
        }
    }

    /** Darkroom developing well overlay inside the ejected miniature print. */
    private final class DarkroomWellView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint sweepPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix sweepMatrix = new Matrix();
        private final LinearGradient sweepShader = new LinearGradient(0f, 0f, 1f, 0.8f,
                new int[]{0x00e89b3c, 0x4de89b3c, 0x00e89b3c},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
        private final ColorMatrixColorFilter latentFilter;
        private final RectF dst = new RectF();
        private Bitmap latent;
        private ValueAnimator anim;
        private float phase;
        private boolean active;

        DarkroomWellView(Context context) {
            super(context);
            sweepPaint.setShader(sweepShader);
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(0.22f);
            cm.postConcat(new ColorMatrix(new float[]{
                    1.05f, 0, 0, 0, 8,
                    0, 0.92f, 0, 0, 2,
                    0, 0, 0.78f, 0, -4,
                    0, 0, 0, 1, 0
            }));
            latentFilter = new ColorMatrixColorFilter(cm);
        }

        void setLatent(Bitmap bmp) {
            this.latent = bmp;
            invalidate();
        }

        void clearLatent() {
            this.latent = null;
            invalidate();
        }

        void setActive(boolean active) {
            if (this.active == active) return;
            this.active = active;
            setVisibility(active ? VISIBLE : GONE);
            if (!active) latent = null;
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            if (active && ValueAnimator.areAnimatorsEnabled()) {
                anim = ValueAnimator.ofFloat(0f, 1f);
                anim.setDuration(1400);
                anim.setRepeatCount(ValueAnimator.INFINITE);
                anim.setInterpolator(new LinearInterpolator());
                anim.addUpdateListener(a -> {
                    phase = (float) a.getAnimatedValue();
                    invalidate();
                });
                anim.start();
            } else {
                invalidate();
            }
        }

        @Override protected void onDetachedFromWindow() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (!active) return;
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            if (latent != null && !latent.isRecycled()) {
                paint.setColorFilter(latentFilter);
                float scale = Math.max((float) w / latent.getWidth(), (float) h / latent.getHeight());
                float dw = latent.getWidth() * scale, dh = latent.getHeight() * scale;
                dst.set((w - dw) * 0.5f, (h - dh) * 0.5f, (w + dw) * 0.5f, (h + dh) * 0.5f);
                canvas.drawBitmap(latent, null, dst, paint);
                paint.setColorFilter(null);
            } else {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x99141312);
                canvas.drawRect(0, 0, w, h, paint);
            }

            float sx = -w + 3f * w * phase;
            sweepMatrix.setScale(w * 0.85f, Math.max(1f, h));
            sweepMatrix.postTranslate(sx, 0f);
            sweepShader.setLocalMatrix(sweepMatrix);
            canvas.drawRect(0, 0, w, h, sweepPaint);
        }
    }
}
