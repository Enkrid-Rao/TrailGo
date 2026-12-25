# 迹行 · TrailGo

> 一款以 **路线设计与模拟行走** 为核心的 Android 位置模拟工具。  
> 参考了开源项目 [ZCShou/GoGoGo](https://github.com/ZCShou/GoGoGo) 的底层原理（通过 Android 模拟位置接口注入定位），但 **界面、交互、路线引擎与工程结构全部重写**。

<p align="center">
  <img src="docs/screenshots/main.png" width="220" />
  <img src="docs/screenshots/design-sheet.png" width="220" />
  <img src="docs/screenshots/stadium-loop.png" width="220" />
</p>
<p align="center">
  <img src="docs/screenshots/loop-running.png" width="220" />
  <img src="docs/screenshots/library.png" width="220" />
  <img src="docs/screenshots/settings.png" width="220" />
</p>

## 功能亮点

### 1. 专注路线的地图工作台
- 全屏百度地图 + 可拖拽底部面板，选点、调参、启停全部在一个页面完成。
- 地图上带 **序号的控制点标记**，可直接 **拖动微调**；长按地图删除最近控制点。
- 支持 **撤销上一点 / 反向路线 / 点列表批量删除 / 清空 / 保存预设**。
- 顶部集成 **POI 搜索**（点击直接添加为路线点）与 **坐标输入**（支持 BD09 / GCJ02 / WGS84 自动转换）。

### 2. 更方便的路线生成
- **快速绕圈**：以地图中心为圆心一键生成 400m / 800m / 1000m / 自定义周长的标准田径场闭合跑道，单圈周长精确校准。
- **贴合道路规划**：开启后使用百度路线规划沿真实道路连接控制点（若地图 Key 未开通路线规划权限，会自动提示并平滑兜底，且记住状态避免重复等待）。
- **GPX 导入 / 导出**：兼容轨迹点 `trkpt`、路线点 `rtept`、航点 `wpt`。
- **路线库**：保存路线预设与收藏位置，一键载入地图或直接开始模拟。
- **收藏位置**：可把地图中心存为常用位置，也可一键加入当前路线。

### 3. 循环跑 / 折返跑 / 单次跑——**绝不瞬移**
三种运动模式的位置都由路线弧长 `s` 的连续函数决定，而不是逐帧累加经纬度：

| 模式 | 行为 | 连续性保证 |
| --- | --- | --- |
| **循环跑** | 沿闭合路线无限绕圈 | 路径 C1 连续，横向抖动是周期为周长的周期函数，跨圈/接缝处 `pos(L) == pos(0)`，无缝衔接 |
| **折返跑** | 跑到路线终点后自然转身原路返回，循环往复 | 只反转弧长推进方向 `dir`，`s` 连续穿过端点；折返前 6m 平滑减速再加速，朝向平滑转向 |
| **单次跑** | 跑完一趟路线即完成 | 到达终点前 8m 平滑减速停下 |

- **目标里程** 设为 0 表示不限距离、手动停止；到目标时在最后 10m 平滑减速，**精确停在当前位置**。
- **完成后位置保持在终点**（通知栏与界面均有提示），直到用户主动点击「停止模拟」才移除 mock provider、恢复真实 GPS。
- **配速抖动**：Ornstein-Uhlenbeck 过程生成平滑变化的速度噪声 + 偶发短暂减速，不是白噪声乱跳。
- **路线抖动**：沿路径法线方向叠加周期连续的平滑横向偏移（默认 1.5m），朝向随实际位移平滑变化。
- 支持 **实时仪表盘**：圈数/趟数、当前/目标距离、进度条、当前配速、已用时间、预计剩余；地图实时绘制已走轨迹与当前位置。

### 4. 省心的模拟与权限
- 独立 **前台服务** 托管模拟：退出界面、切到其他 App 仍持续运行；通知栏显示实时进度并提供「停止模拟」按钮。
- 默认 **不需要悬浮窗权限**（悬浮摇杆改为可选，需手动开启）。
- **Shizuku 集成**：应用中可查看 Shizuku 状态、申请授权，并尝试一键完成 `appops set ... android:mock_location allow` 授权，无需手动进开发者选项（部分厂商系统可能限制，失败会明确提示）。
- 启动时自动清理异常残留的 GPS/Network 测试 provider，防止真实 GPS 被屏蔽。

## 界面结构

底部三栏：

1. **路线**：全屏地图 + 底部抽屉（Peek 常驻区：运动模式 / 路线摘要 / 开始模拟；展开区：路线设计与运动参数）。
2. **路线库**：路线预设与收藏位置管理。
3. **设置**：权限状态检查、Shizuku 快捷授权、清理残留、运行参数（海拔、更新间隔、摇杆档位等）。

> 设计细节见 [docs/DESIGN.md](docs/DESIGN.md)，产品说明见 [docs/PRODUCT.md](docs/PRODUCT.md)。

## 工程结构

```
app/src/main/java/com/trailgo/app/
├── core/          # 纯 Java 核心（可 JVM 单元测试）
│   ├── CoordPoint.java
│   ├── GeoMath.java        # 距离/方位/BD09-GCJ02-WGS84 互转/坐标校验
│   ├── Track.java          # 弧长参数化路径、样条、平滑重采样、标准操场环
│   ├── RouteSimulator.java # 循环/折返/单次模拟引擎 + 配速/路线抖动
│   └── GpxCodec.java       # GPX 1.1 解析与导出
├── data/PresetStore.java   # 路线预设与收藏位置存储
├── service/
│   ├── MockLocationService.java # 定位注入前台服务
│   └── FloatingJoystick.java    # 可选自绘悬浮摇杆
├── shizuku/ShizukuHelper.java   # Shizuku 状态/授权/命令
├── ui/
│   ├── MainActivity.java        # 单 Activity 三标签
│   ├── RouteTabController.java  # 路线工作台
│   ├── LibraryTabController.java
│   ├── SettingsTabController.java
│   └── RoutePlanner.java        # 道路规划（骑行→步行→平滑兜底）
└── TrailApplication.java

app/src/test/java/com/trailgo/app/core/CoreSimulationTest.java
```

## 构建

环境：JDK 17+、Android SDK（compileSdk 34、build-tools 36.0.0）、Gradle Wrapper 8.13。

在项目根目录创建 `local.properties`：

```properties
sdk.dir=你的 Android SDK 路径
MAPS_API_KEY=你的百度地图 Android AK
MAPS_SAFE_CODE=百度地图安全码（可填 32 位占位值）
```

> `app/build.gradle` 还通过 `secrets-gradle-plugin` 读取这两个字段到 `BuildConfig`。

构建：

```bash
./gradlew testDebugUnitTest assembleRelease
```

产物：`app/build/outputs/apk/release/TrailGo_<version>_arm64-v8a_release.apk`。

## 实机验证记录（vivo V2408A / Android 17 / arm64）

- **单元测试** `CoreSimulationTest` 6 项全过：
  - 折返跑连续多次转身无瞬移、目标里程精确（误差 < 0.01m）；
  - 循环跑跨接缝无瞬移（接缝 0.2m 弧长对应地面位移 0.20m）；
  - 400m 操场圈周长误差 < 0.1m；
  - 完成后位置完全静止；坐标转换与 GPX 往返解析。
- **真机循环跑**（400m 圈，目标 0.42km，8m/s，日志 147 个采样）：
  - 全程最大相邻采样地面位移 6.30m（0.65s @ 9.62m/s，属正常配速波动）；
  - 跨越 399.7m 接缝处单步 4.65m，朝向平滑过渡（101.6°→97.6°→89.7°）；
  - 完成后 59 个采样位置漂移 **0.000m**。
- **真机折返跑**（开放路线 343m，目标 0.42km，8m/s，117 个采样）：
  - 到达 343m 端点时速度自然降到 3.96m/s，朝向 176°→277°→335°→350° 平滑掉头；
  - 全程最大相邻采样地面位移 5.02m，无瞬移。
- **停止模拟后**：`MockLocationService` 退出、gps/network 测试 provider 移除、真实 GPS 恢复 `enabled=true`；重新进入应用正常。

## 已知限制

- **包名保留 `com.zcshou.gogogo`**：因为当前工程使用的百度地图 Android AK 绑定了该包名与原签名 SHA1；更换包名后地图瓦片无法加载。应用名称、代码包结构与 UI 均为迹行自有实现。
- **百度路线规划返回 `PERMISSION_UNFINISHED`**：当前提取自官方安装包的 AK 未开通路线规划服务，开启「贴合道路规划」时自动平滑兜底并提示；更换已开通路线规划权限的 AK 后该功能会自动生效。
- **Shizuku 系统级清理**：在 vivo 等系统上 shell 身份可能被拒绝 `remove-test-provider`（本应用自身的 provider 清理不受影响，停止模拟时会正常移除）。
- 不同厂商系统/目标 App 对模拟定位的采纳策略不同，模拟效果以实际表现为准。

## 致谢与许可

- 底层原理参考：[ZCShou/GoGoGo](https://github.com/ZCShou/GoGoGo)（GPL-3.0）。
- 本项目沿用 **GNU General Public License v3.0**（见 [LICENSE](LICENSE)），并保留原项目 `keystore/` 以便与历史版本签名一致。
- 仅用于学习、开发测试与位置模拟研究，请遵守当地法律法规与目标应用的使用条款。
