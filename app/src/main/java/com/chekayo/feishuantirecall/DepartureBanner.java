package com.chekayo.feishuantirecall;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 前台顶部悬浮条汇总所有未读组织动态（离职/调岗/入职）：
 * - 严格读取状态栏与挖孔屏顶部安全区（WindowInsets + status_bar_height 兜底），绝不压状态栏；
 * - 紧凑单行圆角胶囊，支持点击直达动态页、点 × 关闭或左右滑动手势直接划走标已读；
 * - 不在通知或日志展示人员明文资料。
 */
final class DepartureBanner {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.ExecutorService IO = Executors.newSingleThreadExecutor(new ThreadFactory() {
        public Thread newThread(Runnable task) {
            Thread t = new Thread(task, "archive-departure-banner");
            t.setDaemon(true);
            return t;
        }
    });
    private static WeakReference<Activity> foreground = new WeakReference<Activity>(null);
    private static View shown;
    private static boolean installed, busy;
    private static String shownKey = "";
    private static final Runnable POLL = new Runnable() {
        public void run() {
            inspect();
            if (foreground.get() != null) MAIN.postDelayed(this, 2000);
        }
    };

    static synchronized void install(Application application) {
        if (installed) return;
        installed = true;
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            public void onActivityCreated(Activity a, Bundle b) { }
            public void onActivityStarted(Activity a) { }
            public void onActivityResumed(Activity a) {
                remove();
                foreground = new WeakReference<Activity>(a);
                MAIN.removeCallbacks(POLL);
                MAIN.post(POLL);
            }
            public void onActivityPaused(Activity a) {
                if (foreground.get() == a) {
                    foreground.clear();
                    remove();
                    MAIN.removeCallbacks(POLL);
                }
            }
            public void onActivityStopped(Activity a) { }
            public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            public void onActivityDestroyed(Activity a) { }
        });
    }

    static void scopeChanged() {
        MAIN.post(new Runnable() {
            public void run() {
                remove();
                inspect();
            }
        });
    }

    private static void remove() {
        if (shown != null && shown.getParent() instanceof ViewGroup) {
            ((ViewGroup) shown.getParent()).removeView(shown);
        }
        shown = null;
        shownKey = "";
    }

    private static void inspect() {
        final Activity activity = foreground.get();
        if (activity == null || activity.isFinishing()) return;
        final ArchiveScope scope = ArchiveRuntime.current(activity);
        if (scope == null || !Config.resign) {
            remove();
            return;
        }
        if (shown != null && !shownKey.startsWith(scope.key() + ":")) remove();
        if (busy) return;
        busy = true;
        IO.execute(new Runnable() {
            public void run() {
                EmploymentEvents.PendingSummary pending;
                try {
                    synchronized (Config.PROFILES_LOCK) {
                        pending = EmploymentEvents.pendingSummary(scope.directory(activity.getFilesDir()));
                    }
                } catch (Exception ignored) {
                    pending = new EmploymentEvents.PendingSummary(
                            java.util.Collections.<Long>emptyList(), 0, 0, 0, 0);
                }
                final EmploymentEvents.PendingSummary summary = pending;
                MAIN.post(new Runnable() {
                    public void run() {
                        busy = false;
                        if (foreground.get() != activity || !scope.sameSession(ArchiveRuntime.current(activity))) return;
                        if (summary.isEmpty()) {
                            remove();
                            return;
                        }
                        String key = scope.key() + ":" + scope.revision + ":" + summary.ids.toString();
                        if (key.equals(shownKey)) return;
                        remove();
                        show(activity, scope, summary);
                        shownKey = key;
                    }
                });
            }
        });
    }

    private static void show(final Activity activity, final ArchiveScope scope,
                             final EmploymentEvents.PendingSummary summary) {
        final ViewGroup content = activity.findViewById(android.R.id.content);
        if (!(content instanceof FrameLayout)) return;
        final LinearLayout row = buildRow(activity, summary.bannerText());
        final Runnable dismissAction = new Runnable() {
            @Override public void run() {
                remove();
                acknowledgeAsync(activity, scope, summary.ids);
            }
        };
        TextView dismiss = (TextView) row.getChildAt(2);
        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (scope.sameSession(ArchiveRuntime.current(activity))) {
                    ArchiveListPage.showArchive(activity, ArchiveListPage.TAB_EVENTS);
                }
            }
        });
        dismiss.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dismissAction.run();
            }
        });
        installSwipeToDismiss(row, dismissAction);

        final int hMargin = Ui.dp(activity, 14);
        final int gapBelowStatus = Ui.dp(activity, 8);
        final FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        params.setMargins(hMargin, resolveTopSafeInset(activity, content) + gapBelowStatus, hMargin, 0);
        row.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = topInsetFrom(insets);
                if (top <= 0) top = statusBarHeightFallback(activity);
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp instanceof FrameLayout.LayoutParams) {
                    int targetTop = top + gapBelowStatus;
                    if (((FrameLayout.LayoutParams) lp).topMargin != targetTop) {
                        ((FrameLayout.LayoutParams) lp).topMargin = targetTop;
                        v.setLayoutParams(lp);
                    }
                }
                return insets;
            }
        });
        content.addView(row, params);
        row.requestApplyInsets();
        shown = row;
    }

    private static void acknowledgeAsync(final Activity activity, final ArchiveScope scope,
                                         final List<Long> ids) {
        IO.execute(new Runnable() {
            public void run() {
                if (!scope.sameSession(ArchiveRuntime.current(activity))) return;
                try {
                    synchronized (Config.PROFILES_LOCK) {
                        EmploymentEvents.acknowledge(scope.directory(activity.getFilesDir()), ids);
                    }
                } catch (Exception ignored) { }
            }
        });
    }

    private static void installSwipeToDismiss(final View row, final Runnable onDismiss) {
        final int touchSlop = ViewConfiguration.get(row.getContext()).getScaledTouchSlop();
        final int dismissThreshold = Ui.dp(row.getContext(), 72);
        row.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private boolean dragging;

            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        dragging = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downX;
                        float dy = event.getRawY() - downY;
                        if (!dragging && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                            dragging = true;
                        }
                        if (dragging) {
                            v.setTranslationX(dx);
                            float alpha = Math.max(0.25f, 1f - Math.abs(dx) / (dismissThreshold * 2.5f));
                            v.setAlpha(alpha);
                            return true;
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (!dragging) return false;
                        float totalDx = event.getRawX() - downX;
                        if (Math.abs(totalDx) >= dismissThreshold) {
                            onDismiss.run();
                        } else {
                            v.animate().translationX(0f).alpha(1f).setDuration(150L).start();
                        }
                        dragging = false;
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    static int resolveTopSafeInset(Activity activity, View anchor) {
        int inset = 0;
        if (anchor != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            inset = topInsetFrom(anchor.getRootWindowInsets());
        }
        if (inset <= 0 && activity != null && activity.getWindow() != null
                && activity.getWindow().getDecorView() != null
                && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            inset = topInsetFrom(activity.getWindow().getDecorView().getRootWindowInsets());
        }
        if (inset <= 0) inset = statusBarHeightFallback(activity);
        return inset;
    }

    private static int topInsetFrom(WindowInsets insets) {
        if (insets == null) return 0;
        int top = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                top = insets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout()).top;
            } catch (Throwable ignored) { }
        }
        if (top <= 0) {
            try { top = insets.getSystemWindowInsetTop(); } catch (Throwable ignored) { }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                DisplayCutout cutout = insets.getDisplayCutout();
                if (cutout != null && cutout.getSafeInsetTop() > top) {
                    top = cutout.getSafeInsetTop();
                }
            } catch (Throwable ignored) { }
        }
        return top;
    }

    private static int statusBarHeightFallback(Context ctx) {
        if (ctx == null) return 0;
        try {
            int resId = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) return ctx.getResources().getDimensionPixelSize(resId);
        } catch (Throwable ignored) { }
        return Ui.dp(ctx, 32);
    }

    static LinearLayout buildRow(Context context, String text) {
        boolean night = Ui.isNight(context);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(context, 14), Ui.dp(context, 7), Ui.dp(context, 6), Ui.dp(context, 7));

        GradientDrawable background = new GradientDrawable();
        background.setColor(night ? 0xFF203144 : 0xFFEEF5FF);
        background.setCornerRadius(Ui.dp(context, 12));
        background.setStroke(Math.max(1, Ui.dp(context, 1) / 2), night ? 0xFF365476 : 0xFFBBD3FA);
        row.setBackground(background);
        row.setElevation(Ui.dp(context, 8));

        TextView dot = new TextView(context);
        dot.setText("●");
        dot.setTextSize(9);
        dot.setTextColor(Ui.accent(context));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(-2, -2);
        dotLp.setMarginEnd(Ui.dp(context, 8));
        row.addView(dot, dotLp);

        TextView message = new TextView(context);
        message.setText(text);
        message.setTextSize(13);
        message.setTypeface(null, Typeface.BOLD);
        message.setSingleLine(true);
        message.setEllipsize(TextUtils.TruncateAt.END);
        message.setTextColor(Ui.titleColor(context));
        row.addView(message, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView dismiss = new TextView(context);
        dismiss.setText("×");
        dismiss.setTextSize(18);
        dismiss.setTextColor(Ui.subColor(context));
        dismiss.setContentDescription("关闭此次组织动态提醒");
        dismiss.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(Ui.dp(context, 32), Ui.dp(context, 30));
        closeLp.setMarginStart(Ui.dp(context, 4));
        row.addView(dismiss, closeLp);
        return row;
    }

    private DepartureBanner() { }
}
