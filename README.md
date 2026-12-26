# PackageDock（包坞）

一个 AGPL-3.0-or-later 的 Android 工具：从 GitHub Release 与网盘分享中定位 APK，经统一任务下载、完整性校验、APK 体检后调用系统安装器。

## 当前可演示闭环

- GitHub 仓库搜索、10 分钟本地缓存、匿名/个人 Token、限流与错误提示
- 最新 Release 读取，只展示 APK 候选，排除源码包并标记 split 组件
- 下载前按文件名给出 arm64 / universal / 未知 / 不适配提示，下载后做权威体检
- 基于 YunX Range 分片思路重写的下载核心：固定分片、严格 Content-Range、暂停/继续、进程重启续传、下次启动自动恢复未完成 GitHub 任务、取消、指数退避重试、SHA-256 校验、原子落盘
- 后台前台服务与进度通知（Android 13+ 请求通知权限）；GitHub 下载通过 Asset API + `Accept: application/octet-stream` 跟进 CDN 重定向，提高直连受限网络下的可达性
- 云盘任务进程重启恢复：持久化公开分享引用、独立提取码、文件身份与凭证依赖标记；启动/继续时重新打开分享、递归定位原 APK、校验名称/大小并刷新直链；签名直链与 Cookie/Token 请求头只留在内存，不写入任务表；401/403/404/410 最多反应式刷新一次
- APK 体检：包名、版本、minSdk/targetSdk、ABI、权限、危险权限、签名证书 SHA-256、大小与哈希、风险提示
- 通过 PackageInstaller 调用系统确认界面，处理未知来源授权并回传安装状态
- 网盘分享入口第一批已完成：夸克、UC、蓝奏云、蓝奏云优享版、光鸭、123 云盘、139 和彩云、115 网盘、迅雷、百度网盘；123 填写 authorToken、139 填写 Cookie 后可取直链（可显式加密保存以支持冷启动恢复），115 支持匿名浏览和小文件网页直链，迅雷与百度当前支持匿名浏览，仅普通 APK 可进入下载任务；蓝奏云单文件分享可从下载参数补齐真实 APK 文件名

## 尚未完成

- 百度登录/转存取链，以及迅雷登录/验证码/转存等完整登录流程
- 页面测试、更多断点/异常自动化测试、真机矩阵与发布签名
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
