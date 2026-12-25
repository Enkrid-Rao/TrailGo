package com.trailgo.app.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

import com.trailgo.app.core.CoordPoint;
import com.trailgo.app.core.RouteSimulator;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 路线预设与收藏位置的持久化存储（SharedPreferences + JSON）。 */
public class PresetStore {
    public static final class RoutePreset {
        public String id;
        public String name;
        public int runMode = RouteSimulator.MODE_LOOP;
        public double targetKm = 3.0;      // 0 = 不限距离
        public double baseSpeed = 2.5;
        public double paceJitterPct = 10.0;
        public double routeJitterM = 1.5;
        public boolean roadSnap = true;
        /** 控制点 BD09：每项 [lat, lng]（用于地图编辑与显示序号标记） */
        public List<double[]> controlBd = new ArrayList<>();
        /** 已生成的密集轨迹 WGS84：每项 [lat, lng]（直接用于模拟，无需再次道路规划） */
        public List<double[]> trackWgs = new ArrayList<>();
        public long updatedAt;

        public double computeLengthM() {
            List<double[]> src = trackWgs.size() >= 2 ? trackWgs : controlBd;
            double sum = 0;
            for (int i = 1; i < src.size(); i++) {
                double[] a = src.get(i - 1);
                double[] b = src.get(i);
                sum += com.trailgo.app.core.GeoMath.distanceMeters(a[0], a[1], b[0], b[1]);
            }
            if (runMode == RouteSimulator.MODE_LOOP && trackWgs.size() >= 3) {
                // 闭环周长已经包含回路段；若首尾不重合加上闭合段
                double[] f = src.get(0);
                double[] l = src.get(src.size() - 1);
                double endGap = com.trailgo.app.core.GeoMath.distanceMeters(f[0], f[1], l[0], l[1]);
                if (endGap > 0.5 && endGap < sum * 0.2) {
                    sum += endGap;
                }
            }
            return sum;
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("runMode", runMode);
            o.put("targetKm", targetKm);
            o.put("baseSpeed", baseSpeed);
            o.put("paceJitterPct", paceJitterPct);
            o.put("routeJitterM", routeJitterM);
            o.put("roadSnap", roadSnap);
            o.put("updatedAt", updatedAt);
            JSONArray cb = new JSONArray();
            for (double[] p : controlBd) {
                JSONArray arr = new JSONArray();
                arr.put(p[0]);
                arr.put(p[1]);
                cb.put(arr);
            }
            o.put("controlBd", cb);
            JSONArray tw = new JSONArray();
            // 若轨迹点过多，等距抽稀至最多 800 点保留形状，避免 prefs 过大
            int step = Math.max(1, trackWgs.size() / 800);
            for (int i = 0; i < trackWgs.size(); i += step) {
                double[] p = trackWgs.get(i);
                JSONArray arr = new JSONArray();
                arr.put(p[0]);
                arr.put(p[1]);
                tw.put(arr);
            }
            if (!trackWgs.isEmpty()) {
                double[] last = trackWgs.get(trackWgs.size() - 1);
                JSONArray arr = new JSONArray();
                arr.put(last[0]);
                arr.put(last[1]);
                tw.put(arr);
            }
            o.put("trackWgs", tw);
            return o;
        }

        public static RoutePreset fromJson(JSONObject o) {
            RoutePreset p = new RoutePreset();
            p.id = o.optString("id", UUID.randomUUID().toString());
            p.name = o.optString("name", "未命名路线");
            p.runMode = o.optInt("runMode", RouteSimulator.MODE_LOOP);
            p.targetKm = o.optDouble("targetKm", 3.0);
            p.baseSpeed = o.optDouble("baseSpeed", 2.5);
            p.paceJitterPct = o.optDouble("paceJitterPct", 10.0);
            p.routeJitterM = o.optDouble("routeJitterM", 1.5);
            p.roadSnap = o.optBoolean("roadSnap", true);
            p.updatedAt = o.optLong("updatedAt", System.currentTimeMillis());
            JSONArray cb = o.optJSONArray("controlBd");
            if (cb != null) {
                for (int i = 0; i < cb.length(); i++) {
                    JSONArray a = cb.optJSONArray(i);
                    if (a != null && a.length() >= 2) {
                        p.controlBd.add(new double[]{a.optDouble(0), a.optDouble(1)});
                    }
                }
            }
            JSONArray tw = o.optJSONArray("trackWgs");
            if (tw != null) {
                for (int i = 0; i < tw.length(); i++) {
                    JSONArray a = tw.optJSONArray(i);
                    if (a != null && a.length() >= 2) {
                        p.trackWgs.add(new double[]{a.optDouble(0), a.optDouble(1)});
                    }
                }
            }
            return p;
        }
    }

    public static final class SavedPoint {
        public String id;
        public String name;
        public double latBd;
        public double lngBd;
        public long updatedAt;

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("latBd", latBd);
            o.put("lngBd", lngBd);
            o.put("updatedAt", updatedAt);
            return o;
        }

        public static SavedPoint fromJson(JSONObject o) {
            SavedPoint p = new SavedPoint();
            p.id = o.optString("id", UUID.randomUUID().toString());
            p.name = o.optString("name", "收藏位置");
            p.latBd = o.optDouble("latBd", 0);
            p.lngBd = o.optDouble("lngBd", 0);
            p.updatedAt = o.optLong("updatedAt", 0);
            return p;
        }
    }

    private static final String KEY_ROUTES = "trail_presets_v1";
    private static final String KEY_POINTS = "trail_saved_points_v1";
    private final SharedPreferences mPrefs;

    public PresetStore(Context context) {
        mPrefs = PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext());
    }

    public SharedPreferences prefs() {
        return mPrefs;
    }

    public synchronized List<RoutePreset> listRoutes() {
        List<RoutePreset> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(mPrefs.getString(KEY_ROUTES, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    out.add(RoutePreset.fromJson(o));
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** 同 id 覆盖，否则插入到最前面；返回保存后的 preset id。 */
    public synchronized String saveRoute(RoutePreset p) {
        if (p.id == null || p.id.isEmpty()) {
            p.id = UUID.randomUUID().toString();
        }
        p.updatedAt = System.currentTimeMillis();
        List<RoutePreset> all = listRoutes();
        List<RoutePreset> next = new ArrayList<>();
        next.add(p);
        for (RoutePreset old : all) {
            if (!p.id.equals(old.id)) {
                next.add(old);
            }
        }
        writeRoutes(next);
        return p.id;
    }

    public synchronized void updateRouteMeta(String id, String newName) {
        List<RoutePreset> all = listRoutes();
        for (RoutePreset p : all) {
            if (p.id.equals(id)) {
                p.name = newName;
                p.updatedAt = System.currentTimeMillis();
            }
        }
        writeRoutes(all);
    }

    public synchronized void deleteRoute(String id) {
        List<RoutePreset> all = listRoutes();
        List<RoutePreset> next = new ArrayList<>();
        for (RoutePreset p : all) {
            if (!p.id.equals(id)) {
                next.add(p);
            }
        }
        writeRoutes(next);
    }

    private void writeRoutes(List<RoutePreset> list) {
        try {
            JSONArray arr = new JSONArray();
            for (RoutePreset p : list) {
                arr.put(p.toJson());
            }
            mPrefs.edit().putString(KEY_ROUTES, arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public synchronized List<SavedPoint> listPoints() {
        List<SavedPoint> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(mPrefs.getString(KEY_POINTS, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    out.add(SavedPoint.fromJson(o));
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public synchronized void savePoint(String name, double latBd, double lngBd) {
        SavedPoint p = new SavedPoint();
        p.id = UUID.randomUUID().toString();
        p.name = name;
        p.latBd = latBd;
        p.lngBd = lngBd;
        p.updatedAt = System.currentTimeMillis();
        List<SavedPoint> all = listPoints();
        List<SavedPoint> next = new ArrayList<>();
        next.add(p);
        next.addAll(all);
        writePoints(next);
    }

    public synchronized void deletePoint(String id) {
        List<SavedPoint> all = listPoints();
        List<SavedPoint> next = new ArrayList<>();
        for (SavedPoint p : all) {
            if (!p.id.equals(id)) {
                next.add(p);
            }
        }
        writePoints(next);
    }

    private void writePoints(List<SavedPoint> list) {
        try {
            JSONArray arr = new JSONArray();
            for (SavedPoint p : list) {
                arr.put(p.toJson());
            }
            mPrefs.edit().putString(KEY_POINTS, arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public List<CoordPoint> denseWgsAsCoordPoints(RoutePreset p) {
        List<CoordPoint> out = new ArrayList<>();
        for (double[] d : p.trackWgs) {
            out.add(new CoordPoint(d[0], d[1]));
        }
        return out;
    }
}
