package com.trailgo.app.shizuku;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import com.elvishew.xlog.XLog;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

/**
 * Shizuku 辅助工具：检查 binder / 权限状态、申请权限，以及通过 Shizuku shell 执行命令。
 * 用于一键授予 mock_location、清理残留的测试定位 provider。
 */
public final class ShizukuHelper {
    public static final int REQ_CODE_SHIZUKU = 10086;

    public interface Callback {
        void onResult(boolean success, String message);
    }

    private static final ExecutorService sExecutor = Executors.newSingleThreadExecutor();

    private ShizukuHelper() {
    }

    public static boolean isBinderAlive() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isPermissionGranted() {
        try {
            if (!isBinderAlive()) {
                return false;
            }
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isPreV11() {
        try {
            return Shizuku.isPreV11();
        } catch (Throwable t) {
            return false;
        }
    }

    public static int getVersion() {
        try {
            return Shizuku.getVersion();
        } catch (Throwable t) {
            return -1;
        }
    }

    public static void requestPermission() {
        try {
            if (isBinderAlive() && !isPermissionGranted()) {
                Shizuku.requestPermission(REQ_CODE_SHIZUKU);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void addBinderListener(Shizuku.OnBinderReceivedListener l) {
        try {
            Shizuku.addBinderReceivedListenerSticky(l);
        } catch (Throwable ignored) {
        }
    }

    public static void removeBinderListener(Shizuku.OnBinderReceivedListener l) {
        try {
            Shizuku.removeBinderReceivedListener(l);
        } catch (Throwable ignored) {
        }
    }

    public static void addPermissionListener(Shizuku.OnRequestPermissionResultListener l) {
        try {
            Shizuku.addRequestPermissionResultListener(l);
        } catch (Throwable ignored) {
        }
    }

    public static void removePermissionListener(Shizuku.OnRequestPermissionResultListener l) {
        try {
            Shizuku.removeRequestPermissionResultListener(l);
        } catch (Throwable ignored) {
        }
    }

    public static final class ExecResult {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        ExecResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }

    /** 同步执行 shell 命令（必须在子线程调用）。 */
    public static ExecResult execSync(String... cmd) throws Exception {
        if (!isBinderAlive()) {
            throw new IllegalStateException("Shizuku 服务未运行");
        }
        if (!isPermissionGranted()) {
            throw new SecurityException("Shizuku 未授权给本应用，请点击“申请 Shizuku 权限”");
        }
        Method m = Shizuku.class.getDeclaredMethod("newProcess",
                String[].class, String[].class, String.class);
        m.setAccessible(true);
        Process process = (Process) m.invoke(null, cmd, null, null);
        if (process == null) {
            throw new IllegalStateException("无法创建 Shizuku 进程");
        }

        // 并行读取 stdout/stderr，防止缓冲区满阻塞
        StringBuilder outSb = new StringBuilder();
        StringBuilder errSb = new StringBuilder();
        Thread outThread = new Thread(() -> readStream(process.getInputStream(), outSb));
        Thread errThread = new Thread(() -> readStream(process.getErrorStream(), errSb));
        outThread.start();
        errThread.start();
        int code = process.waitFor();
        outThread.join(3000);
        errThread.join(3000);
        XLog.i("Shizuku exec: " + java.util.Arrays.toString(cmd)
                + " -> exit=" + code + " out=" + outSb.toString().trim()
                + " err=" + errSb.toString().trim());
        return new ExecResult(code, outSb.toString().trim(), errSb.toString().trim());
    }

    private static void readStream(java.io.InputStream in, StringBuilder sb) {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Exception ignored) {
        }
    }

    /** 一键授予本应用 android:mock_location 权限（等价于开发者选项勾选模拟位置应用）。 */
    public static void grantMockLocation(Context context, Callback cb) {
        final String pkg = context.getPackageName();
        sExecutor.execute(() -> {
            try {
                ExecResult r = execSync("appops", "set", pkg, "android:mock_location", "allow");
                if (r.exitCode != 0) {
                    post(cb, false, "appops 执行失败：" + (r.stderr.isEmpty() ? r.stdout : r.stderr));
                    return;
                }
                // 验证 appops 是否生效
                ExecResult check = execSync("appops", "get", pkg, "android:mock_location");
                if (check.stdout.toLowerCase().contains("allow")) {
                    post(cb, true, "已通过 Shizuku 开启模拟位置权限");
                } else {
                    post(cb, false, "授权未生效：" + check.stdout);
                }
            } catch (Throwable t) {
                post(cb, false, friendlyError(t));
            }
        });
    }

    /**
     * 通过 Shizuku shell 清理系统里残留的 GPS/NETWORK 测试 provider（当普通 App 无法清理时兜底）。
     */
    public static void removeResidualMockProviders(Callback cb) {
        sExecutor.execute(() -> {
            boolean removedAny = false;
            try {
                try {
                    execSync("appops", "set", "com.android.shell", "android:mock_location", "allow");
                } catch (Throwable ignored) {
                }
                for (String provider : new String[]{"gps", "network", "fused"}) {
                    try {
                        ExecResult r = execSync("cmd", "location", "providers",
                                "remove-test-provider", provider);
                        if (r.exitCode == 0) {
                            removedAny = true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    execSync("appops", "set", "com.android.shell", "android:mock_location", "default");
                } catch (Throwable ignored) {
                }
                if (removedAny) {
                    post(cb, true, "已清理系统级的残留模拟位置 provider");
                } else {
                    post(cb, true, "已停止本应用模拟并恢复自身定位；系统级清理命令被当前系统拒绝（部分厂商限制），如 GPS 仍异常可重启手机");
                }
            } catch (Throwable t) {
                post(cb, false, friendlyError(t));
            }
        });
    }

    /** 通过 Shizuku 把本应用加入系统 Doze 白名单（deviceidle whitelist），降低后台被冻结的概率。 */
    public static void whitelistKeepAlive(Context context, Callback cb) {
        final String pkg = context.getPackageName();
        sExecutor.execute(() -> {
            try {
                ExecResult r = execSync("cmd", "deviceidle", "whitelist", "+" + pkg);
                if (r.exitCode != 0) {
                    post(cb, false, "Doze 白名单执行失败：" + (r.stderr.isEmpty() ? r.stdout : r.stderr));
                    return;
                }
                ExecResult check = execSync("cmd", "deviceidle", "whitelist");
                if (check.stdout.contains(pkg)) {
                    post(cb, true, "已加入系统 Doze 白名单（vivo 等机型仍需在电池设置允许后台耗电）");
                } else {
                    post(cb, false, "白名单命令已执行但未确认生效，请在电池设置中允许后台耗电");
                }
            } catch (Throwable t) {
                post(cb, false, friendlyError(t));
            }
        });
    }

    private static String friendlyError(Throwable t) {
        String msg = t.getMessage();
        if (msg == null) msg = t.toString();
        if (t instanceof SecurityException) {
            return "Shizuku 权限被拒绝，请在 Shizuku 应用中为本应用勾选授权后重试";
        }
        return "Shizuku 操作失败：" + msg;
    }

    private static void post(Callback cb, boolean ok, String msg) {
        if (cb == null) return;
        android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        h.post(() -> cb.onResult(ok, msg));
    }

    public static boolean isLocationHardwareEnabled(Context context) {
        try {
            android.location.LocationManager lm =
                    (android.location.LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            return lm != null && lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER);
        } catch (Exception e) {
            return false;
        }
    }

    public static int sdkInt() {
        return Build.VERSION.SDK_INT;
    }
}
