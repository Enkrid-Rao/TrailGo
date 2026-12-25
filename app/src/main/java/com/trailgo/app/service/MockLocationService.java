package com.trailgo.app.service;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.location.Criteria;
import android.location.Location;
import android.location.LocationManager;
import android.location.provider.ProviderProperties;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;

import androidx.core.app.NotificationCompat;
import androidx.preference.PreferenceManager;

import com.elvishew.xlog.XLog;
import com.trailgo.app.core.CoordPoint;
import com.trailgo.app.core.GeoMath;
import com.trailgo.app.core.RouteSimulator;
import com.trailgo.app.core.Track;
import com.trailgo.app.shizuku.ShizukuHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 定位模拟前台服务。
 * 负责：测试定位 provider 安全注册与彻底清理、定点/路线模拟推进、完成后定点保持、通知栏实时进度与停止。
 */
public class MockLocationService extends Service {
    public static final String ACTION_START_ROUTE = "com.trailgo.app.action.START_ROUTE";
    public static final String ACTION_START_FIXED = "com.trailgo.app.action.START_FIXED";
    public static final String ACTION_SET_FIXED = "com.trailgo.app.action.SET_FIXED";
    public static final String ACTION_STOP = "com.trailgo.app.action.STOP";
    public static final String ACTION_PAUSE = "com.trailgo.app.action.PAUSE";
    public static final String ACTION_RESUME = "com.trailgo.app.action.RESUME";
    public static final String ACTION_UPDATE_PARAMS = "com.trailgo.app.action.UPDATE_PARAMS";
    public static final String ACTION_CLEAN_PROVIDERS = "com.trailgo.app.action.CLEAN_PROVIDERS";

    public static final String ACTION_STATE = "com.trailgo.app.action.STATE";
    public static final String ACTION_PROGRESS = "com.trailgo.app.action.PROGRESS";

    public static final String EXTRA_TRACK_WGS_JSON = "track_wgs_json"; // [[lat,lng],...] WGS84
    public static final String EXTRA_RUN_MODE = "run_mode";
    public static final String EXTRA_TARGET_M = "target_m";
    public static final String EXTRA_BASE_SPEED = "base_speed";
    public static final String EXTRA_PACE_JITTER = "pace_jitter";
    public static final String EXTRA_ROUTE_JITTER = "route_jitter";
    public static final String EXTRA_LAT = "lat";
    public static final String EXTRA_LNG = "lng";
    public static final String EXTRA_ALT = "alt";

    // 广播附带字段
    public static final String B_STATE = "state";           // 0=无模拟 1=定点 2=路线运行中 3=路线已完成(保持终点) 4=已暂停(保持当前位置)
    public static final String B_LAT = "lat";
    public static final String B_LNG = "lng";
    public static final String B_BEARING = "bearing";
    public static final String B_TRAVELED = "traveled";
    public static final String B_TARGET = "target";
    public static final String B_SPEED = "speed";
    public static final String B_ELAPSED = "elapsed";
    public static final String B_LAPS = "laps";
    public static final String B_ROUTE_LEN = "route_len";
    public static final String B_RUN_MODE = "run_mode";

    public static final int STATE_NONE = 0;
    public static final int STATE_FIXED = 1;
    public static final int STATE_ROUTE = 2;
    public static final int STATE_FINISHED_HOLD = 3;
    public static final int STATE_PAUSED = 4;

    private static final String CHANNEL_ID = "trailgo_sim_channel";
    private static final int NOTIF_ID = 1001;

    private static volatile MockLocationService sInstance;

    private LocationManager mLocManager;
    private HandlerThread mThread;
    private Handler mHandler;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private boolean mDestroyed = false;
    private PowerManager.WakeLock mWakeLock;

    // 模拟参数
    private int mState = STATE_NONE;
    private double mCurLat = 34.3730;
    private double mCurLng = 108.9070;
    private double mCurAlt = 55.0;
    private float mCurBearing = 0f;
    private double mCurSpeed = 0.0;
    private long mLastTickNs = 0L;
    private long mStartMs = 0L;

    // 路线模拟
    private RouteSimulator mRouteSim = null;
    private int mRouteMode = RouteSimulator.MODE_LOOP;
    private boolean mFinishBroadcastSent = false;

    // 定点 / 摇杆
    private double mJoySpeed = 0.0;
    private float mJoyBearing = 0f;
    private FloatingJoystick mJoystick;
    private boolean mJoystickDismissed = false;

    // 缓存最近结果用于通知更新
    private double mTraveled, mTarget, mLaps, mRouteLen;
    private long mElapsedMs;
    private long mLastNotifMs = 0L;
    private long mLastLogMs = 0L;
    private long mLastBroadcastMs = 0L;

    public static MockLocationService getInstance() {
        return sInstance;
    }

    public static boolean isRunning() {
        MockLocationService s = sInstance;
        return s != null && s.mState != STATE_NONE;
    }

    public static boolean isRouteRunning() {
        MockLocationService s = sInstance;
        return s != null && s.mState == STATE_ROUTE;
    }

    public int getState() {
        return mState;
    }

    public double getCurLatWgs() {
        return mCurLat;
    }

    public double getCurLngWgs() {
        return mCurLng;
    }

    public int getRunMode() {
        return mRouteMode;
    }

    public double getTraveledM() {
        return mTraveled;
    }

    public double getTargetM() {
        return mTarget;
    }

    public double getLapsDone() {
        return mLaps;
    }

    public long getElapsedMs() {
        return mElapsedMs;
    }

    public double getSpeedMps() {
        return mCurSpeed;
    }

    private final Runnable mTick = new Runnable() {
        @Override
        public void run() {
            if (mDestroyed || mState == STATE_NONE) {
                return;
            }
            long nowNs = SystemClock.elapsedRealtimeNanos();
            double dt = (nowNs - mLastTickNs) / 1_000_000_000.0;
            mLastTickNs = nowNs;

            try {
                if (mState == STATE_ROUTE && mRouteSim != null) {
                    RouteSimulator.Result r = mRouteSim.advance(dt);
                    applyRouteResult(r);
                    long nowMs = SystemClock.uptimeMillis();
                    if (nowMs - mLastBroadcastMs >= 400 || r.finished) {
                        mLastBroadcastMs = nowMs;
                        sendProgressBroadcast(r);
                    }
                    if (r.finished) {
                        // 完成目标后保持在终点精确坐标，不跳回起点也不跳回真实位置
                        mState = STATE_FINISHED_HOLD;
                        mCurSpeed = 0.0;
                        updateNotification(true);
                        sendStateBroadcast();
                        releaseWakeLock();
                    }
                } else if (mState == STATE_FIXED) {
                    tickFixed(dt);
                } else if (mState == STATE_PAUSED && mRouteSim != null) {
                    // 暂停：不推进模拟器，位置、里程、已用时间全部冻结在当前值
                    RouteSimulator.Result r = mRouteSim.current();
                    r.speedMps = 0.0;
                    mCurSpeed = 0.0;
                    long nowMs = SystemClock.uptimeMillis();
                    if (nowMs - mLastBroadcastMs >= 500) {
                        mLastBroadcastMs = nowMs;
                        sendProgressBroadcast(r);
                    }
                    if (nowMs - mLastNotifMs >= 1000) {
                        mLastNotifMs = nowMs;
                        updateNotification(false);
                    }
                } else if (mState == STATE_FINISHED_HOLD && mRouteSim != null) {
                    mCurSpeed = 0.0;
                    RouteSimulator.Result r = mRouteSim.current();
                    r.speedMps = 0.0;
                    long nowMs = SystemClock.uptimeMillis();
                    if (nowMs - mLastBroadcastMs >= 1000) {
                        mLastBroadcastMs = nowMs;
                        sendProgressBroadcast(r);
                    }
                }
                injectLocations();

                long logNow = SystemClock.uptimeMillis();
                if (logNow - mLastLogMs >= 500) {
                    mLastLogMs = logNow;
                    XLog.i(String.format(java.util.Locale.US,
                            "SIMPOS state=%d lat=%.7f lng=%.7f v=%.2f bear=%.1f traveled=%.1f",
                            mState, mCurLat, mCurLng, mCurSpeed, mCurBearing, mTraveled));
                }
                int interval = getIntervalMs();
                if (mState == STATE_PAUSED || mState == STATE_FINISHED_HOLD) {
                    interval = Math.max(500, interval);
                }
                mHandler.postDelayed(this, interval);
            } catch (Exception e) {
                mHandler.postDelayed(this, getIntervalMs());
            }
        }
    };

    private void applyRouteResult(RouteSimulator.Result r) {
        mCurLat = r.lat;
        mCurLng = r.lng;
        mCurBearing = (float) r.bearingDeg;
        mCurSpeed = r.speedMps;
        mTraveled = r.traveledM;
        mTarget = r.targetM;
        mLaps = r.lapsDone;
        mRouteLen = r.routeLengthM;
        mElapsedMs = r.elapsedMs;

        if (r.finished && mState == STATE_ROUTE) {
            mState = STATE_FINISHED_HOLD;
        }

        long nowMs = SystemClock.uptimeMillis();
        if (nowMs - mLastNotifMs >= 1000 || r.finished) {
            mLastNotifMs = nowMs;
            updateNotification(r.finished);
        }
    }

    private void tickFixed(double dt) {
        if (mJoySpeed > 0.001) {
            double rad = Math.toRadians(mJoyBearing);
            double east = mJoySpeed * dt * Math.sin(rad);
            double north = mJoySpeed * dt * Math.cos(rad);
            double[] ll = GeoMath.offsetLatLng(mCurLat, mCurLng, east, north);
            mCurLat = ll[0];
            mCurLng = ll[1];
            mBaseFixedLat = mCurLat;
            mBaseFixedLng = mCurLng;
            mCurSpeed = mJoySpeed;
            mCurBearing = mJoyBearing;
            mElapsedMs = System.currentTimeMillis() - mStartMs;
        } else {
            mCurSpeed = 0.0;
            boolean drift = PreferenceManager.getDefaultSharedPreferences(this)
                    .getBoolean("setting_fixed_drift", true);
            if (drift) {
                // 极小幅度自然呼吸漂移（±1 米内缓慢往复，不偏离目标点）
                double t = (System.currentTimeMillis() - mStartMs) / 1000.0;
                double e = Math.sin(t * 0.31) * 0.6 + Math.sin(t * 0.77) * 0.3;
                double n = Math.cos(t * 0.27) * 0.6 + Math.sin(t * 0.61) * 0.3;
                double[] base = GeoMath.offsetLatLng(mBaseFixedLat, mBaseFixedLng, 0, 0);
                double[] ll = GeoMath.offsetLatLng(base[0], base[1], e, n);
                mCurLat = ll[0];
                mCurLng = ll[1];
            }
        }
        long nowMs = SystemClock.uptimeMillis();
        if (nowMs - mLastBroadcastMs >= 500) {
            mLastBroadcastMs = nowMs;
            sendFixedBroadcast();
        }
    }

    private double mBaseFixedLat, mBaseFixedLng;

    private int getIntervalMs() {
        try {
            String s = PreferenceManager.getDefaultSharedPreferences(this)
                    .getString("setting_update_ms", "50");
            int v = Integer.parseInt(s);
            return Math.max(10, Math.min(500, v));
        } catch (Exception e) {
            return 50;
        }
    }

    private void acquireWakeLock() {
        try {
            if (mWakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm == null) {
                    return;
                }
                mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TrailGo:MockLocation");
                mWakeLock.setReferenceCounted(false);
            }
            if (!mWakeLock.isHeld()) {
                mWakeLock.acquire();
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (mWakeLock != null && mWakeLock.isHeld()) {
                mWakeLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    private double getAlt(Intent intent) {
        if (intent != null && intent.hasExtra(EXTRA_ALT)) {
            return intent.getDoubleExtra(EXTRA_ALT, mCurAlt);
        }
        try {
            String a = PreferenceManager.getDefaultSharedPreferences(this)
                    .getString("setting_alt", "55.0");
            return Double.parseDouble(a);
        } catch (Exception e) {
            return 55.0;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        mLocManager = (LocationManager) getSystemService(LOCATION_SERVICE);

        setupTestProviders();

        mThread = new HandlerThread("TrailGoMockThread", Process.THREAD_PRIORITY_FOREGROUND);
        mThread.start();
        mHandler = new Handler(mThread.getLooper());

        createNotificationChannel();
        startForeground(NOTIF_ID, buildNotification("准备就绪", "点击返回迹行"));

        sendStateBroadcast();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        mCurAlt = getAlt(intent);

        if (ACTION_STOP.equals(action)) {
            stopEverything();
            return START_NOT_STICKY;
        }
        if (ACTION_CLEAN_PROVIDERS.equals(action)) {
            stopEverything();
            // 额外通过 Shizuku 清理系统级残留（若可用）
            ShizukuHelper.removeResidualMockProviders(null);
            return START_NOT_STICKY;
        }
        if (ACTION_PAUSE.equals(action)) {
            pauseRoute();
            return START_STICKY;
        }
        if (ACTION_RESUME.equals(action)) {
            resumeRoute(intent);
            return START_STICKY;
        }
        if (ACTION_UPDATE_PARAMS.equals(action)) {
            updateRouteParams(intent);
            return START_STICKY;
        }
        if (ACTION_START_FIXED.equals(action)) {
            startFixed(intent);
            return START_STICKY;
        }
        if (ACTION_SET_FIXED.equals(action) && mState == STATE_FIXED) {
            mBaseFixedLat = intent.getDoubleExtra(EXTRA_LAT, mBaseFixedLat);
            mBaseFixedLng = intent.getDoubleExtra(EXTRA_LNG, mBaseFixedLng);
            mCurLat = mBaseFixedLat;
            mCurLng = mBaseFixedLng;
            mJoySpeed = 0;
            acquireWakeLock();
            mHandler.removeCallbacks(mTick);
            mLastTickNs = SystemClock.elapsedRealtimeNanos();
            mHandler.post(mTick);
            injectLocations();
            sendFixedBroadcast();
            return START_STICKY;
        }
        if (ACTION_START_ROUTE.equals(action)) {
            startRoute(intent);
            return START_STICKY;
        }
        return START_STICKY;
    }

    private void startFixed(Intent intent) {
        double lat = intent.getDoubleExtra(EXTRA_LAT, mCurLat);
        double lng = intent.getDoubleExtra(EXTRA_LNG, mCurLng);
        if (!GeoMath.isValidLatLng(lat, lng)) {
            sendStateBroadcast();
            return;
        }
        mBaseFixedLat = lat;
        mBaseFixedLng = lng;
        mCurLat = lat;
        mCurLng = lng;
        mRouteSim = null;
        mState = STATE_FIXED;
        mJoySpeed = 0;
        mStartMs = System.currentTimeMillis();
        mJoystickDismissed = false;

        syncJoystick();
        restartTicker();
        injectLocations();
        updateNotification(false);
        sendStateBroadcast();
        sendFixedBroadcast();
    }

    private void startRoute(Intent intent) {
        try {
            String json = intent.getStringExtra(EXTRA_TRACK_WGS_JSON);
            JSONArray arr = new JSONArray(json);
            List<CoordPoint> wgsPts = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONArray pair = arr.getJSONArray(i);
                wgsPts.add(new CoordPoint(pair.getDouble(0), pair.getDouble(1)));
            }
            int mode = intent.getIntExtra(EXTRA_RUN_MODE, RouteSimulator.MODE_LOOP);
            double targetM = intent.getDoubleExtra(EXTRA_TARGET_M, 3000.0);
            double baseSpeed = intent.getDoubleExtra(EXTRA_BASE_SPEED, 2.5);
            double paceJitter = intent.getDoubleExtra(EXTRA_PACE_JITTER, 0.1);
            double routeJitter = intent.getDoubleExtra(EXTRA_ROUTE_JITTER, 1.5);

            // 路线模拟器的路径闭环属性由运动模式决定：循环跑要求闭合曲线，其余保持开放
            boolean closed = (mode == RouteSimulator.MODE_LOOP);
            Track track;
            try {
                track = Track.fromDensePath(wgsPts, closed);
            } catch (Exception e) {
                track = Track.fromControlCurve(wgsPts, closed);
            }

            mRouteMode = mode;
            mRouteSim = new RouteSimulator(track, mode, targetM, baseSpeed, paceJitter, routeJitter);
            applyRouteResult(mRouteSim.current());

            mState = STATE_ROUTE;
            mFinishBroadcastSent = false;
            mJoySpeed = 0;
            mStartMs = System.currentTimeMillis();
            mLastNotifMs = 0;
            mLastLogMs = 0;
            XLog.i("SIMSTART mode=" + mode + " targetM=" + targetM + " speed=" + baseSpeed
                    + " trackLen=" + track.lengthM() + " closed=" + track.isClosed()
                    + " intervalMs=" + getIntervalMs());

            // 路线模式不显示摇杆，避免干扰自动行走
            if (mJoystick != null) {
                mJoystick.hide();
            }

            restartTicker();
            injectLocations();
            updateNotification(false);
            sendStateBroadcast();
            sendProgressBroadcast(mRouteSim.current());
        } catch (Exception e) {
            e.printStackTrace();
            sendStateBroadcast();
        }
    }

    private void restartTicker() {
        acquireWakeLock();
        mHandler.removeCallbacks(mTick);
        mLastTickNs = SystemClock.elapsedRealtimeNanos();
        mHandler.post(mTick);
    }

    private void pauseRoute() {
        if (mState != STATE_ROUTE || mRouteSim == null) {
            return;
        }
        mState = STATE_PAUSED;
        mCurSpeed = 0.0;
        mLastBroadcastMs = 0;
        mLastNotifMs = 0;
        releaseWakeLock();
        XLog.i(String.format(java.util.Locale.US,
                "SIMPAUSE traveled=%.1f lat=%.7f lng=%.7f", mTraveled, mCurLat, mCurLng));
        injectLocations();
        updateNotification(false);
        sendStateBroadcast();
        sendProgressBroadcast(mRouteSim.current());
    }

    private void resumeRoute(Intent intent) {
        if (mRouteSim == null || (mState != STATE_PAUSED && mState != STATE_FINISHED_HOLD)) {
            return;
        }
        applyParamsFromIntent(intent);
        RouteSimulator.Result cur = mRouteSim.current();
        if (cur.finished) {
            mState = STATE_FINISHED_HOLD;
            mCurSpeed = 0.0;
            updateNotification(true);
            sendStateBroadcast();
            sendProgressBroadcast(cur);
            return;
        }
        mState = STATE_ROUTE;
        mFinishBroadcastSent = false;
        mLastBroadcastMs = 0;
        mLastNotifMs = 0;
        mLastLogMs = 0;
        XLog.i(String.format(java.util.Locale.US,
                "SIMRESUME traveled=%.1f targetM=%.1f speed=%.2f lat=%.7f lng=%.7f",
                mTraveled, mRouteSim.getTargetM(), mRouteSim.getBaseSpeed(), mCurLat, mCurLng));
        restartTicker();
        injectLocations();
        updateNotification(false);
        sendStateBroadcast();
        sendProgressBroadcast(mRouteSim.current());
    }

    private void updateRouteParams(Intent intent) {
        if (mRouteSim == null || (mState != STATE_PAUSED && mState != STATE_FINISHED_HOLD)) {
            return;
        }
        applyParamsFromIntent(intent);
        RouteSimulator.Result cur = mRouteSim.current();
        cur.speedMps = 0.0;
        mCurSpeed = 0.0;
        applyRouteResult(cur);
        mLastNotifMs = 0;
        updateNotification(mState == STATE_FINISHED_HOLD);
        XLog.i(String.format(java.util.Locale.US,
                "SIMPARAMS targetM=%.1f speed=%.2f paceJitter=%.3f routeJitter=%.2f traveled=%.1f finished=%s",
                mRouteSim.getTargetM(), mRouteSim.getBaseSpeed(), mRouteSim.getPaceJitter(),
                mRouteSim.getRouteJitter(), mTraveled, mRouteSim.isFinished()));
        sendStateBroadcast();
        sendProgressBroadcast(cur);
    }

    private void applyParamsFromIntent(Intent intent) {
        if (mRouteSim == null || intent == null) {
            return;
        }
        double targetM = intent.hasExtra(EXTRA_TARGET_M)
                ? intent.getDoubleExtra(EXTRA_TARGET_M, mRouteSim.getTargetM()) : mRouteSim.getTargetM();
        double speed = intent.hasExtra(EXTRA_BASE_SPEED)
                ? intent.getDoubleExtra(EXTRA_BASE_SPEED, mRouteSim.getBaseSpeed()) : mRouteSim.getBaseSpeed();
        double paceJitter = intent.hasExtra(EXTRA_PACE_JITTER)
                ? intent.getDoubleExtra(EXTRA_PACE_JITTER, mRouteSim.getPaceJitter()) : mRouteSim.getPaceJitter();
        double routeJitter = intent.hasExtra(EXTRA_ROUTE_JITTER)
                ? intent.getDoubleExtra(EXTRA_ROUTE_JITTER, mRouteSim.getRouteJitter()) : mRouteSim.getRouteJitter();
        if (targetM < 0 || targetM > 1000000.0) {
            targetM = mRouteSim.getTargetM();
        }
        if (speed < 0.05) {
            speed = mRouteSim.getBaseSpeed();
        }
        mRouteSim.updateParameters(targetM, speed, Math.max(0.0, paceJitter), Math.max(0.0, routeJitter));
        RouteSimulator.Result cur = mRouteSim.current();
        mTarget = cur.targetM;
        mTraveled = cur.traveledM;
        mRouteLen = cur.routeLengthM;
        mLaps = cur.lapsDone;
    }

    public void setFixedPoint(double latWgs, double lngWgs) {
        if (mState != STATE_FIXED) {
            return;
        }
        mBaseFixedLat = latWgs;
        mBaseFixedLng = lngWgs;
        mCurLat = latWgs;
        mCurLng = lngWgs;
        injectLocations();
        sendFixedBroadcast();
    }

    public void setAltitude(double alt) {
        mCurAlt = alt;
        injectLocations();
    }

    private void syncJoystick() {
        boolean enabled = PreferenceManager.getDefaultSharedPreferences(this)
                .getBoolean("setting_joystick_enabled", false);
        boolean canOverlay = Settings.canDrawOverlays(this);
        if (mState == STATE_FIXED && enabled && canOverlay && !mJoystickDismissed) {
            if (mJoystick == null) {
                float walk = (float) getPrefDouble("setting_walk", 1.2);
                float run = (float) getPrefDouble("setting_run", 3.3);
                float bike = (float) getPrefDouble("setting_bike", 5.5);
                mJoystick = new FloatingJoystick(this, walk, run, bike, new FloatingJoystick.Listener() {
                    @Override
                    public void onJoystickSpeed(double speedMps, float bearingDeg) {
                        mJoySpeed = speedMps;
                        mJoyBearing = bearingDeg;
                    }

                    @Override
                    public void onClose() {
                        mJoystickDismissed = true;
                        mJoySpeed = 0;
                    }
                });
            }
            mJoystick.show();
        } else {
            if (mJoystick != null) {
                mJoystick.hide();
            }
            mJoySpeed = 0;
        }
    }

    private double getPrefDouble(String key, double def) {
        try {
            String v = PreferenceManager.getDefaultSharedPreferences(this).getString(key, null);
            return v != null ? Double.parseDouble(v) : def;
        } catch (Exception e) {
            return def;
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
    }

    @SuppressLint("WrongConstant")
    private void setupTestProviders() {
        if (mLocManager == null) {
            return;
        }
        // 先移除残留再添加，避免 provider 已存在或 disabled 状态残留
        removeProviders();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                mLocManager.addTestProvider(LocationManager.GPS_PROVIDER, false, true, false,
                        false, true, true, true,
                        ProviderProperties.POWER_USAGE_HIGH, ProviderProperties.ACCURACY_FINE);
            } else {
                mLocManager.addTestProvider(LocationManager.GPS_PROVIDER, false, true, false,
                        false, true, true, true, Criteria.POWER_HIGH, Criteria.ACCURACY_FINE);
            }
            mLocManager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true);
        } catch (Exception e) {
            e.printStackTrace();
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                mLocManager.addTestProvider(LocationManager.NETWORK_PROVIDER, true, false, true,
                        true, true, true, true,
                        ProviderProperties.POWER_USAGE_LOW, ProviderProperties.ACCURACY_COARSE);
            } else {
                mLocManager.addTestProvider(LocationManager.NETWORK_PROVIDER, true, false, true,
                        true, true, true, true, Criteria.POWER_LOW, Criteria.ACCURACY_COARSE);
            }
            mLocManager.setTestProviderEnabled(LocationManager.NETWORK_PROVIDER, true);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void removeProviders() {
        if (mLocManager == null) {
            return;
        }
        try {
            mLocManager.removeTestProvider(LocationManager.GPS_PROVIDER);
        } catch (Exception ignored) {
        }
        try {
            mLocManager.removeTestProvider(LocationManager.NETWORK_PROVIDER);
        } catch (Exception ignored) {
        }
    }

    private void injectLocations() {
        try {
            double t = System.currentTimeMillis() / 1000.0;
            long nowMs = System.currentTimeMillis();
            long elapsedNs = SystemClock.elapsedRealtimeNanos();

            Location gps = new Location(LocationManager.GPS_PROVIDER);
            gps.setLatitude(mCurLat);
            gps.setLongitude(mCurLng);
            gps.setAltitude(mCurAlt);
            gps.setBearing(mCurBearing);
            gps.setSpeed((float) mCurSpeed);
            // 精度贴近原版影梭的高精度输出（约 1.0~1.4m），避免运动类 App 把点当噪声过滤
            gps.setAccuracy((float) (1.0 + 0.4 * (0.5 + 0.5 * Math.sin(t * 0.23))));
            gps.setTime(nowMs);
            gps.setElapsedRealtimeNanos(elapsedNs);
            Bundle extras = new Bundle();
            extras.putInt("satellites", 11 + (int) (Math.abs(Math.sin(t * 0.13)) * 4));
            gps.setExtras(extras);
            mLocManager.setTestProviderLocation(LocationManager.GPS_PROVIDER, gps);

            Location net = new Location(LocationManager.NETWORK_PROVIDER);
            net.setLatitude(mCurLat);
            net.setLongitude(mCurLng);
            net.setAltitude(mCurAlt);
            net.setBearing(mCurBearing);
            net.setSpeed((float) mCurSpeed);
            net.setAccuracy((float) (2.0 + 0.6 * (0.5 + 0.5 * Math.sin(t * 0.17))));
            net.setTime(nowMs);
            net.setElapsedRealtimeNanos(elapsedNs);
            mLocManager.setTestProviderLocation(LocationManager.NETWORK_PROVIDER, net);
        } catch (Exception e) {
            // 权限被撤销时不再抛出
        }
    }

    private void stopEverything() {
        mState = STATE_NONE;
        mRouteSim = null;
        mJoySpeed = 0;
        releaseWakeLock();
        if (mHandler != null) {
            mHandler.removeCallbacks(mTick);
        }
        if (mJoystick != null) {
            mJoystick.hide();
        }
        removeProviders();
        stopForeground(STOP_FOREGROUND_REMOVE);
        sendStateBroadcast();
        stopSelf();
    }

    private void sendStateBroadcast() {
        Intent i = new Intent(ACTION_STATE);
        i.setPackage(getPackageName());
        i.putExtra(B_STATE, mState);
        i.putExtra(B_LAT, mCurLat);
        i.putExtra(B_LNG, mCurLng);
        i.putExtra(B_BEARING, mCurBearing);
        sendBroadcast(i);
    }

    private void sendFixedBroadcast() {
        Intent i = new Intent(ACTION_PROGRESS);
        i.setPackage(getPackageName());
        i.putExtra(B_STATE, STATE_FIXED);
        i.putExtra(B_LAT, mCurLat);
        i.putExtra(B_LNG, mCurLng);
        i.putExtra(B_BEARING, mCurBearing);
        i.putExtra(B_SPEED, mCurSpeed);
        sendBroadcast(i);
    }

    private void sendProgressBroadcast(RouteSimulator.Result r) {
        Intent i = new Intent(ACTION_PROGRESS);
        i.setPackage(getPackageName());
        i.putExtra(B_STATE, mState);
        i.putExtra(B_LAT, r.lat);
        i.putExtra(B_LNG, r.lng);
        i.putExtra(B_BEARING, (float) r.bearingDeg);
        i.putExtra(B_TRAVELED, r.traveledM);
        i.putExtra(B_TARGET, r.targetM);
        i.putExtra(B_SPEED, (mState == STATE_PAUSED || mState == STATE_FINISHED_HOLD) ? 0.0 : r.speedMps);
        i.putExtra(B_ELAPSED, r.elapsedMs);
        i.putExtra(B_LAPS, r.lapsDone);
        i.putExtra(B_ROUTE_LEN, r.routeLengthM);
        i.putExtra(B_RUN_MODE, mRouteMode);
        sendBroadcast(i);
    }

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "模拟位置运行状态", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private void updateNotification(boolean finished) {
        String title;
        String text;
        if (mState == STATE_FIXED) {
            title = "定点模拟中";
            text = String.format(java.util.Locale.US, "当前位置 %.5f, %.5f", mCurLat, mCurLng);
        } else if (mState == STATE_PAUSED) {
            title = "路线模拟已暂停";
            text = String.format(java.util.Locale.US,
                    "已走 %.2f km · 位置保持在当前点，点继续或彻底退出", mTraveled / 1000.0);
        } else if (finished || mState == STATE_FINISHED_HOLD) {
            title = "路线模拟已完成";
            text = String.format(java.util.Locale.US,
                    "已走 %.2f km，保持在终点 · 彻底退出可恢复真实定位", mTraveled / 1000.0);
        } else {
            title = modeLabel();
            String dist = String.format(java.util.Locale.US, "%.2f", mTraveled / 1000.0);
            String tgt = mTarget > 0 ? String.format(java.util.Locale.US, "%.2f km", mTarget / 1000.0) : "不限";
            text = dist + " / " + tgt + " · " + formatPace(mCurSpeed);
        }
        Notification n = buildNotification(title, text);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, n);
        }
    }

    private String modeLabel() {
        switch (mRouteMode) {
            case RouteSimulator.MODE_PINGPONG:
                return "折返跑进行中";
            case RouteSimulator.MODE_ONCE:
                return "单次路线进行中";
            default:
                return "循环跑进行中";
        }
    }

    public static String formatPace(double speedMps) {
        if (speedMps <= 0.05) return "0'00\"/km";
        int secTotal = (int) Math.round(1000.0 / speedMps);
        return (secTotal / 60) + "'" + String.format(java.util.Locale.US, "%02d", secTotal % 60) + "\"/km";
    }

    private Notification buildNotification(String title, String text) {
        Intent openApp = new Intent(this, com.trailgo.app.ui.MainActivity.class);
        openApp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent piOpen = PendingIntent.getActivity(this, 0, openApp, PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(com.zcshou.gogogo.R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(mState != STATE_NONE)
                .setContentIntent(piOpen);

        if (mState == STATE_ROUTE || mState == STATE_PAUSED || mState == STATE_FINISHED_HOLD) {
            boolean running = mState == STATE_ROUTE;
            Intent toggleIntent = new Intent(this, MockLocationService.class);
            toggleIntent.setAction(running ? ACTION_PAUSE : ACTION_RESUME);
            PendingIntent piToggle = PendingIntent.getService(this, 2, toggleIntent,
                    PendingIntent.FLAG_IMMUTABLE);
            b.addAction(0, running ? "暂停模拟" : "继续模拟", piToggle);
        }
        if (mState != STATE_NONE) {
            Intent stopIntent = new Intent(this, MockLocationService.class);
            stopIntent.setAction(ACTION_STOP);
            PendingIntent piStop = PendingIntent.getService(this, 1, stopIntent,
                    PendingIntent.FLAG_IMMUTABLE);
            b.addAction(0, "彻底退出", piStop);
        }
        return b.build();
    }

    public void onSharedPreferenceChanged(android.content.SharedPreferences prefs, String key) {
        if ("setting_joystick_enabled".equals(key)) {
            mMainHandler.post(this::syncJoystick);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return new LocalBinder();
    }

    public class LocalBinder extends Binder {
        public MockLocationService getService() {
            return MockLocationService.this;
        }
    }

    @Override
    public void onDestroy() {
        mDestroyed = true;
        mState = STATE_NONE;
        releaseWakeLock();
        if (mHandler != null) {
            mHandler.removeCallbacks(mTick);
        }
        if (mJoystick != null) {
            mJoystick.hide();
            mJoystick = null;
        }
        removeProviders();
        if (mThread != null) {
            mThread.quit();
        }
        sInstance = null;
        sendStateBroadcast();
        super.onDestroy();
    }
}
