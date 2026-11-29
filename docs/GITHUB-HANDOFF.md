# GitHub publication handoff

Prepared on **27 November 2026** for the existing ChargeMeter repository. No staging, commit, push, remote change, tag or release publication was performed by the assistant. The user's concurrent commits were preserved.

## Ready to review

| Files | Purpose |
| --- | --- |
| [`README.md`](../README.md) | Public entry page: screenshots, features, portable setup, architecture, testing and data/removal guidance |
| [`screenshots/`](../screenshots/README.md) | Real Pixel 4 captures showing several AOD palettes/gauges and application themes |
| [`TECHNICAL-GUIDE.md`](TECHNICAL-GUIDE.md) | Complete retained technical guide and historical verification |
| [`GLOSSARY.md`](GLOSSARY.md) | Self-contained vocabulary used by the existing documentation |
| [`PRIVACY.md`](../PRIVACY.md), [`CHANGELOG.md`](../CHANGELOG.md) | Existing material retained; parent-workspace links made local |
| [`LICENSE`](../LICENSE) | MIT project license with 2026 kaveen attribution, matching DeskClock |
| [`THIRD_PARTY_NOTICES.md`](../THIRD_PARTY_NOTICES.md), [`licenses/`](licenses/index.json), [`runtime-dependencies.json`](runtime-dependencies.json) | Dependency sources, resolved coordinates and preserved upstream notices |
| [`CONTRIBUTING.md`](../CONTRIBUTING.md) | Development checks and privacy-conscious issue guidance |
| [`RELEASE-NOTES-0.15.2.md`](RELEASE-NOTES-0.15.2.md), [`VERIFICATION.md`](VERIFICATION.md) | Prepared release copy and dated evidence/limitations |

The existing `.gitignore` excludes build output, Gradle/Kotlin caches, downloaded app bundles, local SDK paths and signing material. No license from the unrelated local comparison XAPK is transferred to this project; that file must remain excluded.

## Review locally before uploading

From `/home/k1ba/mandala/android/apps/ChargeMeter`, these commands are read-only:

```bash
git status --short --branch
git diff --stat
git diff -- README.md PRIVACY.md CHANGELOG.md
git diff --cached
git ls-files --others --exclude-standard
git ls-files -ci --exclude-standard
git remote -v
```

`git diff` shows modifications to tracked files; it does not show the contents of new untracked files, so open the new guides, license and screenshots separately. `--cached` shows whatever you have staged. `git ls-files -ci --exclude-standard` should print nothing: it detects already-tracked files that current ignore rules would exclude. An ignore file does not remove content from older commits.

The existing remote remains `git@github.com:kaveenkumar/ChargeMeter.git`; this session did not contact GitHub to change repository settings or verify remote visibility. Local Git author metadata is `kaveen <2idli1vada@email.com>` and is separate from authentication.

Stage the files you approve, review the staged diff, then handle commit and push yourself. No automated publishing workflow or assumed branch protection was added. Review repository visibility and its description/topics in GitHub if you intend a public launch.

Suggested repository description:

> Local-first Android battery and charging monitor with session history, customizable charging display, widgets and CSV/JSON exports. No direct network access.

Suggested topics: `android`, `kotlin`, `jetpack-compose`, `battery-monitor`, `charging`, `privacy`, `widgets`.

## Source upload versus APK publication

Source publication is ready for your review independently of APK distribution. The optimized release APK is **unsigned and not installable**; do not publish it as a ready-to-install release. Before distributing an installable release, establish a private release key, preserve its recovery copy, check upgrade continuity and perform final device acceptance. Do not upload signing keys, phone databases, raw exports or the comparison XAPK.

If you deliberately distribute the current debug APK, label it a development build, explain its `.debug` application ID and signing-key compatibility, and attach it as a release asset rather than committing it to source. The [release notes](RELEASE-NOTES-0.15.2.md) and [APK fingerprints](VERIFICATION.md#apk-fingerprints) provide prepared text; publication, tagging and final app promotion remain your actions.
