package com.trailgo.app.core;

/** 坐标系转换与地理距离计算（纯 Java，无 Android 依赖）。 */
public final class GeoMath {
    public static final double PI = Math.PI;
    public static final double X_PI = PI * 3000.0 / 180.0;
    private static final double A = 6378245.0;
    private static final double EE = 0.00669342162296594323;
    private static final double R_EARTH = 6371008.8;

    private GeoMath() {
    }

    public static double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = Math.toRadians(lat2 - lat1);
        double dl = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2)
                + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * R_EARTH * Math.asin(Math.min(1.0, Math.sqrt(a)));
    }

    /** 返回 @param dEast 东向偏移（米）、@param dNorth 北向偏移（米）后的新坐标 [lat, lng]。 */
    public static double[] offsetLatLng(double lat, double lng, double dEast, double dNorth) {
        double dLat = dNorth / 111132.0;
        double cosLat = Math.cos(Math.toRadians(lat));
        double dLng = dEast / (111320.0 * Math.max(0.05, Math.abs(cosLat)));
        return new double[]{lat + dLat, lng + dLng};
    }

    public static double bearingDegrees(double lat1, double lng1, double lat2, double lng2) {
        double dEast = (lng2 - lng1) * 111320.0 * Math.cos(Math.toRadians(lat1));
        double dNorth = (lat2 - lat1) * 111132.0;
        double deg = Math.toDegrees(Math.atan2(dEast, dNorth));
        return (deg + 360.0) % 360.0;
    }

    public static double lerpAngle(double from, double to, double t) {
        double diff = ((to - from + 540.0) % 360.0) - 180.0;
        return (from + diff * t + 360.0) % 360.0;
    }

    public static boolean isValidLatLng(double lat, double lng) {
        if (Double.isNaN(lat) || Double.isNaN(lng) || Double.isInfinite(lat) || Double.isInfinite(lng)) {
            return false;
        }
        if (lat < -85.0 || lat > 85.0 || lng < -180.0 || lng > 180.0) {
            return false;
        }
        // 排除 (0,0) 几内亚湾海上默认坐标
        return Math.abs(lat) > 0.05 || Math.abs(lng) > 0.05;
    }

    private static boolean outOfChina(double lng, double lat) {
        return lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271;
    }

    public static double[] wgs2gcj(double lng, double lat) {
        if (outOfChina(lng, lat)) {
            return new double[]{lng, lat};
        }
        double dLat = transformLat(lng - 105.0, lat - 35.0);
        double dLng = transformLng(lng - 105.0, lat - 35.0);
        double radLat = lat / 180.0 * PI;
        double magic = Math.sin(radLat);
        magic = 1 - EE * magic * magic;
        double sqrtMagic = Math.sqrt(magic);
        dLat = (dLat * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI);
        dLng = (dLng * 180.0) / (A / sqrtMagic * Math.cos(radLat) * PI);
        return new double[]{lng + dLng, lat + dLat};
    }

    public static double[] gcj2wgs(double lng, double lat) {
        if (outOfChina(lng, lat)) {
            return new double[]{lng, lat};
        }
        // 迭代求逆，精度优于一次近似反减
        double guessLng = lng;
        double guessLat = lat;
        for (int i = 0; i < 4; i++) {
            double[] f = wgs2gcj(guessLng, guessLat);
            guessLng += lng - f[0];
            guessLat += lat - f[1];
        }
        return new double[]{guessLng, guessLat};
    }

    public static double[] gcj2bd(double lng, double lat) {
        double z = Math.sqrt(lng * lng + lat * lat) + 0.00002 * Math.sin(lat * X_PI);
        double theta = Math.atan2(lat, lng) + 0.000003 * Math.cos(lng * X_PI);
        return new double[]{z * Math.cos(theta) + 0.0065, z * Math.sin(theta) + 0.006};
    }

    public static double[] bd2gcj(double bdLng, double bdLat) {
        double x = bdLng - 0.0065;
        double y = bdLat - 0.006;
        double z = Math.sqrt(x * x + y * y) - 0.00002 * Math.sin(y * X_PI);
        double theta = Math.atan2(y, x) - 0.000003 * Math.cos(x * X_PI);
        return new double[]{z * Math.cos(theta), z * Math.sin(theta)};
    }

    public static double[] wgs2bd(double lng, double lat) {
        double[] gcj = wgs2gcj(lng, lat);
        return gcj2bd(gcj[0], gcj[1]);
    }

    public static double[] bd2wgs(double bdLng, double bdLat) {
        double[] gcj = bd2gcj(bdLng, bdLat);
        return gcj2wgs(gcj[0], gcj[1]);
    }

    private static double transformLat(double x, double y) {
        double ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(y * PI) + 40.0 * Math.sin(y / 3.0 * PI)) * 2.0 / 3.0;
        ret += (160.0 * Math.sin(y / 12.0 * PI) + 320 * Math.sin(y * PI / 30.0)) * 2.0 / 3.0;
        return ret;
    }

    private static double transformLng(double x, double y) {
        double ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(x * PI) + 40.0 * Math.sin(x / 3.0 * PI)) * 2.0 / 3.0;
        ret += (150.0 * Math.sin(x / 12.0 * PI) + 300.0 * Math.sin(x / 30.0 * PI)) * 2.0 / 3.0;
        return ret;
    }
}
