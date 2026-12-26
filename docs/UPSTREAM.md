# Upstream provenance

This project adapts selected source files from YunX.

- Upstream: https://github.com/CYQawa/YunX
- Commit audited for integration: `ae85eb0354f12835edeb3ed219dff316bfadeb43`
- Upstream license: GNU Affero General Public License v3.0 or later
- License copy: repository root `LICENSE`

## Embedded YunX downloader

`app/src/main/java/com/yunx/app/data/download/ChunkDownloader.kt` and `HttpRangePolicy.kt` are copied from the audited YunX commit and retain their AGPL headers. PackageDock modifications are limited to using its own `YunXChunkRuntime` dispatcher, quiet no-op logging, plain Chinese error strings, and exposing last HTTP 401/403/404/410 status for the cloud-link refresh policy. No Gopeed, Baidu P2P, HLS/DASH, MediaStore, upload, or YunX UI is included.

`YunXChunkRuntime.kt` and `YunXChunkPlanner.kt` are PackageDock adaptations of YunX's heap-based in-flight budget, 32-worker default, 256 KB minimum chunking, 512-chunk cap and Xunlei 8-connection cap.

`YunXDownloadEngine.kt` embeds that transport in PackageDock's APK task model: parallel work-stealing chunks, slow-connection preemption/call cancellation, HTTP/1.1 download client, durable size/validator checkpoints, exact chunk-length checks, final SHA-256 verification, atomic publication, foreground execution, queued task concurrency and network-recovery retry.

## Copied/adapted share-link core

The import script is `tools/import_yunx_share_core.py`. It copies these upstream files without changing their package so their AGPL headers remain intact:

- `data/network/ShareLinkParser.kt`
- `data/network/model/ShareModels.kt`, `ShareExpire.kt`
- `data/network/HttpClients.kt` (replaced by a PackageDock compatibility shim)
- `data/network/QuarkConstants.kt`, `QuarkApiException.kt`, `QuarkApi.kt`, `QuarkUpload.kt`
- `data/network/UCConstants.kt`, `UCApi.kt`
- `data/network/LanzouConstants.kt`, `LanzouApi.kt`
- `data/network/GuangYaConstants.kt`, `GuangYaApi.kt`
- `data/network/ILanzouConstants.kt`, `ILanzouApi.kt`
- `data/network/Pan123Constants.kt`, `Pan123DeviceId.kt`, `Pan123LoginSupport.kt`, `Pan123Api.kt`
- `data/network/C139Constants.kt`, `C139DeviceInfo.kt`, `C139Kouling.kt`, `C139Api.kt`
- `data/network/Pan115Constants.kt`, `Pan115Crypto.kt`, `Pan115Api.kt`
- `data/network/XunleiConstants.kt`, `XunleiDeviceFingerprint.kt`, `XunleiWebCredential.kt`, `XunleiKouling.kt`, `XunleiApi.kt`
- `data/network/BaiduConstants.kt`, `BaiduApiException.kt`, `BaiduDownloadCrypto.kt`, `BaiduP2pSpec.kt`, `BaiduApi.kt`
- `data/repository/ShareResolveRepository.kt`
- `data/repository/QuarkResolveRepository.kt`, `UCResolveRepository.kt`, `LanzouResolveRepository.kt`, `GuangYaResolveRepository.kt`, `ILanzouResolveRepository.kt`, `Pan123ResolveRepository.kt`, `C139ResolveRepository.kt`, `Pan115ResolveRepository.kt`, `XunleiResolveRepository.kt`, `BaiduResolveRepository.kt`
- `LogRedactor.kt` is a PackageDock URL-redaction shim
- `XunleiAccountEntity.kt` is a 9-line PackageDock guest-only compatibility model; Xunlei login still requires the upstream account flow
- `ILanzouAccountRepository.kt` is a 15-line PackageDock guest-only compatibility shim (no credential storage or login UI)
- `data/upload/UploadSource.kt`, `UploadIo.kt`, `UploadSigning.kt` (compile-time dependencies of the copied API files; no upload UI is exposed)
- `app/src/test/.../ShareLinkParserTest.kt`

Generated compatibility shims in `com.yunx.app.{R,util}` exist only to avoid pulling YunX Android resources, settings, diagnostic logging and UI. `com.yunx.app.data.network.HttpClients` and `DiagnosticLog` are PackageDock no-logging shims.

## Copied/adapted parse integration

`com.packagedock.app.data.cloud.CloudShareService` is a new PackageDock adapter around the three first-batch repositories. It uses guest/browser-visible parsing paths, exposes only APK files to the downloader, and holds optional Cookie input only in memory.

## PackageDock modifications after import

- `data/network/LanzouApi.kt` and `data/repository/LanzouResolveRepository.kt`: modified on 2026-12-27 so single-file Lanzou shares whose HTML `<title>` is the generic value `文件` can resolve the real filename from the download `inf` field during listing, cache that single link for the immediate download request, and present the correct APK name/size. Both files retain their AGPL notices and modification notes.
- `YunXDownloadEngine.kt`: extended on 2026-12-27 with `CloudTaskReference` refresh hooks, process-restart auto-resume policy, one-shot reactive refresh on 401/403/404/410, cancellation-safe phase guards, and non-persistence of signed cloud URLs/request headers. Cloud reference serialization and the resolver/refresh policy are PackageDock-original code (AGPL-3.0-or-later).

- `data/download/ChunkDownloader.kt`, `HttpRangePolicy.kt`, `YunXChunkRuntime.kt`, `YunXChunkPlanner.kt` and `YunXDownloadEngine.kt`: embedded in PackageDock on 2026-12-27 to replace the previous 4-connection simplified loop with YunX's actual chunk transport and scheduling model (32 workers, 256 KB work-stealing chunks, slow-connection preemption, HTTP/1.1). Upstream copyright and AGPL notices are preserved and PackageDock modifications are marked in the headers.
