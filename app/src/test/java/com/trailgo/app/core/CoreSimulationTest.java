package com.trailgo.app.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class CoreSimulationTest {

    /** 开放多折线路线：特意让首尾相距不远（~80m），验证旧版容易误判闭环的场景 */
    private static List<CoordPoint> zigzagControl() {
        List<CoordPoint> pts = new ArrayList<>();
        pts.add(new CoordPoint(34.3730, 108.9070));
        pts.add(new CoordPoint(34.3736, 108.9078));
        pts.add(new CoordPoint(34.3744, 108.9074));
        pts.add(new CoordPoint(34.3751, 108.9083));
        pts.add(new CoordPoint(34.3755, 108.9076));
        return pts;
    }

    private static void assertNoTeleport(String label, Track track, int mode,
                                         double targetM, double speed, double paceJitter,
                                         double routeJitter, long seed, int maxTicks) {
        RouteSimulator sim = new RouteSimulator(track, mode, targetM, speed, paceJitter, routeJitter, seed);
        RouteSimulator.Result prev = sim.current();
        assertTrue(prev.lat > 0);
        int ticks = 0;
        double maxStepSeen = 0.0;
        while (!prev.finished && ticks < maxTicks) {
            RouteSimulator.Result cur = sim.advance(0.2);
            double groundStep = GeoMath.distanceMeters(prev.lat, prev.lng, cur.lat, cur.lng);
            maxStepSeen = Math.max(maxStepSeen, groundStep);
            // 任何 0.2s 间隔内，地面位移不得超过 baseSpeed * 0.2 的 3 倍 + 0.5m 容错（绝不可能有瞬移）
            double maxAllowed = speed * 0.2 * 3.0 + 0.5;
            if (groundStep > maxAllowed) {
                throw new AssertionError(label + " TELEPORT at tick " + ticks
                        + ": groundStep=" + groundStep + "m, maxAllowed=" + maxAllowed
                        + "m, traveled=" + cur.traveledM + ", bearing " + prev.bearingDeg + "->" + cur.bearingDeg);
            }
            // 单次推进弧长也不会倒退
            assertTrue(label + " traveled must be monotonic", cur.traveledM >= prev.traveledM - 1e-6);
            prev = cur;
            ticks++;
        }
        if (targetM > 0) {
            assertTrue(label + " should reach target within ticks=" + ticks + " target=" + targetM
                    + " traveled=" + prev.traveledM, prev.finished);
            assertEquals(label + " exact target distance", targetM, prev.traveledM, 0.01);
        }
        System.out.println(label + " OK: target=" + targetM + "m, maxStepPer0.2s="
                + String.format(java.util.Locale.US, "%.3f", maxStepSeen) + "m, ticks=" + ticks);
    }

    @Test
    public void pingPongNeverTeleportsAtTurnarounds() {
        List<CoordPoint> ctrl = zigzagControl();
        // 用稀疏控制点平滑曲线构建开放路线
        Track openTrack = Track.fromControlCurve(ctrl, false);
        // 跑足够长触发 3 次以上折返（目标 2km，路线约 500m）
        assertNoTeleport("PingPong-Spline", openTrack, RouteSimulator.MODE_PINGPONG,
                2000.0, 3.2, 0.15, 3.0, 12345L, 50000);
        // 关闭所有抖动也必须严格不瞬移且里程精确
        assertNoTeleport("PingPong-NoJitter", openTrack, RouteSimulator.MODE_PINGPONG,
                2000.0, 2.5, 0.0, 0.0, 999L, 50000);
        // 不限距离（target=0）长跑 3000 tick = 600 秒，多次折返
        assertNoTeleport("PingPong-Unlimited", openTrack, RouteSimulator.MODE_PINGPONG,
                0.0, 2.8, 0.12, 2.0, 777L, 3000);
    }

    @Test
    public void loopNeverTeleportsAcrossWrapSeam() {
        List<CoordPoint> ctrl = zigzagControl();
        // 首尾不相近（相差约 200m），循环模式自动平滑闭合，跨接缝必须连续
        Track loopTrack = Track.fromControlCurve(ctrl, true);
        assertTrue(loopTrack.isClosed());
        assertNoTeleport("Loop-AutoClose-Wrap", loopTrack, RouteSimulator.MODE_LOOP,
                5000.0, 3.0, 0.15, 4.0, 2024L, 80000);
        assertNoTeleport("Loop-NoJitter", loopTrack, RouteSimulator.MODE_LOOP,
                5000.0, 2.0, 0.0, 0.0, 2025L, 80000);
        // 不限距离连续多圈
        assertNoTeleport("Loop-Unlimited", loopTrack, RouteSimulator.MODE_LOOP,
                0.0, 3.3, 0.12, 3.0, 888L, 6000);
    }

    @Test
    public void stadiumLoopHasExactLapLengthAndSeamlessWrap() {
        Track stadium = Track.stadiumLoop(34.3730, 108.9070, 400.0);
        assertTrue(stadium.isClosed());
        assertEquals("stadium lap length 400m", 400.0, stadium.lengthM(), 0.1);
        // 直接跨接缝取样：s=399.95 与 s=0.05（即 400.05 取模）位置差应 ~0.1m
        CoordPoint a = stadium.sampleLatLng(399.9);
        CoordPoint b = stadium.sampleLatLng(400.1);
        double crossSeam = GeoMath.distanceMeters(a.lat, a.lng, b.lat, b.lng);
        assertEquals("cross seam 0.2m arc step", 0.2, crossSeam, 0.05);

        // 400m 操场循环跑 3km = 7.5 圈
        RouteSimulator sim = new RouteSimulator(stadium, RouteSimulator.MODE_LOOP,
                3000.0, 2.5, 0.08, 1.2, 42L);
        RouteSimulator.Result r = sim.current();
        while (!r.finished) {
            r = sim.advance(0.2);
        }
        assertEquals(3000.0, r.traveledM, 0.01);
        assertEquals(7.5, r.lapsDone, 0.01);
    }

    @Test
    public void finishKeepsPositionStationaryAfterCompletion() {
        Track t = Track.fromControlCurve(zigzagControl(), false);
        RouteSimulator sim = new RouteSimulator(t, RouteSimulator.MODE_PINGPONG,
                150.0, 2.0, 0.0, 1.5, 7L);
        RouteSimulator.Result r = sim.current();
        while (!r.finished) {
            r = sim.advance(0.1);
        }
        assertEquals(150.0, r.traveledM, 0.01);
        assertEquals(0.0, r.speedMps, 1e-9);
        // 完成后继续推进，位置完全不变（由服务保持在终点供定位，绝不跳回起点或真实位置）
        for (int i = 0; i < 50; i++) {
            RouteSimulator.Result after = sim.advance(0.2);
            assertEquals(r.lat, after.lat, 1e-12);
            assertEquals(r.lng, after.lng, 1e-12);
        }
    }

    @Test
    public void onceModeStopsAtRouteEndWithoutOvershoot() {
        Track t = Track.fromControlCurve(zigzagControl(), false);
        double L = t.lengthM();
        RouteSimulator sim = new RouteSimulator(t, RouteSimulator.MODE_ONCE,
                0.0, 2.0, 0.1, 1.0, 5L);
        RouteSimulator.Result r = sim.current();
        RouteSimulator.Result prev = r;
        while (!r.finished) {
            r = sim.advance(0.1);
            double step = GeoMath.distanceMeters(prev.lat, prev.lng, r.lat, r.lng);
            assertTrue("once step too large: " + step, step < 2.0);
            prev = r;
        }
        assertEquals(L, r.traveledM, 0.5);
    }

    @Test
    public void coordConversionsRoundTripAndRejectZeroIsland() throws Exception {
        double[] bd = GeoMath.wgs2bd(108.9070, 34.3730);
        double[] wgsBack = GeoMath.bd2wgs(bd[0], bd[1]);
        assertEquals(108.9070, wgsBack[0], 1e-5);
        assertEquals(34.3730, wgsBack[1], 1e-5);
        double[] gcj = GeoMath.wgs2gcj(108.9070, 34.3730);
        double[] wgsBack2 = GeoMath.gcj2wgs(gcj[0], gcj[1]);
        assertEquals(108.9070, wgsBack2[0], 1e-7);
        assertEquals(34.3730, wgsBack2[1], 1e-7);
        assertFalse(GeoMath.isValidLatLng(-0.0018, 0.0011));
        assertTrue(GeoMath.isValidLatLng(34.3730, 108.9070));

        List<CoordPoint> path = new ArrayList<>();
        path.add(new CoordPoint(34.3730, 108.9070));
        path.add(new CoordPoint(34.3740, 108.9080));
        path.add(new CoordPoint(34.3750, 108.9075));
        String gpx = GpxCodec.toGpx("测试路线 & A", path);
        List<CoordPoint> parsed = GpxCodec.parse(new ByteArrayInputStream(
                gpx.getBytes(StandardCharsets.UTF_8)));
        assertEquals(path.size(), parsed.size());
        for (int i = 0; i < path.size(); i++) {
            assertEquals(path.get(i).lat, parsed.get(i).lat, 1e-6);
            assertEquals(path.get(i).lng, parsed.get(i).lng, 1e-6);
        }
    }

    @Test
    public void pauseThenUpdateParamsThenResumeKeepsPositionContinuous() {
        Track t = Track.fromControlCurve(zigzagControl(), true);
        RouteSimulator sim = new RouteSimulator(t, RouteSimulator.MODE_LOOP,
                1000.0, 2.0, 0.0, 0.0, 11L);
        RouteSimulator.Result prev = sim.current();
        for (int i = 0; i < 200; i++) {
            prev = sim.advance(0.1);
        }
        assertTrue(prev.traveledM > 10.0);

        // 暂停期间服务不调用 advance：位置、里程、时间完全冻结
        for (int i = 0; i < 30; i++) {
            RouteSimulator.Result held = sim.current();
            assertEquals(prev.lat, held.lat, 1e-12);
            assertEquals(prev.lng, held.lng, 1e-12);
            assertEquals(prev.traveledM, held.traveledM, 1e-9);
            assertEquals(prev.elapsedMs, held.elapsedMs);
        }

        // 暂停中修改速度、配速抖动、目标与横向抖动：当前位置不变
        sim.updateParameters(1500.0, 3.3, 0.12, 3.0);
        RouteSimulator.Result afterUpdate = sim.current();
        assertEquals(prev.lat, afterUpdate.lat, 1e-12);
        assertEquals(prev.lng, afterUpdate.lng, 1e-12);
        assertEquals(prev.traveledM, afterUpdate.traveledM, 1e-9);
        assertEquals(1500.0, afterUpdate.targetM, 1e-9);

        // 继续：第一步位移受新速度与平滑横向抖动约束，绝不瞬移；随后达到新目标
        RouteSimulator.Result last = afterUpdate;
        double maxStep = 0.0;
        while (!last.finished) {
            RouteSimulator.Result cur = sim.advance(0.1);
            double step = GeoMath.distanceMeters(last.lat, last.lng, cur.lat, cur.lng);
            maxStep = Math.max(maxStep, step);
            assertTrue("resume teleport step=" + step, step < 3.3 * 0.1 * 3.0 + 0.5);
            last = cur;
        }
        assertEquals(1500.0, last.traveledM, 0.01);
        System.out.println("Pause/update/resume OK maxStep=" + maxStep);
    }

    @Test
    public void finishedHoldCanContinueWhenTargetRaisedWithoutTeleport() {
        Track t = Track.stadiumLoop(34.3730, 108.9070, 400.0);
        RouteSimulator sim = new RouteSimulator(t, RouteSimulator.MODE_LOOP,
                100.0, 2.0, 0.0, 0.0, 3L);
        RouteSimulator.Result r = sim.current();
        while (!r.finished) {
            r = sim.advance(0.1);
        }
        assertEquals(100.0, r.traveledM, 0.01);
        for (int i = 0; i < 10; i++) {
            RouteSimulator.Result held = sim.advance(0.2);
            assertEquals(r.lat, held.lat, 1e-12);
            assertEquals(r.lng, held.lng, 1e-12);
        }

        sim.updateParameters(200.0, 3.3, 0.0, 0.0);
        RouteSimulator.Result cont = sim.current();
        assertEquals(r.lat, cont.lat, 1e-12);
        assertEquals(r.lng, cont.lng, 1e-12);
        assertFalse(sim.isFinished());

        RouteSimulator.Result last = cont;
        while (!last.finished) {
            RouteSimulator.Result cur = sim.advance(0.1);
            double step = GeoMath.distanceMeters(last.lat, last.lng, cur.lat, cur.lng);
            assertTrue("continue teleport step=" + step, step < 3.3 * 0.1 * 3.0 + 0.5);
            last = cur;
        }
        assertEquals(200.0, last.traveledM, 0.01);
    }
}
