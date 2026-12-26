# 隐私与数据说明

- GitHub Token 通过 Android Keystore 的 AES-GCM 密钥加密后保存；`allowBackup=false`，不参与系统备份，不写入日志。
- 网盘 Cookie/Token 默认仅保存在当前 CloudViewModel 内存中；用户显式勾选“加密保存到本机”后，使用 Android Keystore 的 AES-GCM 密钥加密保存，并可一键清除。无论哪种模式都不写入 Room 或日志。
- 为支持进程重启后续传，云盘任务会在本地 Room 保存非敏感引用：平台、公开分享链接、分享提取码、选中文件的 ID/名称/大小、所在目录、解析文件名以及“是否曾依赖用户凭证”标记。账号 Cookie/Token/Authorization 不在此引用中。
- 云盘解析得到的临时签名 CDN URL 与请求头只保存在下载引擎内存；任务数据库中的云盘 URL 固定为不可执行的占位值，不保存签名参数。任务完成、失败、暂停、取消或进程退出后内存请求头会被清除。
- 下载请求头由下载引擎临时保存在内存中，不写入任务数据库，也不输出到日志。
- 搜索词与 GitHub 公共仓库/Release 结果最多缓存 10 分钟。Release JSON 可能含临时下载 URL，但不含 GitHub Token。
- APK 与临时分片保存在应用私有目录。完成后的 APK 可交给系统安装器；卸载应用会删除这些文件。
- 当前版本没有统计、广告、账号系统、后端或崩溃上报 SDK。
