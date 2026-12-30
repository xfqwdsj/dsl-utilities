# Development

The multiplatform library lives in `:dsl-utilities` and the JVM processor in `:dsl-utilities-ksp`.
Each module declares its toolchain and publication metadata. Dependency versions live in
`gradle/libs.versions.toml` and the publication version lives in `gradle.properties`.

## Verification

Run `./gradlew :verify` for formatting, JVM tests, generated documentation and release automation.
Run `./gradlew :verifyTargets --continue` for the Kotlin tests supported by the current host.
`verifyApple` and `verifyWindows` collect test runs from declared Apple and MinGW targets.
Target-family selection follows the Kotlin target declarations, including renamed targets.

CI assigns general tests to Ubuntu, Apple tests to macOS and MinGW tests to Windows. macOS and
Windows run only their platform-specific entry points. The Kotlin plugin determines which native
test binaries can execute on each host. Targets without a runnable test backend retain their
compilation and publication configuration.

The JVM tests in `:dsl-utilities` exercise the processor through KSP. Gradle runs these
tests from the module directory, where they read generated sources under `build/generated/ksp`.
Native test tasks may have no test sources.

## Build constraints

JS and Wasm use Kotlin-managed Node toolchains. Settings leaves `repositoriesMode` unset because
the web toolchain adds a Node distribution repository. Run `./gradlew :kotlinUpgradeYarnLock` and
review changes to `kotlin-js-store/yarn.lock` when web dependencies change.

Gradle and Kotlin compilation use separate daemon memory settings. The checked-in wrapper is
executable. The shared setup action configures Temurin and Gradle; setup-gradle owns wrapper
validation and caching. First-party GitHub and Gradle actions supply CI tools.

## Publication

Use `./gradlew :publishLocal` for local integration. Remote entry points require
`-PreleaseTag=<tag>`, a matching publication version and a clean checkout at that tag. Publication
tasks depend on the same checks even when invoked directly through either module. The release
preflight generates each publication's POM and Gradle Module Metadata, which builds the
artifacts required for that metadata before upload.

Prepare a release with the manual draft workflow, selecting a tag, target branch or commit and an
optional previous tag. It uses GitHub-generated release notes as the initial editable draft and
preserves edits when resuming it. A new tag is created through release publication. The owner edits
and publishes the draft; version changes and draft preparation are separate from publication.

The publish workflow checks the release version and immutable event commit, then requires successful
push Test CI for that exact commit. It observes pending CI without rerunning tests. Publication
runs on macOS to build Apple artifacts. GitHub Packages runs with Gradle `--continue` so independent
publications are attempted; any failure blocks Maven Central. Publication workflows finish existing
uploads, while Test CI cancels superseded runs for the same branch or pull request.

Secrets provide signing keys and publication credentials. Tokens default to read-only content;
release drafts receive content write access and artifact uploads receive package write access.

These contracts follow the official [Kotlin native host support](https://kotlinlang.org/docs/native-target-support.html),
[GitHub Releases API](https://docs.github.com/en/rest/releases/releases),
[Gradle setup action](https://github.com/gradle/actions/blob/main/docs/setup-gradle.md) and
[Kotlin daemon settings](https://kotlinlang.org/docs/gradle-compilation-and-caches.html#the-kotlin-daemon-and-how-to-use-it-with-gradle).

## Build and release tasks

This table is generated from root task declarations. Run `./gradlew :updateBuildDocs` after editing
them; `verify` checks the table and its position in this final level-two section.

<!-- build-contract:start -->
| Root task | Contract |
| --- | --- |
| `./gradlew :verify` | Checks formatting, JVM tests and release automation. |
| `./gradlew :verifyTargets` | Runs verification and Kotlin target tests supported by the host. |
| `./gradlew :verifyApple` | Runs Apple target tests. |
| `./gradlew :verifyWindows` | Runs MinGW target tests. |
| `./gradlew :verifyRelease` | Checks the release tag and clean checkout and generates Maven publication metadata. |
| `./gradlew :publishLocal` | Runs verification and publishes artifacts to Maven Local. |
| `./gradlew :publishCentral` | Verifies the release and publishes to Maven Central. |
| `./gradlew :publishPackages` | Verifies the release and publishes to GitHub Packages. |
<!-- build-contract:end -->
