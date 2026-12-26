# PackageDock（包坞）

一个 AGPL-3.0-or-later 的 Android 工具：从 GitHub Release 与网盘分享中定位 APK，经内置 YunX 分片下载、完整性校验、APK 体检后调用系统安装器。当前完整版为 v0.2.0。

- GitHub 仓库：https://github.com/7723-iog/PackageDock
- v0.2.0 Release：https://github.com/7723-iog/PackageDock/releases/tag/v0.2.0

## 当前可演示闭环

- GitHub 仓库搜索、10 分钟本地缓存、搜索历史、匿名/个人 Token（含资产下载 Authorization）、限流与错误提示
- 最新 Release 读取，只展示 APK 候选，排除源码包、重复资产并标记 split 组件；展示资产更新时间和多 APK 提示
- 下载前按文件名给出 arm64 / universal / 未知 / 不适配提示，下载后做权威体检
- 内置 YunX ChunkDownloader：32 worker 工作窃取、256 KB 动态分片、严格 Content-Range、慢连接主动换线续传、HTTP/1.1、进程级在飞预算、暂停/继续、进程重启续传、取消、指数退避重试、SHA-256 校验、原子落盘；任务页显示实时速度和线程数
- 后台前台服务与进度通知（Android 13+ 请求通知权限）；GitHub 下载通过 Asset API + `Accept: application/octet-stream` 跟进 CDN 重定向，提高直连受限网络下的可达性
- 云盘任务进程重启恢复：持久化公开分享引用、独立提取码、文件身份与凭证依赖标记；启动/继续时重新打开分享、递归定位原 APK、校验名称/大小并刷新直链；签名直链与 Cookie/Token 请求头只留在内存，不写入任务表；401/403/404/410 最多反应式刷新一次
- APK 体检：包名、版本、minSdk/targetSdk、ABI、完整权限列表、危险权限、签名证书 SHA-256、大小与哈希、风险提示；安装前二次校验大小和 SHA-256
- “关于”页：应用版本、AGPL-3.0 许可证、YunX 上游声明、GitHub 仓库 / Release 链接和隐私说明
- 通过 PackageInstaller 调用系统确认界面，处理未知来源授权并回传安装状态；已完成系统安装确认并验证安装成功
- 网盘分享入口第一批已完成：夸克、UC、蓝奏云、蓝奏云优享版、光鸭、123 云盘、139 和彩云、115 网盘、迅雷、百度网盘；123 填写 authorToken、139 填写 Cookie 后可取直链（可显式加密保存以支持冷启动恢复），115 支持匿名浏览和小文件网页直链，迅雷与百度当前支持匿名浏览，仅普通 APK 可进入下载任务；蓝奏云单文件分享可从下载参数补齐真实 APK 文件名

## 尚未完成

- 百度登录/转存取链、迅雷登录/验证码/转存、115 大文件登录转存等非匿名路径
- 更多 Android 版本与实体真机矩阵
- 应用内开源许可页与最终品牌/宣传素材

详细状态见 `docs/STATUS.md`。

## 许可证

项目采用 GNU AGPL-3.0-or-later。下载核心与第一批网盘解析改编自 [CYQawa/YunX](https://github.com/CYQawa/YunX)，上游固定提交、修改与文件清单见 `docs/UPSTREAM.md`。

## 构建

需要 JDK 17、Android SDK 36。Windows 中文路径下 Gradle 测试工作进程可能无法读取类路径；可临时映射盘符后构建：

```powershell
subst P: "E:\YOUXI\01_项目\下载器"
$env:JAVA_HOME = 'E:\melo-toolchain\jdk17\jdk-17.0.20.1+1'
$env:GRADLE_USER_HOME = 'E:\melo-toolchain\gradle-home'
P:\gradlew.bat -p P:\ :app:assembleDebug :app:testDebugUnitTest
```

Debug APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`。签名密钥与 `local.properties` 不应提交到仓库。

## v0.2.0 完整验证

- Debug / AndroidTest / 正式签名 Release 构建通过
- JVM 37/37、仪器测试 3/3 通过
- Android 14 模拟器完成 GitHub 搜索→下载→哈希→体检→未知来源授权→系统确认安装
- 蓝奏云 16.3 MB APK 在 366 KB/s 限速下显示 `3.4 MB/s · 21 线程`，暂停/继续后哈希一致
- 测试报告：`docs/TEST_REPORT.md`
- 已知问题：`docs/KNOWN_ISSUES.md`
