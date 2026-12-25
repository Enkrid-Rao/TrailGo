package com.trailgo.app.ui;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.View;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.zcshou.gogogo.R;
import com.trailgo.app.TrailApplication;
import com.trailgo.app.core.CoordPoint;
import com.trailgo.app.core.GpxCodec;
import com.trailgo.app.data.PresetStore;
import com.trailgo.app.service.MockLocationService;
import com.trailgo.app.shizuku.ShizukuHelper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 迹行主界面（单 Activity 三标签结构）：
 * 0 = 路线地图工作台，1 = 路线库，2 = 设置。
 * 模拟定位由独立前台服务托管，界面销毁/切后台不影响模拟。
 */
public class MainActivity extends AppCompatActivity
        implements LibraryTabController.Host, SettingsTabController.Host, RouteTabController.Host {

    private BottomNavigationView mBottomNav;
    private View mTabRoute, mTabLibrary, mTabSettings;

    private RouteTabController mRouteController;
    private LibraryTabController mLibraryController;
    private SettingsTabController mSettingsController;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final List<Runnable> mAfterLocPermActions = new ArrayList<>();

    private final BroadcastReceiver mSimReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null || mRouteController == null) {
                return;
            }
            String action = intent.getAction();
            if (MockLocationService.ACTION_STATE.equals(action)) {
                mRouteController.onServiceState(intent);
                if (mSettingsController != null) {
                    mSettingsController.refreshStatus();
                }
            } else if (MockLocationService.ACTION_PROGRESS.equals(action)) {
                mRouteController.onServiceProgress(intent);
            }
        }
    };

    private final ActivityResultLauncher<String[]> mLocPermLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                boolean fineGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED;
                if (mRouteController != null) {
                    mRouteController.onLocationPermissionResult();
                }
                if (mSettingsController != null) {
                    mSettingsController.refreshStatus();
                }
                List<Runnable> copy = new ArrayList<>(mAfterLocPermActions);
                mAfterLocPermActions.clear();
                if (fineGranted) {
                    for (Runnable r : copy) r.run();
                } else {
                    showToast("定位权限未授予，地图自动定位将受限（手动选点不受影响）");
                }
            });

    private final ActivityResultLauncher<String[]> mNotifPermLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                // 忽略结果：通知未授权不影响模拟本身
            });

    private final ActivityResultLauncher<String[]> mImportGpxLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    importGpxFromUri(uri);
                }
            });

    private static final class PendingExport {
        String name;
        List<CoordPoint> wgs;
    }

    private PendingExport mPendingExport;

    private final ActivityResultLauncher<String> mExportGpxLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("*/*"), uri -> {
                if (uri != null && mPendingExport != null) {
                    writeGpxToUri(uri, mPendingExport.name, mPendingExport.wgs);
                }
                mPendingExport = null;
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), true);
        getWindow().setStatusBarColor(Color.WHITE);
        getWindow().setNavigationBarColor(Color.WHITE);
        WindowInsetsControllerCompat insetsController = new WindowInsetsControllerCompat(
                getWindow(), getWindow().getDecorView());
        insetsController.setAppearanceLightStatusBars(true);
        insetsController.setAppearanceLightNavigationBars(true);

        setContentView(R.layout.activity_main);

        mBottomNav = findViewById(R.id.bottom_nav);
        mTabRoute = findViewById(R.id.tab_route_layout);
        mTabLibrary = findViewById(R.id.tab_library_layout);
        mTabSettings = findViewById(R.id.tab_settings_layout);

        mRouteController = new RouteTabController(this, mTabRoute, this);
        mLibraryController = new LibraryTabController(this, mTabLibrary, this);
        mSettingsController = new SettingsTabController(this, mTabSettings, this);

        mBottomNav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            if (id == R.id.nav_route_tab) {
                applyTabVisibility(0);
            } else if (id == R.id.nav_library_tab) {
                applyTabVisibility(1);
            } else if (id == R.id.nav_settings_tab) {
                applyTabVisibility(2);
            }
            return true;
        });
        applyTabVisibility(0);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (mRouteController.handleBackPressed()) {
                    return;
                }
                // 不 finish，保护模拟与路线设计状态；从桌面图标或最近任务重新进入即可恢复
                moveTaskToBack(true);
            }
        });

        // 申请通知权限（Android 13+），同时确认定位权限
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                mNotifPermLauncher.launch(new String[]{Manifest.permission.POST_NOTIFICATIONS});
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            requestLocationPermissions();
        }

        // 若正在模拟，切到地图页直接显示状态
        if (MockLocationService.isRunning()) {
            applyTabVisibility(0);
        }
    }

    private void applyTabVisibility(int index) {
        mTabRoute.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        mTabLibrary.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        mTabSettings.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
        if (index == 1 && mLibraryController != null) {
            mLibraryController.refresh();
        }
        if (index == 2 && mSettingsController != null) {
            mSettingsController.refreshStatus();
        }
        if (mBottomNav != null) {
            int itemId = index == 0 ? R.id.nav_route_tab : (index == 1 ? R.id.nav_library_tab : R.id.nav_settings_tab);
            if (mBottomNav.getSelectedItemId() != itemId) {
                mBottomNav.getMenu().findItem(itemId).setChecked(true);
            }
        }
    }

    public void selectRouteTab() {
        applyTabVisibility(0);
        if (mBottomNav != null && mBottomNav.getSelectedItemId() != R.id.nav_route_tab) {
            mBottomNav.setSelectedItemId(R.id.nav_route_tab);
        }
    }

    // ========================= 权限 =========================

    public void requestLocationPermissions() {
        List<String> perms = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (!perms.isEmpty()) {
            mLocPermLauncher.launch(perms.toArray(new String[0]));
        }
    }

    @Override
    public void requestLocationPermissionsForMap() {
        requestLocationPermissions();
    }

    @Override
    public void ensureMockPermissionThen(Runnable action) {
        if (MockLocationService.isRunning() || TrailApplication.canMockLocation(this)) {
            action.run();
            return;
        }

        boolean shizukuReady = ShizukuHelper.isBinderAlive();
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle("尚未开启模拟位置权限")
                .setMessage(shizukuReady
                        ? "检测到 Shizuku 正在运行。\n点击「Shizuku 一键开启」可自动为迹行授予模拟位置权限（若提示授权 Shizuku 请先允许），无需进开发者选项手动勾选。"
                        : "请在系统「开发者选项 → 选择模拟位置信息应用」中选择「迹行」，或在「设置」页用 Shizuku 一键开启。\n\n若模拟过程中定位异常，可点下方「立即恢复真实 GPS」。")
                .setNegativeButton("取消", null);

        if (shizukuReady) {
            builder.setPositiveButton("Shizuku 一键开启", (d, which) -> {
                if (!ShizukuHelper.isPermissionGranted()) {
                    ShizukuHelper.requestPermission();
                    showToast("请先在弹窗中允许迹行使用 Shizuku，然后再点一次「开始模拟」");
                    applyTabVisibility(2);
                    if (mBottomNav != null) mBottomNav.setSelectedItemId(R.id.nav_settings_tab);
                    return;
                }
                ShizukuHelper.grantMockLocation(this, (ok, msg) -> {
                    showToast(msg);
                    if (mSettingsController != null) mSettingsController.refreshStatus();
                    if (ok) {
                        mMainHandler.postDelayed(action, 450);
                    }
                });
            });
        } else {
            builder.setPositiveButton("去开发者选项", (d, which) -> {
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
                } catch (Exception e) {
                    showToast("无法打开开发者选项，请手动进入系统设置");
                }
            });
        }
        builder.setNeutralButton("权限中心", (d, which) -> {
            applyTabVisibility(2);
            if (mBottomNav != null) mBottomNav.setSelectedItemId(R.id.nav_settings_tab);
        });
        builder.show();
    }

    // ========================= GPX 导入导出 =========================

    @Override
    public void onImportGpxRequested() {
        mImportGpxLauncher.launch(new String[]{"*/*"});
    }

    private void importGpxFromUri(Uri uri) {
        showToast("正在读取 GPX 文件…");
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new Exception("无法打开文件");
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                    if (bos.size() > 15 * 1024 * 1024) {
                        throw new Exception("GPX 文件过大（超过 15MB）");
                    }
                }
                byte[] bytes = bos.toByteArray();
                List<CoordPoint> points = GpxCodec.parse(new ByteArrayInputStream(bytes));
                String name = GpxCodec.extractName(new ByteArrayInputStream(bytes), queryDisplayName(uri));
                if (name == null || name.trim().isEmpty()) {
                    name = "GPX 路线";
                }
                final List<CoordPoint> finalPts = points;
                final String finalName = name.replace(".gpx", "").replace(".GPX", "");
                mMainHandler.post(() -> mRouteController.handleImportedGpx(finalPts, finalName));
            } catch (Exception e) {
                final String err = e.getMessage() != null ? e.getMessage() : "文件格式错误";
                mMainHandler.post(() -> new MaterialAlertDialogBuilder(this)
                        .setTitle("GPX 导入失败")
                        .setMessage(err)
                        .setPositiveButton("知道了", null)
                        .show());
            }
        }).start();
    }

    private String queryDisplayName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {
        }
        return "GPX 路线";
    }

    private void writeGpxToUri(Uri uri, String name, List<CoordPoint> trackWgs) {
        new Thread(() -> {
            try (OutputStream out = getContentResolver().openOutputStream(uri, "w")) {
                if (out == null) throw new Exception("无法写入文件");
                GpxCodec.write(out, name, trackWgs);
                mMainHandler.post(() -> showToast("GPX 已导出成功"));
            } catch (Exception e) {
                mMainHandler.post(() -> showToast("导出失败：" + e.getMessage()));
            }
        }).start();
    }

    // ========================= Host 回调：路线库 =========================

    @Override
    public void onOpenPresetInMap(PresetStore.RoutePreset preset) {
        selectRouteTab();
        mRouteController.loadPreset(preset, false);
    }

    @Override
    public void onStartPresetDirectly(PresetStore.RoutePreset preset) {
        selectRouteTab();
        mRouteController.startPresetFromLibrary(preset);
    }

    @Override
    public void onAddPointToRoute(PresetStore.SavedPoint point) {
        mRouteController.addSavedPointToRoute(point);
    }

    @Override
    public void onLocatePointOnMap(PresetStore.SavedPoint point) {
        mRouteController.locatePointOnMap(point);
    }

    @Override
    public void onNewRouteRequested() {
        mRouteController.newBlankRoute();
    }

    @Override
    public void onExportGpxRequested(PresetStore.RoutePreset preset) {
        if (preset.trackWgs == null || preset.trackWgs.size() < 2) {
            showToast("该路线没有轨迹点，无法导出 GPX");
            return;
        }
        List<CoordPoint> wgs = new ArrayList<>();
        for (double[] d : preset.trackWgs) {
            wgs.add(new CoordPoint(d[0], d[1]));
        }
        PendingExport pe = new PendingExport();
        pe.name = preset.name;
        pe.wgs = wgs;
        mPendingExport = pe;
        String safeName = preset.name.replaceAll("[\\\\/:*?\"<>|]", "_") + ".gpx";
        mExportGpxLauncher.launch(safeName);
    }

    // ========================= 通用 =========================

    @Override
    public void showToast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter();
        filter.addAction(MockLocationService.ACTION_STATE);
        filter.addAction(MockLocationService.ACTION_PROGRESS);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(mSimReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(mSimReceiver, filter);
        }
    }

    @Override
    protected void onStop() {
        try {
            unregisterReceiver(mSimReceiver);
        } catch (Exception ignored) {
        }
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mRouteController != null) mRouteController.onHostResume();
        if (mSettingsController != null) mSettingsController.refreshStatus();
    }

    @Override
    protected void onPause() {
        if (mRouteController != null) mRouteController.onHostPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (mRouteController != null) mRouteController.onHostDestroy();
        if (mSettingsController != null) mSettingsController.release();
        super.onDestroy();
    }
}
