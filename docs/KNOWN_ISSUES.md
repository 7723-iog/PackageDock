# PackageDock v0.2.0 已知问题与限制

## 阻断问题

- 当前测试证据范围内未发现 P0/P1 阻断缺陷。

## 尚未覆盖的验证范围

1. 只完成 Android 14 x86_64 模拟器矩阵；未覆盖 Android 5–13、Android 15/16 和实体真机。
2. 未实测所有运营商/弱网/断网组合；网络恢复监听已实现并有单元/构建验证，但缺少真机切换 Wi-Fi/蜂窝的自动化记录。
3. 未实测 GitHub Token 失效、私有仓库资产下载、真实夸克/UC 登录态任务；匿名 GitHub、蓝奏云和 123/139 错误路径已覆盖。
4. 篡改 APK、坏 ZIP、签名历史变更等恶意文件矩阵尚未自动化；当前体检和哈希复验会阻止已知损坏/不一致文件。
5. 115 大文件登录转存、迅雷登录/验证码/转存、百度登录转存取链仍未接入；这些是云盘扩展范围，不属于原始 MVP 必需闭环。
6. split APK 只识别并阻断，不支持合并安装。
7. 没有后端、AI、盘小子和 P2P；这是有意排除，不是缺陷。

## 发布注意

- GitHub Actions CI 工作流已在本地准备好，但当前 `gh` OAuth token 缺少 `workflow` scope，GitHub 拒绝推送 `.github/workflows`。授权后可立即补推 CI。

- Release 签名密钥位于仓库外 `E:\melo-toolchain\packagedock-release.jks`，密码在本地忽略文件 `keystore.properties`。请项目负责人离线备份；一旦丢失，无法同签名升级。
- `keystore.properties`、`.jks` 已被 `.gitignore` 排除，不应提交。
- 本报告不能承诺绝对安全或绝对无 bug；只陈述已验证事实。
