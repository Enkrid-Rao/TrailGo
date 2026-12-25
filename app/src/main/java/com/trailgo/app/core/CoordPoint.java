package com.trailgo.app.core;

/** 纯 Java 经纬度值对象（WGS84 或调用方约定的坐标系，内部注释说明）。 */
public final class CoordPoint {
    public final double lat;
    public final double lng;

    public CoordPoint(double lat, double lng) {
        this.lat = lat;
        this.lng = lng;
    }

    @Override
    public String toString() {
        return lat + "," + lng;
    }
}
