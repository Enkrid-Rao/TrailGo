package com.trailgo.app.service;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * 轻量悬浮摇杆（纯 Canvas 绘制，无第三方依赖）。
 * - 顶部横条拖动窗口位置，右侧 × 关闭。
 * - 圆盘按住拖动控制方向与速度比例，松手即停。
 * - 底部三档速度：步行 / 跑步 / 骑行。
 */
public class FloatingJoystick {
    public interface Listener {
        /** @param speedMps 目标移动速度（0 表示停止） */
        void onJoystickSpeed(double speedMps, float bearingDeg);
        void onClose();
    }

    private final WindowManager mWm;
    private final JoystickView mView;
    private final WindowManager.LayoutParams mParams;
    private boolean mShowing = false;

    public FloatingJoystick(Context context, float walkSpeed, float runSpeed, float bikeSpeed, Listener listener) {
        mWm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        mParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        mParams.gravity = Gravity.TOP | Gravity.START;
        mParams.x = dp(context, 16);
        mParams.y = dp(context, 170);
        mView = new JoystickView(context, walkSpeed, runSpeed, bikeSpeed, listener, () -> hide(), mWm, mParams);
    }

    private static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public void show() {
        if (mShowing) {
            return;
        }
        try {
            mWm.addView(mView, mParams);
            mShowing = true;
        } catch (Exception ignored) {
        }
    }

    public void hide() {
        if (!mShowing) {
            return;
        }
        try {
            mWm.removeView(mView);
        } catch (Exception ignored) {
        }
        mShowing = false;
    }

    private static final class JoystickView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float mWalkSpeed, mRunSpeed, mBikeSpeed;
        private final Listener mListener;
        private final Runnable mOnClose;
        private final WindowManager mWm;
        private final WindowManager.LayoutParams mParams;

        private int mSelectedMode = 1;
        private float mKnobDx = 0f, mKnobDy = 0f;
        private boolean mTouchingPad = false;
        private boolean mDraggingWindow = false;

        private float mDownRawX, mDownRawY;
        private int mStartParamX, mStartParamY;
        private float mDownLocalX;

        JoystickView(Context context, float walk, float run, float bike, Listener listener,
                     Runnable onClose, WindowManager wm, WindowManager.LayoutParams params) {
            super(context);
            mWalkSpeed = walk;
            mRunSpeed = run;
            mBikeSpeed = bike;
            mListener = listener;
            mOnClose = onClose;
            mWm = wm;
            mParams = params;
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension((int) dp(228), (int) dp(282));
        }

        private float padCenterX() {
            return getMeasuredWidth() / 2f;
        }

        private float padCenterY() {
            return dp(40) + dp(88);
        }

        private float padRadius() {
            return dp(72);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getMeasuredWidth();
            float h = getMeasuredHeight();

            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(Color.argb(246, 255, 255, 255));
            canvas.drawRoundRect(0, 0, w, h, dp(20), dp(20), mPaint);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(dp(1));
            mPaint.setColor(Color.rgb(210, 222, 218));
            canvas.drawRoundRect(1, 1, w - 1, h - 1, dp(20), dp(20), mPaint);
            mPaint.setStyle(Paint.Style.FILL);

            mPaint.setColor(Color.rgb(21, 32, 29));
            mPaint.setTextSize(dp(14));
            mPaint.setFakeBoldText(true);
            canvas.drawText("手动摇杆", dp(16), dp(27), mPaint);
            mPaint.setFakeBoldText(false);

            mPaint.setColor(Color.rgb(71, 88, 83));
            mPaint.setTextSize(dp(22));
            mPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("×", w - dp(24), dp(30), mPaint);
            mPaint.setTextAlign(Paint.Align.LEFT);

            mPaint.setColor(Color.rgb(230, 236, 234));
            mPaint.setStrokeWidth(dp(1));
            canvas.drawLine(dp(12), dp(40), w - dp(12), dp(40), mPaint);

            float cx = padCenterX();
            float cy = padCenterY();
            float r = padRadius();
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(Color.rgb(237, 244, 241));
            canvas.drawCircle(cx, cy, r, mPaint);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setColor(Color.rgb(174, 198, 190));
            mPaint.setStrokeWidth(dp(1.5f));
            canvas.drawCircle(cx, cy, r, mPaint);
            mPaint.setStyle(Paint.Style.FILL);

            mPaint.setColor(Color.rgb(206, 220, 214));
            mPaint.setStrokeWidth(dp(1));
            canvas.drawLine(cx - r * 0.8f, cy, cx + r * 0.8f, cy, mPaint);
            canvas.drawLine(cx, cy - r * 0.8f, cx, cy + r * 0.8f, mPaint);

            mPaint.setColor(mTouchingPad ? Color.rgb(14, 111, 99) : Color.rgb(30, 138, 123));
            canvas.drawCircle(cx + mKnobDx, cy + mKnobDy, dp(26), mPaint);
            mPaint.setColor(Color.WHITE);
            canvas.drawCircle(cx + mKnobDx, cy + mKnobDy, dp(8), mPaint);

            String[] labels = {"步行", "跑步", "骑行"};
            float margin = dp(10);
            float gap = dp(6);
            float btnW = (w - margin * 2 - gap * 2) / 3f;
            float btnTop = h - dp(50);
            float btnH = dp(36);
            for (int i = 0; i < 3; i++) {
                float left = margin + i * (btnW + gap);
                boolean sel = (i == mSelectedMode);
                mPaint.setColor(sel ? Color.rgb(14, 111, 99) : Color.rgb(236, 242, 240));
                canvas.drawRoundRect(left, btnTop, left + btnW, btnTop + btnH, dp(10), dp(10), mPaint);
                mPaint.setColor(sel ? Color.WHITE : Color.rgb(40, 60, 54));
                mPaint.setTextSize(dp(12));
                mPaint.setFakeBoldText(sel);
                mPaint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(labels[i], left + btnW / 2, btnTop + dp(22), mPaint);
            }
            mPaint.setFakeBoldText(false);
            mPaint.setTextAlign(Paint.Align.LEFT);
        }

        private int hitModeButton(float x, float y) {
            float h = getMeasuredHeight();
            float margin = dp(10);
            float gap = dp(6);
            float btnW = (getMeasuredWidth() - margin * 2 - gap * 2) / 3f;
            float btnTop = h - dp(50);
            if (y < btnTop || y > btnTop + dp(36)) {
                return -1;
            }
            for (int i = 0; i < 3; i++) {
                float left = margin + i * (btnW + gap);
                if (x >= left && x <= left + btnW) {
                    return i;
                }
            }
            return -1;
        }

        private float currentSpeed() {
            if (mSelectedMode == 0) return mWalkSpeed;
            if (mSelectedMode == 2) return mBikeSpeed;
            return mRunSpeed;
        }

        private void emitMove() {
            float mag = (float) Math.hypot(mKnobDx, mKnobDy) / padRadius();
            if (mag < 0.08f) {
                mListener.onJoystickSpeed(0.0, 0f);
                return;
            }
            double bearing = (Math.toDegrees(Math.atan2(mKnobDx, -mKnobDy)) + 360.0) % 360.0;
            mListener.onJoystickSpeed(currentSpeed() * Math.min(1.0, mag), (float) bearing);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float x = event.getX();
            float y = event.getY();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mDownRawX = event.getRawX();
                    mDownRawY = event.getRawY();
                    mDownLocalX = x;
                    mDraggingWindow = false;
                    mTouchingPad = false;
                    mStartParamX = mParams.x;
                    mStartParamY = mParams.y;

                    if (y <= dp(40)) {
                        mDraggingWindow = true;
                    } else {
                        double distToCenter = Math.hypot(x - padCenterX(), y - padCenterY());
                        if (distToCenter <= padRadius() + dp(16)) {
                            mTouchingPad = true;
                            updateKnob(x, y);
                        }
                    }
                    return true;

                case MotionEvent.ACTION_MOVE:
                    if (mDraggingWindow) {
                        mParams.x = mStartParamX + Math.round(event.getRawX() - mDownRawX);
                        mParams.y = mStartParamY + Math.round(event.getRawY() - mDownRawY);
                        try {
                            mWm.updateViewLayout(this, mParams);
                        } catch (Exception ignored) {
                        }
                    } else if (mTouchingPad) {
                        updateKnob(x, y);
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (mDraggingWindow && event.getActionMasked() == MotionEvent.ACTION_UP) {
                        float moved = (float) Math.hypot(event.getRawX() - mDownRawX, event.getRawY() - mDownRawY);
                        if (moved < dp(8) && mDownLocalX > getMeasuredWidth() - dp(48)) {
                            mOnClose.run();
                            mListener.onClose();
                        }
                    }
                    if (mTouchingPad) {
                        mTouchingPad = false;
                        mKnobDx = 0f;
                        mKnobDy = 0f;
                        mListener.onJoystickSpeed(0.0, 0f);
                        invalidate();
                    }
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                        int btn = hitModeButton(x, y);
                        if (btn >= 0) {
                            mSelectedMode = btn;
                            invalidate();
                        }
                    }
                    mDraggingWindow = false;
                    return true;
            }
            return super.onTouchEvent(event);
        }

        private void updateKnob(float x, float y) {
            float cx = padCenterX();
            float cy = padCenterY();
            float r = padRadius();
            float dx = x - cx;
            float dy = y - cy;
            float d = (float) Math.hypot(dx, dy);
            if (d > r) {
                dx = dx / d * r;
                dy = dy / d * r;
            }
            mKnobDx = dx;
            mKnobDy = dy;
            invalidate();
            emitMove();
        }
    }
}
