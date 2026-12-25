package com.trailgo.app.test;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.trailgo.app.core.GeoMath;
import com.trailgo.app.core.RouteSimulator;
import com.trailgo.app.service.MockLocationService;

import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.FileInputStream;

/**
 * 无界面核心测试：直接驱动 MockLocationService 验证 暂停 -> 改参数 -> 继续 -> 彻底退出 不瞬移。
 */
@RunWith(AndroidJUnit4.class)
public class PauseResumeTest {
    private static final String TAG = "TrailGoTest";

    private static Instrumentation instr() {
        return InstrumentationRegistry.getInstrumentation();
    }

    private static void shell(String cmd) throws Exception {
        ParcelFileDescriptor pfd = instr().getUiAutomation().executeShellCommand(cmd);
        if (pfd == null) return;
        FileInputStream in = new FileInputStream(pfd.getFileDescriptor());
        try {
            byte[] buf = new byte[256];
            while (in.read(buf) != -1) {
                // drain
            }
        } finally {
            try { in.close(); } catch (Exception ignored) { }
            try { pfd.close(); } catch (Exception ignored) { }
        }
    }

    private interface Check {
        boolean ok();
    }

    private static void waitFor(String what, long timeoutMs, Check check) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (check.ok()) return;
            Thread.sleep(100);
        }
        throw new AssertionError("timeout waiting for " + what);
    }

    @Test
    public void pauseUpdateResumeNoTeleport() throws Exception {
        Context ctx = instr().getTargetContext();
        String pkg = ctx.getPackageName();
        shell("appops set " + pkg + " android:mock_location allow");
        shell("pm grant " + pkg + " android.permission.ACCESS_FINE_LOCATION");
        shell("pm grant " + pkg + " android.permission.ACCESS_COARSE_LOCATION");
        shell("pm grant " + pkg + " android.permission.ACCESS_BACKGROUND_LOCATION");
        Thread.sleep(400);

        MockLocationService old = MockLocationService.getInstance();
        if (old != null) {
            ctx.startForegroundService(new Intent(ctx, MockLocationService.class)
                    .setAction(MockLocationService.ACTION_STOP));
            Thread.sleep(700);
        }

        double lat0 = 34.3730, lng0 = 108.9070;
        double[][] pts = {
                {lat0, lng0},
                {lat0, lng0 + 0.0005},
                {lat0 + 0.0004, lng0 + 0.0005},
                {lat0 + 0.0004, lng0}
        };
        JSONArray arr = new JSONArray();
        for (double[] p : pts) {
            JSONArray pair = new JSONArray();
            pair.put(p[0]);
            pair.put(p[1]);
            arr.put(pair);
        }
        Intent start = new Intent(ctx, MockLocationService.class)
                .setAction(MockLocationService.ACTION_START_ROUTE)
                .putExtra(MockLocationService.EXTRA_TRACK_WGS_JSON, arr.toString())
                .putExtra(MockLocationService.EXTRA_RUN_MODE, RouteSimulator.MODE_LOOP)
                .putExtra(MockLocationService.EXTRA_TARGET_M, 200.0)
                .putExtra(MockLocationService.EXTRA_BASE_SPEED, 2.0)
                .putExtra(MockLocationService.EXTRA_PACE_JITTER, 0.0)
                .putExtra(MockLocationService.EXTRA_ROUTE_JITTER, 0.0)
                .putExtra(MockLocationService.EXTRA_ALT, 55.0);
        ctx.startForegroundService(start);
        waitFor("service running", 6000, MockLocationService::isRouteRunning);
        final MockLocationService svc = MockLocationService.getInstance();
        waitFor("traveled > 3m", 10000, () -> MockLocationService.getInstance() != null
                && MockLocationService.getInstance().getTraveledM() > 3.0);
        Log.i(TAG, "started traveled=" + svc.getTraveledM());

        // 暂停
        ctx.startForegroundService(new Intent(ctx, MockLocationService.class)
                .setAction(MockLocationService.ACTION_PAUSE));
        waitFor("paused", 3000, () -> MockLocationService.getInstance() != null
                && MockLocationService.getInstance().getState() == MockLocationService.STATE_PAUSED);
        double pl = svc.getCurLatWgs(), pn = svc.getCurLngWgs();
        double pt = svc.getTraveledM(), pe = svc.getElapsedMs();
        Thread.sleep(1500);
        if (svc.getState() != MockLocationService.STATE_PAUSED) throw new AssertionError("state changed while paused");
        if (GeoMath.distanceMeters(pl, pn, svc.getCurLatWgs(), svc.getCurLngWgs()) > 0.001) {
            throw new AssertionError("position moved while paused");
        }
        if (Math.abs(svc.getTraveledM() - pt) > 0.001 || Math.abs(svc.getElapsedMs() - pe) > 2) {
            throw new AssertionError("progress advanced while paused");
        }
        Log.i(TAG, "paused held traveled=" + pt + " elapsedMs=" + pe);

        // 暂停中修改参数
        Intent upd = new Intent(ctx, MockLocationService.class)
                .setAction(MockLocationService.ACTION_UPDATE_PARAMS)
                .putExtra(MockLocationService.EXTRA_TARGET_M, 150.0)
                .putExtra(MockLocationService.EXTRA_BASE_SPEED, 4.0)
                .putExtra(MockLocationService.EXTRA_PACE_JITTER, 0.05)
                .putExtra(MockLocationService.EXTRA_ROUTE_JITTER, 2.0);
        ctx.startForegroundService(upd);
        Thread.sleep(500);
        if (svc.getState() != MockLocationService.STATE_PAUSED) throw new AssertionError("param update changed state");
        if (GeoMath.distanceMeters(pl, pn, svc.getCurLatWgs(), svc.getCurLngWgs()) > 0.001) {
            throw new AssertionError("param update moved position");
        }
        if (Math.abs(svc.getTraveledM() - pt) > 0.001) throw new AssertionError("param update changed traveled");
        Log.i(TAG, "params updated while paused ok");

        // 继续
        Intent resume = new Intent(ctx, MockLocationService.class)
                .setAction(MockLocationService.ACTION_RESUME)
                .putExtra(MockLocationService.EXTRA_TARGET_M, 150.0)
                .putExtra(MockLocationService.EXTRA_BASE_SPEED, 4.0)
                .putExtra(MockLocationService.EXTRA_PACE_JITTER, 0.05)
                .putExtra(MockLocationService.EXTRA_ROUTE_JITTER, 2.0);
        ctx.startForegroundService(resume);
        waitFor("resumed", 3000, () -> MockLocationService.getInstance() != null
                && MockLocationService.getInstance().getState() == MockLocationService.STATE_ROUTE);
        waitFor("progress after resume", 6000, () -> svc.getTraveledM() > pt + 0.5);
        double dist = GeoMath.distanceMeters(pl, pn, svc.getCurLatWgs(), svc.getCurLngWgs());
        Log.i(TAG, "resumed stepDist=" + dist + " traveled=" + svc.getTraveledM());
        if (dist > 10.0) throw new AssertionError("teleport after resume: " + dist + "m");
        if (svc.getTraveledM() < pt - 0.001) throw new AssertionError("traveled reset after resume");

        // 彻底退出
        ctx.startForegroundService(new Intent(ctx, MockLocationService.class)
                .setAction(MockLocationService.ACTION_STOP));
        waitFor("service stopped", 4000, () -> !MockLocationService.isRunning());
        Log.i(TAG, "full exit ok");
    }
}
