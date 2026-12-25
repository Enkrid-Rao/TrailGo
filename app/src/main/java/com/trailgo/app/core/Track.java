package com.trailgo.app.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 弧长参数化的连续路径。
 *
 * <p>内部在起点局部平面坐标系（东向 east 米、北向 north 米）下均匀采样。
 * 对外通过 {@link #sample(double)} 按弧长 s 线性插值取样，因此只要弧长 s 连续变化，
 * 位置 east/north 必然连续，不会出现任何坐标瞬移。</p>
 */
public final class Track {
    public static final class Sample {
        public final double east;
        public final double north;
        public final double bearingDeg;

        Sample(double east, double north, double bearingDeg) {
            this.east = east;
            this.north = north;
            this.bearingDeg = bearingDeg;
        }
    }

    private static final double M_PER_DEG_LAT = 111132.0;

    private final double lat0;
    private final double lng0;
    private final double metersPerDegLng;
    private final double[] ex;
    private final double[] ny;
    private final int count;
    private final double dsEff;
    private final double lengthM;
    private final boolean closed;

    private Track(double lat0, double lng0, double[] ex, double[] ny, boolean closed) {
        this.lat0 = lat0;
        this.lng0 = lng0;
        this.metersPerDegLng = 111320.0 * Math.max(0.05, Math.cos(Math.toRadians(lat0)));
        this.closed = closed;
        this.ex = ex;
        this.ny = ny;
        this.count = ex.length;
        double segSum = 0.0;
        for (int i = 0; i < (closed ? count : count - 1); i++) {
            int j = closed ? (i + 1) % count : i + 1;
            segSum += Math.hypot(ex[j] - ex[i], ny[j] - ny[i]);
        }
        this.lengthM = Math.max(0.01, segSum);
        this.dsEff = closed ? lengthM / count : lengthM / Math.max(1, count - 1);
    }

    public double lengthM() {
        return lengthM;
    }

    public boolean isClosed() {
        return closed;
    }

    public int pointCount() {
        return count;
    }

    /**
     * 按弧长取样。s 对闭合路径自动按周长取模，对开放路径自动夹取到 [0, lengthM]。
     */
    public Sample sample(double s) {
        double sm;
        int i0, i1;
        double t;
        if (closed) {
            double m = s % lengthM;
            if (m < 0) {
                m += lengthM;
            }
            double f = m / dsEff;
            int fl = (int) Math.floor(f);
            i0 = ((fl % count) + count) % count;
            i1 = (i0 + 1) % count;
            t = Math.max(0.0, Math.min(1.0, f - fl));
        } else {
            sm = Math.max(0.0, Math.min(lengthM, s));
            double f = dsEff > 1e-9 ? sm / dsEff : 0.0;
            int fl = (int) Math.floor(f);
            i0 = Math.max(0, Math.min(count - 1, fl));
            i1 = Math.min(count - 1, i0 + 1);
            t = Math.max(0.0, Math.min(1.0, f - i0));
        }

        double e = ex[i0] + (ex[i1] - ex[i0]) * t;
        double n = ny[i0] + (ny[i1] - ny[i0]) * t;

        int w = Math.max(1, (int) Math.round(3.0 / dsEff));
        int a, b;
        if (closed) {
            a = (((i0 - w) % count) + count) % count;
            b = (i0 + w) % count;
        } else {
            a = Math.max(0, i0 - w);
            b = Math.min(count - 1, i0 + w);
        }
        double dE = ex[b] - ex[a];
        double dN = ny[b] - ny[a];
        double bearing = (Math.hypot(dE, dN) > 1e-6)
                ? (Math.toDegrees(Math.atan2(dE, dN)) + 360.0) % 360.0
                : 0.0;
        return new Sample(e, n, bearing);
    }

    public double[] localToLatLng(double east, double north) {
        double lat = lat0 + north / M_PER_DEG_LAT;
        double lng = lng0 + east / metersPerDegLng;
        return new double[]{lat, lng};
    }

    public CoordPoint sampleLatLng(double s) {
        Sample sm = sample(s);
        double[] ll = localToLatLng(sm.east, sm.north);
        return new CoordPoint(ll[0], ll[1]);
    }

    /**
     * 通过稀疏控制点生成平滑曲线（向心 Catmull-Rom 样条）。
     *
     * @param closed 为 true 时使用周期样条首尾无缝衔接（周期 C1 连续，不需要首尾控制点重合）
     */
    public static Track fromControlCurve(List<CoordPoint> pointsWgs, boolean closed) {
        List<CoordPoint> dedup = dedupPoints(pointsWgs, closed);
        if (dedup.size() < 2) {
            throw new IllegalArgumentException("need at least 2 distinct control points");
        }

        double lat0 = dedup.get(0).lat;
        double lng0 = dedup.get(0).lng;
        double mPerLng = 111320.0 * Math.max(0.05, Math.cos(Math.toRadians(lat0)));
        List<double[]> knots = new ArrayList<>(dedup.size());
        for (CoordPoint p : dedup) {
            knots.add(new double[]{(p.lng - lng0) * mPerLng, (p.lat - lat0) * M_PER_DEG_LAT});
        }

        // 仅 2 个控制点又要闭环时，构造一个以两点连线为主轴的平滑椭圆环
        if (closed && knots.size() == 2) {
            double[] a = knots.get(0);
            double[] b = knots.get(1);
            double mx = (a[0] + b[0]) / 2, my = (a[1] + b[1]) / 2;
            double dx = b[0] - a[0], dy = b[1] - a[1];
            double len = Math.max(10.0, Math.hypot(dx, dy));
            double ux = dx / Math.hypot(dx, dy), uy = dy / Math.hypot(dx, dy);
            double minorHalf = len * 0.25;
            List<double[]> ring = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                double th = 2 * Math.PI * i / 24.0;
                double along = (len / 2) * Math.cos(th);
                double perp = minorHalf * Math.sin(th);
                ring.add(new double[]{mx + ux * along - uy * perp, my + uy * along + ux * perp});
            }
            return buildFromLocalKnots(lat0, lng0, mPerLng, ring, true);
        }

        List<double[]> dense = new ArrayList<>();
        if (closed) {
            int n = knots.size();
            for (int i = 0; i < n; i++) {
                double[] p0 = knots.get((i - 1 + n) % n);
                double[] p1 = knots.get(i);
                double[] p2 = knots.get((i + 1) % n);
                double[] p3 = knots.get((i + 2) % n);
                appendSplineSegment(dense, p0, p1, p2, p3);
            }
        } else {
            int n = knots.size();
            for (int i = 0; i < n - 1; i++) {
                double[] p0 = knots.get(Math.max(0, i - 1));
                double[] p1 = knots.get(i);
                double[] p2 = knots.get(i + 1);
                double[] p3 = knots.get(Math.min(n - 1, i + 2));
                appendSplineSegment(dense, p0, p1, p2, p3);
            }
        }
        return buildFromLocalKnots(lat0, lng0, mPerLng, dense, closed);
    }

    private static Track buildFromLocalKnots(double lat0, double lng0, double mPerLng,
                                             List<double[]> localEN, boolean closed) {
        List<CoordPoint> wgs = new ArrayList<>(localEN.size());
        for (double[] en : localEN) {
            wgs.add(new CoordPoint(lat0 + en[1] / M_PER_DEG_LAT, lng0 + en[0] / mPerLng));
        }
        return fromDensePath(wgs, closed);
    }

    /**
     * 从密集折线（如百度道路规划返回的路径点）构建路径：去重、按约 1m 弧长重采样、平滑尖角。
     */
    public static Track fromDensePath(List<CoordPoint> pointsWgs, boolean closed) {
        List<CoordPoint> dedup = dedupPoints(pointsWgs, closed);
        if (dedup.size() < 2) {
            throw new IllegalArgumentException("path needs at least 2 distinct points");
        }

        final double lat0 = dedup.get(0).lat;
        final double lng0 = dedup.get(0).lng;
        final double mPerLng = 111320.0 * Math.max(0.05, Math.cos(Math.toRadians(lat0)));
        List<double[]> clean = new ArrayList<>(dedup.size());
        for (CoordPoint p : dedup) {
            clean.add(new double[]{(p.lng - lng0) * mPerLng, (p.lat - lat0) * M_PER_DEG_LAT});
        }

        int n = clean.size();
        double total = 0.0;
        for (int i = 0; i < (closed ? n : n - 1); i++) {
            double[] a = clean.get(i);
            double[] b = clean.get((i + 1) % n);
            total += Math.hypot(b[0] - a[0], b[1] - a[1]);
        }
        if (total < 0.5) {
            throw new IllegalArgumentException("path length is near zero");
        }

        final double targetDs = 1.0;
        int m = Math.max(closed ? 8 : 2, (int) Math.round(total / targetDs));
        double stepLen = total / m;
        double[] resE = new double[m];
        double[] resN = new double[m];

        int segIdx = 0;
        double segStartDist = 0.0;
        for (int j = 0; j < m; j++) {
            double targetDist = closed ? j * stepLen : Math.min(total, j * stepLen);
            while (segIdx < n - 1) {
                double[] a = clean.get(segIdx);
                double[] b = clean.get(segIdx + 1);
                double segL = Math.hypot(b[0] - a[0], b[1] - a[1]);
                if (segStartDist + segL >= targetDist - 1e-9) {
                    break;
                }
                segStartDist += segL;
                segIdx++;
            }
            int bIdx = closed ? (segIdx + 1) % n : Math.min(n - 1, segIdx + 1);
            double[] a = clean.get(segIdx);
            double[] b = clean.get(bIdx);
            double segL = Math.hypot(b[0] - a[0], b[1] - a[1]);
            double t = segL > 1e-9
                    ? Math.max(0.0, Math.min(1.0, (targetDist - segStartDist) / segL)) : 0.0;
            resE[j] = a[0] + (b[0] - a[0]) * t;
            resN[j] = a[1] + (b[1] - a[1]) * t;
        }
        if (!closed) {
            resE[m - 1] = clean.get(n - 1)[0];
            resN[m - 1] = clean.get(n - 1)[1];
        }

        // 闭合路径在接缝两侧做周期窗口平滑，保证接缝位置与切线都连续
        double[] smE = new double[m];
        double[] smN = new double[m];
        int radius = Math.min(3, Math.max(0, m / 20));
        for (int i = 0; i < m; i++) {
            double se = 0, sn = 0;
            int cnt = 0;
            for (int d = -radius; d <= radius; d++) {
                if (closed) {
                    int idx = ((i + d) % m + m) % m;
                    se += resE[idx];
                    sn += resN[idx];
                    cnt++;
                } else {
                    int idx = i + d;
                    if (idx >= 0 && idx < m) {
                        se += resE[idx];
                        sn += resN[idx];
                        cnt++;
                    }
                }
            }
            smE[i] = se / cnt;
            smN[i] = sn / cnt;
        }
        if (!closed) {
            smE[0] = clean.get(0)[0];
            smN[0] = clean.get(0)[1];
            smE[m - 1] = clean.get(n - 1)[0];
            smN[m - 1] = clean.get(n - 1)[1];
        }

        return new Track(lat0, lng0, smE, smN, closed);
    }

    /**
     * 生成指定单圈周长的标准田径场形状（两条直道 + 两个半圆弯道）闭合跑道。
     * 周长精确校准到 lapMeters（误差 &lt; 0.1m）。
     */
    public static Track stadiumLoop(double centerLat, double centerLng, double lapMeters) {
        double k = 1.15;
        double r = lapMeters / (2 * Math.PI + 2 * k);
        double s = k * r;
        Track t1 = stadiumShape(centerLat, centerLng, r, s);
        // 用实测周长比例直接修正直道长 s 与弯道半径 r 后重建，避免二次重采样引入误差
        double ratio = lapMeters / t1.lengthM();
        return stadiumShape(centerLat, centerLng, r * ratio, s * ratio);
    }

    private static Track stadiumShape(double centerLat, double centerLng, double r, double s) {
        List<CoordPoint> pts = new ArrayList<>();
        int nStraight = Math.max(6, (int) Math.round(s / 2.5));
        for (int i = 0; i < nStraight; i++) {
            double x = -s / 2 + s * i / nStraight;
            pts.add(localENToWgs(centerLat, centerLng, x, -r));
        }
        int nArc = Math.max(16, (int) Math.round(Math.PI * r / 1.5));
        for (int i = 0; i < nArc; i++) {
            double th = -Math.PI / 2 + Math.PI * i / nArc;
            pts.add(localENToWgs(centerLat, centerLng, s / 2 + r * Math.cos(th), r * Math.sin(th)));
        }
        for (int i = 0; i < nStraight; i++) {
            double x = s / 2 - s * i / nStraight;
            pts.add(localENToWgs(centerLat, centerLng, x, r));
        }
        for (int i = 0; i < nArc; i++) {
            double th = Math.PI / 2 + Math.PI * i / nArc;
            pts.add(localENToWgs(centerLat, centerLng, -s / 2 + r * Math.cos(th), r * Math.sin(th)));
        }
        return fromDensePath(pts, true);
    }

    private static List<CoordPoint> dedupPoints(List<CoordPoint> points, boolean closed) {
        List<CoordPoint> out = new ArrayList<>();
        if (points == null) {
            return out;
        }
        for (CoordPoint p : points) {
            if (out.isEmpty() || GeoMath.distanceMeters(out.get(out.size() - 1).lat, out.get(out.size() - 1).lng,
                    p.lat, p.lng) >= 0.2) {
                out.add(p);
            }
        }
        if (closed && out.size() >= 3) {
            CoordPoint first = out.get(0);
            CoordPoint last = out.get(out.size() - 1);
            if (GeoMath.distanceMeters(first.lat, first.lng, last.lat, last.lng) < 0.5) {
                out.remove(out.size() - 1);
            }
        }
        return out;
    }

    private static CoordPoint localENToWgs(double lat0, double lng0, double east, double north) {
        double mPerLng = 111320.0 * Math.max(0.05, Math.cos(Math.toRadians(lat0)));
        return new CoordPoint(lat0 + north / M_PER_DEG_LAT, lng0 + east / mPerLng);
    }

    private static void appendSplineSegment(List<double[]> out, double[] p0, double[] p1, double[] p2, double[] p3) {
        final double alpha = 0.5;
        double t0 = 0.0;
        double t1 = t0 + Math.pow(Math.max(1e-4, Math.hypot(p1[0] - p0[0], p1[1] - p0[1])), alpha);
        double t2 = t1 + Math.pow(Math.max(1e-4, Math.hypot(p2[0] - p1[0], p2[1] - p1[1])), alpha);
        double t3 = t2 + Math.pow(Math.max(1e-4, Math.hypot(p3[0] - p2[0], p3[1] - p2[1])), alpha);
        double chord = Math.hypot(p2[0] - p1[0], p2[1] - p1[1]);
        int steps = Math.max(6, Math.min(64, (int) Math.round(chord / 3.0)));
        for (int i = 0; i < steps; i++) {
            double t = t1 + (t2 - t1) * i / steps;
            double[] a1 = lerp2(p0, p1, (t1 - t) / (t1 - t0), (t - t0) / (t1 - t0));
            double[] a2 = lerp2(p1, p2, (t2 - t) / (t2 - t1), (t - t1) / (t2 - t1));
            double[] a3 = lerp2(p2, p3, (t3 - t) / (t3 - t2), (t - t2) / (t3 - t2));
            double[] b1 = lerp2(a1, a2, (t2 - t) / (t2 - t0), (t - t0) / (t2 - t0));
            double[] b2 = lerp2(a2, a3, (t3 - t) / (t3 - t1), (t - t1) / (t3 - t1));
            out.add(lerp2(b1, b2, (t2 - t) / (t2 - t1), (t - t1) / (t2 - t1)));
        }
    }

    private static double[] lerp2(double[] a, double[] b, double wa, double wb) {
        return new double[]{a[0] * wa + b[0] * wb, a[1] * wa + b[1] * wb};
    }
}
