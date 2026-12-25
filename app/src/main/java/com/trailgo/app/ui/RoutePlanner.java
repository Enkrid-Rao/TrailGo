package com.trailgo.app.ui;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.baidu.mapapi.model.LatLng;
import com.baidu.mapapi.search.core.SearchResult;
import com.baidu.mapapi.search.route.BikingRouteLine;
import com.baidu.mapapi.search.route.BikingRoutePlanOption;
import com.baidu.mapapi.search.route.BikingRouteResult;
import com.baidu.mapapi.search.route.DrivingRouteResult;
import com.baidu.mapapi.search.route.IndoorRouteResult;
import com.baidu.mapapi.search.route.IntegralRouteResult;
import com.baidu.mapapi.search.route.MassTransitRouteResult;
import com.baidu.mapapi.search.route.OnGetRoutePlanResultListener;
import com.baidu.mapapi.search.route.PlanNode;
import com.baidu.mapapi.search.route.RoutePlanSearch;
import com.baidu.mapapi.search.route.TransitRouteResult;
import com.baidu.mapapi.search.route.WalkingRouteLine;
import com.baidu.mapapi.search.route.WalkingRoutePlanOption;
import com.baidu.mapapi.search.route.WalkingRouteResult;
import com.elvishew.xlog.XLog;
import com.trailgo.app.core.CoordPoint;
import com.trailgo.app.core.GeoMath;
import com.trailgo.app.core.Track;

import java.util.ArrayList;
import java.util.List;

/**
 * 路线生成器：优先用百度骑行路线规划把控制点沿真实道路连接（循环跑自动补回程道路闭环），
 * 网络或接口不可用时回退为本地平滑曲线，保证路线始终可生成。
 */
public class RoutePlanner {
    public interface Callback {
        /**
         * @param permissionBlocked 地图 Key 未开通路线规划权限（PERMISSION_UNFINISHED / KEY_ERROR）
         */
        void onGenerated(List<CoordPoint> trackWgs, boolean usedRoad, String message,
                         boolean permissionBlocked);
    }

    private static final int MAX_CHUNK_WAYPOINTS = 8;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private int mCurrentToken = 0;
    private RoutePlanSearch mActiveSearch;

    public RoutePlanner(Context context) {
    }

    public void cancelPending() {
        mCurrentToken++;
        destroyActiveSearch();
    }

    public void release() {
        cancelPending();
    }

    private static final class Session {
        int token;
        List<List<LatLng>> segments;
        int index = 0;
        List<LatLng> accBd = new ArrayList<>();
        boolean failed = false;
        boolean closedLoop;
        boolean returnLegRunning = false;
        boolean walkingTried = false;
        boolean permissionBlocked = false;
        List<LatLng> currentSeg;
        Callback cb;
    }

    public void generate(List<LatLng> controlBd, boolean roadSnap, boolean closedLoop, Callback cb) {
        cancelPending();
        final int token = mCurrentToken;

        if (controlBd == null || controlBd.size() < 2) {
            post(() -> cb.onGenerated(new ArrayList<>(), false, "至少需要 2 个控制点", false));
            return;
        }

        if (!roadSnap) {
            List<CoordPoint> local = buildLocalSmoothWgs(controlBd, closedLoop);
            post(() -> cb.onGenerated(local, false, "自由平滑连线", false));
            return;
        }

        List<List<LatLng>> segments = new ArrayList<>();
        int n = controlBd.size();
        int startIdx = 0;
        while (startIdx < n - 1) {
            int endIdx = Math.min(n - 1, startIdx + MAX_CHUNK_WAYPOINTS + 1);
            List<LatLng> seg = new ArrayList<>();
            for (int i = startIdx; i <= endIdx; i++) {
                seg.add(controlBd.get(i));
            }
            segments.add(seg);
            startIdx = endIdx;
        }

        Session s = new Session();
        s.token = token;
        s.segments = segments;
        s.closedLoop = closedLoop;
        s.cb = cb;
        runNext(s);
    }

    private void runNext(Session s) {
        if (s.token != mCurrentToken) {
            return;
        }
        destroyActiveSearch();

        if (s.returnLegRunning) {
            finish(s);
            return;
        }

        if (s.index >= s.segments.size()) {
            if (s.closedLoop && !s.accBd.isEmpty()) {
                LatLng first = s.accBd.get(0);
                LatLng last = s.accBd.get(s.accBd.size() - 1);
                double gap = GeoMath.distanceMeters(first.latitude, first.longitude, last.latitude, last.longitude);
                if (gap > 20.0) {
                    s.returnLegRunning = true;
                    List<LatLng> returnSeg = new ArrayList<>();
                    returnSeg.add(last);
                    returnSeg.add(first);
                    executeSegment(s, returnSeg, true);
                    return;
                }
            }
            finish(s);
            return;
        }

        List<LatLng> seg = s.segments.get(s.index);
        s.index++;
        executeSegment(s, seg, false);
    }

    private void executeSegment(Session s, List<LatLng> seg, final boolean isReturnLeg) {
        s.currentSeg = seg;
        s.walkingTried = false;
        final RoutePlanSearch search = RoutePlanSearch.newInstance();
        mActiveSearch = search;

        search.setOnGetRoutePlanResultListener(new OnGetRoutePlanResultListener() {
            @Override
            public void onGetBikingRouteResult(BikingRouteResult result) {
                if (s.token != mCurrentToken) {
                    return;
                }
                destroyActiveSearch();
                List<LatLng> segPts = extractPoints(result);
                if (segPts.size() < 2) {
                    SearchResult.ERRORNO err = result == null ? null : result.error;
                    XLog.i("RoutePlanner biking failed: error=" + err + " segSize=" + seg.size());
                    if (err == SearchResult.ERRORNO.PERMISSION_UNFINISHED
                            || err == SearchResult.ERRORNO.KEY_ERROR) {
                        s.permissionBlocked = true;
                    }
                    if (seg.size() == 2 && !s.walkingTried) {
                        requestWalkingFallback(s, seg);
                    } else {
                        s.failed = true;
                        appendBdPoints(s.accBd, seg);
                        runNext(s);
                    }
                    return;
                }
                appendBdPoints(s.accBd, segPts);
                runNext(s);
            }

            @Override
            public void onGetWalkingRouteResult(WalkingRouteResult result) {
                if (s.token != mCurrentToken || !s.walkingTried) {
                    return;
                }
                destroyActiveSearch();
                List<LatLng> segPts = extractWalkingPoints(result);
                SearchResult.ERRORNO werr = result == null ? null : result.error;
                XLog.i("RoutePlanner walking fallback: error=" + werr + " pts=" + segPts.size());
                if (werr == SearchResult.ERRORNO.PERMISSION_UNFINISHED
                        || werr == SearchResult.ERRORNO.KEY_ERROR) {
                    s.permissionBlocked = true;
                }
                if (segPts.size() < 2) {
                    s.failed = true;
                    appendBdPoints(s.accBd, seg);
                } else {
                    appendBdPoints(s.accBd, segPts);
                }
                runNext(s);
            }

            @Override
            public void onGetTransitRouteResult(TransitRouteResult result) {
            }

            @Override
            public void onGetMassTransitRouteResult(MassTransitRouteResult result) {
            }

            @Override
            public void onGetDrivingRouteResult(DrivingRouteResult result) {
            }

            @Override
            public void onGetIndoorRouteResult(IndoorRouteResult result) {
            }

            @Override
            public void onGetIntegralRouteResult(IntegralRouteResult result) {
            }
        });

        try {
            BikingRoutePlanOption option = new BikingRoutePlanOption()
                    .from(PlanNode.withLocation(seg.get(0)))
                    .to(PlanNode.withLocation(seg.get(seg.size() - 1)));
            if (!isReturnLeg && seg.size() > 2) {
                List<PlanNode> wayPoints = new ArrayList<>();
                for (int i = 1; i < seg.size() - 1; i++) {
                    wayPoints.add(PlanNode.withLocation(seg.get(i)));
                }
                option.passBy(wayPoints);
            }
            boolean started = search.bikingSearch(option);
            if (!started) {
                destroyActiveSearch();
                s.failed = true;
                appendBdPoints(s.accBd, seg);
                runNext(s);
            }
        } catch (Exception e) {
            destroyActiveSearch();
            s.failed = true;
            appendBdPoints(s.accBd, seg);
            runNext(s);
        }
    }

    private void requestWalkingFallback(Session s, List<LatLng> seg) {
        s.walkingTried = true;
        s.currentSeg = seg;
        final RoutePlanSearch search = RoutePlanSearch.newInstance();
        mActiveSearch = search;
        search.setOnGetRoutePlanResultListener(new OnGetRoutePlanResultListener() {
            @Override
            public void onGetBikingRouteResult(BikingRouteResult result) {
            }

            @Override
            public void onGetWalkingRouteResult(WalkingRouteResult result) {
                if (s.token != mCurrentToken) {
                    return;
                }
                destroyActiveSearch();
                List<LatLng> segPts = extractWalkingPoints(result);
                SearchResult.ERRORNO werr = result == null ? null : result.error;
                XLog.i("RoutePlanner walking fallback: error=" + werr + " pts=" + segPts.size());
                if (werr == SearchResult.ERRORNO.PERMISSION_UNFINISHED
                        || werr == SearchResult.ERRORNO.KEY_ERROR) {
                    s.permissionBlocked = true;
                }
                if (segPts.size() < 2) {
                    s.failed = true;
                    appendBdPoints(s.accBd, seg);
                } else {
                    appendBdPoints(s.accBd, segPts);
                }
                runNext(s);
            }

            @Override
            public void onGetTransitRouteResult(TransitRouteResult result) {
            }

            @Override
            public void onGetMassTransitRouteResult(MassTransitRouteResult result) {
            }

            @Override
            public void onGetDrivingRouteResult(DrivingRouteResult result) {
            }

            @Override
            public void onGetIndoorRouteResult(IndoorRouteResult result) {
            }

            @Override
            public void onGetIntegralRouteResult(IntegralRouteResult result) {
            }
        });
        try {
            boolean started = search.walkingSearch(new WalkingRoutePlanOption()
                    .from(PlanNode.withLocation(seg.get(0)))
                    .to(PlanNode.withLocation(seg.get(seg.size() - 1))));
            if (!started) {
                destroyActiveSearch();
                s.failed = true;
                appendBdPoints(s.accBd, seg);
                runNext(s);
            }
        } catch (Exception e) {
            destroyActiveSearch();
            s.failed = true;
            appendBdPoints(s.accBd, seg);
            runNext(s);
        }
    }

    private List<LatLng> extractWalkingPoints(WalkingRouteResult result) {
        List<LatLng> out = new ArrayList<>();
        if (result == null || result.error != SearchResult.ERRORNO.NO_ERROR) {
            return out;
        }
        List<WalkingRouteLine> lines = result.getRouteLines();
        if (lines == null || lines.isEmpty()) {
            return out;
        }
        List<WalkingRouteLine.WalkingStep> steps = lines.get(0).getAllStep();
        if (steps == null) {
            return out;
        }
        for (WalkingRouteLine.WalkingStep step : steps) {
            if (step != null && step.getWayPoints() != null) {
                appendBdPoints(out, step.getWayPoints());
            }
        }
        return out;
    }

    private void finish(Session s) {
        if (s.token != mCurrentToken) {
            return;
        }
        if (s.accBd.size() < 2) {
            s.cb.onGenerated(new ArrayList<>(), false, "路线生成失败，请更换点位重试", s.permissionBlocked);
            return;
        }
        List<CoordPoint> wgs = new ArrayList<>(s.accBd.size());
        for (LatLng p : s.accBd) {
            double[] w = GeoMath.bd2wgs(p.longitude, p.latitude);
            wgs.add(new CoordPoint(w[1], w[0]));
        }
        String msg;
        if (s.permissionBlocked) {
            msg = "当前地图密钥未开通路线规划，已用平滑连线";
        } else if (s.failed) {
            msg = "部分路段道路规划不可用，已平滑补齐";
        } else {
            msg = "已贴合道路生成";
        }
        s.cb.onGenerated(wgs, !s.failed, msg, s.permissionBlocked);
    }

    private List<CoordPoint> buildLocalSmoothWgs(List<LatLng> controlBd, boolean closedLoop) {
        List<CoordPoint> wgsCtrl = new ArrayList<>();
        for (LatLng p : controlBd) {
            double[] w = GeoMath.bd2wgs(p.longitude, p.latitude);
            wgsCtrl.add(new CoordPoint(w[1], w[0]));
        }
        try {
            Track t = Track.fromControlCurve(wgsCtrl, closedLoop);
            List<CoordPoint> out = new ArrayList<>();
            int samples = Math.max(64, (int) Math.min(2000, t.lengthM() / 3.0));
            int endCount = closedLoop ? samples : samples + 1;
            for (int i = 0; i < endCount; i++) {
                double s = t.lengthM() * i / samples;
                out.add(t.sampleLatLng(s));
            }
            return out;
        } catch (Exception e) {
            return wgsCtrl;
        }
    }

    private List<LatLng> extractPoints(BikingRouteResult result) {
        List<LatLng> out = new ArrayList<>();
        if (result == null || result.error != SearchResult.ERRORNO.NO_ERROR) {
            return out;
        }
        List<BikingRouteLine> lines = result.getRouteLines();
        if (lines == null || lines.isEmpty()) {
            return out;
        }
        BikingRouteLine line = lines.get(0);
        List<BikingRouteLine.BikingStep> steps = line.getAllStep();
        if (steps == null || steps.isEmpty()) {
            return out;
        }
        for (BikingRouteLine.BikingStep step : steps) {
            if (step == null || step.getWayPoints() == null) {
                continue;
            }
            appendBdPoints(out, step.getWayPoints());
        }
        return out;
    }

    private static void appendBdPoints(List<LatLng> dest, List<LatLng> src) {
        for (LatLng p : src) {
            if (p == null) continue;
            if (!dest.isEmpty()) {
                LatLng last = dest.get(dest.size() - 1);
                if (GeoMath.distanceMeters(last.latitude, last.longitude, p.latitude, p.longitude) < 0.5) {
                    continue;
                }
            }
            dest.add(p);
        }
    }

    private void destroyActiveSearch() {
        if (mActiveSearch != null) {
            try {
                mActiveSearch.destroy();
            } catch (Exception ignored) {
            }
            mActiveSearch = null;
        }
    }

    private void post(Runnable r) {
        mMainHandler.post(r);
    }
}
