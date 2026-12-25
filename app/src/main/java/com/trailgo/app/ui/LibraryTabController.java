package com.trailgo.app.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.zcshou.gogogo.R;
import com.trailgo.app.core.RouteSimulator;
import com.trailgo.app.data.PresetStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 路线库页：展示并管理路线预设与收藏位置。 */
public class LibraryTabController {
    public interface Host {
        void onOpenPresetInMap(PresetStore.RoutePreset preset);

        void onStartPresetDirectly(PresetStore.RoutePreset preset);

        void onAddPointToRoute(PresetStore.SavedPoint point);

        void onLocatePointOnMap(PresetStore.SavedPoint point);

        void onNewRouteRequested();

        void onImportGpxRequested();

        void onExportGpxRequested(PresetStore.RoutePreset preset);

        void showToast(String msg);
    }

    private static final int TYPE_HEADER = 0;
    private static final int TYPE_ROUTE = 1;
    private static final int TYPE_POINT = 2;

    private final MainActivity mActivity;
    private final Host mHost;
    private final PresetStore mStore;
    private final RecyclerView mRecycler;
    private final View mEmptyView;
    private final TextView mEmptyText;
    private final Adapter mAdapter;

    private int mFilter = 0; // 0 全部, 1 路线, 2 位置
    private final List<Object> mItems = new ArrayList<>();

    public LibraryTabController(MainActivity activity, View root, Host host) {
        mActivity = activity;
        mHost = host;
        mStore = new PresetStore(activity);

        mRecycler = root.findViewById(R.id.lib_recycler);
        mEmptyView = root.findViewById(R.id.lib_empty_view);
        mEmptyText = root.findViewById(R.id.lib_empty_text);

        mRecycler.setLayoutManager(new LinearLayoutManager(activity));
        mAdapter = new Adapter(this);
        mRecycler.setAdapter(mAdapter);

        root.findViewById(R.id.lib_btn_import_gpx).setOnClickListener(v -> mHost.onImportGpxRequested());
        root.findViewById(R.id.lib_btn_new_route).setOnClickListener(v -> mHost.onNewRouteRequested());
        root.findViewById(R.id.lib_empty_btn).setOnClickListener(v -> mHost.onNewRouteRequested());

        ChipGroup group = root.findViewById(R.id.lib_filter_group);
        Chip all = root.findViewById(R.id.lib_filter_all);
        Chip routes = root.findViewById(R.id.lib_filter_routes);
        Chip points = root.findViewById(R.id.lib_filter_points);
        all.setOnClickListener(v -> {
            mFilter = 0;
            refresh();
        });
        routes.setOnClickListener(v -> {
            mFilter = 1;
            refresh();
        });
        points.setOnClickListener(v -> {
            mFilter = 2;
            refresh();
        });

        refresh();
    }

    public void refresh() {
        mItems.clear();
        List<PresetStore.RoutePreset> routes = mStore.listRoutes();
        List<PresetStore.SavedPoint> points = mStore.listPoints();

        if (mFilter == 0 || mFilter == 1) {
            if (!routes.isEmpty() || mFilter == 1) {
                mItems.add("路线预设（" + routes.size() + "）");
            }
            mItems.addAll(routes);
        }
        if (mFilter == 0 || mFilter == 2) {
            if (!points.isEmpty() || mFilter == 2) {
                mItems.add("收藏位置（" + points.size() + "）");
            }
            mItems.addAll(points);
        }

        boolean hasContent = false;
        for (Object o : mItems) {
            if (!(o instanceof String)) {
                hasContent = true;
                break;
            }
        }
        mAdapter.notifyDataSetChanged();
        mEmptyView.setVisibility(hasContent ? View.GONE : View.VISIBLE);
        mRecycler.setVisibility(hasContent ? View.VISIBLE : View.GONE);

        if (!hasContent) {
            if (mFilter == 1) {
                mEmptyText.setText("还没有保存的路线预设\n设计好路线后点击「保存」即可收藏到这里");
            } else if (mFilter == 2) {
                mEmptyText.setText("还没有收藏位置\n在路线地图底部点「收藏当前地图中心」即可添加");
            } else {
                mEmptyText.setText("路线库还是空的\n去设计一条路线，或导入 GPX 文件");
            }
        }
    }

    private void confirmRename(PresetStore.RoutePreset preset) {
        TextInputLayout layout = new TextInputLayout(mActivity,
                null, com.google.android.material.R.attr.textInputOutlinedStyle);
        int padding = (int) (mActivity.getResources().getDisplayMetrics().density * 20);
        layout.setPadding(padding, padding / 2, padding, 0);
        layout.setHint("路线名称");
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setText(preset.name);
        input.setSelection(preset.name.length());
        layout.addView(input);

        new com.google.android.material.dialog.MaterialAlertDialogBuilder(mActivity)
                .setTitle("重命名路线")
                .setView(layout)
                .setPositiveButton("保存", (d, which) -> {
                    String name = input.getText() != null ? input.getText().toString().trim() : "";
                    if (!name.isEmpty()) {
                        mStore.updateRouteMeta(preset.id, name);
                        refresh();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeleteRoute(PresetStore.RoutePreset preset) {
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(mActivity)
                .setTitle("删除路线")
                .setMessage("确定删除路线「" + preset.name + "」吗？此操作不可撤销。")
                .setPositiveButton("删除", (d, which) -> {
                    mStore.deleteRoute(preset.id);
                    refresh();
                    mHost.showToast("已删除「" + preset.name + "」");
                })
                .setNegativeButton("取消", null)
                .show();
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

    private static class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final LibraryTabController ctrl;

        Adapter(LibraryTabController ctrl) {
            this.ctrl = ctrl;
        }

        @Override
        public int getItemViewType(int position) {
            Object o = ctrl.mItems.get(position);
            if (o instanceof String) return TYPE_HEADER;
            if (o instanceof PresetStore.RoutePreset) return TYPE_ROUTE;
            return TYPE_POINT;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inf = LayoutInflater.from(parent.getContext());
            if (viewType == TYPE_HEADER) {
                TextView tv = new TextView(parent.getContext());
                int dp8 = (int) (parent.getResources().getDisplayMetrics().density * 8);
                int dp16 = (int) (parent.getResources().getDisplayMetrics().density * 16);
                tv.setPadding(dp16, dp16, dp16, dp8);
                tv.setTextSize(13);
                tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                tv.setTextColor(0xFF475853);
                return new SimpleHolder(tv);
            }
            if (viewType == TYPE_ROUTE) {
                View v = inf.inflate(R.layout.item_preset_route, parent, false);
                return new RouteHolder(v);
            }
            View v = inf.inflate(R.layout.item_preset_point, parent, false);
            return new PointHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Object item = ctrl.mItems.get(position);
            if (holder instanceof SimpleHolder && item instanceof String) {
                ((SimpleHolder) holder).title.setText((String) item);
            } else if (holder instanceof RouteHolder && item instanceof PresetStore.RoutePreset) {
                PresetStore.RoutePreset p = (PresetStore.RoutePreset) item;
                RouteHolder h = (RouteHolder) holder;
                h.name.setText(p.name);
                h.badge.setText(modeName(p.runMode));
                double km = p.computeLengthM() / 1000.0;
                h.meta.setText(String.format(Locale.US, "全长 %.2f km · %d 个控制点", km, p.controlBd.size()));
                String targetText = p.targetKm > 0 ? String.format(Locale.US, "%.1f km", p.targetKm) : "不限距离";
                h.params.setText(String.format(Locale.US, "目标 %s · %.1f m/s · 抖动 %.0f%%", targetText, p.baseSpeed, p.paceJitterPct));

                h.open.setOnClickListener(v -> ctrl.mHost.onOpenPresetInMap(p));
                h.itemView.setOnClickListener(v -> ctrl.mHost.onOpenPresetInMap(p));
                h.start.setOnClickListener(v -> ctrl.mHost.onStartPresetDirectly(p));
                h.exportBtn.setOnClickListener(v -> ctrl.mHost.onExportGpxRequested(p));
                h.rename.setOnClickListener(v -> ctrl.confirmRename(p));
                h.delete.setOnClickListener(v -> ctrl.confirmDeleteRoute(p));
            } else if (holder instanceof PointHolder && item instanceof PresetStore.SavedPoint) {
                PresetStore.SavedPoint sp = (PresetStore.SavedPoint) item;
                PointHolder h = (PointHolder) holder;
                h.name.setText(sp.name);
                h.coords.setText(String.format(Locale.US, "BD09: %.6f, %.6f", sp.latBd, sp.lngBd));
                h.add.setOnClickListener(v -> ctrl.mHost.onAddPointToRoute(sp));
                h.center.setOnClickListener(v -> ctrl.mHost.onLocatePointOnMap(sp));
                h.delete.setOnClickListener(v -> new com.google.android.material.dialog.MaterialAlertDialogBuilder(ctrl.mActivity)
                        .setTitle("删除收藏位置")
                        .setMessage("确定删除「" + sp.name + "」吗？")
                        .setPositiveButton("删除", (d, which) -> {
                            ctrl.mStore.deletePoint(sp.id);
                            ctrl.refresh();
                        })
                        .setNegativeButton("取消", null)
                        .show());
            }
        }

        @Override
        public int getItemCount() {
            return ctrl.mItems.size();
        }
    }

    private static class SimpleHolder extends RecyclerView.ViewHolder {
        TextView title;

        SimpleHolder(View v) {
            super(v);
            title = (TextView) v;
        }
    }

    private static class RouteHolder extends RecyclerView.ViewHolder {
        TextView name, badge, meta, params;
        MaterialButton open, start;
        ImageButton exportBtn, rename, delete;

        RouteHolder(View v) {
            super(v);
            name = v.findViewById(R.id.pr_name);
            badge = v.findViewById(R.id.pr_badge);
            meta = v.findViewById(R.id.pr_meta);
            params = v.findViewById(R.id.pr_params);
            open = v.findViewById(R.id.pr_btn_open);
            start = v.findViewById(R.id.pr_btn_start);
            exportBtn = v.findViewById(R.id.pr_btn_export);
            rename = v.findViewById(R.id.pr_btn_rename);
            delete = v.findViewById(R.id.pr_btn_delete);
        }
    }

    private static class PointHolder extends RecyclerView.ViewHolder {
        TextView name, coords;
        MaterialButton add, center;
        ImageButton delete;

        PointHolder(View v) {
            super(v);
            name = v.findViewById(R.id.pp_name);
            coords = v.findViewById(R.id.pp_coords);
            add = v.findViewById(R.id.pp_btn_add);
            center = v.findViewById(R.id.pp_btn_center);
            delete = v.findViewById(R.id.pp_btn_delete);
        }
    }
}
