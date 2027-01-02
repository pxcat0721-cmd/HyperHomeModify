# 桌面性能基准

测试设备需要 Root、Android 15 或更新版本的 HyperOS，以及能够以本地签名运行系统版桌面的环境。电脑端与手机端共用同一套 `Plan`、`Trajectory` 和设备端回放器。常规 Release 排除测试入口、测试应用与 Root 驱动。

## 手机端

沿用项目的 [构建和签名配置](../../README.md#安装说明)，在项目根目录构建。记录当前 OpenMiuiHome 和 Glasmio 提交号。

```sh
./gradlew :app:assembleSystemBenchmark
adb -s SERIAL install -r app/build/outputs/apk/system/benchmark/app-system-benchmark.apk
```

从「桌面设置 → 关于」进入，3 秒内连续点版本区域 7 次。选择「检查设备能力」后授予本次 Root 请求，再选择主题和套件。测试期间保持设备解锁，结束后从同一页分享 JSON。功耗套件应在开始前拔掉充电线。桌面会请求临时安装四个没有网络权限的独立测试应用，结束时按 APK 哈希核对并清理。设备已有同名且内容不同的包时停止安装。

**回放中触摸屏幕即可暂停。** 选择「重测本项」会重新装入当前场景并预热，选择「结束测试」会清理临时应用并返回桌面。已完成项目保留在报告中，受干扰的样本作废。启动准备阶段可以直接点「取消」。手机和 CLI 发起的自动测试均适用。

部分 Root 管理器需要手动授权系统桌面。如果测试页提示等待电脑连接，可在 90 秒内执行 `python3 tools/benchmark/omh.py attach`，用已授权的 ADB 启动本轮执行器。连接成功后任务在手机上独立运行。测量放电功耗时，在静置阶段断开充电线。

测试布局、图标、壁纸、应用目录和合成任务存放在内存，关闭会话后恢复原布局。真实应用路线使用系统任务、窗口和手势。运行机的温控、系统动画倍率、性能模式和刷新率策略参与测量。

## 电脑端

使用 Python 3.10+ 和 SDK Platform Tools。先安装相同的测试构建。连接多个设备时追加 `--device SERIAL`。使用 `--processor` 指向本地 Trace Processor 可离线解析实际呈现时间和 MiRIM 场景，也可设置 `TRACE_PROCESSOR`。默认结果在项目 `build/benchmark/` 下。

```sh
python3 tools/benchmark/omh.py doctor
python3 tools/benchmark/omh.py plan --suite full
python3 tools/benchmark/omh.py run --suite smoke
python3 tools/benchmark/omh.py run --suite pr --only X01,X02,X03
python3 tools/benchmark/omh.py run --theme miuix --suite full --only F02
python3 tools/benchmark/omh.py report --input RUN_DIR --share
```

`--only` 接受逗号分隔的路线编号或 `plan` 输出中斜杠右侧的完整参数键。`--warmups` 取 0 到 3，默认 3。跳过预热可检查首次进入。`--no-trace` 仅保留设备端采样。电脑端长时间供电的读数与手机端放电结果分开。

| 套件 | 用途 |
| --- | --- |
| `smoke` | 翻页、文件夹、堆叠、应用启闭、最近任务和两应用交替 |
| `pr` | 每主题 12 个公共配置，覆盖纯图标和复合重载 |
| `interrupt` | 扫描 3 种应用序列与 9 组时间间隔，另测进度触发、跨页、文件夹与后台接力 |
| `full` | 列举设备上适用的自动路线与布局参数。`confirm` 可用 `--only` 复测指定路线 |
| `energy` | 各场景静置 60 秒后采集至少 180 秒，包含静止桌面、翻页、文件夹、堆叠与重复启闭 |
| `stability` | 重复五种重载场景，运行至少 20 分钟 |
| `system` | 真机小窗、分屏、负一屏和通控中心手势，依赖系统设置与外部服务，单独选择 |

固定预置由 384 或 1,024 项合成应用目录、同一张细节壁纸和四个可真实启动的窗口组成。文件夹每屏 1/4/8 个，每夹 3/9/18/36 项。堆叠组件每屏 1/2/4 组，每组 2/4/10 层。W06 使用本地生成的 MAML 样例，分别请求静态、1 Hz 和 30 Hz，系统引擎不可用会标为缺测。正常卡片与混合卡片分别比较，真任务只操作本轮测试应用。

X06 用投影面积确定动作触发点。参数 `phase25/50/75` 对应启动进度，负数对应归位进度。窗口样本第一次达到目标后由设备端发送下一段输入。检查 `phase.cross`、`phaseInputNs` 与是否发生接管。超时会标为 `phase-timeout`。阶段触发的结果与固定节拍分开比较。

从 `home-v2` 起，F04 和 X05 按当前主题展开后的网格点击文件夹首项，完成一次需记录文件夹打开、应用启动、归位和换页。F05 每轮统计两次打开。R02 的纵向和瀑布流按网格实际接收的拖动次数计数，反向接管惯性滚动也计为一次。比较早期提交时请将同一版测试协议、文件夹几何计算和网格计数回移到基线。

自动套件的范围以 `plan` 为准。P05 通过桌面状态模型切换模式与主题。N02 对应功耗套件的四条循环路线，N03 对应 20 分钟连续负载。N04 在同一进程连续切换主题 50 轮，观察恢复后的内存。不同输入法、负一屏内容和外部服务版本的结果分别记录。

需要外部触发的四类场景使用 `observe`。先切到指定主题，按命令提示在采集窗口内手动操作。A06 为秒表和超级岛，Y03 为真实解锁，Y04 为平板悬浮 Dock，Y05 为折叠或外接屏变化。每次默认录制 15 秒 Perfetto，使用 `--duration` 调整至 5–30 秒。报告记录操作者声明的主题，这些观察项独立于自动计分。

```sh
python3 tools/benchmark/omh.py observe --theme miuix --only A06
```

## 比较两个版本

比较命令会覆盖安装并在结束时装回初始 APK。先确认两端的测试构建能依次覆盖安装，并使用兼容的数据格式。使用包含相同测试协议的提交，两个构建会从独立的临时工作树生成。可显式指定同一份 Glasmio 源码。已有两个 APK 时，直接使用 APK 配对。早于测试工具接入的版本需先回移相同测试入口。

```sh
python3 tools/benchmark/omh.py compare --base BASE_SHA --head HEAD --glasmio ../Glasmio --suite pr
python3 tools/benchmark/omh.py compare --base-apk a.apk --head-apk b.apk --suite smoke
```

每块交错执行 A、B、B、A，切换主题顺序。正式对比前先用两份相同的 APK 估计自然波动。单块用于初筛，`--blocks 8` 起计算配对差的 bootstrap 区间。只对同一物理设备的结果做配对。比较不同设备时汇总各自的变化方向及比例。未满足计分条件的行保留原始样本。

## 看报告

- `report.md` 是单次摘要，`measurements.csv` 包含明细。比较结果在 `comparison.md`，构建对应关系在 `builds.json`。PR 可附摘要、相关路线键、两个提交号、设备型号和 ROM 版本。原始 trace 保留在私有目录。
- `report.json` 保存动作计划、注入时间、动画阶段、后端、系统能力与起止计数器。`status=complete` 表示执行流程结束，每条路线另有自己的结果。`observe` 是观测项，`missed` 表示目标计数偏少。`system-fault` 只记录本轮新出现的系统故障标志。缺测值留空。
- `window` 来自桌面窗口的 FrameMetrics。`presentation` 按 SurfaceFrame 对应的 DisplayFrame 去重，统计关联到的实际呈现，包含动作间的停留。纯合成器变换可能沿用同一 buffer。整段最大间隔适合定位时间点，需对照事件区分停留和卡顿。
- `presentation.miRIM` 记录系统侧实际接受的场景和起止时间。对照应用启动的 61、321、777 与上滑归位的 61、319、1351，检查交接时的高刷请求。某些 ROM 缺少这些轨道，此时结合窗口计时和设备能力表解读。
- `peak` 是同时存活的动画数，`retargets` 是同一动画标识的阶段变更数。固定节拍下观察接收的请求、实际启动、归位和重叠数。`X01` 为单应用反转，`X02` 为两应用交替，`X03` 为四应用交替。标准周期为 48 ms 点击、176 ms 等待、144 ms 上滑和 96 ms 等待。
- `cpuMs` 是桌面进程 CPU 时间，`gpuMs` 是可用时的桌面 UID 活跃时间差分。采样边界与窗口帧计时略有差别。电池电流与电压积分得到整机能量估值，仅在放电、单位有效、时间覆盖充足时输出。报告保留原始采样供复算。

## 新增主题或路线

`app/src/benchmark/kotlin/com/miui/home/benchmark/` 下的 `Plan.kt` 注册外观、适用场景与参数。`Fixtures.kt` 生成逻辑项目，`Trajectory.kt` 通过实际网格和目标矩形解析手势，`Measurement.kt` 根据事件判定结果。共用路线保持相同节拍和内容，主题特有交互使用独立路径。修改已有内容、轨迹或指标定义时提升协议版本。新增用户可见文案统一使用五套语言资源。
