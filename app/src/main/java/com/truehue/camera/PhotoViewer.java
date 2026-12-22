package com.truehue.camera;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.LinearInterpolator;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Warm darkroom light-table photo viewer with live developing ritual, filmstrip, and swatch print cards. */
final class PhotoViewer {
    interface Host {
        void onShootColor(int color);
        void onShare(Uri uri);
        void onOpenInGallery(Uri uri);
        void onLibraryChanged(Uri newestUri, long newestTakenAt);
        void onPhotoDeleted(Uri uri);
        void onDismiss();
    }

    private static final int PAGE_SIZE = 60;
    private static final Comparator<PhotoStore.PhotoEntry> NEWEST_FIRST = Comparator
            .comparing((PhotoStore.PhotoEntry photo) -> photo.dateTaken,
                    Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(Comparator.comparingLong((PhotoStore.PhotoEntry photo) -> photo.id).reversed());
    private static final int MAX_FILMSTRIP_ITEMS = 60;
    private static final ExecutorService LOADER = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "TrueHue-Viewer");
        t.setDaemon(true);
        return t;
    });

    private static final ExecutorService THUMB_LOADER = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "TrueHue-Thumbnail");
        t.setDaemon(true);
        return t;
    });

    private final Activity activity;
    private final CameraScreen ui;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<PhotoStore.PhotoEntry> photos = new ArrayList<>();
    private final Set<Uri> excluded = new HashSet<>();
    private final LruCache<Uri, Bitmap> fullCache = new LruCache<>(3);
    private final LruCache<Uri, TrueHuePrintCard.Samples> paletteCache = new LruCache<>(24);
    private static final class Thumbnail {
        final Bitmap bitmap;
        final int requested;
        Thumbnail(Bitmap bitmap, int requested) {
            this.bitmap = bitmap;
            this.requested = requested;
        }
    }

    private final LruCache<Uri, Thumbnail> thumbCache = new LruCache<Uri, Thumbnail>(12 * 1024) {
        @Override protected int sizeOf(Uri key, Thumbnail value) {
            return Math.max(1, value.bitmap.getAllocationByteCount() / 1024);
        }
    };

    private Dialog dialog, cardSheet;
    private Runnable unregisterBack;
    private LinearLayout singleLayer, gridLayer, header, bottomDock, filmstripRow;
    private TextView titleView, timeView, modePill, hdrPill, exifView, loadingText, gridCountView;
    private CameraPanels.ZoomableImageView photoView;
    private LinearLayout loadingOverlay;
    private DarkroomStageView darkroomStage;
    private SwatchBarView swatchBar;
    private TextView shootAgain;
    private HorizontalScrollView filmstripScroll;
    private GridView gridView;
    private GridAdapter gridAdapter;

    private int currentIndex = -1;
    private volatile int loadGen;
    // Keep just the latest 1440px software copy for the colour card. A
    // hardware-backed full-size viewer image cannot be sampled directly.
    private final LruCache<Uri, Bitmap> colorSource = new LruCache<>(1);
    private final LruCache<Uri, PhotoStore.PhotoMeta> metaCache = new LruCache<>(24);
    private int filmstripStart;
    private Uri displayedUri, loadingUri, pendingRevealUri;
    private TextView shareButton, printButton, deleteButton, openGalleryButton;
    private PhotoStore.PhotoEntry pageAnchor;
    private boolean loadingPage, hasMore = true;
    private boolean pendingSave;
    private long latestSavedTime = Long.MIN_VALUE;
    private Uri latestSavedUri;
    private Bitmap latentPreview;
    private boolean showingGrid;
    private boolean chromeVisible = true;
    private boolean userNavigated;
    private volatile boolean dismissed;

    private PhotoViewer(Activity activity, CameraScreen ui, boolean pendingSave, Bitmap latentPreview, Host host) {
        this.activity = activity;
        this.ui = ui;
        this.pendingSave = pendingSave;
        this.latentPreview = latentPreview;
        this.host = host;
    }

    static PhotoViewer open(Activity activity, CameraScreen ui, Uri initialUri, boolean pendingSave, Host host) {
        return open(activity, ui, initialUri, pendingSave, null, host);
    }

    static PhotoViewer open(Activity activity, CameraScreen ui, Uri initialUri, boolean pendingSave,
                            Bitmap latentPreview, Host host) {
        PhotoViewer viewer = new PhotoViewer(activity, ui, pendingSave, latentPreview, host);
        viewer.show(initialUri);
        return viewer;
    }

    void onLatentPreview(Bitmap latent) {
        if (dismissed || latent == null) return;
        this.latentPreview = latent;
        if (darkroomStage != null) darkroomStage.setLatent(latent);
    }

    private void show(Uri initialUri) {
        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(CameraScreen.BG);
        buildSingleLayer(root);
        buildGridLayer(root);
        gridLayer.setVisibility(View.GONE);

        dialog = new Dialog(activity, R.style.CameraPhoto) {
            @Override public void onBackPressed() {
                if (showingGrid) setGridVisible(false);
                else super.onBackPressed();
            }
        };
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setDecorFitsSystemWindows(false);
            window.setColorMode(Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                    ? ActivityInfo.COLOR_MODE_HDR
                    : ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT);
            if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
                window.setWindowAnimations(0);
            }
        }
        CameraScreen.useSystemInsets(root);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            OnBackInvokedDispatcher dispatcher = dialog.getOnBackInvokedDispatcher();
            OnBackInvokedCallback callback = () -> {
                if (showingGrid) setGridVisible(false);
                else dialog.dismiss();
            };
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            unregisterBack = () -> dispatcher.unregisterOnBackInvokedCallback(callback);
        }

        dialog.setOnDismissListener(d -> cleanup());
        dialog.show();

        if (initialUri != null) {
            photos.add(new PhotoStore.PhotoEntry(initialUri, null, 0L));
            if (pendingSave) updateHeaderEmpty();
            else showIndex(0, 0);
        } else {
            updateHeaderEmpty();
        }
        loadNextPage();
    }

    private void buildSingleLayer(FrameLayout root) {
        singleLayer = new LinearLayout(activity);
        singleLayer.setOrientation(LinearLayout.VERTICAL);
        singleLayer.setBackgroundColor(CameraScreen.BG);
        root.addView(singleLayer, new FrameLayout.LayoutParams(-1, -1));

        // Top bar
        header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(ui.dp(6), ui.dp(2), ui.dp(8), ui.dp(2));
        singleLayer.addView(header, new LinearLayout.LayoutParams(-1, ui.dp(56)));

        CameraScreen.Mark backBtn = new CameraScreen.Mark(activity, CameraScreen.Mark.BACK);
        backBtn.setContentDescription("回到取景");
        backBtn.setForeground(ui.ripple(24));
        backBtn.setFocusable(true);
        backBtn.setOnClickListener(v -> dialog.dismiss());
        header.addView(backBtn, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setGravity(Gravity.CENTER_VERTICAL);
        titleCol.setPaddingRelative(ui.dp(6), 0, ui.dp(8), 0);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1));

        titleView = ui.label("本色相册", 16, CameraScreen.INK);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setFontFeatureSettings("tnum");
        titleView.setMaxLines(1);
        titleView.setAccessibilityHeading(true);
        titleCol.addView(titleView);

        timeView = ui.label("", 11, CameraScreen.MUTED);
        timeView.setFontFeatureSettings("tnum");
        timeView.setMaxLines(1);
        timeView.setVisibility(View.GONE);
        titleCol.addView(timeView);

        modePill = ui.label("", 11, CameraScreen.INK);
        modePill.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
        modePill.setBackground(ui.rounded(CameraScreen.ELEVATED, 10, CameraScreen.LINE));
        modePill.setVisibility(View.GONE);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-2, -2);
        mp.setMarginEnd(ui.dp(6));
        header.addView(modePill, mp);

        hdrPill = ui.label("亮彩", 11, CameraScreen.ACCENT);
        hdrPill.setContentDescription("高光亮彩照片");
        hdrPill.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
        hdrPill.setBackground(ui.rounded(0x26e8a838, 10, CameraScreen.ACCENT));
        hdrPill.setVisibility(View.GONE);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
        hp.setMarginEnd(ui.dp(4));
        header.addView(hdrPill, hp);

        CameraScreen.Mark gridBtn = new CameraScreen.Mark(activity, CameraScreen.Mark.ALBUM_GRID);
        gridBtn.setContentDescription("全部照片");
        gridBtn.setTooltipText("全部照片");
        gridBtn.setForeground(ui.ripple(22));
        gridBtn.setFocusable(true);
        gridBtn.setOnClickListener(v -> setGridVisible(true));
        header.addView(gridBtn, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));

        // Center Zoomable Stage
        FrameLayout stage = new FrameLayout(activity);
        stage.setBackgroundColor(CameraScreen.BG);
        singleLayer.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));

        photoView = new CameraPanels.ZoomableImageView(activity);
        photoView.setContentDescription("照片查看，支持左右滑动切换、双指缩放与双击放大");
        photoView.setInteractionListener(new CameraPanels.ZoomableImageView.InteractionListener() {
            @Override public void onTap() { toggleChrome(); }
            @Override public boolean canSwipe(int delta) {
                int target = currentIndex + delta;
                return target >= 0 && target < photos.size();
            }
            @Override public void onSwipe(int delta) {
                int target = currentIndex + delta;
                if (target >= 0 && target < photos.size()) {
                    userNavigated = true;
                    showIndex(target, delta);
                }
            }
            @Override public void onSwipeDownDismiss() { dialog.dismiss(); }
        });
        stage.addView(photoView, new FrameLayout.LayoutParams(-1, -1));

        loadingOverlay = new LinearLayout(activity);
        loadingOverlay.setOrientation(LinearLayout.VERTICAL);
        loadingOverlay.setGravity(Gravity.CENTER);
        loadingOverlay.setVisibility(View.GONE);
        darkroomStage = new DarkroomStageView(activity);
        if (latentPreview != null) darkroomStage.setLatent(latentPreview);
        loadingOverlay.addView(darkroomStage, new LinearLayout.LayoutParams(ui.dp(220), ui.dp(270)));
        loadingText = ui.label("正在加载…", 13, CameraScreen.MUTED);
        loadingText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ltLp = new LinearLayout.LayoutParams(-2, -2);
        ltLp.topMargin = ui.dp(14);
        loadingOverlay.addView(loadingText, ltLp);
        stage.addView(loadingOverlay, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        // Bottom Dock
        bottomDock = new LinearLayout(activity);
        bottomDock.setOrientation(LinearLayout.VERTICAL);
        bottomDock.setBackgroundColor(CameraScreen.PANEL);
        singleLayer.addView(bottomDock, new LinearLayout.LayoutParams(-1, -2));

        View divider = new View(activity);
        divider.setBackgroundColor(CameraScreen.LINE);
        bottomDock.addView(divider, new LinearLayout.LayoutParams(-1, Math.max(1, ui.dp(0.75f))));

        LinearLayout swatchRow = new LinearLayout(activity);
        swatchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(-2, -2);
        swLp.gravity = Gravity.CENTER_HORIZONTAL;
        swLp.topMargin = ui.dp(2);
        bottomDock.addView(swatchRow, swLp);
        swatchBar = new SwatchBarView(activity);
        swatchBar.setVisibility(View.INVISIBLE);
        swatchBar.setContentDescription("查看色卡和色号");
        swatchBar.setOnClickListener(v -> {
            PhotoStore.PhotoEntry entry = displayedEntry();
            if (entry != null) showPrintCardSheet(entry);
        });
        swatchRow.addView(swatchBar, new LinearLayout.LayoutParams(ui.dp(192), ui.dp(48), 1));
        shootAgain = ui.label("再拍同色", 12, CameraScreen.ACCENT);
        shootAgain.setGravity(Gravity.CENTER);
        shootAgain.setMinHeight(ui.dp(48));
        shootAgain.setPaddingRelative(ui.dp(12), 0, ui.dp(10), 0);
        shootAgain.setCompoundDrawablePadding(ui.dp(6));
        shootAgain.setBackground(ui.ripple(12));
        shootAgain.setFocusable(true);
        shootAgain.setVisibility(View.GONE);
        swatchRow.addView(shootAgain, new LinearLayout.LayoutParams(-2, -2));

        exifView = ui.label("", 12, CameraScreen.MUTED);
        exifView.setFontFeatureSettings("tnum");
        exifView.setGravity(Gravity.CENTER);
        exifView.setMaxLines(1);
        exifView.setEllipsize(TextUtils.TruncateAt.END);
        exifView.setPadding(ui.dp(16), ui.dp(6), ui.dp(16), ui.dp(4));
        exifView.setVisibility(View.INVISIBLE);
        bottomDock.addView(exifView, new LinearLayout.LayoutParams(-1, -2));

        filmstripScroll = new HorizontalScrollView(activity);
        filmstripScroll.setHorizontalScrollBarEnabled(false);
        filmstripScroll.setVisibility(View.GONE);
        LinearLayout.LayoutParams fsLp = new LinearLayout.LayoutParams(-1, -2);
        fsLp.topMargin = ui.dp(6);
        bottomDock.addView(filmstripScroll, fsLp);

        filmstripRow = new LinearLayout(activity);
        filmstripRow.setOrientation(LinearLayout.HORIZONTAL);
        filmstripRow.setGravity(Gravity.CENTER_VERTICAL);
        filmstripRow.setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(4));
        filmstripScroll.addView(filmstripRow, new FrameLayout.LayoutParams(-2, -2));

        LinearLayout actionRow = new LinearLayout(activity);
        actionRow.setGravity(Gravity.CENTER);
        actionRow.setBaselineAligned(false);
        actionRow.setPaddingRelative(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(8));
        bottomDock.addView(actionRow, new LinearLayout.LayoutParams(-1, -2));

        shareButton = addAction(actionRow, R.drawable.ic_photo_share, "分享", "分享当前照片", v -> {
            PhotoStore.PhotoEntry entry = displayedEntry();
            if (entry != null) host.onShare(entry.uri);
        });
        printButton = addAction(actionRow, R.drawable.ic_photo_swatches, "色卡", "查看色卡和色号", v -> {
            PhotoStore.PhotoEntry entry = displayedEntry();
            if (entry != null) showPrintCardSheet(entry);
        });
        openGalleryButton = addAction(actionRow, R.drawable.ic_photo_gallery, "相册", "在相册中打开", v -> {
            PhotoStore.PhotoEntry entry = displayedEntry();
            if (entry == null) return;
            Uri target = entry.uri;
            dialog.dismiss();
            host.onOpenInGallery(target);
        });
        deleteButton = addAction(actionRow, R.drawable.ic_photo_delete, "删除", "删除当前照片", v -> {
            PhotoStore.PhotoEntry entry = displayedEntry();
            if (entry != null) confirmDelete(entry);
        });
        setDisplayedUri(null);
    }

    private TextView addAction(LinearLayout row, int icon, String label, String description,
                               View.OnClickListener click) {
        android.widget.Button button = new android.widget.Button(activity, null, 0);
        button.setText(label);
        button.setTextSize(12);
        button.setTextColor(CameraScreen.INK);
        button.setIncludeFontPadding(false);
        button.setGravity(Gravity.CENTER);
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(0, icon, 0, 0);
        button.setCompoundDrawablePadding(ui.dp(5));
        button.setPaddingRelative(0, ui.dp(7), 0, ui.dp(7));
        button.setMinHeight(ui.dp(56));
        button.setBackground(ui.ripple(12));
        button.setFocusable(true);
        button.setContentDescription(description);
        button.setTooltipText(description);
        button.setOnClickListener(click);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() > 0) params.setMarginStart(ui.dp(8));
        row.addView(button, params);
        return button;
    }

    private void buildGridLayer(FrameLayout root) {
        gridLayer = new LinearLayout(activity);
        gridLayer.setOrientation(LinearLayout.VERTICAL);
        gridLayer.setBackgroundColor(0xff121110);
        root.addView(gridLayer, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout gridHeader = new LinearLayout(activity);
        gridHeader.setGravity(Gravity.CENTER_VERTICAL);
        gridHeader.setPadding(ui.dp(6), ui.dp(2), ui.dp(14), ui.dp(2));
        gridLayer.addView(gridHeader, new LinearLayout.LayoutParams(-1, ui.dp(56)));

        CameraScreen.Mark backToSingle = new CameraScreen.Mark(activity, CameraScreen.Mark.BACK);
        backToSingle.setContentDescription("返回单张查看");
        backToSingle.setForeground(ui.ripple(24));
        backToSingle.setFocusable(true);
        backToSingle.setOnClickListener(v -> setGridVisible(false));
        gridHeader.addView(backToSingle, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));

        TextView gridTitle = CameraPanels.heading(ui, "暗房灯箱 · 本色相册");
        gridTitle.setPaddingRelative(ui.dp(6), 0, 0, 0);
        gridHeader.addView(gridTitle, new LinearLayout.LayoutParams(0, -2, 1));

        gridCountView = ui.label("", 12, CameraScreen.MUTED);
        gridCountView.setFontFeatureSettings("tnum");
        gridHeader.addView(gridCountView, new LinearLayout.LayoutParams(-2, -2));

        gridView = new GridView(activity);
        gridView.setNumColumns(3);
        int gap = ui.dp(7);
        gridView.setHorizontalSpacing(gap);
        gridView.setVerticalSpacing(gap);
        gridView.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(14));
        gridView.setClipToPadding(false);
        gridView.setBackground(new LightTableDrawable(ui));
        gridAdapter = new GridAdapter();
        gridView.setAdapter(gridAdapter);
        gridView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int state) {}

            @Override public void onScroll(AbsListView view, int first, int visible, int total) {
                if (showingGrid && visible > 0 && first + visible >= total - 9) loadNextPage();
            }
        });
        gridView.setOnItemClickListener((parent, view, position, id) -> {
            int index = indexOfUri((Uri) view.getTag());
            if (index >= 0) {
                userNavigated = true;
                setGridVisible(false);
                showIndex(index, 0);
            }
        });
        gridView.setOnItemLongClickListener((parent, view, position, id) -> {
            int index = indexOfUri((Uri) view.getTag());
            if (index >= 0) {
                showGridItemSheet(index);
                return true;
            }
            return false;
        });
        gridLayer.addView(gridView, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void setGridVisible(boolean visible) {
        if (dismissed || showingGrid == visible) return;
        showingGrid = visible;
        if (visible) {
            setChromeVisible(true);
            updateGrid();
            gridLayer.setVisibility(View.VISIBLE);
            singleLayer.setVisibility(View.GONE);
            if (currentIndex >= 0 && currentIndex < photos.size()) {
                gridView.setSelection(currentIndex);
            }
        } else {
            gridLayer.setVisibility(View.GONE);
            singleLayer.setVisibility(View.VISIBLE);
        }
    }

    private void toggleChrome() {
        setChromeVisible(!chromeVisible);
    }

    private void setChromeVisible(boolean visible) {
        chromeVisible = visible;
        header.setVisibility(visible ? View.VISIBLE : View.GONE);
        bottomDock.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private PhotoStore.PhotoEntry currentEntry() {
        if (currentIndex < 0 || currentIndex >= photos.size()) return null;
        return photos.get(currentIndex);
    }

    private PhotoStore.PhotoEntry displayedEntry() {
        PhotoStore.PhotoEntry entry = currentEntry();
        return entry != null && entry.uri.equals(displayedUri) ? entry : null;
    }

    private void setDisplayedUri(Uri uri) {
        displayedUri = uri;
        shootAgain.setVisibility(View.GONE);
        for (TextView button : new TextView[]{shareButton, printButton, deleteButton, openGalleryButton}) {
            button.setEnabled(uri != null);
            button.setAlpha(uri != null ? 1f : 0.45f);
        }
    }

    private void showSwatches(Uri uri, TrueHuePrintCard.Samples samples) {
        swatchBar.setSwatches(samples);
        swatchBar.setVisibility(View.VISIBLE);
        int reference = PhotoStore.reference(activity, uri);
        if (reference == 0 && samples.selected < 0) return;
        int color = reference != 0 ? reference : samples.colors[samples.selected];
        android.graphics.drawable.GradientDrawable chip = ui.rounded(color, 5, 0x80ffffff);
        chip.setBounds(0, 0, ui.dp(18), ui.dp(18));
        shootAgain.setCompoundDrawablesRelative(chip, null, null, null);
        shootAgain.setContentDescription((reference != 0 ? "沿用参照色 " : "沿用成片拾色 ") + ScenePalette.hex(color));
        shootAgain.setOnClickListener(v -> {
            if (!uri.equals(displayedUri) || dismissed || cardSheet != null) return;
            dialog.dismiss();
            host.onShootColor(color);
        });
        shootAgain.setVisibility(View.VISIBLE);
    }

    void onPhotoSaved(Uri uri, long takenAt, boolean morePending) {
        if (dismissed) return;
        pendingSave = morePending;
        if (!morePending) latentPreview = null;
        PhotoStore.PhotoEntry selected = currentEntry();
        int existing = indexOfUri(uri);
        if (existing < 0) {
            photos.add(new PhotoStore.PhotoEntry(uri, takenAt, takenAt));
            photos.sort(NEWEST_FIRST);
        }
        if (takenAt >= latestSavedTime) {
            latestSavedTime = takenAt;
            latestSavedUri = uri;
        }
        if (!userNavigated && !morePending) pendingRevealUri = latestSavedUri;
        updateLibrarySelection(userNavigated && selected != null ? selected.uri : latestSavedUri, 0, 0);
    }

    void onPendingSaveFinished() {
        if (dismissed) return;
        pendingSave = false;
        latentPreview = null;
        if (darkroomStage != null) darkroomStage.setActive(false);
        if (!userNavigated && currentIndex < 0) {
            Toast.makeText(activity, "有照片未能保存", Toast.LENGTH_SHORT).show();
            updateLibrarySelection(null, 0, 0);
        } else {
            updateCountersAndTime();
        }
        closeIfEmpty();
    }

    private void loadNextPage() {
        if (dismissed || !hasMore || loadingPage) return;
        loadingPage = true;
        PhotoStore.PhotoEntry anchor = pageAnchor;
        Context appCtx = activity.getApplicationContext();
        LOADER.execute(() -> {
            List<PhotoStore.PhotoEntry> page = PhotoStore.listPhotos(appCtx, PAGE_SIZE + 1, anchor);
            main.post(() -> {
                if (dismissed) return;
                PhotoStore.PhotoEntry selected = currentEntry();
                loadingPage = false;
                hasMore = page.size() > PAGE_SIZE;
                int count = Math.min(PAGE_SIZE, page.size());
                if (count > 0) pageAnchor = page.get(count - 1);
                Set<Uri> incoming = new HashSet<>();
                for (int i = 0; i < count; i++) incoming.add(page.get(i).uri);
                photos.removeIf(entry -> incoming.contains(entry.uri));
                for (int i = 0; i < count; i++) {
                    PhotoStore.PhotoEntry entry = page.get(i);
                    if (!excluded.contains(entry.uri)) photos.add(entry);
                }
                photos.sort(NEWEST_FIRST);
                updateLibrarySelection(selected == null ? null : selected.uri, 0, 0);
                if (anchor == null || selected == null) reportNewest();
                closeIfEmpty();
                if (photos.isEmpty() && hasMore) loadNextPage();
            });
        });
    }

    private void closeIfEmpty() {
        if (photos.isEmpty() && !loadingPage && !hasMore && !pendingSave) {
            Toast.makeText(activity, "本色相册暂无照片", Toast.LENGTH_SHORT).show();
            dialog.dismiss();
        }
    }

    private void updateLibrarySelection(Uri selectedUri, int fallbackIndex, int slideDir) {
        // Entering immediately after the shutter must not expose share/delete
        // actions for the previous shot. Explicit grid navigation still works.
        if (pendingSave && !userNavigated) {
            updateGrid();
            updateHeaderEmpty();
            return;
        }
        int target = indexOfUri(selectedUri);
        if (target < 0 && !photos.isEmpty()) target = Math.min(fallbackIndex, photos.size() - 1);
        currentIndex = target;
        rebuildFilmstrip();
        updateGrid();
        if (target < 0) {
            loadGen++;
            loadingUri = null;
            setDisplayedUri(null);
            photoView.setImageDrawable(null);
            updateHeaderEmpty();
        } else if (!photos.get(target).uri.equals(displayedUri) && !photos.get(target).uri.equals(loadingUri)) {
            showIndex(target, slideDir);
        } else {
            updateCountersAndTime();
        }
    }

    private void updateGrid() {
        gridCountView.setText(photos.size() + (hasMore ? "+ 张" : " 张"));
        gridAdapter.notifyDataSetChanged();
    }

    private void reportNewest() {
        PhotoStore.PhotoEntry newest = photos.isEmpty() ? null : photos.get(0);
        host.onLibraryChanged(newest == null ? null : newest.uri, newest == null ? 0L : newest.takenAt);
    }

    private int indexOfUri(Uri uri) {
        if (uri == null) return -1;
        for (int i = 0; i < photos.size(); i++) {
            if (uri.equals(photos.get(i).uri)) return i;
        }
        return -1;
    }

    private void updateHeaderEmpty() {
        titleView.setText("暗房与相册");
        timeView.setText(pendingSave ? "暗房显影中…" : "");
        timeView.setTextColor(pendingSave ? CameraScreen.ACCENT : CameraScreen.MUTED);
        timeView.setVisibility(pendingSave ? View.VISIBLE : View.GONE);
        modePill.setVisibility(View.GONE);
        hdrPill.setVisibility(View.GONE);
        exifView.setVisibility(View.INVISIBLE);
        swatchBar.setVisibility(View.INVISIBLE);
        loadingText.setText(pendingSave ? "暗房显影中 · 正在还原现场光色…" : "暂无照片");
        loadingText.setTextColor(pendingSave ? CameraScreen.ACCENT : CameraScreen.MUTED);
        darkroomStage.setVisibility(pendingSave ? View.VISIBLE : View.GONE);
        darkroomStage.setActive(pendingSave);
        loadingOverlay.setVisibility(pendingSave ? View.VISIBLE : View.GONE);
    }

    private void updateCountersAndTime() {
        PhotoStore.PhotoEntry entry = currentEntry();
        if (entry == null) {
            updateHeaderEmpty();
            return;
        }
        titleView.setText(photos.size() > 1
                ? (currentIndex + 1) + " / " + photos.size() + (hasMore ? "+" : "") : "照片");
        if (pendingSave) {
            timeView.setText("暗房显影中…");
            timeView.setTextColor(CameraScreen.ACCENT);
            timeView.setVisibility(View.VISIBLE);
        } else {
            String time = PhotoStore.formatTakenTime(entry.takenAt);
            timeView.setText(time);
            timeView.setTextColor(CameraScreen.MUTED);
            timeView.setVisibility(time.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private void showIndex(int index, int slideDir) {
        if (dismissed || index < 0 || index >= photos.size()) return;
        currentIndex = index;
        PhotoStore.PhotoEntry entry = photos.get(index);
        final int gen = ++loadGen;
        if (index >= photos.size() - 4) loadNextPage();
        updateCountersAndTime();
        if (filmstripStart != firstFilmstripIndex()) rebuildFilmstrip();
        else updateFilmstripSelection();
        if (showingGrid) gridAdapter.notifyDataSetChanged();

        Bitmap cached = fullCache.get(entry.uri);
        loadingUri = cached == null ? entry.uri : null;
        if (cached != null) {
            displayPhoto(entry.uri, cached, slideDir);
        } else {
            setDisplayedUri(null);
            photoView.setImageDrawable(null);
            photoView.resetTransform();
            boolean reveal = entry.uri.equals(pendingRevealUri) && darkroomStage.active;
            if (!reveal) {
                darkroomStage.setVisibility(View.GONE);
                darkroomStage.setActive(false);
                loadingOverlay.setVisibility(View.GONE);
                loadingText.setText("正在加载…");
                loadingText.setTextColor(CameraScreen.MUTED);
                // Avoid a flash of loading text when the next image is already close.
                main.postDelayed(() -> {
                    if (!dismissed && gen == loadGen && entry.uri.equals(loadingUri)) {
                        loadingOverlay.setVisibility(View.VISIBLE);
                    }
                }, 120);
            }
        }

        modePill.setVisibility(View.GONE);
        hdrPill.setVisibility(View.GONE);
        exifView.setVisibility(View.INVISIBLE);
        TrueHuePrintCard.Samples cachedPalette = paletteCache.get(entry.uri);
        if (cachedPalette != null && cached != null) showSwatches(entry.uri, cachedPalette);
        else swatchBar.setVisibility(View.INVISIBLE);
        PhotoStore.PhotoMeta knownMeta = metaCache.get(entry.uri);
        if (knownMeta != null) applyMeta(knownMeta);

        final int maxEdge = Math.max(1280, Math.max(ui.getWidth(), ui.getHeight()));
        final Context appCtx = activity.getApplicationContext();
        LOADER.execute(() -> {
            if (dismissed || gen != loadGen) return;
            if (cached == null) {
                try {
                    Bitmap loaded = PhotoStore.read(appCtx, entry.uri, maxEdge);
                    // Let the user see the photo before a second decode, EXIF
                    // queries and palette clustering. Keep the stage size fixed.
                    main.post(() -> {
                        if (!showing(gen, entry.uri)) return;
                        loadingUri = null;
                        fullCache.put(entry.uri, loaded);
                        displayPhoto(entry.uri, loaded, slideDir);
                        if (cachedPalette != null) showSwatches(entry.uri, cachedPalette);
                    });
                } catch (IOException | RuntimeException ex) {
                    main.post(() -> {
                        if (!showing(gen, entry.uri)) return;
                        loadingUri = null;
                        darkroomStage.setActive(false);
                        loadingOverlay.setVisibility(View.GONE);
                        handleUnreadableEntry(entry);
                    });
                    return;
                }
            }
            if (dismissed || gen != loadGen) return;
            if (cachedPalette == null) {
                try {
                    Bitmap sw = TrueHuePrintCard.loadSoftwarePhoto(appCtx, entry.uri, 1440);
                    if (dismissed || gen != loadGen) return;
                    TrueHuePrintCard.Samples palette = TrueHuePrintCard.extractPalette(sw,
                            PhotoStore.pickedPoint(appCtx, entry.uri));
                    main.post(() -> {
                        if (!showing(gen, entry.uri)) return;
                        colorSource.put(entry.uri, sw);
                        paletteCache.put(entry.uri, palette);
                        showSwatches(entry.uri, palette);
                    });
                } catch (IOException | RuntimeException | OutOfMemoryError ignored) {
                    // The photo remains usable if sampling it failed.
                }
            }
            if (dismissed || gen != loadGen) return;
            PhotoStore.PhotoMeta meta = knownMeta != null ? knownMeta : PhotoStore.readMeta(appCtx, entry.uri);
            main.post(() -> {
                if (!showing(gen, entry.uri)) return;
                if (meta != null && knownMeta == null) {
                    metaCache.put(entry.uri, meta);
                    applyMeta(meta);
                }
                preloadNeighbor(currentIndex - 1, maxEdge, appCtx, gen);
                preloadNeighbor(currentIndex + 1, maxEdge, appCtx, gen);
            });
        });
    }

    private boolean showing(int gen, Uri uri) {
        PhotoStore.PhotoEntry selected = currentEntry();
        return !dismissed && gen == loadGen && selected != null && uri.equals(selected.uri);
    }

    private void displayPhoto(Uri uri, Bitmap image, int slideDir) {
        darkroomStage.setActive(false);
        loadingOverlay.setVisibility(View.GONE);
        photoView.setImageBitmap(image);
        photoView.playSlideIn(slideDir);
        setDisplayedUri(uri);
        // The processing animation ends here. Show the finished colours on
        // the first frame, including when the user immediately swipes away.
        if (uri.equals(pendingRevealUri)) pendingRevealUri = null;
    }

    private void preloadNeighbor(int index, int maxEdge, Context appCtx, int gen) {
        if (index < 0 || index >= photos.size()) return;
        Uri uri = photos.get(index).uri;
        if (fullCache.get(uri) != null) return;
        LOADER.execute(() -> {
            if (dismissed || gen != loadGen || fullCache.get(uri) != null) return;
            try {
                Bitmap bmp = PhotoStore.read(appCtx, uri, maxEdge);
                main.post(() -> {
                    if (!dismissed && gen == loadGen) fullCache.put(uri, bmp);
                });
            } catch (IOException | RuntimeException | OutOfMemoryError ignored) {
                // Neighbor preload failure is harmless.
            }
        });
    }

    private void applyMeta(PhotoStore.PhotoMeta meta) {
        if (meta == null) return;
        modePill.setText(meta.hasDng ? "JPG + RAW" : "JPG");
        modePill.setContentDescription(meta.hasDng ? "照片与 RAW 底片（DNG）" : "JPEG 照片");
        modePill.setVisibility(View.VISIBLE);
        hdrPill.setVisibility(meta.ultraHdr ? View.VISIBLE : View.GONE);
        StringBuilder bar = new StringBuilder(meta.modeLabel);
        if (!meta.modeLabel.equals(meta.look)) bar.append(" · ").append(meta.look);
        if (!meta.summary.isEmpty()) bar.append(" · ").append(meta.summary);
        exifView.setText(bar.toString());
        exifView.setVisibility(View.VISIBLE);
    }

    private void removeEntry(Uri uri) {
        PhotoStore.PhotoEntry selected = currentEntry();
        int removed = indexOfUri(uri);
        excluded.add(uri);
        if (removed >= 0) photos.remove(removed);
        fullCache.remove(uri);
        colorSource.remove(uri);
        paletteCache.remove(uri);
        metaCache.remove(uri);
        thumbCache.remove(uri);
        updateLibrarySelection(selected == null ? null : selected.uri, Math.max(0, removed), 0);
        if (removed == 0) reportNewest();
        if (photos.isEmpty() && hasMore) loadNextPage();
        closeIfEmpty();
    }

    private void handleUnreadableEntry(PhotoStore.PhotoEntry entry) {
        Toast.makeText(activity, "照片已被移除或无法打开", Toast.LENGTH_SHORT).show();
        removeEntry(entry.uri);
    }

    private int firstFilmstripIndex() {
        int maxStart = Math.max(0, photos.size() - MAX_FILMSTRIP_ITEMS);
        int step = MAX_FILMSTRIP_ITEMS / 2;
        return Math.min(maxStart, Math.max(0, ((currentIndex + 5) / step - 1) * step));
    }

    private void rebuildFilmstrip() {
        filmstripRow.removeAllViews();
        filmstripStart = firstFilmstripIndex();
        if (photos.size() <= 1) {
            filmstripScroll.setVisibility(View.GONE);
            return;
        }
        filmstripScroll.setVisibility(View.VISIBLE);
        int count = Math.min(photos.size() - filmstripStart, MAX_FILMSTRIP_ITEMS);
        int tileSize = ui.dp(44);
        int margin = ui.dp(3);
        int thumbPx = ui.dp(64);
        Context appCtx = activity.getApplicationContext();

        for (int i = 0; i < count; i++) {
            final int index = filmstripStart + i;
            final PhotoStore.PhotoEntry entry = photos.get(index);
            FrameLayout cell = new FrameLayout(activity);
            cell.setClipToOutline(true);
            cell.setForeground(ui.ripple(8));
            cell.setContentDescription("查看第 " + (index + 1) + " 张照片");
            cell.setOnClickListener(v -> {
                if (index != currentIndex) {
                    userNavigated = true;
                    showIndex(index, index > currentIndex ? 1 : -1);
                }
            });

            ImageView thumb = new ImageView(activity);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setTag(entry.uri);
            cell.addView(thumb, new FrameLayout.LayoutParams(-1, -1));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(tileSize, tileSize);
            lp.setMargins(margin, 0, margin, 0);
            filmstripRow.addView(cell, lp);

            Thumbnail cached = thumbCache.get(entry.uri);
            if (cached != null) {
                thumb.setImageBitmap(cached.bitmap);
            } else {
                THUMB_LOADER.execute(() -> loadThumbInto(appCtx, entry.uri, thumbPx, thumb));
            }
        }
        updateFilmstripSelection();
    }

    private void updateFilmstripSelection() {
        int count = filmstripRow.getChildCount();
        for (int i = 0; i < count; i++) {
            View cell = filmstripRow.getChildAt(i);
            boolean active = filmstripStart + i == currentIndex;
            cell.setBackground(ui.rounded(CameraScreen.PANEL, 8, active ? CameraScreen.ACCENT : CameraScreen.LINE));
            int pad = active ? ui.dp(2) : ui.dp(1);
            cell.setPadding(pad, pad, pad, pad);
            cell.setAlpha(active ? 1f : 0.65f);
            if (active) {
                cell.post(() -> {
                    int targetX = cell.getLeft() - (filmstripScroll.getWidth() - cell.getWidth()) / 2;
                    filmstripScroll.smoothScrollTo(Math.max(0, targetX), 0);
                });
            }
        }
    }

    private void loadThumbInto(Context appCtx, Uri uri, int sizePx, ImageView target) {
        if (dismissed) return;
        try {
            Thumbnail cached = thumbCache.get(uri);
            Thumbnail loaded = cached != null && cached.requested >= sizePx ? cached
                    : new Thumbnail(PhotoStore.readThumbnail(appCtx, uri, sizePx), sizePx);
            main.post(() -> {
                if (dismissed || excluded.contains(uri)) return;
                Thumbnail current = thumbCache.get(uri);
                if (current == null || current.requested < loaded.requested) {
                    thumbCache.put(uri, loaded);
                    current = loaded;
                }
                if (uri.equals(target.getTag())) target.setImageBitmap(current.bitmap);
            });
        } catch (IOException | RuntimeException ignored) {
            // Leave tile blank if thumbnail unreadable.
        }
    }

    private void confirmDelete(PhotoStore.PhotoEntry entry) {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        TextView msg = ui.label("这张照片将从手机相册永久移除。同一文件夹里的同名底片也会删除。",
                13, CameraScreen.MUTED);
        msg.setLineSpacing(ui.dp(2), 1f);
        msg.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(4));
        body.addView(msg);

        Dialog confirm = CameraPanels.sheet(ui, "删除这张照片？", body);
        CameraPanels.sheetActions(ui, body, confirm, "取消", "删除", v -> {
            confirm.dismiss();
            performDelete(entry.uri);
        });
        confirm.show();
        CameraPanels.fitSheet(confirm, ui);
    }

    private void performDelete(Uri uri) {
        Context appCtx = activity.getApplicationContext();
        LOADER.execute(() -> {
            PhotoStore.DeleteResult result = PhotoStore.deletePhoto(appCtx, uri);
            main.post(() -> {
                if (dismissed) {
                    if (result != PhotoStore.DeleteResult.FAILED) host.onPhotoDeleted(uri);
                    return;
                }
                if (result == PhotoStore.DeleteResult.FAILED) {
                    Toast.makeText(activity, "无法删除这张照片，请尝试在系统相册删除", Toast.LENGTH_SHORT).show();
                    return;
                }
                String message = result == PhotoStore.DeleteResult.DNG_REMAINS ? "照片已删除，底片仍保留" : "已删除";
                Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
                removeEntry(uri);
            });
        });
    }

    private void showGridItemSheet(int position) {
        PhotoStore.PhotoEntry entry = photos.get(position);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        Dialog sheet = CameraPanels.sheet(ui, "照片操作", body);
        LinearLayout card = CameraPanels.card(ui);
        body.addView(card, new LinearLayout.LayoutParams(-1, -2));

        addSheetRow(card, R.drawable.ic_photo_expand, "查看大图", v -> {
            sheet.dismiss();
            int index = indexOfUri(entry.uri);
            if (index >= 0) {
                userNavigated = true;
                setGridVisible(false);
                showIndex(index, 0);
            }
        });
        CameraPanels.divider(ui, card);
        addSheetRow(card, R.drawable.ic_photo_share, "分享", v -> {
            sheet.dismiss();
            host.onShare(entry.uri);
        });
        CameraPanels.divider(ui, card);
        addSheetRow(card, R.drawable.ic_photo_swatches, "查看色卡", v -> {
            sheet.dismiss();
            showPrintCardSheet(entry);
        });
        CameraPanels.divider(ui, card);
        addSheetRow(card, R.drawable.ic_photo_gallery, "在相册中打开", v -> {
            sheet.dismiss();
            dialog.dismiss();
            host.onOpenInGallery(entry.uri);
        });
        CameraPanels.divider(ui, card);
        addSheetRow(card, R.drawable.ic_photo_delete, "删除", v -> {
            sheet.dismiss();
            confirmDelete(entry);
        });

        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(-1, -2);
        cancelLp.topMargin = ui.dp(12);
        body.addView(CameraPanels.button(ui, "取消", false, v -> sheet.dismiss()), cancelLp);

        sheet.show();
        CameraPanels.fitSheet(sheet, ui);
    }

    private void showPrintCardSheet(PhotoStore.PhotoEntry entry) {
        if (dismissed || cardSheet != null) return;
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_HORIZONTAL);

        ImageView preview = new ImageView(activity);
        preview.setAdjustViewBounds(true);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setBackground(ui.rounded(CameraScreen.BG, 12, CameraScreen.LINE));
        preview.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));
        int previewHeight = Math.min(ui.dp(300), Math.max(ui.dp(180), Math.round(ui.getHeight() * .36f)));
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(-1, previewHeight);
        pvLp.topMargin = ui.dp(6);
        body.addView(preview, pvLp);

        LinearLayout pair = new LinearLayout(activity);
        pair.setVisibility(View.GONE);
        LinearLayout.LayoutParams pairLp = new LinearLayout.LayoutParams(-1, -2);
        pairLp.topMargin = ui.dp(10);
        body.addView(pair, pairLp);
        LinearLayout codeHeader = new LinearLayout(activity);
        codeHeader.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        TextView statusNote = ui.label("正在提取成片色号…", 12, 0xffc2beb7);
        TextView copyAll = ui.label("复制全部", 13, CameraScreen.INK);
        copyAll.setGravity(Gravity.CENTER);
        copyAll.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        copyAll.setMinHeight(ui.dp(48));
        copyAll.setFocusable(true);
        copyAll.setBackground(ui.ripple(8));
        copyAll.setContentDescription("复制全部五个 HEX 色号，每行一个");
        copyAll.setVisibility(View.INVISIBLE);
        codeHeader.addView(copyAll, new LinearLayout.LayoutParams(-2, -2));
        TextView chooseColor = ui.label("拍同色", 13, CameraScreen.ACCENT);
        chooseColor.setGravity(Gravity.CENTER);
        chooseColor.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        chooseColor.setMinHeight(ui.dp(48));
        chooseColor.setBackground(ui.ripple(10));
        chooseColor.setFocusable(true);
        chooseColor.setVisibility(View.GONE);
        codeHeader.addView(chooseColor, new LinearLayout.LayoutParams(-2, -2));
        float labels = statusNote.getPaint().measureText("sRGB · 点色票复制 HEX")
                + copyAll.getPaint().measureText("复制全部拍同色") + ui.dp(48);
        if (labels > Math.min(ui.getWidth(), ui.dp(560)) - ui.dp(40)) {
            statusNote.setPadding(0, ui.dp(12), 0, 0);
            body.addView(statusNote, new LinearLayout.LayoutParams(-1, -2));
        } else {
            codeHeader.addView(statusNote, 0, new LinearLayout.LayoutParams(0, -2, 1));
        }
        body.addView(codeHeader, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout strip = new LinearLayout(activity);
        strip.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        strip.setMinimumHeight(ui.dp(60));
        body.addView(strip, new LinearLayout.LayoutParams(-1, -2));

        // Keep the shooting reference separate from this photo's measured
        // swatches. It is not copied or printed as though it occurred here.
        int reference = PhotoStore.reference(activity, entry.uri);
        TextView resumeColor = ui.label("", 13, CameraScreen.INK);
        if (reference != 0) {
            android.graphics.drawable.GradientDrawable chip = ui.rounded(reference, 6, 0x80ffffff);
            chip.setBounds(0, 0, ui.dp(23), ui.dp(23));
            resumeColor.setCompoundDrawablesRelative(chip, null, null, null);
            resumeColor.setCompoundDrawablePadding(ui.dp(9));
            resumeColor.setText(activity.getString(R.string.series_resume, ScenePalette.hex(reference)));
            resumeColor.setContentDescription("继续拍同色 " + ScenePalette.hex(reference));
            resumeColor.setGravity(Gravity.CENTER);
            resumeColor.setMinHeight(ui.dp(48));
            resumeColor.setBackground(ui.rounded(CameraScreen.ELEVATED, 12, CameraScreen.LINE));
            resumeColor.setForeground(ui.ripple(12));
            resumeColor.setFocusable(true);
            resumeColor.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
            LinearLayout.LayoutParams resumeLp = new LinearLayout.LayoutParams(-1, -2);
            resumeLp.topMargin = ui.dp(8);
            body.addView(resumeColor, resumeLp);
        }

        LinearLayout styleRow = new LinearLayout(activity);
        styleRow.setOrientation(LinearLayout.HORIZONTAL);
        styleRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(-1, -2);
        srLp.topMargin = ui.dp(10);
        body.addView(styleRow, srLp);

        TextView lightPaperBtn = ui.label("暖白宣纸", 12, CameraScreen.BG);
        lightPaperBtn.setGravity(Gravity.CENTER);
        lightPaperBtn.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8));
        lightPaperBtn.setMinHeight(ui.dp(48));
        lightPaperBtn.setBackground(ui.rounded(CameraScreen.ACCENT, 14, 0));
        lightPaperBtn.setFocusable(true);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1);
        lp1.setMarginEnd(ui.dp(8));
        styleRow.addView(lightPaperBtn, lp1);

        TextView darkPaperBtn = ui.label("暗房炭黑", 12, CameraScreen.INK);
        darkPaperBtn.setGravity(Gravity.CENTER);
        darkPaperBtn.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8));
        darkPaperBtn.setMinHeight(ui.dp(48));
        darkPaperBtn.setBackground(ui.rounded(CameraScreen.ELEVATED, 14, CameraScreen.LINE));
        darkPaperBtn.setFocusable(true);
        styleRow.addView(darkPaperBtn, new LinearLayout.LayoutParams(0, -2, 1));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(-1, -2);
        fLp.topMargin = ui.dp(14);
        body.addView(footer, fLp);

        TextView saveCardBtn = CameraPanels.button(ui, "保存色卡", false, null);
        saveCardBtn.setEnabled(false);
        saveCardBtn.setAlpha(0.45f);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(0, -2, 1);
        scLp.setMarginEnd(ui.dp(10));
        footer.addView(saveCardBtn, scLp);

        TextView shareCardBtn = CameraPanels.button(ui, "分享色卡", true, null);
        shareCardBtn.setEnabled(false);
        shareCardBtn.setAlpha(0.45f);
        footer.addView(shareCardBtn, new LinearLayout.LayoutParams(0, -2, 1));

        Context appCtx = activity.getApplicationContext();
        Dialog sheet = CameraPanels.sheet(ui, "本色色卡", body);
        cardSheet = sheet;

        // Copying colour codes does not depend on decoding or rendering the
        // printable image. Only the latest paper selection may become exportable.
        class CardPreview {
            volatile int revision;
            boolean dark, exporting, choosing;
            Bitmap source, card;
            PhotoStore.PhotoMeta meta;
            TrueHuePrintCard.Samples samples;

            boolean open() {
                return !dismissed && cardSheet == sheet && sheet.isShowing();
            }

            void showCodes(TrueHuePrintCard.Samples palette) {
                if (samples == palette) return;
                samples = palette;
                if (samples.selected >= 0) {
                    ColorCodeBar.bindPair(ui, pair, PhotoStore.pickedPreview(appCtx, entry.uri),
                            samples.colors[samples.selected]);
                    if (pair.getChildCount() > 0) {
                        pair.setVisibility(View.VISIBLE);
                        copyAll.setText("复制五色");
                    }
                }
                copyAll.setOnClickListener(v -> ColorCodeBar.copy(v, ScenePalette.hexLines(palette.colors)));
                chooseColor.setVisibility(View.VISIBLE);
                showChoices(false);
            }

            void showChoices(boolean enabled) {
                choosing = enabled;
                statusNote.setText(enabled ? "点色票作为参照，不改变照片颜色"
                        : pair.getVisibility() == View.VISIBLE ? "成片五色 · sRGB" : "sRGB · 点色票复制 HEX");
                chooseColor.setText(enabled ? "取消" : "拍同色");
                chooseColor.setSelected(enabled);
                copyAll.setVisibility(enabled ? View.GONE : View.VISIBLE);
                ColorCodeBar.bindSwatches(ui, strip, samples, enabled ? this::shootColor : null);
            }

            void shootColor(int color) {
                if (!open() || exporting || color == 0) return;
                sheet.dismiss();
                dialog.dismiss();
                host.onShootColor(color);
            }

            void updateButtons() {
                boolean enabled = card != null && !exporting;
                saveCardBtn.setEnabled(enabled);
                shareCardBtn.setEnabled(enabled);
                saveCardBtn.setAlpha(enabled ? 1f : .45f);
                shareCardBtn.setAlpha(enabled ? 1f : .45f);
                lightPaperBtn.setEnabled(!exporting);
                darkPaperBtn.setEnabled(!exporting);
                chooseColor.setEnabled(!exporting);
                resumeColor.setEnabled(!exporting);
            }

            void selectPaper(boolean black) {
                if (exporting || (dark == black && card != null)) return;
                dark = black;
                for (TextView paper : new TextView[]{lightPaperBtn, darkPaperBtn}) {
                    boolean active = (paper == darkPaperBtn) == dark;
                    paper.setSelected(active);
                    paper.setTextColor(active ? CameraScreen.BG : CameraScreen.INK);
                    paper.setBackground(ui.rounded(active ? CameraScreen.ACCENT : CameraScreen.ELEVATED,
                            14, active ? 0 : CameraScreen.LINE));
                }
                render();
            }

            void render() {
                if (source == null || !open()) return;
                int version = ++revision;
                Bitmap photo = source;
                boolean black = dark;
                TrueHuePrintCard.Samples colors = samples;
                PhotoStore.PhotoMeta info = meta;
                card = null;
                updateButtons();
                LOADER.execute(() -> {
                    if (dismissed || version != revision) return;
                    try {
                        Bitmap result = TrueHuePrintCard.renderCard(photo, info, entry.takenAt, colors, black);
                        main.post(() -> {
                            if (!open() || version != revision) return;
                            card = result;
                            preview.setImageBitmap(result);
                            updateButtons();
                        });
                    } catch (RuntimeException | OutOfMemoryError error) {
                        main.post(() -> {
                            if (!open() || version != revision) return;
                            preview.setImageDrawable(null);
                            Toast.makeText(appCtx, "色卡生成失败，点纸张重试", Toast.LENGTH_SHORT).show();
                        });
                    }
                });
            }

            void export(boolean share) {
                if (card == null || exporting || !open()) return;
                exporting = true;
                updateButtons();
                Bitmap result = card;
                LOADER.execute(() -> {
                    try {
                        Uri uri = share ? TrueHuePrintCard.writeForShare(appCtx, result)
                                : TrueHuePrintCard.saveToPictures(appCtx, result, entry.takenAt);
                        main.post(() -> {
                            if (!share) Toast.makeText(appCtx, "色卡已保存到相册", Toast.LENGTH_SHORT).show();
                            if (!open()) return;
                            exporting = false;
                            updateButtons();
                            if (!share || activity.isFinishing() || activity.isDestroyed()) return;
                            Intent intent = new Intent(Intent.ACTION_SEND).setType("image/jpeg")
                                    .putExtra(Intent.EXTRA_STREAM, uri)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            try {
                                activity.startActivity(Intent.createChooser(intent, "分享色卡"));
                            } catch (ActivityNotFoundException e) {
                                Toast.makeText(appCtx, "没有找到可用于分享的应用", Toast.LENGTH_SHORT).show();
                            }
                        });
                    } catch (IOException | RuntimeException | OutOfMemoryError error) {
                        main.post(() -> {
                            if (!open()) return;
                            exporting = false;
                            updateButtons();
                            Toast.makeText(appCtx, share ? "分享色卡失败" : "保存色卡失败", Toast.LENGTH_SHORT).show();
                        });
                    }
                });
            }
        }

        CardPreview state = new CardPreview();
        chooseColor.setOnClickListener(v -> state.showChoices(!state.choosing));
        resumeColor.setOnClickListener(v -> state.shootColor(reference));
        lightPaperBtn.setSelected(true);
        lightPaperBtn.setOnClickListener(v -> state.selectPaper(false));
        darkPaperBtn.setOnClickListener(v -> state.selectPaper(true));
        saveCardBtn.setOnClickListener(v -> state.export(false));
        shareCardBtn.setOnClickListener(v -> state.export(true));
        sheet.setOnDismissListener(d -> {
            ++state.revision;
            if (cardSheet == sheet) cardSheet = null;
            preview.setImageDrawable(null);
            // The cache, renderer or an active export may still reference these.
            state.card = state.source = null;
        });
        TrueHuePrintCard.Samples cachedSamples = paletteCache.get(entry.uri);
        if (cachedSamples != null) state.showCodes(cachedSamples);
        sheet.show();
        CameraPanels.fitSheet(sheet, ui);

        Bitmap cachedSource = colorSource.get(entry.uri);
        PhotoStore.PhotoMeta cachedMeta = metaCache.get(entry.uri);
        LOADER.execute(() -> {
            if (dismissed || state.revision != 0) return;
            try {
                Bitmap sw = cachedSource != null ? cachedSource
                        : TrueHuePrintCard.loadSoftwarePhoto(appCtx, entry.uri, 1440);
                TrueHuePrintCard.Samples palette = cachedSamples != null ? cachedSamples
                        : TrueHuePrintCard.extractPalette(sw, PhotoStore.pickedPoint(appCtx, entry.uri));
                if (cachedSamples == null) main.post(() -> {
                    if (!state.open()) return;
                    paletteCache.put(entry.uri, palette);
                    state.showCodes(palette);
                });
                PhotoStore.PhotoMeta meta = cachedMeta != null ? cachedMeta : PhotoStore.readMeta(appCtx, entry.uri);
                main.post(() -> {
                    if (!state.open()) return;
                    colorSource.put(entry.uri, sw);
                    if (meta != null) metaCache.put(entry.uri, meta);
                    state.source = sw;
                    state.meta = meta;
                    state.render();
                });
            } catch (IOException | RuntimeException | OutOfMemoryError error) {
                main.post(() -> {
                    if (state.open()) statusNote.setText(state.samples == null ? "无法读取照片" : "预览不可用，仍可复制色号");
                });
            }
        });
    }

    private void addSheetRow(LinearLayout card, int icon, String label, View.OnClickListener click) {
        TextView row = ui.label(label, 15, CameraScreen.INK);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
        row.setCompoundDrawablePadding(ui.dp(14));
        row.setMinHeight(ui.dp(52));
        row.setPaddingRelative(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        row.setBackground(ui.ripple(12));
        row.setFocusable(true);
        row.setOnClickListener(click);
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    void dismiss() {
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
    }

    private void cleanup() {
        dismissed = true;
        if (cardSheet != null) cardSheet.dismiss();
        if (darkroomStage != null) darkroomStage.setActive(false);
        if (unregisterBack != null) {
            unregisterBack.run();
            unregisterBack = null;
        }
        if (photoView != null) photoView.setImageDrawable(null);
        filmstripRow.removeAllViews();
        fullCache.evictAll();
        colorSource.evictAll();
        paletteCache.evictAll();
        metaCache.evictAll();
        thumbCache.evictAll();
        host.onDismiss();
    }

    private final class GridAdapter extends BaseAdapter {
        @Override public int getCount() { return photos.size(); }
        @Override public Object getItem(int position) { return photos.get(position); }
        @Override public long getItemId(int position) { return photos.get(position).id; }
        @Override public boolean hasStableIds() { return true; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            SquareCell cell;
            ImageView image;
            TextView frameIndex;
            if (convertView instanceof SquareCell) {
                cell = (SquareCell) convertView;
                image = (ImageView) cell.getChildAt(0);
                frameIndex = (TextView) cell.getChildAt(1);
            } else {
                cell = new SquareCell(activity);
                cell.setClipToOutline(true);
                image = new ImageView(activity);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cell.addView(image, new FrameLayout.LayoutParams(-1, -1));

                frameIndex = ui.label("", 9, 0xdcf4f1ea);
                frameIndex.setFontFeatureSettings("tnum");
                frameIndex.setPadding(ui.dp(4), ui.dp(2), ui.dp(4), ui.dp(2));
                frameIndex.setBackground(ui.rounded(0x88141312, 4, 0));
                FrameLayout.LayoutParams idxLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
                idxLp.setMargins(ui.dp(4), ui.dp(4), 0, 0);
                cell.addView(frameIndex, idxLp);
            }
            PhotoStore.PhotoEntry entry = photos.get(position);
            cell.setTag(entry.uri);
            boolean active = position == currentIndex;
            cell.setBackground(ui.rounded(0xff1b1a18, 6, active ? CameraScreen.ACCENT : 0xff2d2a26));
            int pad = active ? ui.dp(2) : ui.dp(1);
            cell.setPadding(pad, pad, pad, pad);
            frameIndex.setText(String.format(Locale.ROOT, "%02dA", position + 1));
            image.setTag(entry.uri);
            Thumbnail cached = thumbCache.get(entry.uri);
            // Show the filmstrip proxy immediately, then resolve the larger grid
            // tile. A late small thumbnail may never replace the sharper one.
            if (cached != null) image.setImageBitmap(cached.bitmap);
            else image.setImageDrawable(null);
            int edge = Math.max(ui.dp(96), Math.min(ui.dp(180), ui.getWidth() / 3));
            if (cached == null || cached.requested < edge) {
                THUMB_LOADER.execute(() -> loadThumbInto(activity.getApplicationContext(), entry.uri, edge, image));
            }
            return cell;
        }
    }

    private static final class SquareCell extends FrameLayout {
        SquareCell(Context context) { super(context); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, widthSpec);
        }
    }

    /** Darkroom tray developing animation with AGSL chemical liquid ripples over the latent photo. */
    private final class DarkroomStageView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final OpticalMaterials.DarkroomLiquidRenderer liquid = new OpticalMaterials.DarkroomLiquidRenderer();
        private final android.graphics.Path clipPath = new android.graphics.Path();
        private final RectF frameRect = new RectF();
        private final RectF photoRect = new RectF();
        private Bitmap latent;
        private ValueAnimator anim;
        private float phase;
        private boolean active;

        DarkroomStageView(Context context) {
            super(context);
        }

        void setLatent(Bitmap bmp) {
            this.latent = bmp;
            invalidate();
        }

        void setActive(boolean active) {
            if (this.active == active) return;
            this.active = active;
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            if (active && ValueAnimator.areAnimatorsEnabled()) {
                anim = ValueAnimator.ofFloat(0f, 1f);
                anim.setDuration(2100);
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
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            float pad = ui.dp(10);
            frameRect.set(pad, pad, w - pad, h - pad);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xff161514);
            canvas.drawRoundRect(frameRect, ui.dp(12), ui.dp(12), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(ui.dp(1));
            paint.setColor(CameraScreen.LINE);
            canvas.drawRoundRect(frameRect, ui.dp(12), ui.dp(12), paint);

            float inset = ui.dp(18);
            photoRect.set(inset, inset, w - inset, h - inset);
            if (latent != null && !latent.isRecycled()) {
                float scale = Math.min(photoRect.width() / Math.max(1f, latent.getWidth()),
                        photoRect.height() / Math.max(1f, latent.getHeight()));
                float dw = latent.getWidth() * scale;
                float dh = latent.getHeight() * scale;
                float cx = photoRect.centerX(), cy = photoRect.centerY();
                photoRect.set(cx - dw * 0.5f, cy - dh * 0.5f, cx + dw * 0.5f, cy + dh * 0.5f);
                canvas.save();
                clipPath.reset();
                clipPath.addRoundRect(photoRect, ui.dp(6), ui.dp(6), android.graphics.Path.Direction.CW);
                canvas.clipPath(clipPath);
                liquid.draw(canvas, latent, photoRect, phase);
                canvas.restore();
            } else {
                float cx = w * 0.5f, cy = h * 0.5f, r = ui.dp(22);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(ui.dp(2.2f));
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setColor(0x33f4f1ea);
                canvas.drawCircle(cx, cy, r, paint);
                paint.setColor(CameraScreen.ACCENT);
                photoRect.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawArc(photoRect, phase * 360f, 110f, false, paint);
            }
        }
    }

    /** Embedded 5-color live curator swatch strip shown below every viewed photograph. */
    private final class SwatchBarView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF pill = new RectF();
        private final int[] colors = new int[5];
        private boolean hasColors;

        SwatchBarView(Context context) {
            super(context);
            setClickable(true);
            setFocusable(true);
        }

        private int selected = -1;

        void setSwatches(TrueHuePrintCard.Samples swatches) {
            System.arraycopy(swatches.colors, 0, colors, 0, 5);
            selected = swatches.selected;
            setContentDescription(selected < 0 ? "查看本色色卡" : "第 " + (selected + 1) + " 枚是拾取的颜色，查看本色色卡");
            hasColors = true;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (!hasColors) return;
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float gap = ui.dp(6);
            float cellW = (w - gap * 4f) / 5f;
            float padY = ui.dp(11);
            for (int i = 0; i < 5; i++) {
                float x = i * (cellW + gap);
                pill.set(x, padY, x + cellW, h - padY - (i == selected ? 0 : ui.dp(6)));
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(colors[i]);
                canvas.drawRoundRect(pill, ui.dp(3), ui.dp(3), paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, ui.dp(0.75f)));
                paint.setColor(0x33f4f1ea);
                canvas.drawRoundRect(pill, ui.dp(3), ui.dp(3), paint);
            }
        }
    }

    /** Warm backlit frosted-glass darkroom light table with 120-film sprocket perforation rails. */
    private static final class LightTableDrawable extends android.graphics.drawable.Drawable {
        private final CameraScreen ui;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint railPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint holePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF hole = new RectF();
        private int lastW = -1, lastH = -1;

        LightTableDrawable(CameraScreen ui) {
            this.ui = ui;
            railPaint.setColor(0xff0b0a09);
            holePaint.setColor(0x33e89b3c);
        }

        @Override public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            if (b.isEmpty()) return;
            if (lastW != b.width() || lastH != b.height()) {
                lastW = b.width();
                lastH = b.height();
                bgPaint.setShader(new android.graphics.RadialGradient(
                        b.centerX(), b.centerY() * 0.85f, Math.max(b.width(), b.height()) * 0.72f,
                        new int[]{0xff28241f, 0xff191715, 0xff100f0e},
                        new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            }
            canvas.drawRect(b, bgPaint);

            // Subtle 120-film sprocket track along outer margins
            float railW = ui.dp(10);
            canvas.drawRect(b.left, b.top, b.left + railW, b.bottom, railPaint);
            canvas.drawRect(b.right - railW, b.top, b.right, b.bottom, railPaint);
            float step = ui.dp(18), holeW = ui.dp(4), holeH = ui.dp(6);
            for (float y = b.top + ui.dp(8); y < b.bottom; y += step) {
                hole.set(b.left + ui.dp(3), y, b.left + ui.dp(3) + holeW, y + holeH);
                canvas.drawRoundRect(hole, ui.dp(1.2f), ui.dp(1.2f), holePaint);
                hole.set(b.right - ui.dp(3) - holeW, y, b.right - ui.dp(3), y + holeH);
                canvas.drawRoundRect(hole, ui.dp(1.2f), ui.dp(1.2f), holePaint);
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }
}
