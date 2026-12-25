package com.trailgo.app;

import android.app.Application;
import android.location.LocationManager;

import com.baidu.location.LocationClient;
import com.baidu.mapapi.CoordType;
import com.baidu.mapapi.SDKInitializer;
import com.elvishew.xlog.LogConfiguration;
import com.elvishew.xlog.LogLevel;
import com.elvishew.xlog.XLog;
import com.elvishew.xlog.printer.ConsolePrinter;
import com.elvishew.xlog.printer.file.FilePrinter;
import com.elvishew.xlog.printer.file.backup.NeverBackupStrategy;
import com.elvishew.xlog.printer.file.clean.FileLastModifiedCleanStrategy;
import com.elvishew.xlog.printer.file.naming.ChangelessFileNameGenerator;
import com.zcshou.gogogo.BuildConfig;

import java.io.File;

public class TrailApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();

        initLog();

        // 启动时清理上次异常残留的定位测试 provider，恢复真实 GPS
        cleanupStaleMockProviders();

        SDKInitializer.setAgreePrivacy(this, true);
        LocationClient.setAgreePrivacy(true);
        SDKInitializer.setApiKey(BuildConfig.MAPS_API_KEY);
        SDKInitializer.initialize(this);
        SDKInitializer.setCoordType(CoordType.BD09LL);
    }

    private void initLog() {
        File logDir = getExternalFilesDir("Logs");
        if (logDir != null) {
            LogConfiguration config = new LogConfiguration.Builder()
                    .logLevel(LogLevel.ALL)
                    .tag("TrailGo")
                    .build();
            FilePrinter filePrinter = new FilePrinter.Builder(logDir.getPath())
                    .fileNameGenerator(new ChangelessFileNameGenerator("TrailGo.log"))
                    .backupStrategy(new NeverBackupStrategy())
                    .cleanStrategy(new FileLastModifiedCleanStrategy(3L * 24 * 3600 * 1000))
                    .build();
            XLog.init(config, new ConsolePrinter(), filePrinter);
        } else {
            XLog.init(new LogConfiguration.Builder().logLevel(LogLevel.ALL).tag("TrailGo").build(),
                    new ConsolePrinter());
        }
    }

    private void cleanupStaleMockProviders() {
        try {
            LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            if (lm == null) return;
            try {
                lm.removeTestProvider(LocationManager.GPS_PROVIDER);
            } catch (Exception ignored) {
            }
            try {
                lm.removeTestProvider(LocationManager.NETWORK_PROVIDER);
            } catch (Exception ignored) {
            }
        } catch (Exception ignored) {
        }
    }

    /** 供外部判断当前是否具备模拟位置能力（无副作用：添加后立即移除测试 provider）。 */
    @android.annotation.SuppressLint("WrongConstant")
    public static boolean canMockLocation(android.content.Context context) {
        try {
            LocationManager lm = (LocationManager) context.getSystemService(LOCATION_SERVICE);
            if (lm == null) return false;
            try {
                lm.removeTestProvider(LocationManager.GPS_PROVIDER);
            } catch (Exception ignored) {
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                lm.addTestProvider(LocationManager.GPS_PROVIDER, false, true, false,
                        false, true, true, true,
                        android.location.provider.ProviderProperties.POWER_USAGE_HIGH,
                        android.location.provider.ProviderProperties.ACCURACY_FINE);
            } else {
                lm.addTestProvider(LocationManager.GPS_PROVIDER, false, true, false,
                        false, true, true, true,
                        android.location.Criteria.POWER_HIGH, android.location.Criteria.ACCURACY_FINE);
            }
            lm.removeTestProvider(LocationManager.GPS_PROVIDER);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
