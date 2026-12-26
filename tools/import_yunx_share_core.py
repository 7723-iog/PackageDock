from __future__ import annotations

import html
import re
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
UPSTREAM = ROOT / "upstream" / "YunX"
DEST = ROOT / "app" / "src" / "main" / "java" / "com" / "yunx" / "app"

FILES = [
    "data/network/ShareLinkParser.kt",
    "data/network/model/ShareModels.kt",
    "data/network/model/ShareExpire.kt",
    "data/network/QuarkConstants.kt",
    "data/network/QuarkUpload.kt",
    "data/network/QuarkApiException.kt",
    "data/network/QuarkApi.kt",
    "data/network/UCConstants.kt",
    "data/network/GuangYaConstants.kt",
    "data/network/GuangYaApi.kt",
    "data/network/ILanzouConstants.kt",
    "data/network/ILanzouApi.kt",
    "data/network/Pan123Constants.kt",
    "data/network/Pan123DeviceId.kt",
    "data/network/Pan123LoginSupport.kt",
    "data/network/Pan123Api.kt",
    "data/network/C139Constants.kt",
    "data/network/C139DeviceInfo.kt",
    "data/network/C139Kouling.kt",
    "data/network/C139Api.kt",
    "data/network/Pan115Constants.kt",
    "data/network/Pan115Crypto.kt",
    "data/network/Pan115Api.kt",
    "data/network/XunleiConstants.kt",
    "data/network/XunleiDeviceFingerprint.kt",
    "data/network/XunleiWebCredential.kt",
    "data/network/XunleiKouling.kt",
    "data/network/XunleiApi.kt",
    "data/network/BaiduConstants.kt",
    "data/network/BaiduApiException.kt",
    "data/network/BaiduDownloadCrypto.kt",
    "data/network/BaiduP2pSpec.kt",
    "data/network/BaiduApi.kt",
    "data/network/LanzouConstants.kt",
    "data/network/LanzouApi.kt",
    "data/network/UCApi.kt",
    "data/repository/ShareResolveRepository.kt",
    "data/repository/QuarkResolveRepository.kt",
    "data/repository/UCResolveRepository.kt",
    "data/repository/GuangYaResolveRepository.kt",
    "data/repository/ILanzouResolveRepository.kt",
    "data/repository/Pan123ResolveRepository.kt",
    "data/repository/C139ResolveRepository.kt",
    "data/repository/Pan115ResolveRepository.kt",
    "data/repository/XunleiResolveRepository.kt",
    "data/repository/BaiduResolveRepository.kt",
    "data/repository/LanzouResolveRepository.kt",
    "data/upload/UploadSource.kt",
    "data/upload/UploadIo.kt",
    "data/upload/UploadSigning.kt",
]


def kotlin_string(value: str) -> str:
    return (
        value.replace("\\", "\\\\")
        .replace('"', '\\"')
        .replace("$", "\\$")
        .replace("\r", "")
        .replace("\n", "\\n")
    )


def main() -> None:
    names: set[str] = set()
    for relative in FILES:
        source = UPSTREAM / "app" / "src" / "main" / "kotlin" / "com" / "yunx" / "app" / relative
        target = DEST / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, target)
        names.update(re.findall(r"R\.string\.([A-Za-z0-9_]+)", source.read_text(encoding="utf-8")))

    values: dict[str, str] = {}
    for xml in (UPSTREAM / "app" / "src" / "main" / "res").rglob("*.xml"):
        if xml.parent.name.startswith("values"):
            text = xml.read_text(encoding="utf-8", errors="ignore")
            for name, body in re.findall(r'<string\s+name="([^"]+)"[^>]*>(.*?)</string>', text, re.S):
                cleaned = html.unescape(body)
                cleaned = cleaned.replace("\\'", "'").replace('\\"', '"').replace("\\n", "\n")
                values.setdefault(name, cleaned)

    names = sorted(names)
    for required in ["platform_quark", "platform_uc", "platform_github"]:
        if required not in names:
            names.append(required)
    names = sorted(set(names))
    values.setdefault("platform_quark", "夸克网盘")
    values.setdefault("platform_uc", "UC 网盘")
    values.setdefault("platform_github", "GitHub")

    ids = {name: 100000 + index for index, name in enumerate(names)}
    r_lines = ["package com.yunx.app", "", "// Generated compatibility IDs for adapted YunX share-link sources.", "object R {", "    object string {"]
    for name in names:
        r_lines.append(f"        const val {name} = {ids[name]}")
    r_lines += ["    }", "}", ""]
    (DEST / "R.kt").write_text("\n".join(r_lines), encoding="utf-8")

    util = DEST / "util"
    util.mkdir(parents=True, exist_ok=True)
    a_lines = [
        "package com.yunx.app.util",
        "",
        "import com.yunx.app.R",
        "import java.util.Locale",
        "",
        "// Compatibility shim for upstream error text without bringing YunX resources/UI into PackageDock.",
        "object AppStrings {",
        "    private val values = mapOf(",
    ]
    for name in names:
        message = values.get(name, name)
        a_lines.append(f"        R.string.{name} to \"{kotlin_string(message)}\",")
    a_lines += [
        "    )",
        "",
        "    fun get(id: Int, vararg args: Any): String {",
        "        val template = values[id] ?: \"操作失败\"",
        "        if (args.isEmpty()) return template",
        "        return runCatching { String.format(Locale.getDefault(), template, *args) }.getOrDefault(template)",
        "    }",
        "}",
        "",
    ]
    (util / "AppStrings.kt").write_text("\n".join(a_lines), encoding="utf-8")


if __name__ == "__main__":
    main()
