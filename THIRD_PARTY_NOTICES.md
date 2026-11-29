# Third-party software notices

The [MIT License](LICENSE) applies to ChargeMeter's original project files. It does not relicense dependencies or upstream assets. The application uses the following existing open-source components rather than implementing its own Android framework, database or UI toolkit.

| Component | Role | Upstream license/source |
| --- | --- | --- |
| AndroidX / Jetpack Compose / Material components | UI, lifecycle, navigation, Room database, settings, maintenance and widgets | [AndroidX Apache 2.0 license](https://android.googlesource.com/platform/frameworks/support/+/androidx-main/LICENSE.txt) |
| Kotlin and kotlinx libraries | Language runtime, coroutines and serialization | [Kotlin license](https://github.com/JetBrains/kotlin/blob/master/license/LICENSE.txt), [coroutines](https://github.com/Kotlin/kotlinx.coroutines/blob/master/LICENSE.txt), [serialization](https://github.com/Kotlin/kotlinx.serialization/blob/master/LICENSE.txt) |
| Dagger / Hilt | Dependency injection | [Apache 2.0](https://github.com/google/dagger/blob/master/LICENSE.txt) |
| Okio | Transitive I/O support | [Apache 2.0](https://github.com/square/okio/blob/master/LICENSE.txt) |
| javax.inject / Jakarta Inject | Injection annotations/interfaces | [javax.inject](https://github.com/javax-inject/javax-inject), [Jakarta Inject](https://github.com/jakartaee/inject) |
| Guava listenablefuture, JSR-305, JetBrains annotations, JSpecify | Transitive compatibility and annotations | Exact artifact coordinates are in the inventory below; retain their upstream notices when redistributing |
| JUnit, Truth, AndroidX Test / Espresso and test libraries | Tests; not a claim that these ship as app runtime code | [JUnit](https://github.com/junit-team/junit4/blob/main/LICENSE-junit.txt), [Truth](https://github.com/google/truth/blob/master/LICENSE), AndroidX license above |
| Gradle wrapper and Android/Kotlin build plugins | Build tooling | [Gradle Apache 2.0 license](https://github.com/gradle/gradle/blob/master/LICENSE), respective upstream projects |

## Resolved runtime inventory

[`docs/runtime-dependencies.json`](docs/runtime-dependencies.json) records all **118 artifacts** resolved from `releaseRuntimeClasspath` on 27 November 2026, using the existing offline cache and unchanged dependency versions. It contains coordinates, POM license declarations and upstream URLs where available. Some artifacts lack cached POM/license metadata; an empty license list means metadata was unavailable, not that the artifact is unlicensed or unrestricted. The configuration can contain tooling/lint artifacts, and optimization can remove code, so it is not an assertion that every entry survives in the final APK.

[`docs/licenses/index.json`](docs/licenses/index.json) maps four distinct license/notice texts extracted verbatim from those cached JAR/AAR artifacts to their source coordinates and archive paths. Those texts include AndroidX's Apache 2.0 text, the protobuf redistribution conditions embedded in DataStore's external-protobuf component, and Jakarta Inject's license and notice. A readable [Apache 2.0 copy](docs/licenses/Apache-2.0.txt) is included verbatim from Jakarta Inject’s embedded license resource. These preserved notices are evidence from this build, not a blanket license audit of every transitive dependency or future release.

Dependency versions declared in the catalog are not always the same as every resolved transitive version; use the inventory for this exact configuration. Regenerate/review notices if dependencies change, and retain upstream copyright and NOTICE information when distributing binaries. `app/build.gradle.kts` excludes some generic META-INF license resources during packaging, so an APK alone should not be treated as the complete attribution record.

No fonts or external image packs are bundled in this app's resource tree. The screenshot gallery consists of real captures of ChargeMeter. The unrelated downloaded `ampereflow-2-1-0.xapk` is not project source, is ignored by Git and is not covered by ChargeMeter's MIT license.
