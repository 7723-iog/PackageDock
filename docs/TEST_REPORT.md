# PackageDock v0.2.0 测试报告（2026-12-27）

## 构建与静态检查

| 项 | 命令/证据 | 结果 |
|---|---|---|
| Debug APK | `:app:assembleDebug` | 通过 |
| JVM 单元测试 | `:app:testDebugUnitTest` | 37/37 通过，0 失败 |
| AndroidTest APK | `:app:assembleDebugAndroidTest` | 通过 |
| 仪器测试 | `:app:connectedDebugAndroidTest`（PackageDock_API34 / Android 14 x86_64） | 3/3 通过 |
| Release APK | `:app:assembleRelease` + `apksigner verify` | 通过，v2 签名有效，1 个签名者 |
| Lint vital | `:app:lintVitalRelease` | 通过 |
| CI | GitHub Actions workflow | 已在本地准备好；当前 gh OAuth token 缺少 `workflow` scope，待授权后推送并执行 |

## JVM 覆盖

- APK 资产筛选：6 项（排除源码/非 APK、arm64/universal、split、x86 不适配、未知 ABI、重复资产）
- GitHub API：3 项（401、403/429、网络/响应映射）
- YunX 链接识别：6 项
- 云盘支持与 resolver：9 项（支持平台、游客解析、嵌套目录、改名/改大小拒绝、凭证门禁、HTTPS 校验等）
- 云盘任务引用：4 项（字段白名单、无凭证字段、路径/URL 安全、版本解析）
- 云盘刷新策略：2 项（401/403/404/410 仅一次、非过期错误不消耗额度）
- YunX 分片规划：4 项（6 MB=24×256KB、最小块/上限、迅雷 8 连接、堆预算 8–512）
- YunX 分片传输：2 项（并行 Range 数据一致性、200/403 处理）
- 搜索历史：1 项（去重、裁剪、大小写归一）

## 仪器测试

1. `RoomMigrationInstrumentedTest.migrate1To2PreservesTasksAndRemovesLegacySignedCloudUrl`
   - 手工创建 v1 数据库，迁移到 v2。
   - GitHub 任务保留；旧云盘签名 URL 被替换为不可执行占位 URL；`cloudReferenceJson` 为空。
2. `AndroidApkInspectorInstrumentedTest.inspectsTheInstalledPackageApk`
   - 对已安装 PackageDock APK 体检，验证包名、版本、权限、签名、非 split、本地 SHA-256 格式。
3. `AppSmokeUiTest.mainTabsRenderSearchCloudTasksAndAboutScreens`
   - Compose UI 测试验证 GitHub、网盘、任务、关于四个主页面渲染和切换。

## 模拟器端到端

### YunX 下载性能与断点

- 样本：蓝奏云 `LaoShiTou-Android-v1.3-signed.apk`，17,103,128 字节，GPL-3.0。
- 模拟器网络限速约 366 KB/s。
- 新 YunX 引擎显示 `3.4 MB/s · 21 线程`，数秒内完成。
- 暂停时保留 12,129,592 字节分片；继续后完成。
- 最终大小 17,103,128 字节。
- SHA-256：`2ee53e85f8411af2eab503091d7774cb3452533a3e84c8bfd641baec9efb1ef1`，与 GitHub 官方 Release 摘要一致。
- 前台服务完成后停止，logcat 无 `FATAL EXCEPTION`。

### GitHub 下载、体检与安装

- Release APK 搜索 `APKUpdater`，选择 `rumboalla/apkupdater`。
- 下载 `com.apkupdater.ci-release.apk`，3.9 MB。
- 上游 SHA-256：`96741d501ae60ac73b94983187bc7db3cfe28a8b3520cffc371177d7cda354f2`。
- 体检显示 `com.apkupdater.ci` 0.0.604 (604)、minSdk 23、targetSdk 36、四 ABI、签名指纹、10 项权限及完整权限列表。
- 系统未知来源授权页开启后进入 Google PackageInstaller 确认弹窗。
- 点击 Install 后系统安装成功：`pm list packages` 出现 `com.apkupdater.ci`，版本 0.0.604 (604)。
- logcat 无 `FATAL EXCEPTION`。

### v0.2.0 Release 冒烟

- 正式签名 APK `PackageDock-0.2.0-release-20261227.apk` 安装成功，冷启动约 1.3 秒；“关于”页显示版本、AGPL-3.0、YunX 上游、GitHub 仓库、Release 和隐私说明。
- APK SHA-256：`1387368BB15BBFFB1E7081CB569B13D1959A423678DC40BA7330A6DDC2D02317`。
- 主页 GitHub 搜索 UI 正常渲染。
- logcat 无崩溃。

## 结论

- 当前版本完成计划书 MVP 的搜索、选包、下载、校验、体检、系统安装闭环。
- 下载核心已内置 YunX ChunkDownloader，不再只是 4 并发的简化仿写。
- 已知未覆盖项见 `docs/KNOWN_ISSUES.md`，不能宣称“绝对无 bug”；当前证据范围内未发现阻断缺陷。
