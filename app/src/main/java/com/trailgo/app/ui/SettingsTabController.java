package com.trailgo.app.ui;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.preference.PreferenceManager;

import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.switchmaterial.SwitchMaterial;
import com.google.android.material.textfield.TextInputEditText;
import com.zcshou.gogogo.R;
import com.trailgo.app.TrailApplication;
import com.trailgo.app.service.MockLocationService;
import com.trailgo.app.shizuku.ShizukuHelper;

import rikka.shizuku.Shizuku;

/** 设置页：权限状态检查、Shizuku 授权辅助、模拟默认参数。 */
public class SettingsTabController {
    public interface Host {
        void requestLocationPermissions();

        void showToast(String msg);
    }

    private final MainActivity mActivity;
    private final Host mHost;
    private final SharedPreferences mPrefs;
    private boolean mBinding = false;
    private boolean mPendingMockGrantAfterPerm = false;

    private TextView mTvLocStatus, mTvMockStatus, mTvShizukuStatus, mTvOverlayStatus;
    private TextInputEditText mEtAlt, mEtWalk, mEtRun, mEtBike;
    private SwitchMaterial mSwJoystick, mSwDrift, mSwFollow;
    private Chip mInt100, mInt200, mInt500, mInt1000;

    private final Shizuku.OnRequestPermissionResultListener mShizukuPermListener =
            new rikka.shizuku.Shizuku.OnRequestPermissionResultListener() {
                @Override
                public void onRequestPermissionResult(int requestCode, int grantResult) {
                    if (requestCode == ShizukuHelper.REQ_CODE_SHIZUKU) {
                        refreshStatus();
                        if (grantResult == PackageManager.PERMISSION_GRANTED) {
                            if (mPendingMockGrantAfterPerm) {
                                mPendingMockGrantAfterPerm = false;
                                runShizukuGrantMock();
                            } else {
                                mHost.showToast("Shizuku 权限已授权");
                            }
                        } else {
                            mPendingMockGrantAfterPerm = false;
                            mHost.showToast("Shizuku 授权被拒绝，可在 Shizuku 应用中手动开启");
                        }
                    }
                }
            };

    private final Shizuku.OnBinderReceivedListener mBinderListener = () -> refreshStatus();

    public SettingsTabController(MainActivity activity, View root, Host host) {
        mActivity = activity;
        mHost = host;
        mPrefs = PreferenceManager.getDefaultSharedPreferences(activity);

        mTvLocStatus = root.findViewById(R.id.set_tv_loc_status);
        mTvMockStatus = root.findViewById(R.id.set_tv_mock_status);
        mTvShizukuStatus = root.findViewById(R.id.set_tv_shizuku_status);
        mTvOverlayStatus = root.findViewById(R.id.set_tv_overlay_status);

        mEtAlt = root.findViewById(R.id.set_input_alt);
        mEtWalk = root.findViewById(R.id.set_input_walk);
        mEtRun = root.findViewById(R.id.set_input_run);
        mEtBike = root.findViewById(R.id.set_input_bike);

        mSwJoystick = root.findViewById(R.id.set_switch_joystick);
        mSwDrift = root.findViewById(R.id.set_switch_drift);
        mSwFollow = root.findViewById(R.id.set_switch_follow);

        mInt100 = root.findViewById(R.id.set_int_100);
        mInt200 = root.findViewById(R.id.set_int_200);
        mInt500 = root.findViewById(R.id.set_int_500);
        mInt1000 = root.findViewById(R.id.set_int_1000);

        ShizukuHelper.addPermissionListener(mShizukuPermListener);
        ShizukuHelper.addBinderListener(mBinderListener);

        bindInputs();
        bindButtons();
        refreshStatus();
    }

    private void bindInputs() {
        mBinding = true;
        mEtAlt.setText(mPrefs.getString("setting_alt", "55.0"));
        mEtWalk.setText(mPrefs.getString("setting_walk", "1.2"));
        mEtRun.setText(mPrefs.getString("setting_run", "3.3"));
        mEtBike.setText(mPrefs.getString("setting_bike", "5.5"));
        mSwJoystick.setChecked(mPrefs.getBoolean("setting_joystick_enabled", false));
        mSwDrift.setChecked(mPrefs.getBoolean("setting_fixed_drift", true));
        mSwFollow.setChecked(mPrefs.getBoolean("setting_auto_follow", true));

        String interval = mPrefs.getString("setting_update_ms", "200");
        mInt100.setChecked("100".equals(interval));
        mInt200.setChecked("200".equals(interval));
        mInt500.setChecked("500".equals(interval));
        mInt1000.setChecked("1000".equals(interval));
        mBinding = false;

        watchDecimal(mEtAlt, "setting_alt", 5.0, 8000.0);
        watchDecimal(mEtWalk, "setting_walk", 0.3, 30.0);
        watchDecimal(mEtRun, "setting_run", 0.3, 30.0);
        watchDecimal(mEtBike, "setting_bike", 0.3, 40.0);

        mSwJoystick.setOnCheckedChangeListener((b, checked) -> {
            if (mBinding) return;
            mPrefs.edit().putBoolean("setting_joystick_enabled", checked).apply();
            if (checked && !Settings.canDrawOverlays(mActivity)) {
                mHost.showToast("需要先开启悬浮窗权限才能显示摇杆");
                openOverlaySettings();
            }
        });
        mSwDrift.setOnCheckedChangeListener((b, checked) -> {
            if (!mBinding) mPrefs.edit().putBoolean("setting_fixed_drift", checked).apply();
        });
        mSwFollow.setOnCheckedChangeListener((b, checked) -> {
            if (!mBinding) mPrefs.edit().putBoolean("setting_auto_follow", checked).apply();
        });

        View.OnClickListener intListener = v -> {
            if (mBinding) return;
            String val = "200";
            int id = v.getId();
            if (id == R.id.set_int_100) val = "100";
            else if (id == R.id.set_int_500) val = "500";
            else if (id == R.id.set_int_1000) val = "1000";
            mPrefs.edit().putString("setting_update_ms", val).apply();
        };
        mInt100.setOnClickListener(intListener);
        mInt200.setOnClickListener(intListener);
        mInt500.setOnClickListener(intListener);
        mInt1000.setOnClickListener(intListener);
    }

    private void watchDecimal(TextInputEditText editText, String key, double min, double max) {
        editText.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (mBinding) return;
                try {
                    double v = Double.parseDouble(s.toString().trim());
                    if (v >= min && v <= max) {
                        mPrefs.edit().putString(key, String.valueOf(v)).apply();
                    }
                } catch (Exception ignored) {
                }
            }
        });
    }

    private void bindButtons() {
        mActivity.findViewById(R.id.set_btn_loc_perm).setOnClickListener(v -> mHost.requestLocationPermissions());
        mActivity.findViewById(R.id.set_btn_dev_options).setOnClickListener(v -> {
            try {
                mActivity.startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (Exception e) {
                mHost.showToast("无法打开开发者选项，请在系统设置中搜索「模拟位置」");
            }
        });
        mActivity.findViewById(R.id.set_btn_shizuku_mock).setOnClickListener(v -> requestShizukuMockGrant());
        mActivity.findViewById(R.id.set_btn_shizuku_perm).setOnClickListener(v -> {
            if (!ShizukuHelper.isBinderAlive()) {
                mHost.showToast("Shizuku 服务未运行，请先通过 ADB 或无线调试启动 Shizuku");
            } else if (ShizukuHelper.isPermissionGranted()) {
                mHost.showToast("Shizuku 已授权给迹行");
            } else {
                ShizukuHelper.requestPermission();
                mHost.showToast("请在弹出的 Shizuku 窗口中点击允许");
            }
        });
        mActivity.findViewById(R.id.set_btn_overlay).setOnClickListener(v -> openOverlaySettings());
        mActivity.findViewById(R.id.set_btn_clean_mock).setOnClickListener(v -> cleanResidualMock());
    }

    private void openOverlaySettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + mActivity.getPackageName()));
            mActivity.startActivity(intent);
        } catch (Exception e) {
            mHost.showToast("无法打开悬浮窗设置");
        }
    }

    private void requestShizukuMockGrant() {
        if (!ShizukuHelper.isBinderAlive()) {
            mHost.showToast("Shizuku 服务未运行，请先启动 Shizuku，或点左侧「开发者选项」手动开启");
            return;
        }
        if (!ShizukuHelper.isPermissionGranted()) {
            mPendingMockGrantAfterPerm = true;
            ShizukuHelper.requestPermission();
            mHost.showToast("授权 Shizuku 后将自动开启模拟位置权限");
            return;
        }
        runShizukuGrantMock();
    }

    private void runShizukuGrantMock() {
        mHost.showToast("正在通过 Shizuku 授权模拟位置…");
        ShizukuHelper.grantMockLocation(mActivity, (ok, msg) -> {
            mHost.showToast(msg);
            refreshStatus();
        });
    }

    private void cleanResidualMock() {
        // 1. 停掉本应用模拟服务（服务内部会移除测试 provider）
        try {
            Intent stop = new Intent(mActivity, MockLocationService.class);
            stop.setAction(MockLocationService.ACTION_STOP);
            mActivity.startService(stop);
        } catch (Exception ignored) {
        }
        // 2. 若 Shizuku 可用，再清理系统中其他来源卡住的测试 provider
        if (ShizukuHelper.isBinderAlive() && ShizukuHelper.isPermissionGranted()) {
            ShizukuHelper.removeResidualMockProviders((ok, msg) -> {
                mHost.showToast(msg);
                mActivity.getWindow().getDecorView().postDelayed(this::refreshStatus, 600);
            });
        } else {
            mHost.showToast("已停止模拟并移除本应用测试 provider");
            mActivity.getWindow().getDecorView().postDelayed(this::refreshStatus, 600);
        }
    }

    public void refreshStatus() {
        boolean locGranted = ContextCompat.checkSelfPermission(mActivity, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        mTvLocStatus.setText(locGranted ? "已授权精确位置权限" : "未授权，路线模拟与定位需要此权限");
        mTvLocStatus.setTextColor(locGranted ? 0xFF15803D : 0xFFB45309);

        boolean canMock = MockLocationService.isRunning() || TrailApplication.canMockLocation(mActivity);
        mTvMockStatus.setText(canMock ? "已开启（可以注入模拟位置）" : "未开启（点下方 Shizuku 一键开启或进开发者选项）");
        mTvMockStatus.setTextColor(canMock ? 0xFF15803D : 0xFFB45309);

        if (!ShizukuHelper.isBinderAlive()) {
            mTvShizukuStatus.setText("未运行");
            mTvShizukuStatus.setTextColor(0xFFB45309);
        } else if (ShizukuHelper.isPermissionGranted()) {
            mTvShizukuStatus.setText("运行中 · 已授权给迹行（v" + ShizukuHelper.getVersion() + "）");
            mTvShizukuStatus.setTextColor(0xFF15803D);
        } else {
            mTvShizukuStatus.setText("运行中 · 尚未授权给迹行");
            mTvShizukuStatus.setTextColor(0xFFB45309);
        }

        boolean overlay = Settings.canDrawOverlays(mActivity);
        mTvOverlayStatus.setText(overlay ? "已授权（不影响模拟，仅摇杆需要）" : "未授权（模拟运行不需要此权限）");
        mTvOverlayStatus.setTextColor(overlay ? 0xFF15803D : 0xFF475853);
    }

    public void release() {
        ShizukuHelper.removePermissionListener(mShizukuPermListener);
        ShizukuHelper.removeBinderListener(mBinderListener);
    }
}
