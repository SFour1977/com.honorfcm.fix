package com.honorfcm.fix;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 模块界面：状态总览 / 放行管理 / 功能设置，原生控件实现，跟随系统深浅色。 */
public final class MainActivity extends Activity {

    private static final int PRIMARY = Color.rgb(22, 97, 171); // #1661AB
    private static final int SUCCESS = Color.rgb(31, 157, 99);
    private static final int ERROR = Color.rgb(214, 69, 69);
    private static final int WARN = Color.rgb(138, 90, 18);    // 深琥珀：可疑但未确认断链
    private static final int DANGER = Color.rgb(163, 43, 36);  // 深红：确认断链/通路被阻断
    private static final int REQ_EXPORT = 4101;

    private final LinkedHashSet<String> allow = new LinkedHashSet<>();
    private boolean auto = true;
    private int flags = Conf.F_DEFAULT;

    private final Map<String, CheckBox> appBoxes = new LinkedHashMap<>();
    private final Map<String, String> appLabels = new LinkedHashMap<>();
    private final Map<String, Drawable> appIcons = new LinkedHashMap<>();

    private final ScrollView[] pages = new ScrollView[3];
    private final TextView[] tabs = new TextView[3];
    private final ImageView[] tabIcons = new ImageView[3];
    private final TextView[] statValues = new TextView[4];
    private FrameLayout navBar;
    private View navIndicator;
    private int currentPage = -1;

    private boolean night;
    private int colorBg;
    private int colorCard;
    private int colorText;
    private int colorSubtext;
    private int colorDivider;
    private int colorSoft;
    private int colorInput;

    private TextView heroTitle;
    private TextView heroSubtitle;
    private LinearLayout heroCard;
    private int heroTone = Integer.MIN_VALUE;
    private TextView linkWatchdog;
    private TextView linkDefaultNetwork;
    private TextView linkConnection;
    private TextView linkGcmEndpoint;
    private TextView linkPg;
    private TextView linkPower;
    private TextView linkWake;
    private TextView linkProbe;
    private TextView linkRecovery;
    private TextView linkNetwork;
    private TextView linkProtected;
    private TextView rawStatusView;
    private TextView rawToggle;
    private LinearLayout listView;
    private TextView countView;
    private TextView filterAll;
    private TextView filterSelected;
    private Switch autoSwitch;

    private LinearLayout recentCard;
    private LinearLayout recentBody;
    private LinearLayout historyOverlay;
    private LinearLayout historyList;
    private ScrollView historyScroll;
    private TextView historyCount;
    private TextView historyLatest;
    private TextView historyAutoLabel;
    private TextView historyPause;
    private TextView[] historyFilters = new TextView[4];
    private EditText historySearch;
    private boolean historyOpen;
    private boolean historyAutoScroll = true;
    private boolean historyRefreshScheduled;
    private int historyFilter;
    private List<MessageHistory.Entry> historyEntries = Collections.emptyList();
    private String historyQuery = "";

    private String latestReport = "";
    private String searchQuery = "";
    private boolean showSelectedOnly;
    private boolean receiverOn;
    private boolean exportInProgress;
    private boolean fcmLogExporting;
    private int exportRequestId;
    private String pendingExportText;
    private String pendingExportName;
    private String pendingExportSuccess;
    private boolean rawShowsDiagnostic;
    private boolean diagnosticViewPending;
    private int diagnosticRequestId;
    private volatile long lastReplyAt;

    private final Runnable historyTicker = new Runnable() {
        @Override
        public void run() {
            if (!historyOpen) {
                historyRefreshScheduled = false;
                return;
            }
            AppConfig.requestStatus(MainActivity.this);
            if (heroTitle != null) {
                heroTitle.postDelayed(this, 5_000L);
            }
        }
    };

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String report = intent == null ? null : intent.getStringExtra(Conf.EXTRA_REPORT);
            if (report == null) {
                return;
            }
            lastReplyAt = SystemClock.elapsedRealtime();
            boolean diagnostic = intent.getBooleanExtra(Conf.EXTRA_DIAG, false);
            String historyJson = intent.getStringExtra(Conf.EXTRA_HISTORY);
            if (historyJson != null) {
                historyEntries = MessageHistory.parse(historyJson);
            }
            if (diagnostic && exportInProgress) {
                final String base = buildDiagnostic(report);
                final String name = "honor-fcmfix-diagnostic-"
                        + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date())
                        + ".txt";
                // 网络取证要跑 su + iptables，不能放在广播（主线程）里。
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final String text = base + "\n\n" + collectNetForensics();
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                exportInProgress = false;
                                pendingExportText = text;
                                pendingExportName = name;
                                pendingExportSuccess = "诊断日志已导出";
                                openExportDocument();
                            }
                        });
                    }
                }, "honor-fcmfix-forensics").start();
            } else if (diagnostic && diagnosticViewPending) {
                diagnosticViewPending = false;
                rawShowsDiagnostic = true;
                rawStatusView.setText(buildDiagnostic(report));
                rawStatusView.setVisibility(View.VISIBLE);
                if (rawToggle != null) {
                    rawToggle.setText("收起");
                }
            }
            updateStatus(report);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        AppConfig.migrate(this);
        allow.addAll(AppConfig.allow(this));
        auto = AppConfig.auto(this);
        flags = AppConfig.flags(this);
        initPalette();
        applySystemBars();
        setContentView(buildUi());
        loadAppsAsync();
    }

    @Override
    protected void onStart() {
        super.onStart();
        registerStatus();
        if (historyOpen) {
            startHistoryTicker();
        }
        final long startedAt = SystemClock.elapsedRealtime();
        lastReplyAt = 0L;
        AppConfig.send(this);
        AppConfig.requestStatus(this);
        heroTitle.postDelayed(new Runnable() {
            private int tries;

            @Override
            public void run() {
                if (lastReplyAt >= startedAt || tries++ >= 6) {
                    return;
                }
                AppConfig.requestStatus(MainActivity.this);
                heroTitle.postDelayed(this, 2000L);
            }
        }, 1200L);
        heroTitle.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (lastReplyAt < startedAt) {
                    showNoConnection();
                }
            }
        }, 13_000L);
    }

    @Override
    protected void onStop() {
        diagnosticViewPending = false;
        diagnosticRequestId++;
        stopHistoryTicker();
        if (receiverOn) {
            try {
                unregisterReceiver(statusReceiver);
            } catch (Throwable ignored) {
            }
            receiverOn = false;
        }
        super.onStop();
    }

    private void registerStatus() {
        if (receiverOn) {
            return;
        }
        try {
            IntentFilter f = new IntentFilter(Conf.ACTION_STATUS);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(statusReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(statusReceiver, f);
            }
            receiverOn = true;
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ theme

    private void initPalette() {
        night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (night) {
            colorBg = Color.rgb(15, 20, 26);
            colorCard = Color.rgb(26, 35, 45);
            colorText = Color.rgb(236, 241, 245);
            colorSubtext = Color.rgb(154, 168, 181);
            colorDivider = Color.rgb(43, 53, 64);
            colorSoft = Color.rgb(24, 49, 73);
            colorInput = Color.rgb(21, 29, 38);
        } else {
            colorBg = Color.rgb(244, 246, 248);
            colorCard = Color.WHITE;
            colorText = Color.rgb(24, 33, 43);
            colorSubtext = Color.rgb(100, 112, 125);
            colorDivider = Color.rgb(229, 233, 238);
            colorSoft = Color.rgb(232, 240, 248);
            colorInput = Color.rgb(240, 243, 246);
        }
    }

    private void applySystemBars() {
        getWindow().setStatusBarColor(colorBg);
        getWindow().setNavigationBarColor(colorBg);
        int visibility = 0;
        if (!night) {
            visibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(visibility);
    }

    // ------------------------------------------------------------------ UI

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(colorBg);

        FrameLayout pageHost = new FrameLayout(this);
        root.addView(pageHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        pages[0] = buildStatusPage();
        pages[1] = buildAllowPage();
        pages[2] = buildSettingsPage();
        for (ScrollView page : pages) {
            pageHost.addView(page, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        FrameLayout nav = buildNavigation();
        FrameLayout.LayoutParams navLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(68),
                Gravity.BOTTOM);
        navLp.setMargins(dp(16), 0, dp(16), dp(14));
        root.addView(nav, navLp);

        historyOverlay = buildHistoryOverlay();
        historyOverlay.setVisibility(View.GONE);
        root.addView(historyOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        showPage(0);
        return root;
    }

    private ScrollView pageShell(LinearLayout content) {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(colorBg);
        scroll.setClipToPadding(false);
        scroll.setFillViewport(true);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(12), dp(16), dp(124));
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private ScrollView buildStatusPage() {
        LinearLayout root = new LinearLayout(this);

        LinearLayout header = horizontal();
        LinearLayout heading = vertical();
        heading.addView(text("FCMFix 荣耀", 24, colorText, true));
        heading.addView(text(Build.MANUFACTURER + " " + Build.MODEL + " · Android "
                + Build.VERSION.RELEASE, 11, colorSubtext, false));
        header.addView(heading, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView version = text("v" + BuildInfo.VERSION_NAME, 12, PRIMARY, true);
        version.setBackground(round(colorSoft, 20));
        version.setPadding(dp(12), dp(6), dp(12), dp(6));
        header.addView(version);
        root.addView(header, margins(0, 4, 0, 16));

        LinearLayout hero = card(PRIMARY, 20);
        heroCard = hero;
        hero.addView(text("FCM 链路状态", 12, Color.rgb(215, 230, 245), false));
        heroTitle = text("正在连接系统框架…", 24, Color.WHITE, true);
        hero.addView(heroTitle, margins(0, 5, 0, 0));
        heroSubtitle = text("正在获取长连接与探测结果", 13, Color.rgb(215, 230, 245), false);
        heroSubtitle.setLineSpacing(0, 1.15f);
        hero.addView(heroSubtitle, margins(0, 6, 0, 14));
        LinearLayout actions = horizontal();
        Button probe = button("立即探测", Color.WHITE, PRIMARY, 0);
        probe.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                heroTitle.setText("正在探测 FCM 链路…");
                heroSubtitle.setText("正在检测 mtalk 可达性与 GMS 长连接");
                AppConfig.requestProbe(MainActivity.this);
            }
        });
        actions.addView(probe, weight(1, 0, 0, 8, 0));
        Button refresh = button("刷新状态", PRIMARY, Color.WHITE, Color.rgb(170, 200, 230));
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                heroTitle.setText("正在刷新状态…");
                AppConfig.send(MainActivity.this);
                AppConfig.requestStatus(MainActivity.this);
            }
        });
        actions.addView(refresh, weight(1, 8, 0, 0, 0));
        hero.addView(actions);
        root.addView(hero, margins(0, 0, 0, 12));

        recentCard = buildRecentCard();
        root.addView(recentCard, margins(0, 0, 0, 12));

        LinearLayout statsRow1 = horizontal();
        statsRow1.addView(statCard(0, "Hook 状态"), weight(1, 0, 0, 6, 0));
        statsRow1.addView(statCard(1, "放行应用"), weight(1, 6, 0, 0, 0));
        root.addView(statsRow1, margins(0, 0, 0, 8));
        LinearLayout statsRow2 = horizontal();
        statsRow2.addView(statCard(2, "连续探测失败"), weight(1, 0, 0, 6, 0));
        statsRow2.addView(statCard(3, "已切网"), weight(1, 6, 0, 0, 0));
        root.addView(statsRow2, margins(0, 0, 0, 12));

        LinearLayout details = sectionCard(root, "链路详情");
        linkWatchdog = detailRow(details, "看门狗");
        linkDefaultNetwork = detailRow(details, "默认网络");
        linkConnection = detailRow(details, "长连接");
        linkGcmEndpoint = detailRow(details, "GCM 端点");
        linkPg = detailRow(details, "荣耀 PG");
        linkPower = detailRow(details, "电源状态");
        linkWake = detailRow(details, "定时唤醒");
        linkProbe = detailRow(details, "最近探测");
        linkRecovery = detailRow(details, "自动恢复");
        linkNetwork = detailRow(details, "网络切换");
        linkProtected = detailRow(details, "受保护");
        root.addView(details, margins(0, 0, 0, 12));

        LinearLayout diagnostic = card(colorCard, 18);
        LinearLayout diagnosticHeader = horizontal();
        LinearLayout diagnosticLabels = vertical();
        diagnosticLabels.addView(text("完整诊断报告", 14, colorText, true));
        diagnosticLabels.addView(text("查看当前原始回包，逐项核对 Hook 与链路", 11,
                colorSubtext, false), margins(0, 3, 0, 0));
        diagnosticHeader.addView(diagnosticLabels, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rawToggle = pillButton("查看", false);
        rawToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleDiagnosticReport();
            }
        });
        diagnosticHeader.addView(rawToggle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        diagnostic.addView(diagnosticHeader);
        rawStatusView = text("查询中…", 11, colorSubtext, false);
        rawStatusView.setTypeface(Typeface.MONOSPACE);
        rawStatusView.setTextIsSelectable(true);
        rawStatusView.setLineSpacing(0, 1.12f);
        rawStatusView.setVisibility(View.GONE);
        diagnostic.addView(rawStatusView, margins(0, 14, 0, 0));
        root.addView(diagnostic, margins(0, 0, 0, 12));
        return pageShell(root);
    }

    private LinearLayout buildRecentCard() {
        LinearLayout card = card(colorCard, 18);
        LinearLayout header = horizontal();
        header.addView(text("最近消息", 13, colorText, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView entry = text("广播记录 >", 11, PRIMARY, false);
        entry.setPadding(dp(8), dp(4), 0, dp(4));
        entry.setClickable(true);
        entry.setFocusable(true);
        entry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openHistory();
            }
        });
        header.addView(entry);
        card.addView(header);

        recentBody = vertical();
        card.addView(recentBody, margins(0, 10, 0, 0));
        card.setClickable(false);
        card.setFocusable(false);
        updateRecentMessage();
        return card;
    }

    private void updateRecentMessage() {
        if (recentBody == null) {
            return;
        }
        recentBody.removeAllViews();
        MessageHistory.Entry latest = null;
        MessageHistory.Entry unknown = null;
        for (MessageHistory.Entry entry : historyEntries) {
            if (!entry.isBroadcast()) {
                continue;
            }
            if (entry.shown == 1) {
                latest = entry;
                break;
            }
            if (entry.shown < 0 && unknown == null) {
                unknown = entry;
            }
        }
        if (latest == null) {
            latest = unknown;
        }
        if (latest == null) {
            boolean hasBroadcast = false;
            for (MessageHistory.Entry entry : historyEntries) {
                if (entry.isBroadcast()) {
                    hasBroadcast = true;
                    break;
                }
            }
            TextView empty = text(hasBroadcast
                    ? "暂无已显示通知\n后台同步消息不会显示在这里"
                    : "暂无广播记录", 12, colorSubtext, false);
            empty.setLineSpacing(0, 1.2f);
            empty.setPadding(0, dp(6), 0, dp(6));
            recentBody.addView(empty);
            return;
        }
        LinearLayout row = horizontal();
        row.setGravity(Gravity.CENTER_VERTICAL);
        String label = labelFor(latest.pkg);
        row.addView(iconView(latest.pkg, label, 38),
                new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout labels = vertical();
        labels.setPadding(dp(12), 0, dp(8), 0);
        TextView name = text(label, 14, colorText, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(name);
        if (latest.shown < 0) {
            labels.addView(text("通知状态未确认", 9, colorSubtext, false), margins(0, 2, 0, 0));
        }
        row.addView(labels, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView time = text(messageTime(latest.time), 12, colorSubtext, false);
        row.addView(time);
        recentBody.addView(row);
    }

    private LinearLayout buildHistoryOverlay() {
        LinearLayout overlay = vertical();
        overlay.setBackgroundColor(colorBg);
        overlay.setClickable(true);
        overlay.setPadding(dp(16), dp(8), dp(16), dp(10));

        LinearLayout header = horizontal();
        TextView back = text("‹", 24, colorText, true);
        back.setGravity(Gravity.CENTER);
        back.setBackground(round(colorSoft, 20));
        back.setClickable(true);
        back.setFocusable(true);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeHistory();
            }
        });
        header.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView title = text("广播记录", 22, colorText, true);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.setMargins(dp(12), 0, dp(8), 0);
        header.addView(title, titleLp);
        historyCount = text("全部 0 条", 11, colorSubtext, false);
        header.addView(historyCount);
        overlay.addView(header, margins(0, 0, 0, 10));

        LinearLayout autoRow = horizontal();
        autoRow.addView(text("●", 9, SUCCESS, false));
        historyAutoLabel = text("自动滚动已开启", 11, colorSubtext, false);
        autoRow.addView(historyAutoLabel, margins(6, 0, 0, 0));
        autoRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        historyPause = pillButton("暂停", false);
        historyPause.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleHistoryAutoScroll();
            }
        });
        autoRow.addView(historyPause, new LinearLayout.LayoutParams(dp(76), dp(36)));
        overlay.addView(autoRow, margins(0, 0, 0, 10));

        historySearch = new EditText(this);
        historySearch.setSingleLine(true);
        historySearch.setTextSize(13);
        historySearch.setHint("搜索应用 / 包名 / 消息 ID");
        historySearch.setHintTextColor(colorSubtext);
        historySearch.setTextColor(colorText);
        historySearch.setBackground(round(colorInput, 18));
        historySearch.setPadding(dp(16), dp(10), dp(16), dp(10));
        historySearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                historyQuery = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                rebuildHistoryList();
            }
        });
        overlay.addView(historySearch, margins(0, 0, 0, 10));

        LinearLayout filters = horizontal();
        String[] labels = new String[]{"全部 0", "广播 0", "连接 0", "错误 0"};
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView chip = filterButton(labels[i], false);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            chip.setPadding(dp(6), dp(10), dp(6), dp(10));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    historyFilter = index;
                    rebuildHistoryList();
                }
            });
            historyFilters[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
            if (i > 0) {
                lp.setMargins(dp(4), 0, 0, 0);
            }
            filters.addView(chip, lp);
        }
        overlay.addView(filters, margins(0, 0, 0, 6));

        historyLatest = text("最近更新 --:--:-- · 按时间倒序 · 广播 / 连接 / 错误",
                10, colorSubtext, false);
        overlay.addView(historyLatest, margins(0, 0, 0, 6));

        historyScroll = new ScrollView(this);
        historyScroll.setFillViewport(true);
        historyScroll.setClipToPadding(false);
        historyList = vertical();
        historyList.setPadding(0, 0, 0, dp(8));
        historyScroll.addView(historyList, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        overlay.addView(historyScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout actions = horizontal();
        Button export = button("导出 FCM 日志", colorCard, colorText, colorDivider);
        export.setTextSize(12);
        export.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportSystemFcmLog();
            }
        });
        actions.addView(export, new LinearLayout.LayoutParams(0, dp(44), 1f));
        Button system = button("打开 FCM Diagnostics", PRIMARY, Color.WHITE, 0);
        system.setTextSize(12);
        system.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSystemFcmDiagnostics();
            }
        });
        LinearLayout.LayoutParams systemLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        systemLp.setMargins(dp(8), 0, 0, 0);
        actions.addView(system, systemLp);
        overlay.addView(actions, margins(0, 8, 0, 0));
        return overlay;
    }

    private void openHistory() {
        if (historyOverlay == null) {
            return;
        }
        historyOpen = true;
        historyFilter = 0;
        historyQuery = "";
        historyAutoScroll = true;
        if (historySearch != null) {
            historySearch.setText("");
        }
        if (historyPause != null) {
            historyPause.setText("暂停");
        }
        if (historyAutoLabel != null) {
            historyAutoLabel.setText("自动滚动已开启");
        }
        historyOverlay.setVisibility(View.VISIBLE);
        historyOverlay.bringToFront();
        if (navBar != null) {
            navBar.setVisibility(View.INVISIBLE);
        }
        rebuildHistoryList();
        startHistoryTicker();
        AppConfig.requestStatus(this);
    }

    private void closeHistory() {
        historyOpen = false;
        stopHistoryTicker();
        if (historyOverlay != null) {
            historyOverlay.setVisibility(View.GONE);
        }
        if (navBar != null) {
            navBar.setVisibility(View.VISIBLE);
        }
    }

    private void startHistoryTicker() {
        if (historyRefreshScheduled || heroTitle == null) {
            return;
        }
        historyRefreshScheduled = true;
        heroTitle.postDelayed(historyTicker, 5_000L);
    }

    private void stopHistoryTicker() {
        historyRefreshScheduled = false;
        if (heroTitle != null) {
            heroTitle.removeCallbacks(historyTicker);
        }
    }

    private void toggleHistoryAutoScroll() {
        historyAutoScroll = !historyAutoScroll;
        if (historyPause != null) {
            historyPause.setText(historyAutoScroll ? "暂停" : "继续");
        }
        if (historyAutoLabel != null) {
            historyAutoLabel.setText(historyAutoScroll ? "自动滚动已开启" : "自动滚动已暂停");
        }
        if (historyAutoScroll) {
            scrollHistoryToTop();
        }
    }

    private void scrollHistoryToTop() {
        if (historyScroll == null) {
            return;
        }
        historyScroll.post(new Runnable() {
            @Override
            public void run() {
                historyScroll.fullScroll(View.FOCUS_UP);
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (historyOpen) {
            closeHistory();
            return;
        }
        super.onBackPressed();
    }

    private void rebuildHistoryList() {
        if (historyList == null) {
            return;
        }
        final int oldScrollY = historyScroll == null ? 0 : historyScroll.getScrollY();
        historyList.removeAllViews();
        updateHistoryFilters();
        MessageHistory.Entry latest = historyEntries.isEmpty() ? null : historyEntries.get(0);
        if (historyLatest != null) {
            historyLatest.setText(latest == null
                    ? "最近更新 --:--:-- · 按时间倒序 · 广播 / 连接 / 错误"
                    : "最近更新 " + rawTimestamp(latest.time)
                    + " · 按时间倒序 · 广播 / 连接 / 错误");
        }
        int shown = 0;
        for (MessageHistory.Entry entry : historyEntries) {
            String label = labelFor(entry.pkg);
            if (historyFilter == 1 && !entry.isBroadcast()) {
                continue;
            }
            if (historyFilter == 2 && !MessageHistory.KIND_CONNECT.equals(entry.kind)) {
                continue;
            }
            if (historyFilter == 3 && !MessageHistory.KIND_ERROR.equals(entry.kind)) {
                continue;
            }
            if (historyQuery.length() > 0
                    && !label.toLowerCase(Locale.ROOT).contains(historyQuery)
                    && !entry.pkg.toLowerCase(Locale.ROOT).contains(historyQuery)
                    && !entry.id.toLowerCase(Locale.ROOT).contains(historyQuery)
                    && !entry.title.toLowerCase(Locale.ROOT).contains(historyQuery)
                    && !entry.detail.toLowerCase(Locale.ROOT).contains(historyQuery)) {
                continue;
            }
            addHistoryCard(entry, label, entry == latest);
            shown++;
        }
        if (shown == 0) {
            TextView empty = text(historyEntries.isEmpty()
                    ? "暂无记录\n收到 FCM 广播、连接或错误事件后会自动出现" : "没有匹配的记录", 13,
                    colorSubtext, false);
            empty.setGravity(Gravity.CENTER);
            empty.setLineSpacing(0, 1.2f);
            empty.setPadding(0, dp(48), 0, dp(48));
            historyList.addView(empty);
        }
        if (historyAutoScroll) {
            scrollHistoryToTop();
        } else if (historyScroll != null) {
            historyScroll.post(new Runnable() {
                @Override
                public void run() {
                    historyScroll.scrollTo(0, oldScrollY);
                }
            });
        }
    }

    private void updateHistoryFilters() {
        if (historyFilters[0] == null) {
            return;
        }
        int broadcast = 0;
        int connect = 0;
        int error = 0;
        for (MessageHistory.Entry entry : historyEntries) {
            if (entry.isBroadcast()) {
                broadcast++;
            } else if (MessageHistory.KIND_CONNECT.equals(entry.kind)) {
                connect++;
            } else if (MessageHistory.KIND_ERROR.equals(entry.kind)) {
                error++;
            }
        }
        int total = historyEntries.size();
        historyFilters[0].setText("全部 " + total);
        historyFilters[1].setText("广播 " + broadcast);
        historyFilters[2].setText("连接 " + connect);
        historyFilters[3].setText("错误 " + error);
        for (int i = 0; i < historyFilters.length; i++) {
            styleFilter(historyFilters[i], historyFilter == i);
        }
        if (historyCount != null) {
            historyCount.setText("全部 " + total + " 条");
        }
    }

    private void addHistoryCard(MessageHistory.Entry entry, String label, boolean latest) {
        boolean broadcast = entry.isBroadcast();
        boolean connect = MessageHistory.KIND_CONNECT.equals(entry.kind);
        boolean error = MessageHistory.KIND_ERROR.equals(entry.kind);
        LinearLayout card = vertical();
        card.setBackground(latest ? roundStroke(colorCard, 14, PRIMARY) : round(colorCard, 14));
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setElevation(dp(1));

        LinearLayout top = horizontal();
        TextView time = text(rawTimestamp(entry.time), 10, colorSubtext, false);
        time.setTypeface(Typeface.MONOSPACE);
        top.addView(time, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (latest) {
            top.addView(statusPill("最新", Color.WHITE, PRIMARY));
        }
        if (broadcast) {
            top.addView(statusPill("广播", PRIMARY, colorSoft));
            if (entry.shown == 0) {
                top.addView(statusPill("后台", colorSubtext, colorInput));
            }
        } else if (connect) {
            top.addView(statusPill("连接", Color.WHITE, SUCCESS));
        } else {
            top.addView(statusPill("错误", Color.WHITE, ERROR));
        }
        card.addView(top);

        LinearLayout appRow = horizontal();
        appRow.setGravity(Gravity.CENTER_VERTICAL);
        String shownLabel = broadcast ? label : (entry.title.length() > 0 ? entry.title : "FCM");
        appRow.addView(iconView(entry.pkg, shownLabel, 30),
                new LinearLayout.LayoutParams(dp(30), dp(30)));
        LinearLayout appLabels = vertical();
        appLabels.setPadding(dp(10), 0, dp(8), 0);
        TextView appName = text(shownLabel, 14, colorText, true);
        appName.setSingleLine(true);
        appName.setEllipsize(TextUtils.TruncateAt.END);
        appLabels.addView(appName);
        appRow.addView(appLabels, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        boolean high = "高".equals(entry.priority);
        if (broadcast) {
            appRow.addView(statusPill(entry.priority, high ? PRIMARY : colorSubtext,
                    high ? colorSoft : colorInput));
        }
        card.addView(appRow, margins(0, 6, 0, 0));

        if (broadcast) {
            String raw = entry.pkg + "  id=" + (TextUtils.isEmpty(entry.id) ? "--" : entry.id)
                    + "  took=" + durationText(entry.durationMs)
                    + "  pri=" + (high ? "high" : "normal");
            TextView rawView = text(raw, 9, colorSubtext, false);
            rawView.setTypeface(Typeface.MONOSPACE);
            rawView.setTextIsSelectable(true);
            rawView.setLineSpacing(0, 1.15f);
            card.addView(rawView, margins(0, 6, 0, 0));
        } else {
            TextView detail = text(entry.detail.length() > 0 ? entry.detail : "--",
                    10, connect ? colorText : Color.rgb(230, 130, 130), false);
            detail.setTypeface(Typeface.MONOSPACE);
            detail.setTextIsSelectable(true);
            detail.setLineSpacing(0, 1.2f);
            card.addView(detail, margins(0, 7, 0, 1));
        }
        historyList.addView(card, margins(0, 0, 0, 8));
    }

    private TextView statusPill(String label, int fg, int bg) {
        TextView pill = text(label, 10, fg, false);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(8), dp(3), dp(8), dp(3));
        pill.setBackground(round(bg, 10));
        return pill;
    }

    private View iconView(String pkg, String label, int sizeDp) {
        FrameLayout box = new FrameLayout(this);
        Drawable icon = drawableFor(pkg);
        if (icon != null) {
            ImageView image = new ImageView(this);
            image.setImageDrawable(icon);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            box.addView(image, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            TextView avatar = text(firstLetter(label), 15, PRIMARY, true);
            avatar.setGravity(Gravity.CENTER);
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(colorSoft);
            avatar.setBackground(circle);
            box.addView(avatar, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        return box;
    }

    private String labelFor(String pkg) {
        String label = appLabels.get(pkg);
        if (label != null && label.length() > 0) {
            return label;
        }
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(pkg, 0);
            CharSequence cs = getPackageManager().getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) {
                return cs.toString();
            }
        } catch (Throwable ignored) {
        }
        return pkg == null ? "未知应用" : pkg;
    }

    private Drawable drawableFor(String pkg) {
        Drawable icon = appIcons.get(pkg);
        if (icon != null) {
            return icon;
        }
        try {
            return getPackageManager().getApplicationIcon(pkg);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String messageTime(long time) {
        if (time <= 0) {
            return "--:--";
        }
        Calendar now = Calendar.getInstance();
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(time);
        String pattern;
        if (now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)) {
            pattern = "HH:mm";
        } else if (now.get(Calendar.YEAR) == then.get(Calendar.YEAR)) {
            pattern = "MM-dd HH:mm";
        } else {
            pattern = "yyyy-MM-dd HH:mm";
        }
        return new SimpleDateFormat(pattern, Locale.US).format(new Date(time));
    }

    private String rawTimestamp(long time) {
        if (time <= 0) {
            return "--:--:--.---";
        }
        Calendar now = Calendar.getInstance();
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(time);
        String pattern;
        if (now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)) {
            pattern = "HH:mm:ss.SSS";
        } else {
            pattern = "MM-dd HH:mm:ss.SSS";
        }
        return new SimpleDateFormat(pattern, Locale.US).format(new Date(time));
    }

    private String durationText(long ms) {
        if (ms < 1000L) {
            return ms + "ms";
        }
        return String.format(Locale.US, "%.1fs", ms / 1000.0f);
    }

    private ScrollView buildAllowPage() {
        LinearLayout root = new LinearLayout(this);
        root.addView(text("放行管理", 24, colorText, true), margins(0, 4, 0, 2));
        countView = text("正在扫描应用…", 12, colorSubtext, false);
        root.addView(countView, margins(0, 0, 0, 16));

        EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setTextSize(14);
        search.setHint("搜索应用或包名");
        search.setHintTextColor(colorSubtext);
        search.setTextColor(colorText);
        search.setBackground(round(colorInput, 16));
        search.setPadding(dp(16), dp(12), dp(16), dp(12));
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                searchQuery = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                rebuildAppList();
            }
        });
        root.addView(search, margins(0, 0, 0, 12));

        LinearLayout autoCard = card(colorCard, 18);
        LinearLayout row = horizontal();
        LinearLayout labels = vertical();
        labels.addView(text("自动放行所有 FCM 应用", 15, colorText, true));
        labels.addView(text("新安装的应用自动纳入保护", 12, colorSubtext, false));
        row.addView(labels, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        autoSwitch = new Switch(this);
        tintSwitch(autoSwitch);
        autoSwitch.setChecked(auto);
        autoSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                auto = isChecked;
                persistAndSend();
            }
        });
        row.addView(autoSwitch);
        autoCard.addView(row);
        root.addView(autoCard, margins(0, 0, 0, 12));

        LinearLayout filters = horizontal();
        filterAll = filterButton("全部", false);
        filterAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSelectedOnly = false;
                rebuildAppList();
                refreshCount();
            }
        });
        filters.addView(filterAll, weight(1, 0, 0, 6, 0));
        filterSelected = filterButton("已选择", true);
        filterSelected.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSelectedOnly = true;
                rebuildAppList();
                refreshCount();
            }
        });
        filters.addView(filterSelected, weight(1, 6, 0, 0, 0));
        root.addView(filters, margins(0, 0, 0, 12));

        listView = vertical();
        listView.setBackground(round(colorCard, 18));
        listView.setPadding(dp(6), dp(6), dp(6), dp(6));
        root.addView(listView, margins(0, 0, 0, 24));
        return pageShell(root);
    }

    private ScrollView buildSettingsPage() {
        LinearLayout root = new LinearLayout(this);
        root.addView(text("功能设置", 24, colorText, true), margins(0, 4, 0, 2));
        root.addView(text("更改后立即同步到系统框架", 12, colorSubtext, false), margins(0, 0, 0, 12));

        sectionTitle(root, "核心保护");
        LinearLayout core = card(colorCard, 18);
        addSwitchRow(core, "FCM 广播放行", "允许已停止的应用接收推送", Conf.F_BROADCAST, null);
        addSwitchRow(core, "保持 GMS 唤醒", "不掐 wakelock，维持心跳", Conf.F_WAKELOCK, null);
        addSwitchRow(core, "强制 Google keep-alive", "让系统持续为 GMS 保活", Conf.F_KEEPALIVE, null);
        addSwitchRow(core, "不放缓 GMS 闹钟", "保证断线后按时重连", Conf.F_ALARM, null);
        addSwitchRow(core, "阻止 PG 冻结 GMS（实验）",
                "默认关闭；只保护 com.google.android.gms，异常时关掉即可", Conf.F_FREEZE, null);
        root.addView(core);

        sectionTitle(root, "网络与链路");
        LinearLayout network = card(colorCard, 18);
        addSwitchRow(network, "Google 可达", "避免系统因探测失败而降级", Conf.F_GOOGLE, null);
        addSwitchRow(network, "GMS 后台联网", "不受后台数据限制", Conf.F_NET, AppConfig.keyNetUser());
        addSwitchRow(network, "链路看门狗", "探测 mtalk 与长连接，仅记录", Conf.F_WATCH,
                AppConfig.keyWatchUser());
        addSwitchRow(network, "失败自动切网", "探测失败或长连接缺失时深切网：断开并保持约 10 秒后恢复",
                Conf.F_WATCH_FIX, null);
        root.addView(network);

        sectionTitle(root, "诊断与反馈");
        LinearLayout diagnostic = card(colorCard, 18);
        diagnostic.addView(text("仅在本机收集模块状态，不上传任何数据", 12, colorSubtext, false));
        diagnostic.addView(insetDivider(0, 14, 0, 14));

        LinearLayout exportRow = horizontal();
        LinearLayout exportLabels = vertical();
        exportLabels.addView(text("导出诊断日志", 14, colorText, true));
        exportLabels.addView(text("Hook、链路、计数与最近 200 行日志", 11,
                colorSubtext, false), margins(0, 3, 0, 0));
        exportRow.addView(exportLabels, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView exportAction = pillButton("导出", true);
        exportAction.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startExport();
            }
        });
        exportRow.addView(exportAction, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        diagnostic.addView(exportRow);

        root.addView(diagnostic, margins(0, 0, 0, 12));

        TextView author = text("酷安：白水加糖注汽", 13, PRIMARY, true);
        author.setGravity(Gravity.CENTER);
        author.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        root.addView(author, margins(0, 26, 0, 8));
        TextView footer = text("仅 hook 系统框架，不上传任何数据\n"
                + "不拦截冻结，避免荣耀冻结状态机失稳\n"
                + "与荣耀、Google 均无关联，自担风险", 11, colorSubtext, false);
        footer.setGravity(Gravity.CENTER);
        footer.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        footer.setLineSpacing(0, 1.25f);
        root.addView(footer, margins(0, 0, 0, 24));
        return pageShell(root);
    }

    private FrameLayout buildNavigation() {
        FrameLayout nav = new FrameLayout(this);
        nav.setBackground(round(colorCard, 32));
        nav.setPadding(dp(6), dp(6), dp(6), dp(6));
        nav.setElevation(dp(12));
        nav.setClipToPadding(false);
        navBar = nav;

        navIndicator = new View(this);
        navIndicator.setBackground(roundStroke(
                night ? Color.rgb(31, 50, 70) : Color.rgb(235, 243, 251),
                28, night ? Color.rgb(62, 93, 124) : Color.rgb(190, 213, 235)));
        navIndicator.setElevation(0);
        nav.addView(navIndicator, new FrameLayout.LayoutParams(0, 0));

        LinearLayout items = horizontal();
        String[] labels = {"状态", "放行", "设置"};
        int[] icons = {R.drawable.ic_tab_status, R.drawable.ic_tab_allow, R.drawable.ic_tab_settings};
        for (int i = 0; i < labels.length; i++) {
            final int page = i;
            LinearLayout tab = vertical();
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(0, dp(7), 0, dp(6));
            tab.setClickable(true);
            tab.setFocusable(true);

            ImageView icon = new ImageView(this);
            icon.setImageResource(icons[i]);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            tab.addView(icon, new LinearLayout.LayoutParams(dp(23), dp(23)));
            tabIcons[i] = icon;

            TextView label = text(labels[i], 12, colorSubtext, false);
            label.setGravity(Gravity.CENTER);
            tab.addView(label, margins(0, 3, 0, 0));
            tabs[i] = label;

            tab.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showPage(page);
                }
            });
            items.addView(tab, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        nav.addView(items, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        nav.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                positionNavIndicator(false);
            }
        });
        return nav;
    }

    private void showPage(int index) {
        if (index < 0 || index >= pages.length) {
            return;
        }
        boolean changed = currentPage != index;
        currentPage = index;
        int selectedColor = night ? Color.rgb(126, 181, 235) : PRIMARY;
        for (int i = 0; i < pages.length; i++) {
            boolean selected = i == index;
            pages[i].setVisibility(selected ? View.VISIBLE : View.GONE);
            tabs[i].setTextColor(selected ? selectedColor : colorSubtext);
            tabs[i].setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            if (tabIcons[i] != null) {
                tabIcons[i].setColorFilter(selected ? selectedColor : colorSubtext);
            }
        }
        positionNavIndicator(changed);
    }

    private void positionNavIndicator(boolean animate) {
        if (navBar == null || navIndicator == null || currentPage < 0) {
            return;
        }
        int innerWidth = navBar.getWidth() - navBar.getPaddingLeft() - navBar.getPaddingRight();
        int innerHeight = navBar.getHeight() - navBar.getPaddingTop() - navBar.getPaddingBottom();
        if (innerWidth <= 0 || innerHeight <= 0) {
            navBar.post(new Runnable() {
                @Override
                public void run() {
                    positionNavIndicator(false);
                }
            });
            return;
        }
        int slot = innerWidth / pages.length;
        int pillWidth = Math.max(dp(1), slot - dp(4));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) navIndicator.getLayoutParams();
        if (lp.width != pillWidth || lp.height != innerHeight) {
            lp.width = pillWidth;
            lp.height = innerHeight;
            navIndicator.setLayoutParams(lp);
        }
        int targetOffset = currentPage * slot + dp(2);
        if (animate && navIndicator.isLaidOut()) {
            navIndicator.animate()
                    .translationX(targetOffset)
                    .setDuration(260L)
                    .setInterpolator(new DecelerateInterpolator(1.5f))
                    .start();
        } else {
            navIndicator.animate().cancel();
            navIndicator.setTranslationX(targetOffset);
        }
    }

    // -------------------------------------------------------------- status data

    private void updateStatus(String report) {
        latestReport = report;
        if (!rawShowsDiagnostic && !diagnosticViewPending && rawStatusView != null) {
            rawStatusView.setText(report);
        }

        String probe = lineAfter(report, "最近探测");
        String connection = lineAfter(report, "长连接：");
        String defaultNetwork = lineAfter(report, "默认网络：");
        String gcmEndpoint = lineAfter(report, "GCM 端点：");
        String pg = lineAfter(report, "荣耀 PG：");
        String power = lineAfter(report, "电源：");
        String wake = lineAfter(report, "定时唤醒：");
        String probeDetail = lineAfter(report, "端口 ");
        String gmsLinkCount = match(connection, "GMS 持有\\s+(\\d+)");
        int gmsLinks = 0;
        if (gmsLinkCount.length() > 0) {
            try {
                gmsLinks = Integer.parseInt(gmsLinkCount);
            } catch (NumberFormatException ignored) {
            }
        }
        boolean linkPresent = gmsLinks > 0;
        boolean tlsBlocked = probe.contains("TLS 阻断") || probe.contains("TLS 不通");
        boolean probeOk = probe.contains("成功") && !tlsBlocked;
        boolean probeFailed = probe.contains("失败") && !tlsBlocked;
        boolean probeNotReady = probe.contains("未就绪");
        if (linkPresent && probeNotReady) {
            // 网络还没验证通过时探测会主动跳过，不能算 FCM 异常。
            heroTitle.setText("连接在线，网络待就绪");
            heroTitle.setTextColor(Color.WHITE);
            setHeroTone(PRIMARY);
        } else if (linkPresent && tlsBlocked) {
            heroTitle.setText("连接在线，TLS 探测被阻断");
            heroTitle.setTextColor(Color.WHITE);
            setHeroTone(WARN);
        } else if (linkPresent && probeFailed) {
            // 直连探测失败只说明 system_server 这条临时连接走不通；
            // /proc 里仍有 GMS 长连接时，不能据此判 FCM 断线。
            heroTitle.setText("连接在线，探测超时");
            heroTitle.setTextColor(Color.WHITE);
            setHeroTone(PRIMARY);
        } else if (linkPresent && probeOk) {
            heroTitle.setText("FCM 连接正常");
            heroTitle.setTextColor(Color.WHITE);
            setHeroTone(PRIMARY);
        } else if (linkPresent) {
            heroTitle.setText("FCM 连接在线");
            heroTitle.setTextColor(Color.WHITE);
            setHeroTone(PRIMARY);
        } else if (probeNotReady) {
            heroTitle.setText("网络未就绪");
            heroTitle.setTextColor(Color.WHITE);
            setHeroTone(WARN);
        } else if (tlsBlocked) {
            heroTitle.setText("TLS 通路被阻断");
            heroTitle.setTextColor(Color.WHITE);
            setHeroTone(DANGER);
        } else if (probeFailed) {
            heroTitle.setText(connection.contains("读不到")
                    ? "探测失败，连接未知" : "FCM 链路异常");
            heroTitle.setTextColor(Color.WHITE);
            setHeroTone(DANGER);
        } else if (probeOk) {
            if (gcmEndpoint.contains("不可达")) {
                heroTitle.setText("GCM 候选端点不可达");
            } else {
                heroTitle.setText("探测可达，连接未建立");
            }
            heroTitle.setTextColor(Color.WHITE);
            setHeroTone(WARN);
        } else {
            heroTitle.setText("模块已连接");
            heroTitle.setTextColor(Color.WHITE);
            setHeroTone(PRIMARY);
        }
        StringBuilder subtitle = new StringBuilder();
        if (connection.length() > 0) {
            subtitle.append(connection);
        }
        if (probe.length() > 0) {
            if (subtitle.length() > 0) {
                subtitle.append('\n');
            }
            subtitle.append(probe);
            if (probeDetail.length() > 0) {
                subtitle.append(" · ").append(probeDetail);
            }
        }
        if (linkPresent && probeFailed) {
            subtitle.append("\n长连接仍在，直连探测受限");
        }
        if (tlsBlocked) {
            subtitle.append("\nTCP 可达，但 TLS 握手被阻断（疑似中间盒/代理）");
        }
        if (!linkPresent && probeOk && gcmEndpoint.contains("不可达")) {
            subtitle.append("\n主探测 mtalk 可达，但 GCM 候选端点有不可达");
        }
        if (probeNotReady) {
            subtitle.append("\n默认网络未验证，本次探测已跳过");
        }
        heroSubtitle.setText(subtitle.length() > 0 ? subtitle.toString() : "状态已更新");

        statValues[0].setText(hookSummary(report));
        statValues[0].setTextColor(SUCCESS);
        String apps = match(report, "放行包\\s+(\\d+)\\s+个");
        statValues[1].setText(apps.length() > 0 ? apps + " 个" : "--");
        String failures = numberAfter(report, "连续失败");
        statValues[2].setText(failures.length() > 0 ? failures + " 次" : "--");
        String toggles = numberAfter(report, "已切网");
        statValues[3].setText(toggles.length() > 0 ? toggles + " 次" : "--");

        linkWatchdog.setText(valueOrDefault(lineAfter(report, "看门狗："), "未知"));
        linkDefaultNetwork.setText(valueOrDefault(defaultNetwork, "未知"));
        linkConnection.setText(valueOrDefault(connection, "未知"));
        linkGcmEndpoint.setText(valueOrDefault(gcmEndpoint, "未探测"));
        linkPg.setText(valueOrDefault(pg, "未知"));
        linkPower.setText(valueOrDefault(power, "未知"));
        linkWake.setText(valueOrDefault(wake, "未知"));
        linkProbe.setText(valueOrDefault(probe + (probeDetail.length() > 0
                ? " · " + probeDetail : ""), "尚未探测"));
        linkRecovery.setText(valueOrDefault(lineAfter(report, "自动恢复："), "暂无记录"));
        linkNetwork.setText(valueOrDefault(lineAfter(report, "网络切换事件"), "暂无记录"));
        linkProtected.setText(valueOrDefault(lineAfter(report, "GMS 核心 uid"), "未知"));
        updateRecentMessage();
        if (historyOpen) {
            rebuildHistoryList();
        }
    }

    private void showNoConnection() {
        diagnosticViewPending = false;
        rawShowsDiagnostic = false;
        heroTitle.setText("未连接系统框架");
        heroTitle.setTextColor(Color.WHITE);
        setHeroTone(DANGER);
        heroSubtitle.setText("请检查 LSPosed 是否启用、作用域是否只勾系统框架，并确认已经重启");
        String help = "没有收到系统框架的回包，请检查：\n\n"
                + "1. LSPosed 里本模块是否已启用；\n"
                + "2. 作用域是否勾了「系统框架」（只勾这个）；\n"
                + "3. 装完或改完作用域后是否重启过手机。\n\n"
                + "再看 LSPosed 日志搜 HonorFcmFix：\n"
                + "· 有 system_server: android … → 模块已注入；\n"
                + "· 有 config receiver registered → 广播注册成功；\n"
                + "· 都没有 → 作用域未生效。";
        rawStatusView.setText(help);
        rawStatusView.setVisibility(View.GONE);
        if (rawToggle != null) {
            rawToggle.setText("查看");
        }
    }

    private String hookSummary(String report) {
        int start = report.indexOf("\nHook\n");
        int end = report.indexOf("\n计数\n");
        if (start < 0 || end <= start) {
            return "--";
        }
        String[] lines = report.substring(start + 6, end).split("\n");
        int total = 0;
        int ok = 0;
        for (String line : lines) {
            String s = line.trim();
            if (!s.contains(":")) {
                continue;
            }
            total++;
            if (s.endsWith(": OK")) {
                ok++;
            }
        }
        return total == 0 ? "--" : ok + "/" + total + (ok == total ? " 正常" : " 需检查");
    }

    private static String lineAfter(String report, String prefix) {
        for (String line : report.split("\n")) {
            String s = line.trim();
            if (s.startsWith(prefix)) {
                return s.substring(prefix.length()).trim();
            }
        }
        return "";
    }

    private static String numberAfter(String report, String prefix) {
        String value = lineAfter(report, prefix);
        Matcher m = Pattern.compile("^(\\d+)").matcher(value);
        return m.find() ? m.group(1) : "";
    }

    private static String match(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : "";
    }

    private static String valueOrDefault(String value, String fallback) {
        return value == null || value.trim().length() == 0 ? fallback : value;
    }

    // -------------------------------------------------------------- app list

    private void persistAndSend() {
        AppConfig.save(this, allow, auto, flags);
        AppConfig.send(this);
        refreshCount();
    }

    private void refreshCount() {
        if (countView == null) {
            return;
        }
        countView.setText(appLabels.isEmpty() ? "正在扫描应用…"
                : appLabels.size() + " 个含 FCM 的应用 · 手动选择 " + allow.size() + " 个");
        filterAll.setText("全部 " + appLabels.size());
        filterSelected.setText("已选择 " + allow.size());
        styleFilter(filterAll, !showSelectedOnly);
        styleFilter(filterSelected, showSelectedOnly);
    }

    private void loadAppsAsync() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                Context ctx = MainActivity.this;
                Set<String> pkgs = FcmScan.packages(ctx);
                final List<String> sorted = new ArrayList<>(pkgs);
                final Map<String, String> labels = new LinkedHashMap<>();
                final Map<String, Drawable> icons = new LinkedHashMap<>();
                PackageManager pm = ctx.getPackageManager();
                Collections.sort(sorted);
                for (String p : sorted) {
                    String label = p;
                    try {
                        ApplicationInfo ai = pm.getApplicationInfo(p, 0);
                        CharSequence cs = pm.getApplicationLabel(ai);
                        if (cs != null && cs.length() > 0) {
                            label = cs.toString();
                        }
                        Drawable icon = pm.getApplicationIcon(ai);
                        if (icon != null) {
                            icons.put(p, icon);
                        }
                    } catch (Throwable ignored) {
                    }
                    labels.put(p, label);
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        appLabels.clear();
                        appLabels.putAll(labels);
                        appIcons.clear();
                        appIcons.putAll(icons);
                        rebuildAppList();
                        refreshCount();
                    }
                });
            }
        }, "fcm-scan").start();
    }

    private void rebuildAppList() {
        if (listView == null) {
            return;
        }
        listView.removeAllViews();
        appBoxes.clear();
        int visible = 0;
        for (final Map.Entry<String, String> e : appLabels.entrySet()) {
            final String pkg = e.getKey();
            final String label = e.getValue();
            if (showSelectedOnly && !allow.contains(pkg)) {
                continue;
            }
            if (searchQuery.length() > 0
                    && !label.toLowerCase(Locale.ROOT).contains(searchQuery)
                    && !pkg.toLowerCase(Locale.ROOT).contains(searchQuery)) {
                continue;
            }
            if (visible > 0) {
                listView.addView(insetDivider(50, 0, 0, 0));
            }
            visible++;

            LinearLayout row = horizontal();
            row.setPadding(dp(10), dp(10), dp(6), dp(10));

            FrameLayout iconBox = new FrameLayout(this);
            Drawable icon = appIcons.get(pkg);
            boolean iconAdded = false;
            if (icon != null) {
                try {
                    ImageView image = new ImageView(this);
                    image.setImageDrawable(icon);
                    image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    iconBox.addView(image, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    iconAdded = true;
                } catch (Throwable ignored) {
                    iconBox.removeAllViews();
                }
            }
            if (!iconAdded) {
                TextView avatar = text(firstLetter(label), 17, PRIMARY, true);
                avatar.setGravity(Gravity.CENTER);
                GradientDrawable circle = new GradientDrawable();
                circle.setShape(GradientDrawable.OVAL);
                circle.setColor(colorSoft);
                avatar.setBackground(circle);
                iconBox.addView(avatar, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            row.addView(iconBox, new LinearLayout.LayoutParams(dp(42), dp(42)));

            LinearLayout labels = vertical();
            labels.setPadding(dp(14), 0, dp(8), 0);
            TextView name = text(label, 15, colorText, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            labels.addView(name);
            TextView packageView = text(pkg, 11, colorSubtext, false);
            packageView.setSingleLine(true);
            packageView.setEllipsize(TextUtils.TruncateAt.END);
            labels.addView(packageView, margins(0, 2, 0, 0));
            row.addView(labels, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            final CheckBox cb = new CheckBox(this);
            cb.setButtonTintList(new ColorStateList(
                    new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                    new int[]{PRIMARY, colorSubtext}));
            cb.setPadding(0, 0, 0, 0);
            cb.setChecked(allow.contains(pkg));
            cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                    if (isChecked) {
                        allow.add(pkg);
                    } else {
                        allow.remove(pkg);
                    }
                    persistAndSend();
                    if (showSelectedOnly) {
                        rebuildAppList();
                    }
                }
            });
            row.addView(cb, new LinearLayout.LayoutParams(dp(48), dp(48)));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    cb.setChecked(!cb.isChecked());
                }
            });
            row.setBackgroundColor(Color.TRANSPARENT);
            appBoxes.put(pkg, cb);
            listView.addView(row, margins(0, 0, 0, 0));
        }
        if (visible == 0) {
            String message = appLabels.isEmpty() ? "正在扫描含 FCM 的应用…"
                    : (showSelectedOnly ? "还没有手动选择应用" : "没有匹配的应用");
            TextView tv = text(message, 13, colorSubtext, false);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(24), 0, dp(24));
            listView.addView(tv, margins(0, 0, 0, 0));
        }
    }

    private static String firstLetter(String label) {
        if (label == null || label.length() == 0) {
            return "?";
        }
        return label.substring(0, 1).toUpperCase(Locale.ROOT);
    }

    // -------------------------------------------------------------- export

    private void toggleDiagnosticReport() {
        if (rawStatusView == null || rawToggle == null) {
            return;
        }
        if (exportInProgress) {
            Toast.makeText(this, "正在导出诊断日志，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        if (diagnosticViewPending) {
            diagnosticViewPending = false;
            rawStatusView.setVisibility(View.GONE);
            rawToggle.setText("查看");
            return;
        }
        if (rawShowsDiagnostic) {
            rawShowsDiagnostic = false;
            rawStatusView.setVisibility(View.GONE);
            rawStatusView.setText(latestReport);
            rawToggle.setText("查看");
            return;
        }
        diagnosticViewPending = true;
        final int requestId = ++diagnosticRequestId;
        rawStatusView.setText("正在获取完整诊断…");
        rawStatusView.setVisibility(View.VISIBLE);
        rawToggle.setText("加载中");
        AppConfig.requestDiagnostic(this);
        rawToggle.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (diagnosticViewPending && diagnosticRequestId == requestId) {
                    diagnosticViewPending = false;
                    rawStatusView.setText("未收到完整诊断，请先确认模块已连接系统框架。");
                    rawToggle.setText("重试");
                }
            }
        }, 15_000L);
    }

    private void startExport() {
        if (exportInProgress) {
            Toast.makeText(this, "正在收集诊断日志，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        if (diagnosticViewPending) {
            Toast.makeText(this, "正在获取完整诊断，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        exportInProgress = true;
        final int requestId = ++exportRequestId;
        Toast.makeText(this, "正在收集诊断日志…", Toast.LENGTH_SHORT).show();
        AppConfig.requestDiagnostic(this);
        heroTitle.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (exportInProgress && exportRequestId == requestId) {
                    exportInProgress = false;
                    Toast.makeText(MainActivity.this,
                            "未收到完整诊断，请先确认模块已连接系统框架", Toast.LENGTH_LONG).show();
                }
            }
        }, 15_000L);
    }

    /**
     * 网络层取证：GCM Diagnostics 里 err:3 每次都在 10ms 内失败，
     * 说明不是“被墙超时”，而是本地直接被拒。这里把 GMS uid 的 iptables 规则和
     * Doze 状态一起带出来，判断是不是有按 uid 的 REJECT/DROP。
     */
    private String collectNetForensics() {
        StringBuilder sb = new StringBuilder();
        sb.append("===== 网络层取证 =====\n");
        int uid = -1;
        try {
            uid = getPackageManager().getPackageUid("com.google.android.gms", 0);
        } catch (Throwable ignored) {
        }
        sb.append("GMS uid：").append(uid).append('\n');
        try {
            android.os.PowerManager pm =
                    (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
            boolean idle = pm != null && pm.isDeviceIdleMode();
            sb.append("Doze：").append(idle ? "设备处于 Doze 空闲" : "非 Doze 空闲").append('\n');
        } catch (Throwable t) {
            sb.append("Doze：读取失败（").append(t.getClass().getSimpleName()).append("）\n");
        }
        if (uid <= 0) {
            sb.append("GMS uid 读不到，跳过规则扫描\n");
            return sb.toString();
        }
        List<String> lines = runAsRoot(
                "iptables -S 2>/dev/null; echo '--- ip6 ---'; ip6tables -S 2>/dev/null", 10);
        if (lines.isEmpty()) {
            sb.append("规则读取失败：su 不可用或被 SELinux 拦下\n");
            return sb.toString();
        }
        int total = 0;
        int matched = 0;
        int reject = 0;
        ArrayList<String> hits = new ArrayList<>();
        String uidToken = String.valueOf(uid);
        for (String line : lines) {
            String l = line.trim();
            if (l.length() == 0) {
                continue;
            }
            total++;
            if (l.contains("REJECT")) {
                reject++;
            }
            boolean owner = l.contains("--uid-owner " + uidToken)
                    || l.contains("--uid-owner=" + uidToken)
                    || l.contains(" owner uid " + uidToken)
                    || l.contains("uid " + uidToken + " ");
            if (owner) {
                matched++;
                if (hits.size() < 8) {
                    hits.add(l);
                }
            }
        }
        sb.append("iptables：共 ").append(total).append(" 行，REJECT 规则 ")
                .append(reject).append(" 条，命中 GMS uid 的规则 ").append(matched).append(" 条\n");
        if (hits.isEmpty()) {
            sb.append("未发现按 uid 限制 GMS 的 iptables 规则\n");
        } else {
            for (String h : hits) {
                sb.append("  ").append(h).append('\n');
            }
        }
        return sb.toString();
    }

    private String buildDiagnostic(String report) {
        String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        return "FCMFix 荣耀 诊断日志\n"
                + "生成时间：" + time + "\n"
                + "模块版本：" + BuildInfo.VERSION_NAME + "（versionCode " + BuildInfo.VERSION_CODE + "）\n"
                + "设备：" + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "系统：Android " + Build.VERSION.RELEASE + " / SDK " + Build.VERSION.SDK_INT + "\n"
                + "MagicOS：" + magicVersion() + "\n"
                + "酷安：白水加糖注汽\n"
                + "说明：仅包含模块状态、计数与最近日志，不包含账号或通知正文。\n"
                + "----------------------------------------\n\n"
                + report;
    }

    private void openSystemFcmDiagnostics() {
        String[][] targets = new String[][]{
                {"com.google.android.gms", "com.google.android.gms.gcm.GcmDiagnostics"},
                {"com.google.android.gms", "com.google.android.gms.gcm.GTalkServiceDiagnostics"}
        };
        for (String[] target : targets) {
            try {
                Intent intent = new Intent();
                intent.setComponent(new ComponentName(target[0], target[1]));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
                return;
            } catch (Throwable ignored) {
            }
        }
        Toast.makeText(this, "未找到 FCM Diagnostics，请确认 Google Play 服务已启用",
                Toast.LENGTH_LONG).show();
    }

    private void exportSystemFcmLog() {
        if (fcmLogExporting) {
            Toast.makeText(this, "正在读取 FCM 系统日志，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        if (exportInProgress) {
            Toast.makeText(this, "正在收集诊断日志，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        fcmLogExporting = true;
        Toast.makeText(this, "正在读取 FCM 系统日志…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final int[] stats = new int[2];
                final String log = readSystemFcmLog(stats);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        fcmLogExporting = false;
                        if (TextUtils.isEmpty(log)) {
                            Toast.makeText(MainActivity.this,
                                    "未读取到 FCM/GCM 日志，请确认 root 授权和 Google Play 服务已运行",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        pendingExportText = buildFcmLogExport(log, stats[0], stats[1]);
                        pendingExportName = "honor-fcmfix-fcm-"
                                + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                                .format(new Date()) + ".txt";
                        pendingExportSuccess = "FCM 系统日志已导出";
                        openExportDocument();
                    }
                });
            }
        }, "honor-fcmfix-fcm-log").start();
    }

    private String readSystemFcmLog(int[] stats) {
        int gmsUid = -1;
        try {
            gmsUid = getPackageManager().getPackageUid("com.google.android.gms", 0);
        } catch (Throwable ignored) {
        }
        ArrayList<String> out = new ArrayList<>();
        int total = 0;

        // ① GMS 自己的日志：按 uid 取整个 buffer，不受 -t 行数限制，
        //    也不会被模块自己的 UI 日志挤掉（test7 那次 193 行几乎全是模块噪声）。
        if (gmsUid > 0) {
            List<String> lines = runAsRoot(
                    "logcat -d -b all -v threadtime -t 20000 --uid=" + gmsUid, 25);
            ArrayList<String> kept = new ArrayList<>();
            for (String line : lines) {
                if (isLogcatError(line)) {
                    continue;
                }
                total++;
                if (isLogNoise(line)) {
                    continue;
                }
                kept.add(line);
                if (kept.size() >= 3000) {
                    break;
                }
            }
            if (!kept.isEmpty()) {
                out.add("===== Google Play 服务（uid " + gmsUid + "）=====");
                out.addAll(kept);
            }
        }

        // ② 冻结 / PG 相关 tag：判断“GMS 到底有没有被冻”的直接证据。
        List<String> freeze = runAsRoot(
                "logcat -d -b all -v threadtime -t 20000 -s HnFreezerController:V PG_ash:V "
                        + "PGManagerService:V ActivityManager:W", 25);
        ArrayList<String> keptFreeze = new ArrayList<>();
        for (String line : freeze) {
            if (isLogcatError(line)) {
                continue;
            }
            total++;
            if (isLogNoise(line) || !isFcmLogLine(line)) {
                continue;
            }
            keptFreeze.add(line);
            if (keptFreeze.size() >= 1500) {
                break;
            }
        }
        if (!keptFreeze.isEmpty()) {
            out.add("");
            out.add("===== 冻结 / PG / AMS =====");
            out.addAll(keptFreeze);
        }

        // ③ 兜底：前两条都没结果时再退回关键字筛选。
        if (out.isEmpty()) {
            List<String> all = runAsRoot("logcat -d -b all -v threadtime -t 20000", 25);
            ArrayList<String> kept = new ArrayList<>();
            for (String line : all) {
                total++;
                if (isFcmLogLine(line)) {
                    kept.add(line);
                    if (kept.size() >= 2000) {
                        break;
                    }
                }
            }
            out.addAll(kept);
        }

        stats[0] = total;
        stats[1] = out.size();
        if (out.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String line : out) {
            sb.append(line).append('\n');
        }
        return sb.toString().trim();
    }

    /** 以 root 跑一条 logcat 命令，返回它吐出来的所有行。 */
    private List<String> runAsRoot(String cmd, int timeoutSec) {
        final List<String> lines = Collections.synchronizedList(new ArrayList<String>());
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder("su", "-c", cmd);
            builder.redirectErrorStream(true);
            process = builder.start();
            final Process running = process;
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader in = new BufferedReader(new InputStreamReader(
                            running.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = in.readLine()) != null) {
                            lines.add(line);
                            if (lines.size() >= 40000) {
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "honor-fcmfix-logcat");
            reader.start();
            if (!process.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                process.destroy();
            }
            reader.join(2000);
        } catch (Throwable ignored) {
            return new ArrayList<>();
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
        synchronized (lines) {
            return new ArrayList<>(lines);
        }
    }

    /** logcat 自己的报错行，以及模块/系统的纯噪声行。 */
    private boolean isLogNoise(String line) {
        if (line == null || line.length() == 0) {
            return true;
        }
        if (line.startsWith("---------")) {
            return true;
        }
        return line.contains("SubscriptionManager: recomputing cache_key")
                || line.contains("NearbyMediums:")
                || line.contains("FraudProtectUtils")
                || line.contains("ComponentChangedIO")
                || line.contains(" wm_on_")
                || line.contains("viewroot_draw_event")
                || line.contains("input_focus: ViewRootImpl")
                || line.contains("PG_ash  : view add")
                || line.contains("PG_ash  : view remove")
                || line.contains("PG_ash  : input=");
    }

    private boolean isLogcatError(String line) {
        if (line == null) {
            return true;
        }
        String lower = line.toLowerCase(Locale.US);
        return lower.startsWith("logcat: ")
                || lower.contains("unrecognized option")
                || lower.contains("unknown option")
                || lower.contains("usage: logcat")
                || lower.contains("permission denied");
    }

    private boolean isFcmLogLine(String line) {
        if (line == null || line.length() == 0) {
            return false;
        }
        String lower = line.toLowerCase(Locale.US);
        // 模块自己的包名/进程名里就带 "fcm"，不排掉的话导出会被自己的 UI 日志淹掉。
        if (lower.contains("com.honorfcm.fix") || lower.contains("honorfcm")) {
            return false;
        }
        return lower.contains("fcm")
                || lower.contains("gcm")
                || lower.contains("mcsservice")
                || lower.contains("mcs")
                || lower.contains("mtalk")
                || lower.contains("c2dm")
                || lower.contains("com.google.android.gms")
                || lower.contains("firebase")
                || lower.contains("hnfreezer")
                || lower.contains("pg_ash")
                || lower.contains("pgmanager")
                || lower.contains("setprocessfrozen");
    }

    private String buildFcmLogExport(String log, int total, int matched) {
        return "FCMFix 荣耀 FCM 系统日志\n"
                + "生成时间：" + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date()) + "\n"
                + "模块版本：" + BuildInfo.VERSION_NAME
                + "（versionCode " + BuildInfo.VERSION_CODE + "）\n"
                + "设备：" + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "系统：Android " + Build.VERSION.RELEASE
                + " / SDK " + Build.VERSION.SDK_INT + "\n"
                + "MagicOS：" + magicVersion() + "\n"
                + "来源：① GMS uid 全量日志 ② HnFreezerController/PG_ash/PGManagerService/AMS 标签 ③ 兜底关键字筛选\n"
                + "扫描：" + total + " 行，输出：" + matched + " 行\n"
                + "说明：这是系统 logcat 中与 FCM/GCM/冻结相关的原始行，"
                + "不是 *#*#426#*#* 页面 EVENTS/STATUS 的原样导出。\n"
                + "----------------------------------------\n"
                + log + "\n";
    }

    private void openExportDocument() {
        try {
            String name = pendingExportName;
            if (TextUtils.isEmpty(name)) {
                name = "honor-fcmfix-log-"
                        + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                        .format(new Date()) + ".txt";
            }
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("text/plain");
            intent.putExtra(Intent.EXTRA_TITLE, name);
            startActivityForResult(intent, REQ_EXPORT);
        } catch (Throwable t) {
            pendingExportText = null;
            pendingExportName = null;
            pendingExportSuccess = null;
            Toast.makeText(this, "无法打开导出位置：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_EXPORT) {
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            pendingExportText = null;
            pendingExportName = null;
            pendingExportSuccess = null;
            return;
        }
        Uri uri = data.getData();
        try {
            OutputStream out = getContentResolver().openOutputStream(uri, "w");
            if (out == null) {
                throw new IllegalStateException("目标位置不可写");
            }
            try {
                out.write(pendingExportText.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } finally {
                out.close();
            }
            Toast.makeText(this, TextUtils.isEmpty(pendingExportSuccess)
                    ? "日志已导出" : pendingExportSuccess, Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "导出失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        } finally {
            pendingExportText = null;
            pendingExportName = null;
            pendingExportSuccess = null;
        }
    }

    // -------------------------------------------------------------- widgets

    private LinearLayout sectionCard(LinearLayout root, String title) {
        LinearLayout card = card(colorCard, 18);
        card.addView(text(title, 14, colorText, true), margins(0, 0, 0, 12));
        return card;
    }

    private void sectionTitle(LinearLayout root, String title) {
        root.addView(text(title, 14, colorText, true), margins(0, 18, 0, 8));
    }

    private LinearLayout statCard(int index, String title) {
        LinearLayout card = card(colorCard, 16);
        card.addView(text(title, 11, colorSubtext, false));
        statValues[index] = text("--", 21, colorText, true);
        card.addView(statValues[index], margins(0, 4, 0, 0));
        return card;
    }

    private TextView detailRow(LinearLayout parent, String label) {
        if (parent.getChildCount() > 0) {
            parent.addView(insetDivider(0, 10, 0, 10));
        }
        LinearLayout row = horizontal();
        TextView key = text(label, 12, colorSubtext, false);
        row.addView(key, new LinearLayout.LayoutParams(dp(82),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView value = text("--", 12, colorText, false);
        value.setGravity(Gravity.END);
        row.addView(value, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
        return value;
    }

    private void addSwitchRow(LinearLayout parent, String title, String subtitle,
                              final int bit, final String userKey) {
        if (parent.getChildCount() > 0) {
            parent.addView(divider());
        }
        LinearLayout row = horizontal();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));
        LinearLayout labels = vertical();
        labels.addView(text(title, 14, colorText, true));
        TextView sub = text(subtitle, 11, bit == Conf.F_WATCH_FIX || bit == Conf.F_FREEZE
                ? (night ? Color.rgb(255, 183, 77) : Color.rgb(154, 98, 0)) : colorSubtext, false);
        labels.addView(sub, margins(0, 3, 0, 0));
        row.addView(labels, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        tintSwitch(sw);
        sw.setChecked(Conf.on(flags, bit));
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (isChecked) {
                    flags |= bit;
                } else {
                    flags &= ~bit;
                }
                if (userKey != null) {
                    AppConfig.markUserSet(MainActivity.this, userKey);
                }
                persistAndSend();
            }
        });
        row.addView(sw);
        parent.addView(row);
    }

    private void tintSwitch(Switch sw) {
        sw.setThumbTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{PRIMARY, night ? Color.rgb(138, 150, 163) : Color.WHITE}));
        sw.setTrackTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{night ? Color.rgb(59, 99, 137) : Color.rgb(155, 185, 214),
                        night ? Color.rgb(58, 70, 82) : Color.rgb(212, 218, 225)}));
    }

    private TextView filterButton(String label, boolean selected) {
        TextView tv = text(label, 13, selected ? PRIMARY : colorSubtext, selected);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(10), dp(10), dp(10));
        tv.setBackground(round(selected ? colorSoft : colorInput, 16));
        return tv;
    }

    private void styleFilter(TextView view, boolean selected) {
        view.setTextColor(selected ? PRIMARY : colorSubtext);
        view.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        view.setBackground(round(selected ? colorSoft : colorInput, 16));
    }

    /** 顶部卡片随链路状态换底色：正常蓝、可疑琥珀、确认断链深红。 */
    private void setHeroTone(int color) {
        if (heroCard == null || heroTone == color) {
            return;
        }
        heroTone = color;
        heroCard.setBackground(round(color, 20));
    }

    private LinearLayout card(int color, int radiusDp) {
        LinearLayout card = vertical();
        card.setBackground(round(color, radiusDp));
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setElevation(dp(1));
        return card;
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout horizontal() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private TextView text(String value, float sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        return tv;
    }

    private Button button(String label, int background, int foreground, int stroke) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(13);
        button.setTextColor(foreground);
        button.setAllCaps(false);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(12), dp(10), dp(12), dp(10));
        button.setBackground(roundStroke(background, 14, stroke));
        button.setBackgroundTintList(null);
        button.setElevation(0);
        button.setStateListAnimator(null);
        return button;
    }

    private TextView pillButton(String label, boolean filled) {
        TextView pill = text(label, 12,
                filled ? Color.WHITE : (night ? Color.rgb(126, 181, 235) : PRIMARY), true);
        pill.setGravity(Gravity.CENTER);
        pill.setMinWidth(dp(64));
        pill.setMinHeight(dp(36));
        pill.setPadding(dp(16), 0, dp(16), 0);
        pill.setBackground(round(filled ? PRIMARY : colorSoft, 18));
        pill.setClickable(true);
        pill.setFocusable(true);
        pill.setElevation(0);
        pill.setStateListAnimator(null);
        return pill;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(colorDivider);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        return v;
    }

    private View insetDivider(int left, int top, int right, int bottom) {
        View v = divider();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        v.setLayoutParams(lp);
        return v;
    }

    private GradientDrawable round(int color, float radiusDp) {
        return roundStroke(color, radiusDp, 0);
    }

    private GradientDrawable roundStroke(int color, float radiusDp, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) {
            d.setStroke(dp(1), strokeColor);
        }
        return d;
    }

    private LinearLayout.LayoutParams margins(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return lp;
    }

    private LinearLayout.LayoutParams weight(float weight, int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return lp;
    }

    private int dp(float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics());
    }

    private String magicVersion() {
        String v = getProp("ro.build.version.magic");
        if (TextUtils.isEmpty(v)) {
            v = getProp("ro.build.display.id");
        }
        return TextUtils.isEmpty(v) ? "?" : v;
    }

    private String getProp(String key) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Object v = c.getMethod("get", String.class).invoke(null, key);
            return v instanceof String ? (String) v : "";
        } catch (Throwable t) {
            return "";
        }
    }
}
