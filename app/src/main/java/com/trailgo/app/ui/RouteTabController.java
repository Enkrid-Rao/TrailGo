package com.trailgo.app.ui;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.widget.NestedScrollView;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.baidu.location.BDAbstractLocationListener;
import com.baidu.location.BDLocation;
import com.baidu.location.LocationClient;
import com.baidu.location.LocationClientOption;
import com.baidu.mapapi.map.BaiduMap;
import com.baidu.mapapi.map.BitmapDescriptor;
import com.baidu.mapapi.map.BitmapDescriptorFactory;
import com.baidu.mapapi.map.MapPoi;
import com.baidu.mapapi.map.MapStatus;
import com.baidu.mapapi.map.MapStatusUpdateFactory;
import com.baidu.mapapi.map.MapView;
import com.baidu.mapapi.map.Marker;
import com.baidu.mapapi.map.MarkerOptions;
import com.baidu.mapapi.map.MyLocationData;
import com.baidu.mapapi.map.Polyline;
import com.baidu.mapapi.map.PolylineOptions;
import com.baidu.mapapi.model.LatLng;
import com.baidu.mapapi.model.LatLngBounds;
import com.baidu.mapapi.search.core.SearchResult;
import com.baidu.mapapi.search.sug.SuggestionResult;
import com.baidu.mapapi.search.sug.SuggestionResult.SuggestionInfo;
import com.baidu.mapapi.search.sug.SuggestionSearch;
import com.baidu.mapapi.search.sug.SuggestionSearchOption;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.slider.Slider;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.zcshou.gogogo.R;
import com.trailgo.app.core.CoordPoint;
import com.trailgo.app.core.GeoMath;
import com.trailgo.app.core.GpxCodec;
import com.trailgo.app.core.RouteSimulator;
import com.trailgo.app.core.Track;
import com.trailgo.app.data.PresetStore;
import com.trailgo.app.service.MockLocationService;

import org.json.JSONArray;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 主工作台：路线设计、选点微调、道路规划、操场绕圈与实时模拟状态仪表盘。 */
public class RouteTabController {
    public interface Host {
        void showToast(String msg);

        void ensureMockPermissionThen(Runnable action);

        void requestLocationPermissionsForMap();

        void onImportGpxRequested();
    }

    private static final LatLng DEFAULT_CENTER = new LatLng(34.3730, 108.9070); // 西电长安校区附近兜底

    private final MainActivity mActivity;
    private final Host mHost;
    private final PresetStore mStore;
    private final SharedPreferences mPrefs;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private final MapView mMapView;
    private final BaiduMap mMap;
    private final LinearLayout mSearchCard;
    private final LinearLayout mMapButtons;
    private final EditText mSearchInput;
    private final ImageButton mBtnClearSearch;
    private final RecyclerView mSearchResults;

    private final View mBottomSheet;
    private final BottomSheetBehavior<View> mSheetBehavior;
    private final LinearLayout mPeekSetup, mPeekRunning;
    private final Chip mModeLoop, mModePingpong, mModeOnce;
    private final TextView mPeekSummary;
    private final MaterialButton mBtnStartPeek, mBtnStopPeek, mBtnExitPeek;

    private final TextView mRunTitle, mRunDistance, mRunPace, mRunElapsed, mRunEta, mRunEtaLabel;
    private final LinearProgressIndicator mRunProgress;

    private final Chip mBtnStadium, mChipRoadSnap, mBtnImportGpx;
    private final TextView mRouteStats, mParamsLockHint, mTvSpeedVal, mTvPaceJitter, mTvRouteJitter, mTvEstTime;
    private final MaterialButton mBtnUndo, mBtnReverse, mBtnPointList, mBtnClear, mBtnSave;
    private final TextInputEditText mEtTargetKm;
    private final Slider mSliderSpeed, mSliderPaceJitter, mSliderRouteJitter;
    private final NestedScrollView mDetailScroll;
    private final MaterialButton mBtnSaveFavPoint;
    private final ViewGroup mParamsContainerView;

    // 数据状态
    private final List<LatLng> mControlBd = new ArrayList<>(); // 地图上的控制点（BD09）
    private final List<CoordPoint> mTrackWgs = new ArrayList<>(); // 当前生成的密集路线（WGS84）
    private boolean mHasDirectTrack = false; // mTrackWgs 是否已与当前控制点同步（预设/GPX直接加载为 true）
    private boolean mIsGenerating = false;
    private boolean mPendingStartAfterGenerate = false;
    private String mLastPlanMessage = "";

    private int mRunMode = RouteSimulator.MODE_LOOP;
    private boolean mRoadSnap = true;
    private int mRunState = MockLocationService.STATE_NONE;
    private String mCurrentPresetId = null;
    private String mCurrentPresetName = null;
    private double mLoopLapMeters = 0; // >0 表示当前路线是快速绕圈生成的标准周长环

    // 地图覆盖物
    private final List<Marker> mControlMarkers = new ArrayList<>();
    private final Map<String, BitmapDescriptor> mBadgeCache = new HashMap<>();
    private Polyline mRoutePolyline = null;
    private Polyline mTraveledPolyline = null;
    private Marker mSimPositionMarker = null;
    private BitmapDescriptor mSimMarkerIcon;
    private boolean mIsDraggingMarker = false;

    private final List<LatLng> mTraveledTrail = new ArrayList<>();
    private LatLng mLastSimBd = null;
    private float mLastSimBearing = 0f;
    private long mLastFollowMs = 0L;
    private double mLastSimTraveled = 0.0;
    private final Runnable mPushParamsRunnable = this::pushParamsToService;

    // 定位与搜索
    private LocationClient mLocationClient;
    private LatLng mLastRealBd = null;
    private String mCity = null;
    private boolean mAutoCenteredOnce = false;
    private SuggestionSearch mSuggestionSearch;
    private final List<SearchItem> mSearchItems = new ArrayList<>();
    private SearchAdapter mSearchAdapter;
    private final Runnable mSearchRunnable = this::performSearch;

    private boolean mBinding = false;
    private int mStatusBarInsetPx = 0;
    private ChipGroup mTargetGroup;
    private ChipGroup mSpeedGroup;

    private static final class SearchItem {
        String name;
        String addr;
        LatLng pt;
    }

    public RouteTabController(MainActivity activity, View root, Host host) {
        mActivity = activity;
        mHost = host;
        mStore = new PresetStore(activity);
        mPrefs = PreferenceManager.getDefaultSharedPreferences(activity);

        mMapView = root.findViewById(R.id.rt_map_view);
        mMap = mMapView.getMap();
        mSearchCard = root.findViewById(R.id.rt_search_card);
        mMapButtons = root.findViewById(R.id.rt_map_buttons);
        mSearchInput = root.findViewById(R.id.rt_search_input);
        mBtnClearSearch = root.findViewById(R.id.rt_btn_clear_search);
        mSearchResults = root.findViewById(R.id.rt_search_results);

        mBottomSheet = root.findViewById(R.id.rt_bottom_sheet);
        mSheetBehavior = BottomSheetBehavior.from(mBottomSheet);
        mPeekSetup = root.findViewById(R.id.rt_peek_setup);
        mPeekRunning = root.findViewById(R.id.rt_peek_running);
        mModeLoop = root.findViewById(R.id.rt_mode_loop);
        mModePingpong = root.findViewById(R.id.rt_mode_pingpong);
        mModeOnce = root.findViewById(R.id.rt_mode_once);
        mPeekSummary = root.findViewById(R.id.rt_peek_summary);
        mBtnStartPeek = root.findViewById(R.id.rt_btn_start_peek);
        mBtnStopPeek = root.findViewById(R.id.rt_btn_stop_peek);
        mBtnExitPeek = root.findViewById(R.id.rt_btn_exit_peek);

        mRunTitle = root.findViewById(R.id.rt_run_title);
        mRunDistance = root.findViewById(R.id.rt_run_distance);
        mRunPace = root.findViewById(R.id.rt_run_pace);
        mRunElapsed = root.findViewById(R.id.rt_run_elapsed);
        mRunEta = root.findViewById(R.id.rt_run_eta);
        mRunEtaLabel = root.findViewById(R.id.rt_run_eta_label);
        mRunProgress = root.findViewById(R.id.rt_run_progress);

        mBtnStadium = root.findViewById(R.id.rt_btn_stadium);
        mChipRoadSnap = root.findViewById(R.id.rt_chip_road_snap);
        mBtnImportGpx = root.findViewById(R.id.rt_btn_import_gpx);
        mRouteStats = root.findViewById(R.id.rt_route_stats);
        mParamsLockHint = root.findViewById(R.id.rt_params_lock_hint);
        mTvSpeedVal = root.findViewById(R.id.rt_tv_speed_val);
        mTvPaceJitter = root.findViewById(R.id.rt_tv_pace_jitter);
        mTvRouteJitter = root.findViewById(R.id.rt_tv_route_jitter);
        mTvEstTime = root.findViewById(R.id.rt_tv_est_time);
        mBtnUndo = root.findViewById(R.id.rt_btn_undo);
        mBtnReverse = root.findViewById(R.id.rt_btn_reverse);
        mBtnPointList = root.findViewById(R.id.rt_btn_point_list);
        mBtnClear = root.findViewById(R.id.rt_btn_clear);
        mBtnSave = root.findViewById(R.id.rt_btn_save);
        mEtTargetKm = root.findViewById(R.id.rt_input_target_km);
        mSliderSpeed = root.findViewById(R.id.rt_slider_speed);
        mSliderPaceJitter = root.findViewById(R.id.rt_slider_pace_jitter);
        mSliderRouteJitter = root.findViewById(R.id.rt_slider_route_jitter);
        mTargetGroup = root.findViewById(R.id.rt_target_group);
        mSpeedGroup = root.findViewById(R.id.rt_speed_group);
        mDetailScroll = root.findViewById(R.id.rt_detail_scroll);
        mBtnSaveFavPoint = root.findViewById(R.id.rt_btn_save_fav_point);
        mParamsContainerView = root.findViewById(R.id.rt_params_container);

        initMap();
        initParamsAndChips();
        initButtons();
        initSearch();
        initSheetBehavior();
        initLocationClient();

        syncServiceStateNow();
        updateParamLabels();
        updateRouteStats();
        redrawMapOverlays();
    }

    private int dp(float v) {
        return (int) (v * mActivity.getResources().getDisplayMetrics().density + 0.5f);
    }

    public void applyStatusBarInset(int insetPx) {
        mStatusBarInsetPx = insetPx;
        FrameLayout.LayoutParams lpSearch = (FrameLayout.LayoutParams) mSearchCard.getLayoutParams();
        // CoordinatorLayout 的子 View 默认使用 CoordinatorLayout.LayoutParams
        ViewGroup.LayoutParams rawLp = mSearchCard.getLayoutParams();
        if (rawLp instanceof CoordinatorLayout.LayoutParams) {
            CoordinatorLayout.LayoutParams clp = (CoordinatorLayout.LayoutParams) rawLp;
            clp.topMargin = insetPx + dp(10);
            mSearchCard.setLayoutParams(clp);
        } else if (rawLp instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) rawLp).topMargin = insetPx + dp(10);
            mSearchCard.setLayoutParams(rawLp);
        }

        ViewGroup.LayoutParams rawBtn = mMapButtons.getLayoutParams();
        if (rawBtn instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) rawBtn).topMargin = insetPx + dp(114);
            mMapButtons.setLayoutParams(rawBtn);
        }
    }

    // ========================= 地图与交互 =========================

    private void initMap() {
        mMapView.showZoomControls(false);
        mMap.setMapType(BaiduMap.MAP_TYPE_NORMAL);
        mMap.setMyLocationEnabled(true);
        mMap.setMapStatus(MapStatusUpdateFactory.newLatLngZoom(DEFAULT_CENTER, 16.0f));

        mSimMarkerIcon = BitmapDescriptorFactory.fromBitmap(makeSimPositionBitmap());

        mMap.setOnMapClickListener(new BaiduMap.OnMapClickListener() {
            @Override
            public void onMapClick(LatLng point) {
                onMapPointTapped(point);
            }

            @Override
            public void onMapPoiClick(MapPoi poi) {
                if (poi != null) {
                    onMapPointTapped(poi.getPosition());
                }
            }
        });

        mMap.setOnMapLongClickListener(point -> {
            if (mRunState != MockLocationService.STATE_NONE) {
                mHost.showToast("模拟进行中，编辑路线需先「彻底退出」（暂停仅可修改运动参数）");
                return;
            }
            if (mControlBd.isEmpty()) {
                return;
            }
            // 找最近的控制点（200m 内允许长按删除，或取最近点给出提示）
            int nearest = -1;
            double bestDist = Double.MAX_VALUE;
            for (int i = 0; i < mControlBd.size(); i++) {
                LatLng p = mControlBd.get(i);
                double d = GeoMath.distanceMeters(point.latitude, point.longitude, p.latitude, p.longitude);
                if (d < bestDist) {
                    bestDist = d;
                    nearest = i;
                }
            }
            if (nearest >= 0 && bestDist <= 120.0) {
                mControlBd.remove(nearest);
                onControlPointsEdited("已删除控制点 #" + (nearest + 1));
            } else {
                mHost.showToast("长按位置附近没有控制点（需靠近标记 120m 内）");
            }
        });

        mMap.setOnMarkerDragListener(new BaiduMap.OnMarkerDragListener() {
            @Override
            public void onMarkerDragStart(Marker marker) {
                mIsDraggingMarker = true;
            }

            @Override
            public void onMarkerDrag(Marker marker) {
            }

            @Override
            public void onMarkerDragEnd(Marker marker) {
                mIsDraggingMarker = false;
                if (mRunState != MockLocationService.STATE_NONE) {
                    mHost.showToast("模拟进行中不能移动控制点，请先彻底退出");
                    redrawMapOverlays();
                    return;
                }
                int idx = indexOfMarker(marker);
                if (idx >= 0 && idx < mControlBd.size()) {
                    mControlBd.set(idx, marker.getPosition());
                    mLoopLapMeters = 0;
                    onControlPointsEdited("已移动控制点 #" + (idx + 1));
                }
            }
        });
    }

    private void onMapPointTapped(LatLng point) {
        if (point == null) {
            return;
        }
        if (mSearchResults.getVisibility() == View.VISIBLE) {
            mSearchResults.setVisibility(View.GONE);
            return;
        }
        if (mRunState != MockLocationService.STATE_NONE) {
            mHost.showToast("模拟进行中，修改路线需先「彻底退出」（暂停仅可修改运动参数）");
            return;
        }
        addControlPoint(point);
    }

    private void addControlPoint(LatLng point) {
        if (!mControlBd.isEmpty()) {
            LatLng last = mControlBd.get(mControlBd.size() - 1);
            if (GeoMath.distanceMeters(last.latitude, last.longitude, point.latitude, point.longitude) < 2.0) {
                return;
            }
        }
        mControlBd.add(point);
        mLoopLapMeters = 0;
        onControlPointsEdited(null);
    }

    private void onControlPointsEdited(String toastMsg) {
        mHasDirectTrack = false;
        mLoopLapMeters = 0;
        if (toastMsg != null) {
            mHost.showToast(toastMsg);
        }
        updateRouteStats();
        // 先用平滑曲线立即画出轮廓，同时触发道路规划
        buildLocalTrackPreview();
        redrawMapOverlays();
        scheduleRoadGeneration(false);
    }

    private void scheduleRoadGeneration(boolean immediate) {
        mMainHandler.removeCallbacks(mAutoGenerateRunnable);
        if (mControlBd.size() < 2) {
            mIsGenerating = false;
            mTrackWgs.clear();
            updateRouteStats();
            redrawMapOverlays();
            return;
        }
        mIsGenerating = true;
        mLastPlanMessage = "正在生成路线…";
        mPeekSummary.setText("正在生成路线（" + mControlBd.size() + " 个控制点）…");
        mMainHandler.postDelayed(mAutoGenerateRunnable, immediate ? 0 : 450);
    }

    private final Runnable mAutoGenerateRunnable = () -> startRouteGeneration(false);

    private void buildLocalTrackPreview() {
        if (mControlBd.size() < 2) {
            return;
        }
        try {
            List<CoordPoint> wgs = controlBdToWgs(mControlBd);
            Track t = Track.fromControlCurve(wgs, mRunMode == RouteSimulator.MODE_LOOP);
            List<CoordPoint> preview = sampleTrackWgs(t, 250);
            if (mTrackWgs.isEmpty() || mIsGenerating) {
                // 道路规划回来之前先展示平滑轮廓（标记非道路版本）
            }
            // 仅在尚未有道路结果时绘制预览，避免覆盖已生成轨迹
            if (mTrackWgs.isEmpty()) {
                mTrackWgs.clear();
                mTrackWgs.addAll(preview);
            }
        } catch (Exception ignored) {
        }
    }

    private void startRouteGeneration(boolean autoStartWhenDone) {
        if (mControlBd.size() < 2) {
            mIsGenerating = false;
            if (autoStartWhenDone) {
                mHost.showToast("请至少添加 2 个控制点");
            }
            return;
        }
        mPendingStartAfterGenerate = mPendingStartAfterGenerate || autoStartWhenDone;
        final int requestControlCount = mControlBd.size();
        mIsGenerating = true;

        RoutePlanner planner = getRoutePlanner();
        planner.generate(new ArrayList<>(mControlBd), mRoadSnap, mRunMode == RouteSimulator.MODE_LOOP,
                (trackWgs, usedRoad, message, permissionBlocked) -> {
                    // 若期间控制点又被修改，RoutePlanner 内部 token 已自动丢弃旧回调
                    mIsGenerating = false;
                    mLastPlanMessage = message;
                    mHasDirectTrack = true;
                    mTrackWgs.clear();
                    mTrackWgs.addAll(trackWgs);
                    if (permissionBlocked) {
                        // 地图 Key 未开通路线规划权限：记住该状态并关闭芯片，避免每次选点都白等请求
                        mRoadSnap = false;
                        mPrefs.edit().putBoolean("road_snap_unsupported", true).apply();
                        mBinding = true;
                        mChipRoadSnap.setChecked(false);
                        mBinding = false;
                    }
                    updateRouteStats();
                    updatePeekSummaryText();
                    redrawMapOverlays();
                    if (mPendingStartAfterGenerate) {
                        mPendingStartAfterGenerate = false;
                        startSimulation();
                    }
                    if (permissionBlocked) {
                        mHost.showToast("当前地图密钥未开通路线规划，已自动改用平滑连线（可手动重新开启贴合道路重试）");
                    }
                });
    }

    private RoutePlanner mRoutePlanner;

    private RoutePlanner getRoutePlanner() {
        if (mRoutePlanner == null) {
            mRoutePlanner = new RoutePlanner(mActivity);
        }
        return mRoutePlanner;
    }

    // ========================= 参数与控件 =========================

    private void initParamsAndChips() {
        mBinding = true;
        // 之前检测到地图 Key 无路线规划权限时默认关闭贴合道路，用户可手动再打开重试
        mRoadSnap = !mPrefs.getBoolean("road_snap_unsupported", false);
        mChipRoadSnap.setChecked(mRoadSnap);
        int savedMode = mPrefs.getInt("last_run_mode", RouteSimulator.MODE_LOOP);
        setRunModeChecked(savedMode, false);
        mRunMode = savedMode;

        String targetKm = mPrefs.getString("last_target_km", "3.0");
        mEtTargetKm.setText(targetKm);
        try {
            mSliderSpeed.setValue(Float.parseFloat(mPrefs.getString("last_speed", "2.5")));
        } catch (Exception e) {
            mSliderSpeed.setValue(2.5f);
        }
        try {
            mSliderPaceJitter.setValue(Float.parseFloat(mPrefs.getString("last_pace_jitter", "10")));
        } catch (Exception e) {
            mSliderPaceJitter.setValue(10f);
        }
        try {
            mSliderRouteJitter.setValue(Float.parseFloat(mPrefs.getString("last_route_jitter", "1.5")));
        } catch (Exception e) {
            mSliderRouteJitter.setValue(1.5f);
        }
        mBinding = false;
        syncTargetChips();
        syncSpeedChips();

        View.OnClickListener modeClick = v -> {
            if (mBinding) return;
            int mode = v.getId() == R.id.rt_mode_pingpong ? RouteSimulator.MODE_PINGPONG
                    : v.getId() == R.id.rt_mode_once ? RouteSimulator.MODE_ONCE : RouteSimulator.MODE_LOOP;
            setRunModeChecked(mode, false);
            mRunMode = mode;
            mPrefs.edit().putInt("last_run_mode", mode).apply();
            onRunModeChanged();
        };
        mModeLoop.setOnClickListener(modeClick);
        mModePingpong.setOnClickListener(modeClick);
        mModeOnce.setOnClickListener(modeClick);

        mChipRoadSnap.setOnCheckedChangeListener((b, checked) -> {
            if (mBinding) return;
            mRoadSnap = checked;
            if (checked) {
                mPrefs.edit().putBoolean("road_snap_unsupported", false).apply();
            }
            mLoopLapMeters = 0;
            if (mControlBd.size() >= 2) {
                onControlPointsEdited(checked ? "已开启贴合道路，重新规划路线" : "已切换为自由平滑连线");
            }
        });

        // 目标距离快捷 chip
        bindTargetChip(R.id.rt_t_1, "1");
        bindTargetChip(R.id.rt_t_3, "3");
        bindTargetChip(R.id.rt_t_5, "5");
        bindTargetChip(R.id.rt_t_10, "10");
        bindTargetChip(R.id.rt_t_free, "0");

        mEtTargetKm.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!mBinding) {
                    syncTargetChips();
                    updateParamLabels();
                }
            }
        });

        // 速度预设 chip
        bindSpeedChip(R.id.rt_chip_speed_walk, 1.2f);
        bindSpeedChip(R.id.rt_chip_speed_jog, 2.5f);
        bindSpeedChip(R.id.rt_chip_speed_run, 3.3f);
        bindSpeedChip(R.id.rt_chip_speed_bike, 5.5f);

        mSliderSpeed.addOnChangeListener((s, v, fromUser) -> {
            if (!mBinding) {
                syncSpeedChips();
                updateParamLabels();
            }
        });
        mSliderPaceJitter.addOnChangeListener((s, v, fromUser) -> {
            if (!mBinding) updateParamLabels();
        });
        mSliderRouteJitter.addOnChangeListener((s, v, fromUser) -> {
            if (!mBinding) updateParamLabels();
        });
    }

    private void bindTargetChip(int id, String val) {
        mActivity.findViewById(id).setOnClickListener(v -> {
            mEtTargetKm.setText(val);
            mEtTargetKm.setSelection(mEtTargetKm.getText().length());
            mEtTargetKm.post(this::syncTargetChips);
            updateParamLabels();
        });
    }

    private void syncTargetChips() {
        if (mTargetGroup == null || mEtTargetKm == null) return;
        double v = parseDoubleSafe(mEtTargetKm.getText() != null ? mEtTargetKm.getText().toString() : "", -1);
        int targetId = -1;
        if (Math.abs(v - 1.0) < 1e-6) targetId = R.id.rt_t_1;
        else if (Math.abs(v - 3.0) < 1e-6) targetId = R.id.rt_t_3;
        else if (Math.abs(v - 5.0) < 1e-6) targetId = R.id.rt_t_5;
        else if (Math.abs(v - 10.0) < 1e-6) targetId = R.id.rt_t_10;
        else if (Math.abs(v) < 1e-6) targetId = R.id.rt_t_free;
        mBinding = true;
        if (targetId == -1) {
            mTargetGroup.clearCheck();
        } else {
            mTargetGroup.check(targetId);
        }
        mBinding = false;
    }

    private void syncSpeedChips() {
        if (mSpeedGroup == null || mSliderSpeed == null) return;
        float v = mSliderSpeed.getValue();
        int id = -1;
        if (Math.abs(v - 1.2f) < 0.01f) id = R.id.rt_chip_speed_walk;
        else if (Math.abs(v - 2.5f) < 0.01f) id = R.id.rt_chip_speed_jog;
        else if (Math.abs(v - 3.3f) < 0.01f) id = R.id.rt_chip_speed_run;
        else if (Math.abs(v - 5.5f) < 0.01f) id = R.id.rt_chip_speed_bike;
        mBinding = true;
        if (id == -1) {
            mSpeedGroup.clearCheck();
        } else {
            mSpeedGroup.check(id);
        }
        mBinding = false;
    }

    private void bindSpeedChip(int id, float speed) {
        mActivity.findViewById(id).setOnClickListener(v -> {
            mSliderSpeed.setValue(speed);
            mSliderSpeed.post(this::syncSpeedChips);
            updateParamLabels();
        });
    }

    private void setRunModeChecked(int mode, boolean fromUser) {
        mBinding = true;
        mModeLoop.setChecked(mode == RouteSimulator.MODE_LOOP);
        mModePingpong.setChecked(mode == RouteSimulator.MODE_PINGPONG);
        mModeOnce.setChecked(mode == RouteSimulator.MODE_ONCE);
        mBinding = false;
    }

    private void onRunModeChanged() {
        if (mRunState != MockLocationService.STATE_NONE) {
            mHost.showToast("模拟进行中不能切换运动模式，请先彻底退出");
            return;
        }
        if (mLoopLapMeters > 0 && mRunMode != RouteSimulator.MODE_LOOP) {
            // 操场圈也可以折返跑，但去掉闭环属性，由开放曲线处理
            mHasDirectTrack = false;
        }
        updateRouteStats();
        if (mControlBd.size() >= 2) {
            mHasDirectTrack = false;
            scheduleRoadGeneration(true);
        }
        updateParamLabels();
    }

    private void updateParamLabels() {
        float speed = mSliderSpeed.getValue();
        mTvSpeedVal.setText(String.format(Locale.US, "%.2f m/s（%s）", speed, paceString(speed)));
        mTvPaceJitter.setText(String.format(Locale.US, "%d%%", Math.round(mSliderPaceJitter.getValue())));
        mTvRouteJitter.setText(String.format(Locale.US, "%.1f 米", mSliderRouteJitter.getValue()));

        double targetKm = parseDoubleSafe(mEtTargetKm.getText() != null ? mEtTargetKm.getText().toString() : "0", 0);
        if (targetKm <= 0) {
            mTvEstTime.setText("目标为不限距离：一直按当前节奏跑，直到手动暂停或彻底退出");
        } else {
            // 按平均 95% 基础速度估算（考虑起步与偶发减速）
            double avgSpeed = speed * 0.94;
            double seconds = targetKm * 1000.0 / Math.max(0.2, avgSpeed);
            mTvEstTime.setText(String.format(Locale.US, "预计用时：约 %s", humanDuration(seconds)));
        }
        maybePushParamsToService();
    }

    /** 仅在暂停/已完成（保持原位）状态下实时把运动参数同步给服务；运行中保持锁定。 */
    private void maybePushParamsToService() {
        if (mRunState != MockLocationService.STATE_PAUSED
                && mRunState != MockLocationService.STATE_FINISHED_HOLD) {
            return;
        }
        mMainHandler.removeCallbacks(mPushParamsRunnable);
        mMainHandler.postDelayed(mPushParamsRunnable, 200);
    }

    private void pushParamsToService() {
        if (mRunState != MockLocationService.STATE_PAUSED
                && mRunState != MockLocationService.STATE_FINISHED_HOLD) {
            return;
        }
        try {
            double targetKm = parseDoubleSafe(mEtTargetKm.getText().toString(), 3.0);
            if (targetKm < 0 || targetKm > 1000.0) {
                return;
            }
            Intent intent = new Intent(mActivity, MockLocationService.class);
            intent.setAction(MockLocationService.ACTION_UPDATE_PARAMS);
            putRouteParamExtras(intent, targetKm);
            mActivity.startService(intent);
            saveRouteParamPrefs(targetKm);
        } catch (Exception ignored) {
        }
    }

    private void putRouteParamExtras(Intent intent, double targetKm) {
        double speed = mSliderSpeed.getValue();
        double paceJitter = mSliderPaceJitter.getValue() / 100.0;
        double routeJitter = mSliderRouteJitter.getValue();
        intent.putExtra(MockLocationService.EXTRA_TARGET_M, targetKm * 1000.0);
        intent.putExtra(MockLocationService.EXTRA_BASE_SPEED, speed);
        intent.putExtra(MockLocationService.EXTRA_PACE_JITTER, paceJitter);
        intent.putExtra(MockLocationService.EXTRA_ROUTE_JITTER, routeJitter);
    }

    private void saveRouteParamPrefs(double targetKm) {
        mPrefs.edit()
                .putString("last_target_km", trimNum(targetKm))
                .putString("last_speed", String.valueOf(mSliderSpeed.getValue()))
                .putString("last_pace_jitter", String.valueOf(mSliderPaceJitter.getValue()))
                .putString("last_route_jitter", String.valueOf(mSliderRouteJitter.getValue()))
                .apply();
    }

    private void initButtons() {
        mBtnStartPeek.setOnClickListener(v -> startSimulation());
        mBtnStopPeek.setOnClickListener(v -> onPauseResumeClicked());
        mBtnExitPeek.setOnClickListener(v -> confirmFullExit());

        mBtnStadium.setOnClickListener(v -> showStadiumDialog());
        mBtnImportGpx.setOnClickListener(v -> mHost.onImportGpxRequested());

        mBtnUndo.setOnClickListener(v -> {
            if (mRunState != MockLocationService.STATE_NONE) {
                mHost.showToast("模拟进行中不能编辑路线，请先彻底退出");
                return;
            }
            if (!mControlBd.isEmpty()) {
                mControlBd.remove(mControlBd.size() - 1);
                onControlPointsEdited("已撤销上一点");
            }
        });

        mBtnReverse.setOnClickListener(v -> {
            if (mRunState != MockLocationService.STATE_NONE) {
                mHost.showToast("模拟进行中不能编辑路线，请先彻底退出");
                return;
            }
            if (mControlBd.size() < 2) {
                mHost.showToast("至少需要 2 个控制点才能反向");
                return;
            }
            java.util.Collections.reverse(mControlBd);
            // 反向已有轨迹（逆序点集同样连续，无需重新规划）
            java.util.Collections.reverse(mTrackWgs);
            redrawMapOverlays();
            updateRouteStats();
            mHost.showToast("已反转路线方向");
        });

        mBtnPointList.setOnClickListener(v -> showPointListDialog());
        mBtnClear.setOnClickListener(v -> {
            if (mRunState != MockLocationService.STATE_NONE) {
                mHost.showToast("模拟进行中不能清空路线，请先彻底退出");
                return;
            }
            if (mControlBd.isEmpty() && mTrackWgs.isEmpty()) {
                return;
            }
            new MaterialAlertDialogBuilder(mActivity)
                    .setTitle("清空当前路线")
                    .setMessage("清空所有控制点和当前轨迹？已保存到路线库的预设不受影响。")
                    .setPositiveButton("清空", (d, which) -> clearRoute())
                    .setNegativeButton("取消", null)
                    .show();
        });

        mBtnSave.setOnClickListener(v -> saveCurrentRouteDialog());

        mBtnSaveFavPoint.setOnClickListener(v -> {
            LatLng center = mMap.getMapStatus() != null ? mMap.getMapStatus().target : null;
            if (center == null) return;
            mHost.showToast("已收藏地图中心点 (" + String.format(Locale.US, "%.5f, %.5f", center.latitude, center.longitude) + ")");
            String defaultName = "常用位置 " + (mStore.listPoints().size() + 1);
            showTextInputDialog("收藏常用位置", "位置名称", defaultName, name -> {
                mStore.savePoint(name, center.latitude, center.longitude);
                mHost.showToast("已收藏到「路线库 → 收藏位置」");
            });
        });

        // 地图右侧悬浮按钮
        mActivity.findViewById(R.id.rt_btn_locate).setOnClickListener(v -> moveToMyLocation());
        mActivity.findViewById(R.id.rt_btn_map_type).setOnClickListener(v -> toggleMapType());
        mActivity.findViewById(R.id.rt_btn_fit_route).setOnClickListener(v -> fitRouteBounds());
        mActivity.findViewById(R.id.rt_btn_zoom_in).setOnClickListener(v -> mMap.animateMapStatus(MapStatusUpdateFactory.zoomIn()));
        mActivity.findViewById(R.id.rt_btn_zoom_out).setOnClickListener(v -> mMap.animateMapStatus(MapStatusUpdateFactory.zoomOut()));
    }

    // ========================= BottomSheet =========================

    private void initSheetBehavior() {
        mSheetBehavior.setHideable(false);
        mSheetBehavior.setFitToContents(true);
        mSheetBehavior.setSkipCollapsed(false);

        mDetailScroll.post(() -> {
            int screenH = mActivity.getResources().getDisplayMetrics().heightPixels;
            ViewGroup.LayoutParams lp = mDetailScroll.getLayoutParams();
            lp.height = (int) (screenH * 0.46);
            mDetailScroll.setLayoutParams(lp);
            updateSheetPeekHeight();
        });

        mSheetBehavior.addBottomSheetCallback(new BottomSheetBehavior.BottomSheetCallback() {
            @Override
            public void onStateChanged(@androidx.annotation.NonNull View bottomSheet, int newState) {
            }

            @Override
            public void onSlide(@androidx.annotation.NonNull View bottomSheet, float slideOffset) {
                // 地图底部留白跟随抽屉高度，比例尺不被遮住
                int visibleBottom = Math.max(0, bottomSheet.getHeight() - bottomSheet.getTop());
                mMapView.setPadding(0, mStatusBarInsetPx + dp(56), 0, visibleBottom + dp(8));
            }
        });

        // 点击顶部空白/拖拽把手或摘要可展开收起详情
        mPeekSummary.setOnClickListener(v -> toggleSheetExpanded());
    }

    private void toggleSheetExpanded() {
        if (mSheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED) {
            mSheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
        } else {
            mSheetBehavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        }
    }

    private void collapseSheet() {
        mSheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
    }

    private void updateSheetPeekHeight() {
        mBottomSheet.post(() -> {
            View activePeek = (mRunState == MockLocationService.STATE_NONE) ? mPeekSetup : mPeekRunning;
            int peekContentH = activePeek.getHeight();
            if (peekContentH <= 0) {
                peekContentH = dp(180);
            }
            int totalPeek = dp(20) + peekContentH;
            mSheetBehavior.setPeekHeight(totalPeek);
            // 同步设置地图底部 padding
            if (mSheetBehavior.getState() == BottomSheetBehavior.STATE_COLLAPSED) {
                mMapView.setPadding(0, mStatusBarInsetPx + dp(56), 0, totalPeek + dp(8));
            }
        });
    }

    public boolean handleBackPressed() {
        if (mSearchResults.getVisibility() == View.VISIBLE) {
            mSearchResults.setVisibility(View.GONE);
            hideKeyboard();
            return true;
        }
        if (mSheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED) {
            collapseSheet();
            return true;
        }
        return false;
    }

    // ========================= 路线统计与绘制 =========================

    private void updateRouteStats() {
        double lenM = computeCurrentRouteLengthM();
        String extra = "";
        if (mControlBd.size() < 2 && mTrackWgs.isEmpty()) {
            mRouteStats.setText("路线全长 0.00 km · 0 个控制点");
            return;
        }
        if (mLoopLapMeters > 0) {
            extra = String.format(Locale.US, "（标准圈 %.0fm，可跑 %.2f 圈）",
                    mLoopLapMeters, parseDoubleSafe(mEtTargetKm.getText().toString(), 0) * 1000.0 / mLoopLapMeters);
        }
        String modeHint = mRunMode == RouteSimulator.MODE_LOOP ? "循环" : mRunMode == RouteSimulator.MODE_PINGPONG ? "折返" : "单程";
        mRouteStats.setText(String.format(Locale.US, "全长 %.2f km · %s跑 · %d 个控制点%s",
                lenM / 1000.0, modeHint, mControlBd.size(), extra));
        updateParamLabels();
    }

    private void updatePeekSummaryText() {
        if (mRunState != MockLocationService.STATE_NONE) {
            return;
        }
        if (mIsGenerating) {
            mPeekSummary.setText("正在规划路线，请稍候…");
            return;
        }
        if (mControlBd.size() < 2 && mTrackWgs.size() < 2) {
            mPeekSummary.setText("点地图添加控制点，或展开面板用「快速绕圈」");
            return;
        }
        double km = computeCurrentRouteLengthM() / 1000.0;
        String prefix = (mCurrentPresetName != null && !mCurrentPresetName.isEmpty()) ? mCurrentPresetName + " · " : "";
        mPeekSummary.setText(String.format(Locale.US, "%s%.2f km · %s", prefix, km,
                TextUtils.isEmpty(mLastPlanMessage) ? (mRoadSnap ? "路线已生成" : "平滑连线") : mLastPlanMessage));
    }

    private double computeCurrentRouteLengthM() {
        if (mTrackWgs.size() >= 2) {
            double sum = 0;
            for (int i = 1; i < mTrackWgs.size(); i++) {
                CoordPoint a = mTrackWgs.get(i - 1);
                CoordPoint b = mTrackWgs.get(i);
                sum += GeoMath.distanceMeters(a.lat, a.lng, b.lat, b.lng);
            }
            if (mRunMode == RouteSimulator.MODE_LOOP) {
                CoordPoint f = mTrackWgs.get(0);
                CoordPoint l = mTrackWgs.get(mTrackWgs.size() - 1);
                double gap = GeoMath.distanceMeters(f.lat, f.lng, l.lat, l.lng);
                if (gap > 0.5 && gap < sum * 0.3) sum += gap;
            }
            return sum;
        }
        double sum = 0;
        for (int i = 1; i < mControlBd.size(); i++) {
            LatLng a = mControlBd.get(i - 1);
            LatLng b = mControlBd.get(i);
            sum += GeoMath.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude);
        }
        return sum;
    }

    private void redrawMapOverlays() {
        if (mIsDraggingMarker) {
            return;
        }
        mMap.clear();
        mControlMarkers.clear();
        mRoutePolyline = null;
        mTraveledPolyline = null;
        mSimPositionMarker = null;

        // 1. 绘制路线折线（BD09）
        if (mTrackWgs.size() >= 2) {
            List<LatLng> bdLine = new ArrayList<>();
            int step = Math.max(1, mTrackWgs.size() / 1500);
            for (int i = 0; i < mTrackWgs.size(); i += step) {
                CoordPoint p = mTrackWgs.get(i);
                double[] bd = GeoMath.wgs2bd(p.lng, p.lat);
                bdLine.add(new LatLng(bd[1], bd[0]));
            }
            if (mRunMode == RouteSimulator.MODE_LOOP && !bdLine.isEmpty()) {
                LatLng first = bdLine.get(0);
                LatLng last = bdLine.get(bdLine.size() - 1);
                if (GeoMath.distanceMeters(first.latitude, first.longitude, last.latitude, last.longitude) > 0.5) {
                    bdLine.add(first); // 画线闭合显示，不影响内部 Track 连续函数
                }
            }
            if (bdLine.size() >= 2) {
                mRoutePolyline = (Polyline) mMap.addOverlay(new PolylineOptions()
                        .points(bdLine).width(14).color(0x990E6F63));
            }
        } else if (mControlBd.size() >= 2) {
            mRoutePolyline = (Polyline) mMap.addOverlay(new PolylineOptions()
                    .points(new ArrayList<>(mControlBd)).width(10).color(0x660E6F63));
        }

        // 2. 绘制控制点序号标记
        for (int i = 0; i < mControlBd.size(); i++) {
            int labelNum = i + 1;
            int color = 0xFF0E6F63;
            if (i == 0) {
                color = 0xFF15803D;
            } else if (i == mControlBd.size() - 1 && mRunMode != RouteSimulator.MODE_LOOP) {
                color = 0xFFC2410C;
            }
            BitmapDescriptor icon = getBadgeIcon(String.valueOf(labelNum), color);
            Marker m = (Marker) mMap.addOverlay(new MarkerOptions()
                    .position(mControlBd.get(i))
                    .icon(icon)
                    .draggable(mRunState == MockLocationService.STATE_NONE)
                    .anchor(0.5f, 0.5f));
            m.setTitle(String.valueOf(i));
            mControlMarkers.add(m);
        }

        // 3. 若模拟进行中，恢复当前位置与已走轨迹
        if (mRunState != MockLocationService.STATE_NONE && mLastSimBd != null) {
            mSimPositionMarker = (Marker) mMap.addOverlay(new MarkerOptions()
                    .position(mLastSimBd).icon(mSimMarkerIcon).anchor(0.5f, 0.5f));
            mSimPositionMarker.setRotate(mLastSimBearing);
        }
    }

    private BitmapDescriptor getBadgeIcon(String label, int color) {
        String key = label + "_" + color;
        BitmapDescriptor cached = mBadgeCache.get(key);
        if (cached != null) {
            return cached;
        }
        BitmapDescriptor created = BitmapDescriptorFactory.fromBitmap(makeNumberBadgeBitmap(label, color));
        mBadgeCache.put(key, created);
        return created;
    }

    private Bitmap makeNumberBadgeBitmap(String label, int fillColor) {
        int size = 76;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 底部微阴影
        p.setColor(0x33000000);
        canvas.drawCircle(size / 2f, size / 2f + 3f, size / 2f - 6f, p);

        // 白边
        p.setColor(Color.WHITE);
        canvas.drawCircle(size / 2f, size / 2f, size / 2f - 4f, p);

        // 主体圆
        p.setColor(fillColor);
        canvas.drawCircle(size / 2f, size / 2f, size / 2f - 8f, p);

        // 数字
        p.setColor(Color.WHITE);
        p.setTextAlign(Paint.Align.CENTER);
        p.setFakeBoldText(true);
        float textSize = label.length() >= 3 ? 22f : (label.length() == 2 ? 27f : 32f);
        p.setTextSize(textSize);
        Paint.FontMetrics fm = p.getFontMetrics();
        float baseline = size / 2f - (fm.ascent + fm.descent) / 2f;
        canvas.drawText(label, size / 2f, baseline, p);
        return bmp;
    }

    private Bitmap makeSimPositionBitmap() {
        int size = 108;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float c = size / 2f;

        // 外圈光晕
        p.setColor(0x44E11D48);
        canvas.drawCircle(c, c, c - 2, p);

        // 白色圆盘
        p.setColor(Color.WHITE);
        canvas.drawCircle(c, c, 28, p);

        // 红色主体
        p.setColor(0xFFE11D48);
        canvas.drawCircle(c, c, 21, p);

        // 指向上方的白色小箭头（随 bearing 旋转）
        p.setColor(Color.WHITE);
        Path arrow = new Path();
        arrow.moveTo(c, c - 14);
        arrow.lineTo(c + 10, c + 9);
        arrow.lineTo(c, c + 4);
        arrow.lineTo(c - 10, c + 9);
        arrow.close();
        canvas.drawPath(arrow, p);
        return bmp;
    }

    private int indexOfMarker(Marker marker) {
        for (int i = 0; i < mControlMarkers.size(); i++) {
            if (mControlMarkers.get(i) == marker) {
                return i;
            }
        }
        // 兼容部分机型回调包装实例不同：按 title 序号匹配
        String title = marker.getTitle();
        if (title != null) {
            try {
                int idx = Integer.parseInt(title);
                if (idx >= 0 && idx < mControlMarkers.size()) return idx;
            } catch (Exception ignored) {
            }
        }
        return -1;
    }

    public void fitRouteBounds() {
        List<LatLng> pts = new ArrayList<>();
        if (mTrackWgs.size() >= 2) {
            int step = Math.max(1, mTrackWgs.size() / 120);
            for (int i = 0; i < mTrackWgs.size(); i += step) {
                CoordPoint p = mTrackWgs.get(i);
                double[] bd = GeoMath.wgs2bd(p.lng, p.lat);
                pts.add(new LatLng(bd[1], bd[0]));
            }
        } else {
            pts.addAll(mControlBd);
        }
        if (pts.isEmpty()) {
            mHost.showToast("还没有路线，点击地图添加控制点后再试");
            return;
        }
        collapseSheet();
        mBottomSheet.postDelayed(() -> {
            collapseSheet();
            if (pts.size() == 1) {
                mMap.animateMapStatus(MapStatusUpdateFactory.newLatLngZoom(pts.get(0), 16.5f), 350);
                return;
            }
            try {
                LatLngBounds.Builder b = new LatLngBounds.Builder();
                for (LatLng p : pts) b.include(p);
                mMap.animateMapStatus(MapStatusUpdateFactory.newLatLngBounds(
                        b.build(), dp(40), mStatusBarInsetPx + dp(100), dp(60), mSheetBehavior.getPeekHeight() + dp(40)), 350);
            } catch (Exception e) {
                mMap.animateMapStatus(MapStatusUpdateFactory.newLatLngZoom(pts.get(0), 16f), 300);
            }
        }, 120);
    }

    // ========================= 操场快速绕圈 =========================

    private void showStadiumDialog() {
        if (mRunState != MockLocationService.STATE_NONE) {
            mHost.showToast("模拟进行中，生成新路线前请先彻底退出当前模拟");
            return;
        }
        LinearLayout box = new LinearLayout(mActivity);
        box.setOrientation(LinearLayout.VERTICAL);
        int padH = dp(24);
        box.setPadding(padH, dp(6), padH, 0);

        TextView desc = new TextView(mActivity);
        desc.setTextSize(13.5f);
        desc.setTextColor(0xFF475853);
        desc.setLineSpacing(dp(2), 1.15f);
        desc.setText("以当前地图中心为圆心生成首尾无缝闭合的标准田径场跑道，循环跑跨圈零跳变、永不瞬移。");
        box.addView(desc);

        RadioGroup group = new RadioGroup(mActivity);
        group.setOrientation(RadioGroup.VERTICAL);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gLp.topMargin = dp(8);
        box.addView(group, gLp);

        String[] labels = {"标准操场 400 米 / 圈", "800 米 / 圈", "1000 米（1 公里）/ 圈", "自定义圈长…"};
        int[] ids = new int[labels.length];
        for (int i = 0; i < labels.length; i++) {
            RadioButton rb = new RadioButton(mActivity);
            rb.setText(labels[i]);
            rb.setTextSize(14.5f);
            rb.setTextColor(0xFF15201D);
            rb.setId(View.generateViewId());
            ids[i] = rb.getId();
            if (i == 0) rb.setChecked(true);
            group.addView(rb, new RadioGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        }

        new MaterialAlertDialogBuilder(mActivity)
                .setTitle("一键生成闭合跑道")
                .setView(box)
                .setPositiveButton("生成路线", (d, which) -> {
                    int checked = group.getCheckedRadioButtonId();
                    double lap = 400.0;
                    boolean custom = false;
                    if (checked == ids[1]) lap = 800.0;
                    else if (checked == ids[2]) lap = 1000.0;
                    else if (checked == ids[3]) custom = true;

                    if (custom) {
                        showTextInputDialog("自定义单圈长度", "单圈长度（米，100~20000）", "400", text -> {
                            double v = parseDoubleSafe(text, 0);
                            if (v < 100 || v > 20000) {
                                mHost.showToast("单圈长度请在 100 ~ 20000 米之间");
                            } else {
                                generateStadium(v);
                            }
                        });
                    } else {
                        generateStadium(lap);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void generateStadium(double lapMeters) {
        LatLng centerBd = (mMap.getMapStatus() != null && mMap.getMapStatus().target != null)
                ? mMap.getMapStatus().target : DEFAULT_CENTER;
        double[] wgs = GeoMath.bd2wgs(centerBd.longitude, centerBd.latitude);

        Track stadium = Track.stadiumLoop(wgs[1], wgs[0], lapMeters);
        double actualLap = stadium.lengthM();

        mLoopLapMeters = actualLap;
        mRunMode = RouteSimulator.MODE_LOOP;
        setRunModeChecked(RouteSimulator.MODE_LOOP, false);
        mPrefs.edit().putInt("last_run_mode", RouteSimulator.MODE_LOOP).apply();

        mBinding = true;
        mRoadSnap = false;
        mChipRoadSnap.setChecked(false);
        mBinding = false;

        // 8 个参考控制点用于显示与可选拖动编辑；轨迹直接使用精确跑道
        List<CoordPoint> loopWgs = sampleTrackWgs(stadium, 200);
        mTrackWgs.clear();
        mTrackWgs.addAll(loopWgs);

        mControlBd.clear();
        for (int i = 0; i < 8; i++) {
            CoordPoint p = stadium.sampleLatLng(actualLap * i / 8.0);
            double[] bd = GeoMath.wgs2bd(p.lng, p.lat);
            mControlBd.add(new LatLng(bd[1], bd[0]));
        }
        mHasDirectTrack = true;
        mCurrentPresetId = null;
        mCurrentPresetName = String.format(Locale.US, "%.0fm 操场圈", actualLap);
        mLastPlanMessage = "标准闭合跑道已生成";

        mCenterOnLatLng(centerBd, 16.8f);
        updateRouteStats();
        updatePeekSummaryText();
        redrawMapOverlays();
        collapseSheet();
        fitRouteBounds();
        mHost.showToast(String.format(Locale.US, "已生成 %.1fm 闭合跑道，点「开始模拟」即可循环跑", actualLap));
    }

    // ========================= 点位列表与保存 =========================

    private void showPointListDialog() {
        if (mControlBd.isEmpty()) {
            mHost.showToast("当前还没有控制点，点击地图添加");
            return;
        }
        final List<LatLng> snapshot = new ArrayList<>(mControlBd);
        final List<LatLng> working = new ArrayList<>(snapshot);

        LinearLayout container = new LinearLayout(mActivity);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        container.setPadding(pad, dp(8), pad, 0);

        final TextView header = new TextView(mActivity);
        header.setTextSize(13);
        header.setTextColor(0xFF475853);
        header.setPadding(0, 0, 0, dp(6));
        header.setText("点击右侧图标删除对应点，完成后点「应用修改」生效");
        container.addView(header);

        final RecyclerView rv = new RecyclerView(mActivity);
        rv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(380)));
        rv.setLayoutManager(new LinearLayoutManager(mActivity));

        final class PointRowHolder extends RecyclerView.ViewHolder {
            TextView index, coords;
            ImageButton delete;

            PointRowHolder(View itemView) {
                super(itemView);
                index = itemView.findViewById(R.id.pt_index);
                coords = itemView.findViewById(R.id.pt_coords);
                delete = itemView.findViewById(R.id.pt_btn_delete);
            }
        }

        RecyclerView.Adapter<RecyclerView.ViewHolder> adapter = new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @androidx.annotation.NonNull
            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(@androidx.annotation.NonNull ViewGroup parent, int viewType) {
                View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_point_row, parent, false);
                return new PointRowHolder(v);
            }

            @Override
            public void onBindViewHolder(@androidx.annotation.NonNull RecyclerView.ViewHolder holder, int position) {
                PointRowHolder h = (PointRowHolder) holder;
                LatLng p = working.get(position);
                h.index.setText("#" + (position + 1));
                h.coords.setText(String.format(Locale.US, "%.6f, %.6f", p.latitude, p.longitude));
                h.delete.setOnClickListener(v -> {
                    int pos = h.getBindingAdapterPosition();
                    if (pos >= 0 && pos < working.size()) {
                        working.remove(pos);
                        header.setText("已标记删除 " + (snapshot.size() - working.size())
                                + " 个点，点「应用修改」生效");
                        notifyDataSetChanged();
                    }
                });
            }

            @Override
            public int getItemCount() {
                return working.size();
            }
        };
        rv.setAdapter(adapter);
        container.addView(rv);

        new MaterialAlertDialogBuilder(mActivity)
                .setTitle("控制点列表（共 " + working.size() + " 个）")
                .setView(container)
                .setPositiveButton("应用修改", (d, which) -> {
                    if (mRunState != MockLocationService.STATE_NONE) {
                        mHost.showToast("模拟进行中，请先彻底退出当前模拟");
                        return;
                    }
                    mControlBd.clear();
                    mControlBd.addAll(working);
                    onControlPointsEdited("已应用控制点修改");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void saveCurrentRouteDialog() {
        if (mRunState != MockLocationService.STATE_NONE) {
            mHost.showToast("模拟进行中，请先彻底退出当前模拟再保存预设");
            return;
        }
        if (mTrackWgs.size() < 2) {
            if (mControlBd.size() < 2) {
                mHost.showToast("请先生成一条路线（至少 2 个控制点）再保存");
                return;
            }
            // 还没生成轨迹则先生成（自由平滑即可立即保存）
            List<CoordPoint> wgs = controlBdToWgs(mControlBd);
            try {
                Track t = Track.fromControlCurve(wgs, mRunMode == RouteSimulator.MODE_LOOP);
                mTrackWgs.clear();
                mTrackWgs.addAll(sampleTrackWgs(t, 300));
                mHasDirectTrack = true;
            } catch (Exception e) {
                mHost.showToast("路线太短，请拉开控制点间距后再保存");
                return;
            }
        }

        final String suggested = (mCurrentPresetName != null && !mCurrentPresetName.isEmpty())
                ? mCurrentPresetName : ("我的路线 " + (mStore.listRoutes().size() + 1));

        if (mCurrentPresetId != null) {
            String[] options = {"更新原预设「" + mCurrentPresetName + "」", "另存为新预设"};
            new MaterialAlertDialogBuilder(mActivity)
                    .setTitle("保存路线")
                    .setItems(options, (d, which) -> {
                        if (which == 0) {
                            PresetStore.RoutePreset p = buildPresetFromCurrent(mCurrentPresetName);
                            p.id = mCurrentPresetId;
                            mStore.saveRoute(p);
                            mHost.showToast("已更新预设「" + mCurrentPresetName + "」");
                        } else {
                            showTextInputDialog("另存为新预设", "路线名称", suggested, name -> persistPresetAsNew(name));
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } else {
            showTextInputDialog("保存路线预设", "路线名称", suggested, name -> persistPresetAsNew(name));
        }
    }

    private void persistPresetAsNew(String name) {
        PresetStore.RoutePreset p = buildPresetFromCurrent(name);
        mCurrentPresetId = mStore.saveRoute(p);
        mCurrentPresetName = name;
        updatePeekSummaryText();
        mHost.showToast("已保存到路线库：「" + name + "」");
    }

    private PresetStore.RoutePreset buildPresetFromCurrent(String name) {
        PresetStore.RoutePreset p = new PresetStore.RoutePreset();
        p.name = name;
        p.runMode = mRunMode;
        p.targetKm = parseDoubleSafe(mEtTargetKm.getText().toString(), 3.0);
        p.baseSpeed = mSliderSpeed.getValue();
        p.paceJitterPct = mSliderPaceJitter.getValue();
        p.routeJitterM = mSliderRouteJitter.getValue();
        p.roadSnap = mRoadSnap;
        for (LatLng pt : mControlBd) {
            p.controlBd.add(new double[]{pt.latitude, pt.longitude});
        }
        for (CoordPoint cp : mTrackWgs) {
            p.trackWgs.add(new double[]{cp.lat, cp.lng});
        }
        return p;
    }

    // ========================= 预设加载 / GPX / 收藏位置接口 =========================

    public void loadPreset(PresetStore.RoutePreset p, boolean autoStart) {
        if (p == null) return;
        if (mRunState != MockLocationService.STATE_NONE && !autoStart) {
            mHost.showToast("模拟进行中，载入新路线前请先彻底退出当前模拟");
            return;
        }
        mControlBd.clear();
        for (double[] arr : p.controlBd) {
            mControlBd.add(new LatLng(arr[0], arr[1]));
        }
        mTrackWgs.clear();
        for (double[] arr : p.trackWgs) {
            mTrackWgs.add(new CoordPoint(arr[0], arr[1]));
        }
        mRunMode = p.runMode;
        mLoopLapMeters = 0;
        setRunModeChecked(p.runMode, false);
        mPrefs.edit().putInt("last_run_mode", p.runMode).apply();

        mBinding = true;
        mRoadSnap = p.roadSnap;
        mChipRoadSnap.setChecked(p.roadSnap);
        mEtTargetKm.setText(trimNum(p.targetKm));
        mSliderSpeed.setValue(Math.max(0.8f, Math.min(8.0f, (float) p.baseSpeed)));
        mSliderPaceJitter.setValue(Math.max(0f, Math.min(30f, (float) p.paceJitterPct)));
        mSliderRouteJitter.setValue(Math.max(0f, Math.min(8f, (float) p.routeJitterM)));
        mBinding = false;

        mCurrentPresetId = p.id;
        mCurrentPresetName = p.name;
        mHasDirectTrack = mTrackWgs.size() >= 2;
        mLastPlanMessage = mHasDirectTrack ? "已载入预设" : "待生成路线";

        updateParamLabels();
        updateRouteStats();
        updatePeekSummaryText();
        redrawMapOverlays();

        mActivity.selectRouteTab();
        fitRouteBounds();

        if (autoStart) {
            startSimulationInternal(true);
        } else {
            mHost.showToast("已载入路线「" + p.name + "」，可点开始模拟或继续编辑");
        }
    }

    public void handleImportedGpx(List<CoordPoint> wgsPoints, String name) {
        if (mRunState != MockLocationService.STATE_NONE) {
            mHost.showToast("模拟进行中，请先彻底退出当前模拟再导入 GPX");
            return;
        }
        mTrackWgs.clear();
        mTrackWgs.addAll(wgsPoints);

        // 控制点抽样到最多 40 个（避免几千个轨迹点生成大量标记拖慢地图）
        mControlBd.clear();
        int targetCount = Math.min(40, wgsPoints.size());
        for (int i = 0; i < targetCount; i++) {
            int idx = Math.min(wgsPoints.size() - 1, Math.round((float) i * (wgsPoints.size() - 1) / Math.max(1, targetCount - 1)));
            CoordPoint cp = wgsPoints.get(idx);
            double[] bd = GeoMath.wgs2bd(cp.lng, cp.lat);
            mControlBd.add(new LatLng(bd[1], bd[0]));
        }

        mLoopLapMeters = 0;
        mHasDirectTrack = true;
        mCurrentPresetId = null;
        mCurrentPresetName = name != null && !name.trim().isEmpty() ? name.trim() : "导入的 GPX 路线";
        mLastPlanMessage = "已导入 GPX 轨迹";

        // 导入轨迹若首尾接近且当前是循环模式，自然闭环；若距离很远自动切为折返或单次由用户选择
        updateRouteStats();
        updatePeekSummaryText();
        redrawMapOverlays();
        mActivity.selectRouteTab();
        fitRouteBounds();
        mHost.showToast("已导入 GPX「" + mCurrentPresetName + "」，可调整参数后点开始模拟，或点保存收入路线库");
    }

    public void addSavedPointToRoute(PresetStore.SavedPoint sp) {
        if (mRunState != MockLocationService.STATE_NONE) {
            mHost.showToast("模拟进行中不能添加控制点，请先彻底退出");
            return;
        }
        mActivity.selectRouteTab();
        addControlPoint(new LatLng(sp.latBd, sp.lngBd));
        mCenterOnLatLng(new LatLng(sp.latBd, sp.lngBd), 17f);
        mHost.showToast("已将「" + sp.name + "」加入当前路线");
    }

    public void locatePointOnMap(PresetStore.SavedPoint sp) {
        mActivity.selectRouteTab();
        mCenterOnLatLng(new LatLng(sp.latBd, sp.lngBd), 17f);
    }

    public void newBlankRoute() {
        if (mRunState != MockLocationService.STATE_NONE) {
            mHost.showToast("模拟进行中，请先彻底退出当前模拟再新建");
            return;
        }
        clearRoute();
        mActivity.selectRouteTab();
        if (mLastRealBd != null) {
            mCenterOnLatLng(mLastRealBd, 16.5f);
        }
        mHost.showToast("已新建空白路线，点击地图添加控制点");
    }

    private void clearRoute() {
        mControlBd.clear();
        mTrackWgs.clear();
        mLoopLapMeters = 0;
        mHasDirectTrack = false;
        mCurrentPresetId = null;
        mCurrentPresetName = null;
        mLastPlanMessage = "";
        getRoutePlanner().cancelPending();
        mIsGenerating = false;
        mPendingStartAfterGenerate = false;
        updateRouteStats();
        updatePeekSummaryText();
        redrawMapOverlays();
    }

    public void startPresetFromLibrary(PresetStore.RoutePreset p) {
        if (mRunState != MockLocationService.STATE_NONE) {
            new MaterialAlertDialogBuilder(mActivity)
                    .setTitle("已有模拟正在进行")
                    .setMessage("将结束当前模拟并按预设「" + p.name + "」从新路线起点开始（位置会切换到新路线起点）。\n只是想修改配速/目标后接着跑，请先在路线页暂停。")
                    .setPositiveButton("结束当前并从头开始", (d, which) -> loadPreset(p, true))
                    .setNegativeButton("取消", null)
                    .show();
        } else {
            loadPreset(p, true);
        }
    }

    // ========================= 启动 / 停止模拟 =========================

    public void startSimulation() {
        startSimulationInternal(false);
    }

    /**
     * @param restartSession true 表示用户已明确同意放弃当前会话、直接从新路线起点开始
     */
    private void startSimulationInternal(boolean restartSession) {
        if (!restartSession && mRunState != MockLocationService.STATE_NONE) {
            if (mRunState == MockLocationService.STATE_PAUSED
                    || mRunState == MockLocationService.STATE_FINISHED_HOLD) {
                resumeSimulation();
            } else {
                mHost.showToast("模拟正在运行中，请先点「暂停模拟」再修改参数");
            }
            return;
        }

        if (!mHasDirectTrack || mTrackWgs.size() < 2) {
            if (mControlBd.size() < 2) {
                mHost.showToast("请先点地图添加至少 2 个控制点，或用「快速绕圈」生成跑道");
                mSheetBehavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                return;
            }
            // 先生成路线再自动开始
            mHost.showToast("正在生成路线，生成后自动开始…");
            startRouteGeneration(true);
            return;
        }

        final double targetKm = parseDoubleSafe(mEtTargetKm.getText().toString(), 3.0);
        if (targetKm < 0 || targetKm > 1000.0) {
            mHost.showToast("目标距离需在 0 ~ 1000 km 之间");
            return;
        }
        final double speed = mSliderSpeed.getValue();
        final double paceJitter = mSliderPaceJitter.getValue() / 100.0;
        final double routeJitter = mSliderRouteJitter.getValue();

        mHost.ensureMockPermissionThen(() -> {
            if (!restartSession && mRunState != MockLocationService.STATE_NONE) return;
            try {
                // 打包 WGS84 轨迹为 JSON（限制最大 3000 点，保证 Intent 体积安全）
                JSONArray arr = new JSONArray();
                int total = mTrackWgs.size();
                int count = Math.min(3000, total);
                for (int i = 0; i < count; i++) {
                    int idx = (total <= count) ? i : Math.round((float) i * (total - 1) / (count - 1));
                    CoordPoint cp = mTrackWgs.get(idx);
                    JSONArray pair = new JSONArray();
                    pair.put(cp.lat);
                    pair.put(cp.lng);
                    arr.put(pair);
                }

                double alt = parseDoubleSafe(mPrefs.getString("setting_alt", "55.0"), 55.0);

                Intent intent = new Intent(mActivity, MockLocationService.class);
                intent.setAction(MockLocationService.ACTION_START_ROUTE);
                intent.putExtra(MockLocationService.EXTRA_TRACK_WGS_JSON, arr.toString());
                intent.putExtra(MockLocationService.EXTRA_RUN_MODE, mRunMode);
                intent.putExtra(MockLocationService.EXTRA_TARGET_M, targetKm * 1000.0);
                intent.putExtra(MockLocationService.EXTRA_BASE_SPEED, speed);
                intent.putExtra(MockLocationService.EXTRA_PACE_JITTER, paceJitter);
                intent.putExtra(MockLocationService.EXTRA_ROUTE_JITTER, routeJitter);
                intent.putExtra(MockLocationService.EXTRA_ALT, alt);
                mActivity.startForegroundService(intent);

                saveRouteParamPrefs(targetKm);

                mTraveledTrail.clear();
                if (mTraveledPolyline != null) {
                    mTraveledPolyline.remove();
                    mTraveledPolyline = null;
                }
                collapseSheet();
                mHost.showToast("已开始" + modeName(mRunMode) + "模拟，退出界面也会持续运行");
            } catch (Exception e) {
                e.printStackTrace();
                mHost.showToast("启动模拟失败：" + e.getMessage());
            }
        });
    }

    private void onPauseResumeClicked() {
        if (mRunState == MockLocationService.STATE_ROUTE) {
            pauseSimulation();
        } else if (mRunState == MockLocationService.STATE_PAUSED
                || mRunState == MockLocationService.STATE_FINISHED_HOLD) {
            resumeSimulation();
        }
    }

    private void pauseSimulation() {
        if (mRunState != MockLocationService.STATE_ROUTE) {
            return;
        }
        try {
            Intent intent = new Intent(mActivity, MockLocationService.class);
            intent.setAction(MockLocationService.ACTION_PAUSE);
            mActivity.startService(intent);
            mHost.showToast("已暂停：位置保持在当前点，可修改参数后点「继续模拟」");
            mSheetBehavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        } catch (Exception e) {
            mHost.showToast("暂停失败：" + e.getMessage());
        }
    }

    private void resumeSimulation() {
        if (mRunState != MockLocationService.STATE_PAUSED
                && mRunState != MockLocationService.STATE_FINISHED_HOLD) {
            return;
        }
        final double targetKm = parseDoubleSafe(mEtTargetKm.getText().toString(), 3.0);
        if (targetKm < 0 || targetKm > 1000.0) {
            mHost.showToast("目标距离需在 0 ~ 1000 km 之间");
            return;
        }
        if (mRunState == MockLocationService.STATE_FINISHED_HOLD) {
            double targetM = targetKm * 1000.0;
            if (targetM > 0 && targetM <= mLastSimTraveled + 1e-6) {
                mHost.showToast("当前目标已达成，请调大目标公里数（或填 0 不限）后再继续");
                return;
            }
            if (mRunMode == RouteSimulator.MODE_ONCE
                    && mLastSimTraveled >= computeCurrentRouteLengthM() - 1.0) {
                mHost.showToast("单次跑已到路线终点，请彻底退出后重新开始");
                return;
            }
        }
        try {
            Intent intent = new Intent(mActivity, MockLocationService.class);
            intent.setAction(MockLocationService.ACTION_RESUME);
            putRouteParamExtras(intent, targetKm);
            mActivity.startService(intent);
            saveRouteParamPrefs(targetKm);
            mHost.showToast("已从当前位置继续模拟");
            collapseSheet();
        } catch (Exception e) {
            mHost.showToast("继续模拟失败：" + e.getMessage());
        }
    }

    private void confirmFullExit() {
        if (mRunState == MockLocationService.STATE_NONE) {
            return;
        }
        new MaterialAlertDialogBuilder(mActivity)
                .setTitle("彻底退出模拟")
                .setMessage("将停止模拟并恢复真实定位，当前模拟进度不会保留。\n如果只是想修改配速/目标后接着跑，请点「暂停模拟」。")
                .setPositiveButton("彻底退出", (d, which) -> fullExitSimulation())
                .setNegativeButton("取消", null)
                .show();
    }

    private void fullExitSimulation() {
        stopServiceDirect();
        mHost.showToast("已彻底退出，恢复真实定位");
    }

    public void stopSimulation() {
        // 保留旧接口：语义为彻底退出并恢复真实定位
        confirmFullExit();
    }

    private void stopServiceDirect() {
        try {
            Intent intent = new Intent(mActivity, MockLocationService.class);
            intent.setAction(MockLocationService.ACTION_STOP);
            mActivity.startService(intent);
        } catch (Exception e) {
            // 兜底直接杀服务状态
            MockLocationService svc = MockLocationService.getInstance();
            if (svc != null) {
                svc.stopSelf();
            }
        }
    }

    // ========================= 模拟状态同步与仪表盘 =========================

    private void syncServiceStateNow() {
        MockLocationService svc = MockLocationService.getInstance();
        if (svc != null && MockLocationService.isRunning()) {
            mRunState = svc.getState();
            double[] bd = GeoMath.wgs2bd(svc.getCurLngWgs(), svc.getCurLatWgs());
            mLastSimBd = new LatLng(bd[1], bd[0]);
            applyRunStateUi();
            if (mRunState == MockLocationService.STATE_ROUTE
                    || mRunState == MockLocationService.STATE_PAUSED
                    || mRunState == MockLocationService.STATE_FINISHED_HOLD) {
                updateRunningDashboard(svc.getTraveledM(), svc.getTargetM(), svc.getSpeedMps(),
                        svc.getElapsedMs(), svc.getLapsDone(), svc.getRunMode(),
                        mRunState == MockLocationService.STATE_FINISHED_HOLD);
            }
        } else {
            mRunState = MockLocationService.STATE_NONE;
            applyRunStateUi();
        }
    }

    public void onServiceState(Intent intent) {
        int state = intent.getIntExtra(MockLocationService.B_STATE, MockLocationService.STATE_NONE);
        if (state != MockLocationService.STATE_NONE) {
            double lat = intent.getDoubleExtra(MockLocationService.B_LAT, 0);
            double lng = intent.getDoubleExtra(MockLocationService.B_LNG, 0);
            float bearing = intent.getFloatExtra(MockLocationService.B_BEARING, 0f);
            if (GeoMath.isValidLatLng(lat, lng)) {
                double[] bd = GeoMath.wgs2bd(lng, lat);
                mLastSimBd = new LatLng(bd[1], bd[0]);
                mLastSimBearing = bearing;
            }
            if (state == MockLocationService.STATE_FIXED) {
                mHost.showToast("定点模拟已启动");
            }
        }
        applyServiceState(state);
    }

    public void onServiceProgress(Intent intent) {
        int state = intent.getIntExtra(MockLocationService.B_STATE, MockLocationService.STATE_ROUTE);
        double lat = intent.getDoubleExtra(MockLocationService.B_LAT, mLastSimBd != null ? mLastSimBd.latitude : 0);
        double lng = intent.getDoubleExtra(MockLocationService.B_LNG, mLastSimBd != null ? mLastSimBd.longitude : 0);
        float bearing = intent.getFloatExtra(MockLocationService.B_BEARING, mLastSimBearing);
        if (GeoMath.isValidLatLng(lat, lng)) {
            double[] bd = GeoMath.wgs2bd(lng, lat);
            mLastSimBd = new LatLng(bd[1], bd[0]);
            mLastSimBearing = bearing;
        }

        if (mRunState != state) {
            applyServiceState(state);
        }

        if (state == MockLocationService.STATE_ROUTE
                || state == MockLocationService.STATE_PAUSED
                || state == MockLocationService.STATE_FINISHED_HOLD) {
            updateRunningDashboard(
                    intent.getDoubleExtra(MockLocationService.B_TRAVELED, 0),
                    intent.getDoubleExtra(MockLocationService.B_TARGET, 0),
                    intent.getDoubleExtra(MockLocationService.B_SPEED, 0),
                    intent.getLongExtra(MockLocationService.B_ELAPSED, 0),
                    intent.getDoubleExtra(MockLocationService.B_LAPS, 0),
                    intent.getIntExtra(MockLocationService.B_RUN_MODE, mRunMode),
                    state == MockLocationService.STATE_FINISHED_HOLD);
        }

        updateSimMarkerAndFollow();
    }

    private void applyServiceState(int newState) {
        int oldState = mRunState;
        mRunState = newState;
        applyRunStateUi();
        if (newState == MockLocationService.STATE_PAUSED
                && oldState != MockLocationService.STATE_PAUSED) {
            mSheetBehavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            mMainHandler.postDelayed(this::updateSheetPeekHeight, 120);
        }
    }

    private void updateSimMarkerAndFollow() {
        if (mLastSimBd == null) return;
        if (mSimPositionMarker == null) {
            mSimPositionMarker = (Marker) mMap.addOverlay(new MarkerOptions()
                    .position(mLastSimBd).icon(mSimMarkerIcon).anchor(0.5f, 0.5f));
        } else {
            mSimPositionMarker.setPosition(mLastSimBd);
            mSimPositionMarker.setRotate(mLastSimBearing);
        }

        // 已走轨迹线（暂停/保持时避免重复堆叠同一个点）
        boolean shouldAppend = mTraveledTrail.isEmpty();
        if (!shouldAppend) {
            LatLng last = mTraveledTrail.get(mTraveledTrail.size() - 1);
            shouldAppend = GeoMath.distanceMeters(last.latitude, last.longitude,
                    mLastSimBd.latitude, mLastSimBd.longitude) > 0.02;
        }
        if (shouldAppend) {
            mTraveledTrail.add(mLastSimBd);
            if (mTraveledTrail.size() > 4000) {
                mTraveledTrail.remove(0);
            }
        }
        if (mTraveledTrail.size() >= 2) {
            if (mTraveledPolyline == null) {
                mTraveledPolyline = (Polyline) mMap.addOverlay(new PolylineOptions()
                        .points(new ArrayList<>(mTraveledTrail)).width(10).color(0xCC0A544B));
            } else {
                mTraveledPolyline.setPoints(new ArrayList<>(mTraveledTrail));
            }
        }

        // 镜头自动跟随（限制 1.5s 一次，平滑移动）
        boolean follow = mPrefs.getBoolean("setting_auto_follow", true);
        long now = System.currentTimeMillis();
        if (follow && now - mLastFollowMs >= 1500 && mSheetBehavior.getState() == BottomSheetBehavior.STATE_COLLAPSED) {
            mLastFollowMs = now;
            mMap.animateMapStatus(MapStatusUpdateFactory.newLatLng(mLastSimBd), 800);
        }
    }

    private void applyRunStateUi() {
        boolean active = (mRunState != MockLocationService.STATE_NONE);
        boolean paused = mRunState == MockLocationService.STATE_PAUSED;
        boolean finished = mRunState == MockLocationService.STATE_FINISHED_HOLD;
        mPeekSetup.setVisibility(active ? View.GONE : View.VISIBLE);
        mPeekRunning.setVisibility(active ? View.VISIBLE : View.GONE);

        // 运行中锁定参数；暂停或已完成时允许修改配速/目标/抖动，路线与控制点仍需彻底退出后编辑
        mParamsLockHint.setVisibility(active ? View.VISIBLE : View.GONE);
        if (paused) {
            mParamsLockHint.setText("已暂停 · 可改配速/目标/抖动，点「继续模拟」接着跑");
        } else if (finished) {
            mParamsLockHint.setText("已完成 · 调大目标后可点「继续模拟」");
        } else {
            mParamsLockHint.setText("运行中锁定，点「暂停模拟」后可修改");
        }
        boolean paramsEditable = !active || paused || finished;
        setChildrenEnabled(mParamsContainer(), paramsEditable);
        mParamsContainer().setAlpha(paramsEditable ? 1.0f : 0.55f);
        boolean routeEditable = !active;
        mBtnUndo.setEnabled(routeEditable);
        mBtnReverse.setEnabled(routeEditable);
        mBtnClear.setEnabled(routeEditable);
        mBtnSave.setEnabled(routeEditable);
        mBtnStadium.setEnabled(routeEditable);
        mChipRoadSnap.setEnabled(routeEditable);

        if (mRunState == MockLocationService.STATE_ROUTE) {
            mBtnStopPeek.setText("暂停模拟");
            mBtnStopPeek.setIconResource(R.drawable.ic_pause);
            mBtnStopPeek.setTextColor(0xFF0E6F63);
            mBtnStopPeek.setIconTintResource(R.color.primary);
            mBtnStopPeek.setStrokeColor(android.content.res.ColorStateList.valueOf(0xFF9CCBC3));
        } else if (paused || finished) {
            mBtnStopPeek.setText("继续模拟");
            mBtnStopPeek.setIconResource(R.drawable.ic_play);
            mBtnStopPeek.setTextColor(0xFF0E6F63);
            mBtnStopPeek.setIconTintResource(R.color.primary);
            mBtnStopPeek.setStrokeColor(android.content.res.ColorStateList.valueOf(0xFF9CCBC3));
        }
        mBtnExitPeek.setVisibility(active ? View.VISIBLE : View.GONE);

        if (mRunState == MockLocationService.STATE_FINISHED_HOLD) {
            mRunTitle.setText("已完成 · 位置保持在终点");
            mRunTitle.setTextColor(0xFF15803D);
            mRunEtaLabel.setText("完成提示");
            mRunEta.setText("彻底退出恢复定位");
        } else if (mRunState == MockLocationService.STATE_PAUSED) {
            mRunTitle.setText("已暂停 · 位置保持在当前点");
            mRunTitle.setTextColor(0xFFB45309);
            mRunEtaLabel.setText("状态");
            mRunEta.setText("可改参数后继续");
        } else if (mRunState == MockLocationService.STATE_ROUTE) {
            mRunTitle.setText(modeName(mRunMode) + "进行中");
            mRunTitle.setTextColor(0xFF0E6F63);
            mRunEtaLabel.setText("预计剩余");
        }

        updateSheetPeekHeight();
        updatePeekSummaryText();
        if (!active) {
            // 服务停止时移除模拟位置标记与轨迹线，避免误以为还在模拟
            if (mSimPositionMarker != null) {
                mSimPositionMarker.remove();
                mSimPositionMarker = null;
            }
            if (mTraveledPolyline != null) {
                mTraveledPolyline.remove();
                mTraveledPolyline = null;
            }
            mTraveledTrail.clear();
            mLastSimBd = null;
            mLastSimTraveled = 0.0;
            redrawMapOverlays();
        }
    }

    private ViewGroup mParamsContainer() {
        return mParamsContainerView;
    }

    private void setChildrenEnabled(ViewGroup group, boolean enabled) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            child.setEnabled(enabled);
            if (child instanceof ViewGroup) {
                setChildrenEnabled((ViewGroup) child, enabled);
            }
        }
    }

    private void updateRunningDashboard(double traveled, double target, double speed,
                                        long elapsedMs, double laps, int runMode, boolean finished) {
        mLastSimTraveled = traveled;
        String unit = runMode == RouteSimulator.MODE_LOOP ? "圈" : "趟";
        double lapVal = runMode == RouteSimulator.MODE_LOOP ? laps : laps;
        String modeLabel = modeName(runMode);
        boolean paused = (mRunState == MockLocationService.STATE_PAUSED);
        if (finished) {
            mRunTitle.setText(modeLabel + "已完成 · 停在终点");
            mRunTitle.setTextColor(0xFF15803D);
        } else if (paused) {
            mRunTitle.setText(modeLabel + "已暂停 · 位置保持在当前点");
            mRunTitle.setTextColor(0xFFB45309);
        } else {
            mRunTitle.setText(String.format(Locale.US, "%s中 · 已走 %.2f %s", modeLabel, lapVal, unit));
            mRunTitle.setTextColor(0xFF0E6F63);
        }

        if (target > 0) {
            mRunDistance.setText(String.format(Locale.US, "%.2f / %.2f km", traveled / 1000.0, target / 1000.0));
            int prog = (int) Math.max(0, Math.min(1000, traveled / target * 1000.0));
            mRunProgress.setProgress(prog);
            mRunProgress.setVisibility(View.VISIBLE);
        } else {
            mRunDistance.setText(String.format(Locale.US, "%.2f km（不限距离）", traveled / 1000.0));
            mRunProgress.setVisibility(View.GONE);
        }

        mRunPace.setText(finished ? "已停步" : paused ? "已暂停" : paceString(speed));
        mRunElapsed.setText(formatHMS(elapsedMs / 1000.0));

        if (finished) {
            mRunEtaLabel.setText("完成提示");
            mRunEta.setText("彻底退出可恢复定位");
        } else if (paused) {
            mRunEtaLabel.setText("状态");
            mRunEta.setText("可改参数后继续");
        } else if (target > 0) {
            mRunEtaLabel.setText("预计剩余");
            double remainM = Math.max(0, target - traveled);
            double avgSpeed = speed > 0.2 ? (0.5 * speed + 0.5 * getCurrentBaseSpeed()) : getCurrentBaseSpeed();
            mRunEta.setText(humanDuration(remainM / Math.max(0.2, avgSpeed)));
        } else {
            mRunEtaLabel.setText("目标");
            mRunEta.setText("暂停或彻底退出");
        }
    }

    private float getCurrentBaseSpeed() {
        return mSliderSpeed.getValue();
    }

    // ========================= 坐标输入对话框 =========================

    public void showCoordinateInputDialog() {
        LinearLayout box = new LinearLayout(mActivity);
        box.setOrientation(LinearLayout.VERTICAL);
        int padH = dp(20);
        box.setPadding(padH, dp(8), padH, 0);

        RadioGroup coordType = new RadioGroup(mActivity);
        coordType.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton rbBd = new RadioButton(mActivity);
        rbBd.setText("BD09");
        rbBd.setId(View.generateViewId());
        rbBd.setChecked(true);
        RadioButton rbGcj = new RadioButton(mActivity);
        rbGcj.setText("GCJ02");
        rbGcj.setId(View.generateViewId());
        RadioButton rbWgs = new RadioButton(mActivity);
        rbWgs.setText("WGS84");
        rbWgs.setId(View.generateViewId());
        coordType.addView(rbBd);
        coordType.addView(rbGcj);
        coordType.addView(rbWgs);
        box.addView(coordType);

        TextInputLayout lngLayout = new TextInputLayout(mActivity, null,
                com.google.android.material.R.attr.textInputOutlinedStyle);
        lngLayout.setHint("经度（如 108.9070）");
        TextInputEditText etLng = new TextInputEditText(lngLayout.getContext());
        etLng.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        lngLayout.addView(etLng);
        LinearLayout.LayoutParams lpLng = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpLng.topMargin = dp(10);
        box.addView(lngLayout, lpLng);

        TextInputLayout latLayout = new TextInputLayout(mActivity, null,
                com.google.android.material.R.attr.textInputOutlinedStyle);
        latLayout.setHint("纬度（如 34.3730）");
        TextInputEditText etLat = new TextInputEditText(latLayout.getContext());
        etLat.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        latLayout.addView(etLat);
        LinearLayout.LayoutParams lpLat = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpLat.topMargin = dp(10);
        box.addView(latLayout, lpLat);

        RadioGroup actionGroup = new RadioGroup(mActivity);
        actionGroup.setOrientation(RadioGroup.HORIZONTAL);
        actionGroup.setPadding(0, dp(8), 0, 0);
        RadioButton rbAdd = new RadioButton(mActivity);
        rbAdd.setText("添加为路线点");
        rbAdd.setId(View.generateViewId());
        rbAdd.setChecked(true);
        RadioButton rbMove = new RadioButton(mActivity);
        rbMove.setText("仅定位到此");
        rbMove.setId(View.generateViewId());
        actionGroup.addView(rbAdd);
        actionGroup.addView(rbMove);
        box.addView(actionGroup);

        new MaterialAlertDialogBuilder(mActivity)
                .setTitle("输入经纬度坐标")
                .setView(box)
                .setPositiveButton("确定", (d, which) -> {
                    double lng = parseDoubleSafe(etLng.getText() != null ? etLng.getText().toString() : "", Double.NaN);
                    double lat = parseDoubleSafe(etLat.getText() != null ? etLat.getText().toString() : "", Double.NaN);
                    if (!GeoMath.isValidLatLng(lat, lng)) {
                        mHost.showToast("坐标无效，请输入合法的经纬度数值");
                        return;
                    }
                    double bdLng, bdLat;
                    if (rbBd.isChecked()) {
                        bdLng = lng;
                        bdLat = lat;
                    } else if (rbGcj.isChecked()) {
                        double[] bd = GeoMath.gcj2bd(lng, lat);
                        bdLng = bd[0];
                        bdLat = bd[1];
                    } else {
                        double[] bd = GeoMath.wgs2bd(lng, lat);
                        bdLng = bd[0];
                        bdLat = bd[1];
                    }
                    LatLng bdPoint = new LatLng(bdLat, bdLng);
                    if (rbAdd.isChecked()) {
                        if (mRunState != MockLocationService.STATE_NONE) {
                            mHost.showToast("模拟运行中不能添加控制点，已为您移动地图");
                        } else {
                            mActivity.selectRouteTab();
                            addControlPoint(bdPoint);
                        }
                    }
                    mCenterOnLatLng(bdPoint, 16.5f);
                    mActivity.selectRouteTab();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ========================= 搜索 =========================

    private void initSearch() {
        mSearchResults.setLayoutManager(new LinearLayoutManager(mActivity));
        mSearchAdapter = new SearchAdapter();
        mSearchResults.setAdapter(mSearchAdapter);

        mSuggestionSearch = SuggestionSearch.newInstance();
        mSuggestionSearch.setOnGetSuggestionResultListener(result -> {
            if (result == null || result.getAllSuggestions() == null || result.getAllSuggestions().isEmpty()) {
                mSearchItems.clear();
                mSearchAdapter.notifyDataSetChanged();
                mSearchResults.setVisibility(View.GONE);
                return;
            }
            mSearchItems.clear();
            for (SuggestionInfo info : result.getAllSuggestions()) {
                if (info == null || info.pt == null) continue;
                SearchItem item = new SearchItem();
                item.name = info.key != null ? info.key : "未命名地点";
                StringBuilder addr = new StringBuilder();
                if (info.city != null) addr.append(info.city);
                if (info.district != null) addr.append(info.district);
                item.addr = addr.length() > 0 ? addr.toString() : "BD09: " + String.format(Locale.US, "%.4f, %.4f", info.pt.latitude, info.pt.longitude);
                item.pt = info.pt;
                mSearchItems.add(item);
            }
            if (mSearchItems.isEmpty()) {
                mSearchResults.setVisibility(View.GONE);
            } else {
                mSearchAdapter.notifyDataSetChanged();
                mSearchResults.setVisibility(View.VISIBLE);
            }
        });

        mBtnClearSearch.setVisibility(View.GONE);
        mSearchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                mMainHandler.removeCallbacks(mSearchRunnable);
                String q = s != null ? s.toString().trim() : "";
                mBtnClearSearch.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                if (q.isEmpty()) {
                    mSearchResults.setVisibility(View.GONE);
                } else {
                    mMainHandler.postDelayed(mSearchRunnable, 420);
                }
            }
        });

        mSearchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                    (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                mMainHandler.removeCallbacks(mSearchRunnable);
                performSearch();
                return true;
            }
            return false;
        });

        mBtnClearSearch.setOnClickListener(v -> {
            mSearchInput.setText("");
            mSearchResults.setVisibility(View.GONE);
            hideKeyboard();
        });
    }

    private void performSearch() {
        String q = mSearchInput.getText() != null ? mSearchInput.getText().toString().trim() : "";
        if (q.isEmpty()) {
            mSearchResults.setVisibility(View.GONE);
            return;
        }
        try {
            SuggestionSearchOption opt = new SuggestionSearchOption().keyword(q);
            if (mCity != null && !mCity.isEmpty()) {
                opt.city(mCity);
            }
            mSuggestionSearch.requestSuggestion(opt);
        } catch (Exception e) {
            mHost.showToast("搜索失败，请检查网络连接");
        }
    }

    private void hideKeyboard() {
        View focus = mActivity.getCurrentFocus();
        if (focus != null) {
            InputMethodManager imm = (InputMethodManager) mActivity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
        mSearchInput.clearFocus();
    }

    private class SearchAdapter extends RecyclerView.Adapter<SearchAdapter.Holder> {
        @androidx.annotation.NonNull
        @Override
        public Holder onCreateViewHolder(@androidx.annotation.NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_search_result, parent, false);
            return new Holder(v);
        }

        @Override
        public void onBindViewHolder(@androidx.annotation.NonNull Holder holder, int position) {
            SearchItem item = mSearchItems.get(position);
            holder.name.setText(item.name);
            holder.addr.setText(item.addr);
            holder.itemView.setOnClickListener(v -> {
                mSearchResults.setVisibility(View.GONE);
                hideKeyboard();
                mCenterOnLatLng(item.pt, 17f);
                if (mRunState == MockLocationService.STATE_NONE) {
                    addControlPoint(item.pt);
                    mHost.showToast("已添加「" + item.name + "」为控制点");
                } else {
                    mHost.showToast("已定位到「" + item.name + "」（模拟进行中未修改路线）");
                }
            });
            holder.itemView.setOnLongClickListener(v -> {
                mSearchResults.setVisibility(View.GONE);
                hideKeyboard();
                mCenterOnLatLng(item.pt, 17f);
                mHost.showToast("地图已定位到「" + item.name + "」");
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return mSearchItems.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            TextView name, addr;

            Holder(View v) {
                super(v);
                name = v.findViewById(R.id.sr_name);
                addr = v.findViewById(R.id.sr_addr);
            }
        }
    }

    // ========================= 当前定位 =========================

    private void initLocationClient() {
        ensureLocationClientStarted();
    }

    public void ensureLocationClientStarted() {
        if (mLocationClient != null) {
            try {
                mLocationClient.start();
            } catch (Exception ignored) {
            }
            return;
        }
        try {
            if (androidx.core.content.ContextCompat.checkSelfPermission(mActivity,
                    android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return;
            }
            LocationClient.setAgreePrivacy(true);
            mLocationClient = new LocationClient(mActivity.getApplicationContext());
            mLocationClient.registerLocationListener(new BDAbstractLocationListener() {
                @Override
                public void onReceiveLocation(BDLocation bd) {
                    if (bd == null) return;
                    double lat = bd.getLatitude();
                    double lng = bd.getLongitude();
                    if (!GeoMath.isValidLatLng(lat, lng)) return;
                    mLastRealBd = new LatLng(lat, lng);
                    if (bd.getCity() != null) {
                        mCity = bd.getCity();
                    }
                    try {
                        mMap.setMyLocationData(new MyLocationData.Builder()
                                .accuracy(bd.getRadius() > 0 ? bd.getRadius() : 5f)
                                .latitude(lat).longitude(lng).build());
                    } catch (Exception ignored) {
                    }
                    if (!mAutoCenteredOnce && mControlBd.isEmpty() && !MockLocationService.isRunning()) {
                        mAutoCenteredOnce = true;
                        mCenterOnLatLng(new LatLng(lat, lng), 16.5f);
                    }
                }
            });
            LocationClientOption option = new LocationClientOption();
            option.setLocationMode(LocationClientOption.LocationMode.Hight_Accuracy);
            option.setCoorType("bd09ll");
            option.setScanSpan(3000);
            option.setIsNeedAddress(false);
            option.setNeedDeviceDirect(false);
            option.setIsNeedLocationDescribe(false);
            option.setIsNeedLocationPoiList(false);
            option.setOpenGnss(true);
            mLocationClient.setLocOption(option);
            mLocationClient.start();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void onLocationPermissionResult() {
        ensureLocationClientStarted();
    }

    private void moveToMyLocation() {
        if (mRunState != MockLocationService.STATE_NONE && mLastSimBd != null) {
            mCenterOnLatLng(mLastSimBd, 17f);
            mHost.showToast("已定位到当前模拟位置");
            return;
        }
        if (mLastRealBd != null) {
            mCenterOnLatLng(mLastRealBd, 17f);
        } else {
            mHost.requestLocationPermissionsForMap();
            mHost.showToast("正在获取当前位置，请稍候…");
        }
    }

    private void mCenterOnLatLng(LatLng point, float zoom) {
        if (point == null) return;
        try {
            mMap.animateMapStatus(MapStatusUpdateFactory.newLatLngZoom(point, zoom), 350);
        } catch (Exception ignored) {
        }
    }

    private void toggleMapType() {
        int cur = mMap.getMapType();
        if (cur == BaiduMap.MAP_TYPE_SATELLITE) {
            mMap.setMapType(BaiduMap.MAP_TYPE_NORMAL);
            mHost.showToast("已切换为普通地图");
        } else {
            mMap.setMapType(BaiduMap.MAP_TYPE_SATELLITE);
            mHost.showToast("已切换为卫星地图");
        }
    }

    // ========================= 生命周期 =========================

    public void onHostResume() {
        mMapView.onResume();
        syncServiceStateNow();
        if (mRunState != MockLocationService.STATE_NONE && mLastSimBd != null) {
            mMap.animateMapStatus(MapStatusUpdateFactory.newLatLng(mLastSimBd), 200);
        }
    }

    public void onHostPause() {
        mMapView.onPause();
    }

    public void onHostDestroy() {
        if (mRoutePlanner != null) mRoutePlanner.release();
        mMainHandler.removeCallbacksAndMessages(null);
        if (mLocationClient != null) {
            try {
                mLocationClient.stop();
            } catch (Exception ignored) {
            }
            mLocationClient = null;
        }
        if (mSuggestionSearch != null) {
            try {
                mSuggestionSearch.destroy();
            } catch (Exception ignored) {
            }
        }
        try {
            mMapView.onDestroy();
        } catch (Exception ignored) {
        }
    }

    // ========================= 工具方法 =========================

    private interface InputCallback {
        void onInput(String text);
    }

    private void showTextInputDialog(String title, String hint, String defaultText, InputCallback cb) {
        TextInputLayout layout = new TextInputLayout(mActivity, null,
                com.google.android.material.R.attr.textInputOutlinedStyle);
        int pad = dp(20);
        FrameLayout wrapper = new FrameLayout(mActivity);
        wrapper.setPadding(pad, dp(6), pad, 0);
        layout.setHint(hint);
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setText(defaultText);
        input.setSelection(input.getText().length());
        layout.addView(input);
        wrapper.addView(layout);

        new MaterialAlertDialogBuilder(mActivity)
                .setTitle(title)
                .setView(wrapper)
                .setPositiveButton("确定", (d, which) -> {
                    String text = input.getText() != null ? input.getText().toString().trim() : "";
                    if (text.isEmpty()) {
                        mHost.showToast("名称不能为空");
                    } else {
                        cb.onInput(text);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private List<CoordPoint> controlBdToWgs(List<LatLng> listBd) {
        List<CoordPoint> out = new ArrayList<>(listBd.size());
        for (LatLng p : listBd) {
            double[] w = GeoMath.bd2wgs(p.longitude, p.latitude);
            out.add(new CoordPoint(w[1], w[0]));
        }
        return out;
    }

    private List<CoordPoint> sampleTrackWgs(Track t, int samples) {
        List<CoordPoint> out = new ArrayList<>();
        int count = Math.max(2, samples);
        // 闭合轨迹采样 [0, L) 均匀分布，由服务内 Track.fromDensePath 闭环无缝衔接
        int endCount = t.isClosed() ? count : count + 1;
        for (int i = 0; i < endCount; i++) {
            out.add(t.sampleLatLng(t.lengthM() * i / count));
        }
        return out;
    }

    private static String modeName(int mode) {
        switch (mode) {
            case RouteSimulator.MODE_PINGPONG:
                return "折返跑";
            case RouteSimulator.MODE_ONCE:
                return "单次跑";
            default:
                return "循环跑";
        }
    }

    private static String trimNum(double v) {
        if (Math.abs(v - Math.round(v)) < 1e-6) {
            return String.valueOf((long) Math.round(v));
        }
        return String.format(Locale.US, "%.2f", v);
    }

    private static double parseDoubleSafe(String s, double def) {
        try {
            if (s == null) return def;
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static String paceString(double speedMps) {
        return MockLocationService.formatPace(speedMps);
    }

    private static String formatHMS(double seconds) {
        long total = Math.max(0, Math.round(seconds));
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    private static String humanDuration(double seconds) {
        long s = Math.max(0, Math.round(seconds));
        if (s < 60) return s + " 秒";
        long min = s / 60;
        long sec = s % 60;
        if (min < 60) {
            return sec > 0 ? String.format(Locale.US, "%d 分 %02d 秒", min, sec) : String.format(Locale.US, "%d 分钟", min);
        }
        long h = min / 60;
        long m = min % 60;
        return String.format(Locale.US, "%d 小时 %d 分", h, m);
    }
}
