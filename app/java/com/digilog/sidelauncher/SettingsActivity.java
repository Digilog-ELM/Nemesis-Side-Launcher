package com.digilog.sidelauncher;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.digilog.sidelauncher.ipc.SideWidgetProtocol;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Head-unit configuration, live preview, and diagnostic screen for SideLauncher.
 * Positioned on the left side (0..1240px) so the user can toggle and inspect the live
 * 640x720 right-hand overlay side-by-side in real time.
 */
public final class SettingsActivity extends Activity {
    private static final String SIGNATURE_TEXT = "Digilog-ELM";

    private WidgetPrefs prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();

    private TextView txtTitle;
    private TextView txtSub;
    private TextView lblLang;
    private TextView lblAccent;
    private TextView lblTune;
    private TextView lblDiag;
    private TextView txtRightHint;
    private Button btnPreview;
    private Button btnAutoShow;
    private Button btnDisplayMode;
    private Button btnLangAuto;
    private Button btnLangKo;
    private Button btnLangEn;
    private Button btnDriveAccent;
    private Button btnLayer;
    private Button btnWidth;
    private Button btnClose;
    private final Button[] accentButtons = new Button[WidgetPrefs.ACCENT_COLORS.length];
    private TextView txtDiag;
    private boolean resumed = false;
    private DaemonClient.Reply lastDiagReply;
    private DaemonClient.Reply lastRpmReply;

    private final Runnable diagPoller = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            ioPool.execute(new Runnable() {
                @Override
                public void run() {
                    final DaemonClient.Reply reply = DaemonClient.fetchStatus();
                    final DaemonClient.Reply rpmReply = reply.ok ? DaemonClient.fetchDiagRpm() : null;
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!resumed) return;
                            lastDiagReply = reply;
                            lastRpmReply = rpmReply;
                            updateDiagnostics(reply, rpmReply);
                            refreshButtonLabels();
                            mainHandler.postDelayed(diagPoller, 600L);
                        }
                    });
                }
            });
        }
    };

    private String resolveVersionName() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (pi != null && pi.versionName != null && !pi.versionName.isEmpty()) {
                return pi.versionName;
            }
        } catch (Throwable ignored) {
        }
        return "0.9.5.1";
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new WidgetPrefs(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(0xFF0A0D11);

        // Left column (1240px max) keeps right 640px clear for live overlay preview
        ScrollView scroll = new ScrollView(this);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(44, 30, 44, 30);

        // Title row: left = dynamic version title, right = permanent "Digilog-ELM" signature
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        txtTitle = new TextView(this);
        txtTitle.setTextColor(0xFFF2F5F8);
        txtTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, 32f);
        txtTitle.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleRow.addView(txtTitle, titleLp);

        TextView signature = new TextView(this);
        signature.setText(SIGNATURE_TEXT);
        signature.setTextColor(0xFF9FB4C9);
        signature.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19f);
        signature.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        signature.setPadding(16, 7, 16, 7);
        GradientDrawable sigBg = new GradientDrawable();
        sigBg.setColor(0xFF141C24);
        sigBg.setCornerRadius(16f);
        sigBg.setStroke(1, 0xFF2B3847);
        signature.setBackground(sigBg);
        titleRow.addView(signature, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        left.addView(titleRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        txtSub = new TextView(this);
        txtSub.setTextColor(0xFF8A96A3);
        txtSub.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19f);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = 8;
        subLp.bottomMargin = 20;
        left.addView(txtSub, subLp);

        // Row 1: Preview & Auto-show
        LinearLayout row1 = makeRow();
        btnPreview = makeActionButton("", 0xFF2FD3C4, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean next = !SideWidgetService.isOverlayShowing();
                sendServiceAction(next ? SideWidgetProtocol.ACTION_PREVIEW_SHOW : SideWidgetProtocol.ACTION_PREVIEW_HIDE);
                mainHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        refreshButtonLabels();
                    }
                }, 150L);
            }
        });
        btnAutoShow = makeActionButton("", 0xFF5B8CFF, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.setAutoShow(!prefs.isAutoShow());
                sendServiceAction(SideWidgetProtocol.ACTION_APPLY_CONFIG);
                refreshButtonLabels();
            }
        });
        addWeighted(row1, btnPreview, 1f, 0, 12);
        addWeighted(row1, btnAutoShow, 1f, 12, 0);
        left.addView(row1);

        btnDisplayMode = makeActionButton("", 0xFF38BDF8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int next = (prefs.getDisplayMode() + 1) % 3;
                prefs.setDisplayMode(next);
                sendServiceAction(SideWidgetProtocol.ACTION_APPLY_CONFIG);
                refreshButtonLabels();
            }
        });
        LinearLayout.LayoutParams dispLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 64);
        dispLp.topMargin = 12;
        left.addView(btnDisplayMode, dispLp);

        // Section: Language (Auto OS / Korean / English)
        lblLang = makeSectionLabel("");
        left.addView(lblLang);
        LinearLayout langRow = makeRow();
        btnLangAuto = makeActionButton("", 0xFF38BDF8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectLanguageMode(WidgetPrefs.LANG_AUTO);
            }
        });
        btnLangKo = makeActionButton("한국어", 0xFF2FD3C4, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectLanguageMode(WidgetPrefs.LANG_KO);
            }
        });
        btnLangEn = makeActionButton("English", 0xFF5B8CFF, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectLanguageMode(WidgetPrefs.LANG_EN);
            }
        });
        addWeighted(langRow, btnLangAuto, 1f, 0, 8);
        addWeighted(langRow, btnLangKo, 1f, 8, 8);
        addWeighted(langRow, btnLangEn, 1f, 8, 0);
        left.addView(langRow);

        // Section: Accent color
        lblAccent = makeSectionLabel("");
        left.addView(lblAccent);
        LinearLayout colorRow = makeRow();
        for (int i = 0; i < WidgetPrefs.ACCENT_COLORS.length; i++) {
            final int idx = i;
            Button b = makeActionButton("", WidgetPrefs.ACCENT_COLORS[i], new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    prefs.setAccentIndex(idx);
                    prefs.setSyncDriveAccent(false);
                    sendServiceAction(SideWidgetProtocol.ACTION_APPLY_CONFIG);
                    refreshButtonLabels();
                }
            });
            accentButtons[i] = b;
            addWeighted(colorRow, b, 1f, i == 0 ? 0 : 8, 0);
        }
        left.addView(colorRow);

        btnDriveAccent = makeActionButton("", 0xFF34D399, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.setSyncDriveAccent(!prefs.isSyncDriveAccent());
                sendServiceAction(SideWidgetProtocol.ACTION_APPLY_CONFIG);
                refreshButtonLabels();
            }
        });
        LinearLayout.LayoutParams drvLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 64);
        drvLp.topMargin = 12;
        left.addView(btnDriveAccent, drvLp);

        // Section: Real-car window layer & width tuning
        lblTune = makeSectionLabel("");
        left.addView(lblTune);
        LinearLayout rowTune = makeRow();
        btnLayer = makeActionButton("", 0xFFFFA126, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.cycleWindowType();
                sendServiceAction(SideWidgetProtocol.ACTION_APPLY_CONFIG);
                refreshButtonLabels();
            }
        });
        btnWidth = makeActionButton("", 0xFFA57BFF, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.setWindowWidthPx(prefs.getWindowWidthPx() == 640 ? 560 : 640);
                sendServiceAction(SideWidgetProtocol.ACTION_APPLY_CONFIG);
                refreshButtonLabels();
            }
        });
        addWeighted(rowTune, btnLayer, 1f, 0, 12);
        addWeighted(rowTune, btnWidth, 1f, 12, 0);
        left.addView(rowTune);

        // Diagnostics panel
        lblDiag = makeSectionLabel("");
        left.addView(lblDiag);
        txtDiag = new TextView(this);
        txtDiag.setTextColor(0xFFC4CDD6);
        txtDiag.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19f);
        txtDiag.setPadding(20, 16, 20, 16);
        GradientDrawable diagBg = new GradientDrawable();
        diagBg.setColor(0xFF12171D);
        diagBg.setCornerRadius(14f);
        diagBg.setStroke(2, 0xFF1E252D);
        txtDiag.setBackground(diagBg);
        left.addView(txtDiag, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Close button
        btnClose = makeActionButton("", 0xFF6E7A87, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(260, 62);
        closeLp.topMargin = 18;
        left.addView(btnClose, closeLp);

        scroll.addView(left, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(1240, ViewGroup.LayoutParams.MATCH_PARENT));

        // Right placeholder guide area (640px)
        txtRightHint = new TextView(this);
        txtRightHint.setGravity(Gravity.CENTER);
        txtRightHint.setTextColor(0xFF4A5563);
        txtRightHint.setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f);
        txtRightHint.setBackgroundColor(0xFF0E1217);
        root.addView(txtRightHint, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
        applyLanguage();
        refreshButtonLabels();
    }

    private void selectLanguageMode(int mode) {
        prefs.setLanguageMode(mode);
        sendServiceAction(SideWidgetProtocol.ACTION_APPLY_CONFIG);
        applyLanguage();
        refreshButtonLabels();
        if (lastDiagReply != null) {
            updateDiagnostics(lastDiagReply, lastRpmReply);
        }
    }

    private void applyLanguage() {
        boolean ko = AppLang.isKorean(prefs);
        String ver = resolveVersionName();
        txtTitle.setText(ko ? ("사이드런처 설정 (v" + ver + ")") : ("SideLauncher Settings (v" + ver + ")"));
        txtSub.setText(ko
                ? "1p 탭: 속도·RPM · 스와이프: 4종 · 2p 탭: 배터리↔연료 · 3p 길게(정차): 숏컷편집 · 4p: 미디어/앨범아트"
                : "1p Tap: Speed/RPM · Swipe: 4 Styles · 2p Tap: Bat↔Fuel · 3p Hold(Park): Edit · 4p: Media");
        lblLang.setText(ko ? "언어 / Language (기본: OS 언어 자동 감지 · 한국어 외 영문)" : "Language / 언어 (Default: OS Auto · English for non-Korean)");
        lblAccent.setText(ko ? "강조 색상 (속도·RPM 게이지 · 4P 미디어 · 페이지 점)" : "Accent Color (Speed/RPM Gauge · 4P Media · Page Dots)");
        lblTune.setText(ko
                ? "실차 오버레이 튜닝 (기본: ALERT L17 = AA 마크 위 · 카메라 L20 / 순정 패널 L21 아래)"
                : "Overlay Tuning (Default: ALERT L17 = Above AA Mark · Below Camera L20 / Stock Split L21)");
        lblDiag.setText(ko ? "실시간 연결 및 차량 데이터 진단" : "Live Connection & Vehicle Telemetry Diagnostics");
        btnClose.setText(ko ? "설정 창 닫기" : "Close Settings");
        txtRightHint.setText(ko
                ? "오른쪽 분할화면 미리보기 영역\n(640 × 720)\n\n왼쪽의 [오버레이 미리보기] 버튼을\n누르면 이 자리에 위젯이 표시됩니다."
                : "Right Split-Screen Preview Area\n(640 × 720)\n\nPress [Show Overlay Preview] on the left\nto display the live widget here.");
        if (lastDiagReply == null) {
            txtDiag.setText(ko ? "루트 데몬 연결 확인 중..." : "Checking root daemon connection...");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        applyLanguage();
        refreshButtonLabels();
        mainHandler.removeCallbacks(diagPoller);
        mainHandler.post(diagPoller);
    }

    @Override
    protected void onPause() {
        resumed = false;
        mainHandler.removeCallbacks(diagPoller);
        // Never leave manual preview lingering when leaving SettingsActivity (prevents covering Home!)
        sendServiceAction(SideWidgetProtocol.ACTION_PREVIEW_HIDE);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ioPool.shutdownNow();
        super.onDestroy();
    }

    private void sendServiceAction(String action) {
        Intent i = new Intent(this, SideWidgetService.class);
        i.setAction(action);
        startService(i);
    }

    private void refreshButtonLabels() {
        boolean ko = AppLang.isKorean(prefs);
        boolean showing = SideWidgetService.isOverlayShowing();
        btnPreview.setText(ko
                ? (showing ? "오버레이 미리보기 끄기" : "오버레이 미리보기 켜기")
                : (showing ? "Hide Overlay Preview" : "Show Overlay Preview"));
        styleButton(btnPreview, showing ? 0xFF2FD3C4 : 0xFF2A333D, showing);

        boolean auto = prefs.isAutoShow();
        btnAutoShow.setText(ko
                ? ("자동 표시: " + (auto ? "켜짐" : "꺼짐"))
                : ("Auto Show: " + (auto ? "ON" : "OFF")));
        styleButton(btnAutoShow, auto ? 0xFF5B8CFF : 0xFF2A333D, auto);

        int dm = prefs.getDisplayMode();
        btnDisplayMode.setText((ko ? "표시 위치/조건: " : "Display Condition: ") + AppLang.displayModeLabel(dm, ko));
        styleButton(btnDisplayMode, 0xFF38BDF8, dm == WidgetPrefs.DISPLAY_MODE_AA_MARK_ONLY);

        int langMode = prefs.getLanguageMode();
        btnLangAuto.setText(ko ? "자동 (OS)" : "Auto (OS)");
        styleButton(btnLangAuto, 0xFF38BDF8, langMode == WidgetPrefs.LANG_AUTO);
        styleButton(btnLangKo, 0xFF2FD3C4, langMode == WidgetPrefs.LANG_KO);
        styleButton(btnLangEn, 0xFF5B8CFF, langMode == WidgetPrefs.LANG_EN);

        boolean sync = prefs.isSyncDriveAccent();
        btnDriveAccent.setText(ko
                ? ("주행모드별 강조색 자동 연동 (SMART/SPORT/ECO): " + (sync ? "켜짐" : "꺼짐"))
                : ("Auto Accent by Drive Mode (SMART/SPORT/ECO): " + (sync ? "ON" : "OFF")));
        styleButton(btnDriveAccent, sync ? 0xFF34D399 : 0xFF2A333D, sync);

        int sel = prefs.getAccentIndex();
        for (int i = 0; i < accentButtons.length; i++) {
            accentButtons[i].setText(AppLang.accentName(i, ko));
            boolean active = (!sync && i == sel);
            styleButton(accentButtons[i], WidgetPrefs.ACCENT_COLORS[i], active);
        }

        btnLayer.setText((ko ? "창 레이어: " : "Window Layer: ") + AppLang.windowTypeLabel(prefs.getWindowType(), ko));
        styleButton(btnLayer, 0xFFFFA126, false);

        int w = prefs.getWindowWidthPx();
        btnWidth.setText(ko
                ? ("창 폭: " + (w == 640 ? "640px (전체 + 84px 여백)" : "560px (손잡이 완전 개방)"))
                : ("Width: " + (w == 640 ? "640px (Full + 84px Safe)" : "560px (Handle Open)")));
        styleButton(btnWidth, 0xFFA57BFF, false);
    }

    private void updateDiagnostics(DaemonClient.Reply r, DaemonClient.Reply rpmReply) {
        boolean ko = AppLang.isKorean(prefs);
        if (!r.ok) {
            if (ko) {
                txtDiag.setText("루트 데몬: 미연결 (" + r.message + ")\n"
                        + "※ NEMESIS 설치 및 재부팅 후 자동 실행됩니다.\n"
                        + "※ 오른쪽 미리보기 UI와 스와이프는 데몬 없이도 테스트할 수 있습니다.");
            } else {
                txtDiag.setText("Root Daemon: Disconnected (" + r.message + ")\n"
                        + "* Starts automatically after NEMESIS install & reboot.\n"
                        + "* You can still test the right preview UI and gestures without the daemon.");
            }
            return;
        }
        Map<String, String> v = r.values;
        String rpmVal = (rpmReply != null && rpmReply.ok) ? rpmReply.values.get("engine.rpm") : v.get("engine.rpm");
        String hevLabel = AppLang.hevStatusText(v.get("hev.mode_name"), v.get("hev.mode_text"), ko);
        String avgFuel = v.get("hev.avg_fuel");
        if (avgFuel == null || avgFuel.isEmpty()) avgFuel = v.get("fuel.avg");

        StringBuilder sb = new StringBuilder();
        if (ko) {
            sb.append("루트 데몬: 정상 연결됨  |  분할화면: ").append(r.splitVisible ? "열림" : "닫힘")
                    .append("  |  AA 감지: ").append(r.aaForeground ? "ON" : "OFF")
                    .append("  |  카메라: ").append(r.cameraActive ? "ON(숨김)" : "OFF")
                    .append("  |  저장 페이지: ").append(prefs.getLastPage() + 1).append("p\n");
            if (!r.fgPackage.isEmpty()) {
                sb.append("현재 화면 앱: ").append(r.fgPackage).append("\n");
            }
            sb.append("속도: ").append(orDash(v.get("speed"))).append(" km/h  |  RPM: ")
                    .append(orDash(rpmVal)).append("  |  배터리: ")
                    .append(orDash(v.get("hev.battery_level"))).append("/8칸");
            if (v.containsKey("hv.soc")) {
                sb.append(" (SOC ").append(v.get("hv.soc")).append("%)");
            }
            sb.append("  |  HEV: ").append(hevLabel)
                    .append("  |  주행모드: ").append(orDash(v.get("drive.mode"))).append("\n");
            sb.append("연료: ").append(orDash(v.get("fuel.level"))).append("%")
                    .append("  |  주행가능: ").append(orDash(v.get("fuel.dte"))).append(" km")
                    .append("  |  평균연비: ").append(orDash(avgFuel)).append(" km/L")
                    .append("  |  저연료경고: ").append(onOff(v.get("fuel.low"))).append("\n");
            sb.append("공조: ").append(onOff(v.get("climate.on")))
                    .append("  |  에어컨: ").append(onOff(v.get("climate.ac")))
                    .append("  |  앞유리: ").append(onOff(v.get("climate.front_defrost")))
                    .append("  |  내기순환: ").append(onOff(v.get("climate.recirc")))
                    .append("  |  핸들: ").append(onOff(v.get("wheel_heat")))
                    .append("  |  뒷유리: ").append(onOff(v.get("defogger")))
                    .append("  |  도어잠금: ").append(onOff(v.get("door.lock_state"))).append("\n");
            sb.append("시트열선(운/조): ").append(orDash(v.get("seat_heat.driver")))
                    .append("/").append(orDash(v.get("seat_heat.passenger")))
                    .append("  |  뒷좌석열선(좌/우): ").append(orDash(v.get("seat_heat.rear_left")))
                    .append("/").append(orDash(v.get("seat_heat.rear_right")))
                    .append("  |  통풍(운/조): ").append(orDash(v.get("seat_vent.driver")))
                    .append("/").append(orDash(v.get("seat_vent.passenger")));
            String camSrc = v.get("diag.camera_src");
            if (camSrc != null && !camSrc.isEmpty()) {
                sb.append("\n카메라 소스: ").append(camSrc);
            }
            sb.append("  |  EQ: ").append(LiveAudioAnalyzer.getStatusDiag());
            sb.append("\n미디어/앨범아트: ").append(MediaInfoStore.getDiagSummary());
            String mediaCmdDiag = v.get("diag.media_cmd");
            if (mediaCmdDiag != null && !mediaCmdDiag.isEmpty()) {
                sb.append("\n미디어 제어: ").append(mediaCmdDiag);
            }
            String rawDiag = v.get("diag.raw");
            if (rawDiag != null && !rawDiag.isEmpty()) {
                sb.append("\nBCM/시트 원본: ").append(rawDiag);
            }
            if (r.lastSplitLog != null && !r.lastSplitLog.isEmpty()) {
                sb.append("\n최근 신호: ").append(r.lastSplitLog);
            }
        } else {
            sb.append("Root Daemon: Connected  |  Split: ").append(r.splitVisible ? "OPEN" : "CLOSED")
                    .append("  |  AA/CP: ").append(r.aaForeground ? "ON" : "OFF")
                    .append("  |  Camera: ").append(r.cameraActive ? "ON (Hide)" : "OFF")
                    .append("  |  Page: ").append(prefs.getLastPage() + 1).append("p\n");
            if (!r.fgPackage.isEmpty()) {
                sb.append("Foreground App: ").append(r.fgPackage).append("\n");
            }
            sb.append("Speed: ").append(orDash(v.get("speed"))).append(" km/h  |  RPM: ")
                    .append(orDash(rpmVal)).append("  |  Battery: ")
                    .append(orDash(v.get("hev.battery_level"))).append("/8");
            if (v.containsKey("hv.soc")) {
                sb.append(" (SOC ").append(v.get("hv.soc")).append("%)");
            }
            sb.append("  |  HEV: ").append(hevLabel)
                    .append("  |  Drive: ").append(orDash(v.get("drive.mode"))).append("\n");
            sb.append("Fuel: ").append(orDash(v.get("fuel.level"))).append("%")
                    .append("  |  Range: ").append(orDash(v.get("fuel.dte"))).append(" km")
                    .append("  |  Avg: ").append(orDash(avgFuel)).append(" km/L")
                    .append("  |  Low Fuel: ").append(onOff(v.get("fuel.low"))).append("\n");
            sb.append("Climate: ").append(onOff(v.get("climate.on")))
                    .append("  |  A/C: ").append(onOff(v.get("climate.ac")))
                    .append("  |  Front: ").append(onOff(v.get("climate.front_defrost")))
                    .append("  |  Recirc: ").append(onOff(v.get("climate.recirc")))
                    .append("  |  Wheel: ").append(onOff(v.get("wheel_heat")))
                    .append("  |  Rear: ").append(onOff(v.get("defogger")))
                    .append("  |  Lock: ").append(onOff(v.get("door.lock_state"))).append("\n");
            sb.append("Seat Heat (D/P): ").append(orDash(v.get("seat_heat.driver")))
                    .append("/").append(orDash(v.get("seat_heat.passenger")))
                    .append("  |  Rear Heat (L/R): ").append(orDash(v.get("seat_heat.rear_left")))
                    .append("/").append(orDash(v.get("seat_heat.rear_right")))
                    .append("  |  Vent (D/P): ").append(orDash(v.get("seat_vent.driver")))
                    .append("/").append(orDash(v.get("seat_vent.passenger")));
            String camSrc = v.get("diag.camera_src");
            if (camSrc != null && !camSrc.isEmpty()) {
                sb.append("\nCamera Src: ").append(camSrc);
            }
            sb.append("  |  EQ: ").append(LiveAudioAnalyzer.getStatusDiag());
            sb.append("\nMedia/Art: ").append(MediaInfoStore.getDiagSummary());
            String mediaCmdDiag = v.get("diag.media_cmd");
            if (mediaCmdDiag != null && !mediaCmdDiag.isEmpty()) {
                sb.append("\nMedia Cmd: ").append(mediaCmdDiag);
            }
            String rawDiag = v.get("diag.raw");
            if (rawDiag != null && !rawDiag.isEmpty()) {
                sb.append("\nBCM/Seat Raw: ").append(rawDiag);
            }
            if (r.lastSplitLog != null && !r.lastSplitLog.isEmpty()) {
                sb.append("\nLast Event: ").append(r.lastSplitLog);
            }
        }
        txtDiag.setText(sb.toString());
    }

    private static String orDash(String s) {
        return (s == null || s.isEmpty()) ? "--" : s;
    }

    private static String onOff(String s) {
        if ("1".equals(s)) return "ON";
        if ("0".equals(s)) return "OFF";
        return "--";
    }

    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFFC4CDD6);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 22;
        lp.bottomMargin = 10;
        tv.setLayoutParams(lp);
        return tv;
    }

    private LinearLayout makeRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 68));
        return row;
    }

    private void addWeighted(LinearLayout row, View child, float weight, int leftMargin, int rightMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
        lp.leftMargin = leftMargin;
        lp.rightMargin = rightMargin;
        row.addView(child, lp);
    }

    private Button makeActionButton(String text, int accent, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(0xFFF2F5F8);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, 20f);
        b.setAllCaps(false);
        b.setOnClickListener(listener);
        styleButton(b, accent, false);
        return b;
    }

    private void styleButton(Button b, int strokeColor, boolean highlight) {
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(14f);
        gd.setColor(highlight ? 0xFF1D2833 : 0xFF141A21);
        gd.setStroke(highlight ? 3 : 2, highlight ? strokeColor : 0xFF28323D);
        b.setBackground(gd);
    }
}
