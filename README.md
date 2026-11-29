# GenLauncher Mod Downloader (Android, unofficial)

A standalone Android app that browses and downloads Command & Conquer: Generals / Zero Hour mods
from the **same live catalog** the real [GenLauncher](https://github.com/p0ls3r/GenLauncher) desktop
app uses — no game install, no ModDB scraping, no new/invented API.

This is a research/interop prototype, not affiliated with the GenLauncher project.

## What this does (and doesn't)

- Fetches the two public master-index YAML files from `GenLauncherModsData` on GitHub, resolves
  every mod's manifest (and its patches/addons), and lists them with name, version, image, and size.
- Downloads a mod either via its direct link (Dropbox/OneDrive rewritten the same way the desktop
  client does) or from its self-hosted S3/MinIO bucket, with `Range`-header resume that is
  validated against the server's actual response (206 + matching `Content-Range`, vs. a server
  that ignores `Range` and has to be overwritten from scratch — see `resolveResumeStart` in
  `DownloadManager.kt`) and MD5-vs-ETag checksum behavior, skipping the comparison for multipart
  ETags that aren't meaningfully comparable to a whole-file MD5 (`Md5.isComparableToMd5`).
- Saves into a folder **you** pick via Android's Storage Access Framework — never a game directory.
- Does **not** install mods into a game, extract archives, or launch anything.

See `docs/reverse-engineering-report.md` for the full protocol writeup this was built from (also
delivered to you as a Claude Doc).

## Building

Requirements: Android Studio (Koala+ recommended) or a CLI setup with:
- Android SDK with `compileSdk 34` / `minSdk 24` platform + build-tools installed
- JDK 17

This project was **written but not compiled** in the environment that generated it (no Android SDK
and no package-download network access there) — open it in Android Studio first; it will likely
flag a couple of small things to fix (API surface drift between Compose BOM versions, icon artifact
resolution, etc.) that are easy fixes but couldn't be verified here. Specifically worth checking first:

1. `Icons.Default.Search` resolves from `androidx.compose.material:material-icons-core`, normally
   pulled in transitively by `material3` — if Studio flags it unresolved, add that artifact
   explicitly (same version family as the Compose BOM).
2. `Divider` is deprecated in favor of `HorizontalDivider` in newer Material3 — cosmetic, builds fine
   either way, update if you bump the BOM.

Then:
```
./gradlew assembleDebug
```

## Project layout

```
app/src/main/java/com/genlauncher/moddl/
  data/model/      Kotlin mirror of the real ModificationReposVersion / ReposModsData schema
  data/yaml/        case-insensitive, defensive YAML -> model parsing (snakeyaml)
  data/remote/      CatalogRepository (GitHub raw fetch+merge) + hand-rolled MinIO ListObjectsV2 (SigV4)
  data/download/    DownloadLinkParser, FileNameSanitizer, MD5 checksum, DownloadManager (resume, progress, both backends)
  ui/               Compose: mod list + search, mod detail + download, ViewModel
```

## Reliability pass (download resume/checksum/filename handling)

A second review pass found and fixed five real issues in the original prototype's
`DownloadManager.kt` / `Md5.kt` (no UI, catalog, or architecture changes):

1. **HTTP 200 vs. 206 on resume (both paths).** The original code sent a `Range` header whenever a
   partial file existed and then just appended whatever came back — if a server silently ignored
   `Range` and answered `200 OK` with the *entire* file, the old code would have appended the full
   body onto the existing partial bytes, corrupting the file. Fixed via `resolveResumeStart()`:
   a `200` response, or a `206` whose `Content-Range` start doesn't match what was asked for,
   now overwrites the file from byte 0 instead of appending.
2. **S3 Range end off-by-one.** The S3 path previously sent `Range: bytes=<n>-<size>` — HTTP
   ranges are inclusive on both ends, so this asked for one byte past the object's last valid
   offset. Changed to an open-ended `bytes=<n>-`.
3. **Multipart ETag vs. MD5.** A MinIO/S3 ETag only equals the object's MD5 for a *non-multipart*
   upload (a 32-hex-char string); a multipart upload's ETag is `"<hex>-<partCount>"`, the MD5 of
   the concatenated part digests, not of the file. The old code blindly stripped dashes before
   comparing, which is meaningless for multipart ETags. `Md5.isComparableToMd5()` now detects the
   plain-hex form and skips the comparison otherwise (same as trusting byte count, same as any
   non-checksummed extension).
4. **Metadata probe.** The direct-download path's initial request for headers (content type,
   filename, size) now tries `HEAD` first, falling back to a plain `GET` only if `HEAD` fails —
   avoids depending on a GET response body at all for metadata.
5. **Filename handling.** `Content-Disposition` filenames are attacker-influenceable (they come
   from whatever host a mod's manifest points at). Added `FileNameSanitizer`: parses both
   `filename=` and the RFC 5987 `filename*=UTF-8''...` form (preferring the latter per RFC 6266),
   then strips path separators, `..` sequences, and control characters before the name is ever
   handed to `DocumentFile.createFile`.

Also added: a bounded retry (3 attempts) around each S3 file's network I/O, not just its checksum
mismatch — a transient connection drop mid-file no longer fails the whole download; whatever was
already flushed to disk stays there and the next attempt resumes from it via the same
`resolveResumeStart` validation, rather than silently trusting a partial file as correct.

### Suggested test cases

- Interrupt a direct-link download mid-stream (kill the app / airplane mode), relaunch, retry the
  same mod -> file should resume (`Range` sent, `206` honored) and finish at the correct size.
- Point `SimpleDownloadLink` at a server known to ignore `Range` (or a local `nginx` stub without
  range support) with a partial file already present -> file should be fully **overwritten**, end
  at the correct size, not corrupted/duplicated.
- Point `S3HostLink` at a MinIO bucket seeded with a multipart-uploaded file whose ETag contains
  `-N` -> checksum step should be skipped (not falsely fail) and the file should still download
  correctly end-to-end.
- Seed a bucket object with a deliberately corrupted upload so its real MD5 won't match a
  plain-hex ETag -> should retry up to 3 times, deleting and re-fetching each time, then fail
  cleanly after exhausting attempts (not loop forever, not leave a half-written file mistaken for
  complete).
- A `Content-Disposition` header with `filename="../../evil.sh"` or
  `filename*=UTF-8''%2e%2e%2fevil.sh` -> resulting on-disk name must be a plain leaf name with no
  path traversal, created inside the chosen folder.
- A server that supports only `HEAD` partially (e.g. returns `405`) -> probe must fall back to
  `GET` and still resolve filename/size correctly.
- Resume a file that is already fully present on disk (`alreadyWritten >= total`) -> should skip
  the network request entirely for that file.

**Compilation / device testing status:** none of the above was run against a real server or
device — this environment has no Android SDK and no network access to pull Gradle dependencies,
so only manual code review was possible. Please build in Android Studio and exercise at least the
first two test cases against a real or local test server before trusting this in practice.

## Round 2: real-device 403s (S3 listing + OneDrive)

After building and running on-device, every S3-backed mod failed `ListObjectsV2` with a plain
nginx `403 Forbidden` page (not a MinIO/S3 XML error), and a direct OneDrive link also came back
`403`. Two fixes, both in request construction, no protocol/behavior redesign:

1. **SigV4 query encoding bug** (`MinioListObjectsClient.urlEncode`, in `MinioListObjects.kt`): the
   helper was un-escaping `%2F` back to a literal `/` before using it in the query string. AWS
   SigV4 requires `/` to stay percent-encoded (`%2F`) inside a query *value* (unlike a URI *path*,
   where `/` is a separator) — and every `prefix` here always ends in `/`, so **every** listing
   request was signed incorrectly, 100% of the time, regardless of which bucket. Fixed by no
   longer un-escaping it.
2. **User-Agent.** OkHttp's default UA (`okhttp/4.x`) gets blocked by some hosts before the
   request even reaches the real backend — consistent with the plain nginx error page (a block at
   the reverse-proxy layer, not a MinIO-generated error) and with OneDrive's own bot filtering.
   Added a standard desktop-browser `User-Agent` via an OkHttp interceptor on `DownloadManager`'s
   shared client (covers both the per-file downloads and the S3 listing calls; harmless to the
   SigV4 signature, since `User-Agent` isn't one of the signed headers).

If S3 listing still 403s after these two fixes, that points at something this app can't work
around alone: an operator-side IP allowlist, a WAF rule beyond UA, or the reverse proxy genuinely
blocking bucket-root requests outright. Worth confirming directly from a phone browser (which this
sandbox can't do — it has no route to `gen.insave.ovh`): open
`https://gen.insave.ovh/<bucket>?list-type=2&prefix=<folder>/` with no auth at all — if *that*
also 403s with the same plain nginx page, the block is unconditional and not about our signature.

## Known gaps / next steps

- Downloads run on the ViewModel's coroutine scope, so they stop if the app is killed in the
  background. A production build should move `DownloadManager.download()` into a foreground
  `Service` with a progress notification.
- No local "already downloaded / installed version" bookkeeping yet (the desktop app tracks this
  per version folder) — right now re-opening a mod always starts a fresh download pass, though it
  will skip files that are already complete on disk.
- `S3Updater`'s download-host quirk (always `https://host` without the port, even though the
  listing call uses `host:port`) is reproduced as-is for protocol fidelity — flagged in code
  comments in `DownloadManager.kt` in case a given mod's bucket actually needs the port.
