package com.trailgo.app.core;

import java.util.List;
import java.util.Random;

/**
 * 路线运动模拟器：循环跑 / 折返跑 / 单次跑。
 *
 * <p><b>绝不瞬移的核心机制</b>：位置永远是路径弧长 {@code s} 的连续函数 {@code pos(s)}
 * 加上沿法线方向的平滑横向抖动（循环模式下横向抖动是周期为路线周长的连续周期函数）。
 * 折返时只改变弧长推进方向 {@code dir}，{@code s} 本身连续穿过端点；循环跨圈时
 * {@code pos(L) == pos(0)} 且横向偏移、切线均周期连续，因此任意时刻相邻两次输出的
 * 地面位移都被 {@code speed * dt} 严格约束。</p>
 */
public final class RouteSimulator {
    public static final int MODE_LOOP = 1;       // 循环跑
    public static final int MODE_PINGPONG = 2;   // 折返跑（沿原路往返）
    public static final int MODE_ONCE = 3;       // 单次跑（到路线终点即完成）

    public static class Result {
        public double lat;
        public double lng;
        public double bearingDeg;
        public double speedMps;
        public double traveledM;
        public double targetM;         // 0 表示不限距离
        public double routeLengthM;    // 路线自身长度（闭环周长或单程长度）
        public double lapsDone;        // 圈数（循环）或来回趟数（折返，按 2 倍单程长计）
        public long elapsedMs;
        public boolean finished;
        public int mode;
    }

    private final Track mTrack;
    private final double mLength;
    private final int mMode;
    private double mTargetM;
    private double mBaseSpeed;
    private double mPaceJitter;
    private double mRouteJitter;
    private double mActiveRouteJitter;
    private final Random mRandom;

    // 连续相位偏移（避免每次轨迹完全一样）
    private final double mPhase1, mPhase2, mPhase3;
    private final int mK1, mK2, mK3;

    // 状态
    private double mS;               // 当前在路线上的弧长位置（m），连续
    private int mDir = 1;            // 弧长推进方向（+1 / -1）
    private double mTraveled;        // 累计走过的弧长（m），单调递增
    private double mElapsed;         // 累计时间（秒）
    private double mPaceNoise;       // 配速 OU 噪声（时间连续）
    private double mWobbleNoise;     // 横向慢漂 OU 噪声（时间连续）
    private double mNextSlowAt;
    private double mSlowUntil = -1.0;
    private double mBearing;         // 当前平滑朝向（度）
    private double mLastE, mLastN;   // 上一次输出的局部平面坐标
    private double mLastSpeed;
    private boolean mFinished;
    private boolean mInitializedPos;

    public RouteSimulator(Track track, int mode, double targetMeters, double baseSpeedMps,
                          double paceJitterFraction, double routeJitterMeters) {
        this(track, mode, targetMeters, baseSpeedMps, paceJitterFraction, routeJitterMeters,
                new Random().nextLong());
    }

    public RouteSimulator(Track track, int mode, double targetMeters, double baseSpeedMps,
                          double paceJitterFraction, double routeJitterMeters, long seed) {
        if (track == null) {
            throw new IllegalArgumentException("track is null");
        }
        if (baseSpeedMps <= 0) {
            throw new IllegalArgumentException("base speed must be positive");
        }
        if (targetMeters < 0) {
            targetMeters = 0;
        }
        this.mTrack = track;
        this.mLength = track.lengthM();
        this.mMode = mode;
        this.mTargetM = targetMeters;
        this.mBaseSpeed = baseSpeedMps;
        this.mPaceJitter = Math.max(0.0, paceJitterFraction);
        this.mRouteJitter = Math.max(0.0, routeJitterMeters);
        this.mActiveRouteJitter = this.mRouteJitter;
        this.mRandom = new Random(seed);

        mPhase1 = mRandom.nextDouble() * 2 * Math.PI;
        mPhase2 = mRandom.nextDouble() * 2 * Math.PI;
        mPhase3 = mRandom.nextDouble() * 2 * Math.PI;

        // 闭合模式横向抖动的空间频率取整数倍周期，保证 s=L 与 s=0 处相位完全一致
        int baseCycles = Math.max(1, (int) Math.round(mLength / 90.0));
        mK1 = baseCycles;
        mK2 = baseCycles * 2 + 1;
        mK3 = baseCycles * 3 + 2;

        mS = 0.0;
        mDir = 1;
        mNextSlowAt = 40.0 + mRandom.nextDouble() * 70.0;
        mBearing = mTrack.sample(0).bearingDeg;

        Track.Sample s0 = mTrack.sample(0.0);
        initLastFromSample(s0, 0.0);
        mLastSpeed = 0.0;
    }

    private void initLastFromSample(Track.Sample s0, double s) {
        double brgRad = Math.toRadians(s0.bearingDeg);
        // bearing 从正北顺时针：单位切线 east = sin(brg), north = cos(brg)；左侧法线 east = -cos(brg), north = sin(brg)
        double leftEast = -Math.cos(brgRad);
        double leftNorth = Math.sin(brgRad);
        mLastE = s0.east + leftEast * lateralOffset(s);
        mLastN = s0.north + leftNorth * lateralOffset(s);
    }

    public Result current() {
        double[] ll = mTrack.localToLatLng(mLastE, mLastN);
        Result r = new Result();
        r.lat = ll[0];
        r.lng = ll[1];
        r.bearingDeg = mBearing;
        r.speedMps = mLastSpeed;
        r.traveledM = mTraveled;
        r.targetM = mTargetM;
        r.routeLengthM = mLength;
        if (mMode == MODE_LOOP) {
            r.lapsDone = mTraveled / mLength;
        } else if (mMode == MODE_PINGPONG) {
            r.lapsDone = mTraveled / (2.0 * mLength);
        } else {
            r.lapsDone = mTraveled / mLength;
        }
        r.elapsedMs = Math.round(mElapsed * 1000.0);
        r.finished = mFinished;
        r.mode = mMode;
        return r;
    }

    /** 暂停期间修改运动参数：保留当前弧长位置、方向、里程、已用时间与噪声状态，绝不重置位置。 */
    public void updateParameters(double targetMeters, double baseSpeedMps,
                                 double paceJitterFraction, double routeJitterMeters) {
        if (baseSpeedMps <= 0) {
            throw new IllegalArgumentException("base speed must be positive");
        }
        if (targetMeters < 0) {
            targetMeters = 0;
        }
        this.mTargetM = targetMeters;
        this.mBaseSpeed = baseSpeedMps;
        this.mPaceJitter = Math.max(0.0, paceJitterFraction);
        this.mRouteJitter = Math.max(0.0, routeJitterMeters);

        // 重新判定完成状态：完成后调大目标可继续；调小到已走里程以内则立即完成。
        boolean reachedOnceEnd = (mMode == MODE_ONCE && mS >= mLength - 1e-6);
        boolean reachedTarget = (mTargetM > 0 && mTraveled >= mTargetM - 1e-6);
        if (reachedOnceEnd || reachedTarget) {
            mFinished = true;
            mLastSpeed = 0.0;
        } else {
            mFinished = false;
        }
    }

    public double getTargetM() {
        return mTargetM;
    }

    public double getBaseSpeed() {
        return mBaseSpeed;
    }

    public double getPaceJitter() {
        return mPaceJitter;
    }

    public double getRouteJitter() {
        return mRouteJitter;
    }

    public boolean isFinished() {
        return mFinished;
    }

    /**
     * 推进模拟。
     *
     * @param dtSeconds 真实经过秒数（内部夹取到 0~0.5 秒，防止卡顿恢复后大步跳变）
     */
    public Result advance(double dtSeconds) {
        if (mFinished || dtSeconds <= 0.0) {
            return current();
        }
        double dt = Math.min(dtSeconds, 0.5);
        mElapsed += dt;

        // 路线横向抖动幅度变化时平滑过渡，避免参数修改造成位置横向跳变
        if (mActiveRouteJitter != mRouteJitter) {
            double k = 1.0 - Math.exp(-dt / 5.0);
            mActiveRouteJitter += (mRouteJitter - mActiveRouteJitter) * k;
            if (Math.abs(mRouteJitter - mActiveRouteJitter) < 1e-4) {
                mActiveRouteJitter = mRouteJitter;
            }
        }

        // ---- 1. 配速抖动（平滑 OU 噪声 + 偶发短暂减速） ----
        double paceFactor = 1.0;
        if (mPaceJitter > 0.0) {
            double tau = 22.0;
            mPaceNoise += (-mPaceNoise / tau) * dt
                    + Math.sqrt(2.0 * dt / tau) * mRandom.nextGaussian();
            mPaceNoise = clamp(mPaceNoise, -2.2, 2.2);
            paceFactor = 1.0 + mPaceJitter * mPaceNoise + 0.01 * mPaceJitter * mRandom.nextGaussian();

            if (mElapsed >= mNextSlowAt) {
                mNextSlowAt = mElapsed + 40.0 + mRandom.nextDouble() * 70.0;
                if (mRandom.nextDouble() < 0.4) {
                    mSlowUntil = mElapsed + 1.5 + mRandom.nextDouble() * 2.5;
                }
            }
            if (mElapsed < mSlowUntil) {
                paceFactor *= 0.6;
            }
        }
        paceFactor = clamp(paceFactor, 0.25, 1.6);

        // ---- 2. 自然速度包络：起步加速、折返减速、终点缓停 ----
        double env = 1.0;
        double ramp = clamp(mElapsed / 2.0, 0.0, 1.0);
        env *= 0.35 + 0.65 * (ramp * ramp * (3.0 - 2.0 * ramp));

        if (mMode == MODE_PINGPONG) {
            double dTurn = mDir > 0 ? (mLength - mS) : mS;
            if (dTurn < 6.0) {
                double f = clamp(dTurn / 6.0, 0.0, 1.0);
                env *= 0.45 + 0.55 * f; // 折返点处降到 45% 速度，随后平滑提速
            }
        }

        double remainTarget = mTargetM > 0 ? (mTargetM - mTraveled) : Double.MAX_VALUE;
        if (remainTarget < 10.0) {
            double f = clamp(remainTarget / 10.0, 0.0, 1.0);
            env *= 0.2 + 0.8 * f * f; // 最后 10m 平滑减速到 20% 速度
        }
        if (mMode == MODE_ONCE) {
            double dEnd = mLength - mS;
            if (dEnd < 8.0) {
                double f = clamp(dEnd / 8.0, 0.0, 1.0);
                env *= Math.min(env, 0.2 + 0.8 * f);
            }
        }

        double speed = mBaseSpeed * paceFactor * Math.min(env, 1.6);
        speed = Math.max(0.03, speed);

        // ---- 3. 推进弧长 s（折返只反向，不取模；循环按周长连续环绕） ----
        double want = speed * dt;
        double step = Math.min(want, remainTarget);
        if (mMode == MODE_ONCE) {
            step = Math.min(step, mLength - mS);
        }
        if (step < 0.0) {
            step = 0.0;
        }

        double moved = 0.0;
        if (step > 0.0) {
            if (mMode == MODE_LOOP) {
                // s 连续前进，sample() 内部按周长取模，跨圈位置严格等于起点位置
                mS = (mS + step) % mLength;
                moved = step;
            } else {
                double rem = step;
                int guard = 0;
                while (rem > 1e-9 && guard++ < 64) {
                    double avail = mDir > 0 ? (mLength - mS) : mS;
                    if (rem <= avail) {
                        mS += mDir * rem;
                        moved += rem;
                        rem = 0.0;
                    } else {
                        moved += avail;
                        rem -= avail;
                        mS = mDir > 0 ? mLength : 0.0;
                        if (mMode == MODE_ONCE) {
                            rem = 0.0;
                        } else {
                            mDir = -mDir; // 在精确端点处转身，s 未发生任何跳变
                        }
                    }
                }
            }
        }
        mTraveled = Math.min(mTargetM > 0 ? mTargetM : Double.MAX_VALUE, mTraveled + moved);

        // ---- 4. 横向抖动（沿路径法线，平滑连续） ----
        // OU 慢漂噪声随时间连续演化（不依赖 s 跳变）
        double wTau = 4.0;
        mWobbleNoise += (-mWobbleNoise / wTau) * dt
                + Math.sqrt(2.0 * dt / wTau) * mRandom.nextGaussian();
        mWobbleNoise = clamp(mWobbleNoise, -2.0, 2.0);

        Track.Sample cs = mTrack.sample(mS);
        double brgRad = Math.toRadians(cs.bearingDeg);
        double leftEast = -Math.cos(brgRad);
        double leftNorth = Math.sin(brgRad);
        double off = lateralOffset(mS);
        double outE = cs.east + leftEast * off;
        double outN = cs.north + leftNorth * off;

        // ---- 5. 朝向平滑过渡（折返时朝向平滑转向而不是瞬间反向 180°） ----
        double dE = outE - mLastE;
        double dN = outN - mLastN;
        double movedGround = Math.hypot(dE, dN);
        if (movedGround > 0.01) {
            double targetBrg = (Math.toDegrees(Math.atan2(dE, dN)) + 360.0) % 360.0;
            mBearing = GeoMath.lerpAngle(mBearing, targetBrg, 0.35);
        } else {
            double baseBrg = mDir < 0 && mMode != MODE_LOOP ? (cs.bearingDeg + 180.0) % 360.0 : cs.bearingDeg;
            mBearing = GeoMath.lerpAngle(mBearing, baseBrg, 0.15);
        }

        mLastE = outE;
        mLastN = outN;
        mLastSpeed = moved / dt;

        // ---- 6. 完成判定 ----
        if (mTargetM > 0 && mTraveled >= mTargetM - 1e-6) {
            mTraveled = mTargetM;
            mFinished = true;
        }
        if (mMode == MODE_ONCE && (mS >= mLength - 1e-6 || (mTargetM > 0 && mTraveled >= mTargetM - 1e-6))) {
            mFinished = true;
        }
        if (mFinished) {
            mLastSpeed = 0.0;
        }
        return current();
    }

    /** 横向偏移函数：对闭环路径严格满足 off(L) == off(0)，跨圈不跳变。 */
    private double lateralOffset(double s) {
        if (mActiveRouteJitter <= 0.0) {
            return 0.0;
        }
        if (mMode == MODE_LOOP || mTrack.isClosed()) {
            double u = s / mLength; // [0,1) 弧长相位
            double periodic = 0.50 * Math.sin(2 * Math.PI * mK1 * u + mPhase1)
                    + 0.30 * Math.sin(2 * Math.PI * mK2 * u + mPhase2)
                    + 0.20 * Math.sin(2 * Math.PI * mK3 * u + mPhase3);
            return mActiveRouteJitter * (periodic + 0.18 * mWobbleNoise);
        } else {
            double wave = 0.55 * Math.sin(s / 26.0 + mPhase1)
                    + 0.30 * Math.sin(s / 11.0 + mPhase2);
            return mActiveRouteJitter * (wave + 0.25 * mWobbleNoise);
        }
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    /** 由控制点列表便捷构造轨迹（开放平滑曲线）。 */
    public static Track buildOpenTrackFromWgs(List<CoordPoint> wgs) {
        return Track.fromControlCurve(wgs, false);
    }
}
