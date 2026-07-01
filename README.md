# Jellyfin Books (tachi-mihon-jellyfin)

`tachi-mihon-jellyfin` is a Mihon/Tachiyomi-compatible extension that lets the Mihon reader browse and read book and comic libraries hosted by Jellyfin.

This project is a modification of the Kavita Mihon extension from [Kareadita/tach-extension](https://github.com/Kareadita/tach-extension). The Kavita provider has been removed and replaced with Jellyfin-specific API access, metadata mapping, authentication, library selection, and archive reading.

> Notice: this was created with AI assistance as a one-time test to see whether Jellyfin can viably serve CBZ/ZIP books to Mihon/Tachiyomi. It was built around an individual source-file naming scheme where child book titles are expected to look like `{folder title} c{number}` or `{folder title} v{number}`, for example `Example Series c162.5` and `Example Series v01`. Those names are displayed in Mihon as `Chapter 162.5` and `Volume 01`, with a folder-order preference for `chapters, other, volumes` or `volumes, other, chapters`. This project is not planned for further development, but anyone is free to continue make the jellyfin books experience better.

## How to Add the Repo

<a href="https://intradeus.github.io/http-protocol-redirector/?r=tachiyomi://add-repo?url=https://raw.githubusercontent.com/jellyfin-books/tachi-mihon-jellyfin/repo/index.min.json">
    <img alt="Install Jellyfin Books Repo" src="https://img.shields.io/badge/Click%20to%20Add%20Jellyfin%20Books%20Repo-49CC90?style=for-the-badge&labelColor=555555&color=49CC90&logo=android&logoColor=white">
</a>

Or copy and paste this URL into Mihon or another compatible Tachiyomi/Mihon client:

```text
https://raw.githubusercontent.com/jellyfin-books/tachi-mihon-jellyfin/repo/index.min.json
```

## What It Supports

- Jellyfin username/password login through `Users/AuthenticateByName`.
- Book library discovery from Jellyfin collections with `CollectionType = books`.
- Jellyfin folder view for source entries, matching the way Jellyfin Web can browse book folders.
- Jellyfin `Book` items inside each folder exposed as Mihon chapters.
- Folder metadata fallback from child books when Jellyfin folders have sparse metadata.
- Title, overview, author, artist, genres, tags, people, cover art, dates.
- Exact folder-title chapter/volume parsing for `{folder title} c{number}` and `{folder title} v{number}` names.
- Configurable chapter group order: chapters first or volumes first, with unmatched titles kept in the middle.
- Optional first-volume cover selection based on the lowest recognized `v{number}` item.
- CBZ and ZIP reading by downloading Jellyfin's `/Items/{id}/File` stream and extracting image pages locally.
- Multiple source instances, so different Jellyfin servers, users, or libraries can be configured in one Mihon install.
- Jellyfin-specific settings for source names, login/library selection, chapter group order, first-volume covers and release-date preference.

## Jellyfin 12 Notes

This extension was written and tested only with Jellyfin 12. It assumes Jellyfin 12 book libraries expose folders, book items, metadata, cover images, and downloadable book files through the normal Jellyfin item APIs.

Other Jellyfin versions may work, but they were not tested.

## Current Limitations

- CBZ and ZIP are working.
- CBR, CB7, CBT, PDF, and EPUB are detected as Jellyfin books, but the extension does not yet extract reader pages from them.
- Jellyfin currently exposes books as downloadable files, not as a stable server-side page API for Mihon-style page loading. If Jellyfin adds a page endpoint later, the page loader can be swapped behind the same chapter/page flow.
- Opening a CBZ/ZIP chapter downloads the whole archive into the app cache before individual pages are served to Mihon. Mihon's downloader can show this as a long initializing step because extension APIs only return page download progress after `getPageList()` has completed. The extension shows a Toast when this cold archive download starts.

## Install

1. Build the APK from this repository. Or download it from the GitHub Release.
2. Copy the APK to your Android device.
3. Install the APK. Android may ask you to allow installs from your file manager or browser.
4. Open Mihon and Trust/enable the extension if prompted.
5. Open the extension settings for `Jellyfin Books`.
6. Set your Jellyfin address without a trailing slash, for example `https://jellyfin.example.com`.
7. Enter your Jellyfin username and password.
8. Tap `Log in / refresh libraries`.
9. Select the Jellyfin book library you want Mihon to browse.

After that, browse `Jellyfin Books` like a normal Mihon source. Each Jellyfin folder appears as a manga entry and each Jellyfin book/comic file in that folder appears as a chapter.

## Build Quick Start

On Windows PowerShell, from this repository root:

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-17'
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:PATH="$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:PATH"
.\gradlew.bat :src:all:jellyfinbooks:assembleDebug
$extVersionCode = (Select-String -Path src/all/jellyfinbooks/build.gradle -Pattern 'extVersionCode = (\d+)').Matches[0].Groups[1].Value
$apkVersion = "1.4.$extVersionCode"
$debugApk = "src/all/jellyfinbooks/build/outputs/apk/debug/tachiyomi-all.jellyfinbooks-v$apkVersion-debug.apk"
$debugApk
```

The debug APK path follows this pattern:

```text
src/all/jellyfinbooks/build/outputs/apk/debug/tachiyomi-all.jellyfinbooks-v1.4.<extVersionCode>-debug.apk
```

## Credit

Parts of Tachiyomi/Mihon extensions and the Kavita Mihon extension were adopted into this codebase, also licensed under `Apache License Version 2.0` and `Copyright 2015 Javier Tomas`.

You can obtain a copy of `Apache License Version 2.0` from http://www.apache.org/licenses/LICENSE-2.0

Changes made for `tachi-mihon-jellyfin` are licensed under the `MIT License`.

## License

    MIT License
    
    Copyright (c) 2026 Contributors to tachi-mihon-jellyfin

    Permission is hereby granted, free of charge, to any person obtaining a copy
    of this software and associated documentation files (the "Software"), to deal
    in the Software without restriction, including without limitation the rights
    to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
    copies of the Software, and to permit persons to whom the Software is
    furnished to do so, subject to the following conditions:
    
    The above copyright notice and this permission notice shall be included in all
    copies or substantial portions of the Software.
    
    THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
    IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
    FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
    AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
    LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
    OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
    SOFTWARE.

## Disclaimer

This project does not have any affiliation with the content providers available.

This project is not affiliated with Jellyfin/Kavita/Komikku/Mihon/Tachiyomi. Don't ask for help about these extensions at the official support means of Jellyfin/Kavita/Komikku/Mihon/Tachiyomi. All credits to the codebase goes to the original contributors.


The developer of this application does not have any affiliation with the content providers available.
