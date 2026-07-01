import json
import os
import re
import subprocess
from pathlib import Path
from zipfile import ZipFile

PACKAGE_NAME_REGEX = re.compile(r"package: name='([^']+)'")
VERSION_CODE_REGEX = re.compile(r"versionCode='([^']+)'")
VERSION_NAME_REGEX = re.compile(r"versionName='([^']+)'")
IS_NSFW_REGEX = re.compile(r"'tachiyomi.extension.nsfw' value='([^']+)'")
APPLICATION_LABEL_REGEX = re.compile(
    r"^application-label:'([^']+)'", re.MULTILINE)
APPLICATION_ICON_320_REGEX = re.compile(
    r"^application-icon-320:'([^']+)'", re.MULTILINE)
LANGUAGE_REGEX = re.compile(r"tachiyomi-([^.]+)")
APK_SIGNER_SHA256_REGEX = re.compile(r"Signer #1 certificate SHA-256 digest:\s*([0-9a-fA-F]+)")
KEYTOOL_SHA256_REGEX = re.compile(r"SHA256:\s*([0-9A-Fa-f:]+)")

*_, ANDROID_BUILD_TOOLS = (Path(os.environ["ANDROID_HOME"]) / "build-tools").iterdir()
REPO_DIR = Path("repo")
REPO_APK_DIR = REPO_DIR / "apk"
REPO_ICON_DIR = REPO_DIR / "icon"

REPO_ICON_DIR.mkdir(parents=True, exist_ok=True)

with open("output.json", encoding="utf-8") as f:
    inspector_data = json.load(f)


def signing_key_fingerprint(apk: Path) -> str:
    apksigner_name = "apksigner.bat" if os.name == "nt" else "apksigner"
    apksigner = ANDROID_BUILD_TOOLS / apksigner_name

    apksigner_output = subprocess.check_output(
        [
            apksigner,
            "verify",
            "--print-certs",
            apk,
        ]
    ).decode()
    apksigner_match = APK_SIGNER_SHA256_REGEX.search(apksigner_output)
    if apksigner_match:
        return apksigner_match.group(1).lower()

    keytool_output = subprocess.check_output(
        [
            "keytool",
            "-printcert",
            "-jarfile",
            apk,
        ],
        stderr=subprocess.STDOUT,
    ).decode()
    keytool_match = KEYTOOL_SHA256_REGEX.search(keytool_output)
    if keytool_match:
        return keytool_match.group(1).replace(":", "").lower()

    raise RuntimeError(f"Could not determine signing key fingerprint for {apk}")


apk_files = sorted(REPO_APK_DIR.glob("*.apk"))
index_min_data = []

for apk in apk_files:
    badging = subprocess.check_output(
        [
            ANDROID_BUILD_TOOLS / "aapt",
            "dump",
            "--include-meta-data",
            "badging",
            apk,
        ]
    ).decode()

    package_info = next(x for x in badging.splitlines()
                        if x.startswith("package: "))
    package_name = PACKAGE_NAME_REGEX.search(package_info).group(1)
    application_icon = APPLICATION_ICON_320_REGEX.search(badging).group(1)

    with ZipFile(apk) as z, z.open(application_icon) as i, (
        REPO_ICON_DIR / f"{package_name}.png"
    ).open("wb") as f:
        f.write(i.read())

    language = LANGUAGE_REGEX.search(apk.name).group(1)
    sources = inspector_data[package_name]

    if len(sources) == 1:
        source_language = sources[0]["lang"]

        if (
            source_language != language
            and source_language not in {"all", "other"}
            and language not in {"all", "other"}
        ):
            language = source_language

    common_data = {
        "name": APPLICATION_LABEL_REGEX.search(badging).group(1),
        "pkg": package_name,
        "apk": apk.name,
        "lang": language,
        "code": int(VERSION_CODE_REGEX.search(package_info).group(1)),
        "version": VERSION_NAME_REGEX.search(package_info).group(1),
        "nsfw": int(IS_NSFW_REGEX.search(badging).group(1)),
    }
    min_data = {
        **common_data,
        "sources": [],
    }

    for source in sources:
        min_data["sources"].append(
            {
                "name": source["name"],
                "lang": source["lang"],
                "id": source["id"],
                "baseUrl": source["baseUrl"],
            }
        )

    index_min_data.append(min_data)

with REPO_DIR.joinpath("index.min.json").open("w", encoding="utf-8") as index_file:
    json.dump(index_min_data, index_file,
              ensure_ascii=False, separators=(",", ":"))

# --- Generate badge-version.json ---
if index_min_data:
    latest_version = index_min_data[0]["version"]
    badge_data = {
        "schemaVersion": 1,
        "label": "Current Version",
        "message": latest_version,
        "color": "61affe"
    }
    with REPO_DIR.joinpath("badge-version.json").open("w", encoding="utf-8") as badge_file:
        json.dump(badge_data, badge_file, ensure_ascii=False, indent=2)

    repo_data = {
        "meta": {
            "name": "Jellyfin Books Extension Repo",
            "shortName": "Jellyfin Books",
            "website": "https://github.com/jellyfin-books/tachi-mihon-jellyfin",
            "signingKeyFingerprint": signing_key_fingerprint(apk_files[0]),
        }
    }
    with REPO_DIR.joinpath("repo.json").open("w", encoding="utf-8") as repo_file:
        json.dump(repo_data, repo_file, ensure_ascii=False, indent=2)
