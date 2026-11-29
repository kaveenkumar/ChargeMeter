# ChargeMeter technical vocabulary

A self-contained selection of the Mandala learning glossary used by the original application guide. Each entry keeps its original explanation. Explicit anchors preserve links in GitHub and documentation renderers.

<a id="aod"></a>

## AOD

<!-- aliases: AOD, always-on -->

Always-on display is a reduced display mode that remains visible when the watch is not actively being used. Its brightness, update frequency, and power constraints differ from the active screen. A desktop preview cannot establish actual battery use on the watch.

<a id="api"></a>

## API

<!-- aliases: API, APIs -->

An application programming interface is a defined way for software to ask another component to do something or return data. A browser UI and an automation script may use the same service API. Access rights matter: a read-only token should retrieve information without permitting edits.

<a id="apk"></a>

## APK

<!-- aliases: APK -->

An Android application package installed on a device. A signed candidate APK is a built artifact, not proof that phone usability checks passed. Keep candidate distribution separate from the published release until the agreed verification is complete.

<a id="artifact"></a>

## Artifact

<!-- aliases: artifact, artifacts -->

A file produced by a build or verification step, such as an APK, firmware image, test report, or temporary recovery copy. Some artifacts are reproducible; others contain sensitive data. Their retention and backup policy depends on what they contain.

<a id="atomic-replacement"></a>

## Atomic replacement

<!-- aliases: atomic, atomically -->

An operation whose visible result switches as one unit, such as replacing a filesystem link with a single rename. Readers see the old or new pointer instead of an intentionally empty intermediate path. Atomic publication does not make multiple separate browser requests one indivisible transaction.

<a id="cache"></a>

## Cache

<!-- aliases: cache, cached, caching -->

A saved copy or computed result used to avoid repeating work. A cache can be stale and often can be regenerated. Do not assume a directory is safely disposable merely because its name contains cache; use the project's documented storage boundary.

<a id="calibration"></a>

## Calibration

<!-- aliases: calibration, calibrated -->

Relating a sensor's raw electrical measurement to a useful scale using known reference points. Upavana's dry/water probe calibration makes readings comparable, but does not establish one universal watering threshold for all plants and soils.

<a id="checksum"></a>

## Checksum

<!-- aliases: checksum, checksums, SHA256, SHA-256, hash -->

A value calculated from data to help detect changes or identify content. A cryptographic hash such as SHA-256 is useful for comparing recovered files with expected originals. Matching an untrusted hash does not establish authenticity; password hashes and firmware checksums have different security roles.

<a id="commit"></a>

## Commit

<!-- aliases: commit, commits -->

In Git, a recorded set of file changes with an author and message. Staging selects the content to include; committing records it locally; pushing transfers commits to a remote. In database discussions, commit instead means finalizing a transaction. Neither meaning implies a cloud backup of all project data.

<a id="coroutine"></a>

## Coroutine

<!-- aliases: coroutine, coroutines -->

A task that can suspend while waiting and resume later. Kotlin coroutines have scopes and cancellation so obsolete work can stop. Blocking network APIs may still take time to unwind; catch-and-ignore of cancellation can let obsolete results or work continue unexpectedly.

<a id="cpu"></a>

## CPU

<!-- aliases: CPU, processor -->

The central processor executes instructions. A high CPU measurement means work is being done, not automatically that something is broken. Container CPU limits constrain available processing capacity; they are not guarantees of response speed.

<a id="database"></a>

## Database

<!-- aliases: database, databases, DB -->

A system for organizing persistent records and querying or updating them. A database often stores relationships and references as well as visible content. Recovering only source code does not recover those records, and attached files may live separately.

<a id="deterministic"></a>

## Deterministic

<!-- aliases: deterministic -->

Producing the same result from the same inputs under the specified rules. A deterministic status row is computed by code rather than freely narrated by a language model. It can still be wrong if its inputs or rules are wrong.

<a id="docker-compose"></a>

## Docker Compose

<!-- aliases: Docker Compose, Compose -->

Compose reads a compose.yaml file that describes an application's services, images, ports, storage, and settings. It then creates or updates the corresponding containers. Run its commands in the intended component directory or pass the file path explicitly; otherwise you may inspect or change a different deployment.

<a id="encryption"></a>

## Encryption

<!-- aliases: encryption, encrypted -->

Transforming readable data into a form that needs a secret key to recover. Encryption at rest protects stored data; encryption in transit protects a connection. If the server holds the decryption key, it can read that data. Losing the matching key can make recovery impossible even with intact files.

<a id="endpoint"></a>

## Endpoint

<!-- aliases: endpoint, endpoints -->

An endpoint is a specific address through which a service exposes a function, such as a health check, login, or API resource. Different endpoints on the same service can have different access rules. A successful health endpoint proves only what that check tests.

<a id="entity"></a>

## Entity

<!-- aliases: entity, entities -->

In Home Assistant, a named representation of a sensor, switch, or other value/control. A displayed sensor value can remain unchanged while the device is sleeping. Freshness and availability need their own interpretation rather than assuming every unchanged number is stale.

<a id="git"></a>

## Git

<!-- aliases: Git -->

A version-control tool recording selected file changes as commits. It is useful for source and documentation history. Uncommitted changes are not in commit history, and ignored application state usually is not in Git at all. Backups must cover what Git does not.

<a id="github"></a>

## GitHub

<!-- aliases: GitHub -->

A hosting service for Git repositories and related collaboration tools. A private repository restricts ordinary access but should still exclude credentials. Local commits reach GitHub only when pushed; creating a local repository does not automatically create a remote one.

<a id="gradle"></a>

## Gradle

<!-- aliases: Gradle, Gradle wrapper -->

A build automation tool used by Android projects to coordinate compilation, dependencies, tests and application packaging. A project's `gradlew` script is its Gradle wrapper: it selects the project's declared Gradle version and may download that version when first run. Build commands write generated output and can download libraries; they do not install an app on a phone unless an installation task is explicitly requested. Source, build configuration and private release signing keys should be preserved separately from regenerable build output and caches.

<a id="idempotent"></a>

## Idempotent

<!-- aliases: idempotent, idempotency -->

An operation designed so repeating the same request does not create additional unintended effects. It matters when a network timeout leaves a client unsure whether a write succeeded. Merely retrying a command does not make that command idempotent.

<a id="json"></a>

## JSON

<!-- aliases: JSON -->

JavaScript Object Notation is a text format for structured data: objects with named fields, lists, numbers, strings, and other basic values. APIs and configuration files often use it. A valid JSON document can still contain incorrect application data; syntax validation and behavior validation are different checks.

<a id="kanban"></a>

## Kanban

<!-- aliases: kanban, bucket, buckets -->

Kanban presents work as cards in columns representing states. Vikunja calls those columns buckets in its API. Moving a card changes its workflow location; marking work done should reflect actual completion and verification, not merely a move performed for testing.

<a id="keystore"></a>

## Keystore

<!-- aliases: keystore, signing key -->

A protected store of cryptographic material used to sign application releases. Android uses signing identity when deciding whether an update belongs to an installed application. Losing the signing key can prevent a straightforward update path, so preserve it separately from reproducible build output.

<a id="log"></a>

## Log

<!-- aliases: logs, log file -->

A record of events or diagnostic messages emitted by software. Logs help explain failures but can include private details or credentials, so inspect and share them selectively. Retaining unlimited logs can consume disk even when the application is otherwise healthy.

<a id="metadata"></a>

## Metadata

<!-- aliases: metadata -->

Information describing other content, such as a file's title, author, date, dimensions, or location. Metadata can be useful and sensitive even when the actual file content is not shared. A policy allowing filenames does not automatically authorize indexing document text.

<a id="metric"></a>

## Metric

<!-- aliases: metrics, metric -->

A numerical observation such as request count, temperature, or free memory, typically with timestamps and labels. A blank graph may mean missing measurements rather than a true value of zero. Check both collection health and freshness.

<a id="migration"></a>

## Migration

<!-- aliases: migration, migrations, schema -->

A schema describes a database's structure: tables, fields, and relationships. A migration changes that structure or data for a new application version. Old application software may not understand the new state, so rollback usually needs a matching pre-upgrade recovery set.

<a id="mutex-and-lock"></a>

## Mutex and lock

<!-- aliases: flock, mutex, lock -->

A coordination mechanism preventing conflicting work from running together. A filesystem lock can stop overlapping backup jobs or builds from writing the same output simultaneously. It does not itself validate the correctness of the data being written.

<a id="permissions"></a>

## Permissions

<!-- aliases: permissions, mode 600, mode 0600, mode 0700 -->

Rules controlling who can read, write, or execute/search files and directories. Mode 0600 permits the owner to read and write a file; 0700 additionally permits directory traversal for its owner. Shared readers, such as a monitoring process, may need carefully chosen group access.

<a id="port"></a>

## Port

<!-- aliases: port, ports -->

A number identifying a network service at an address, such as 443 for ordinary HTTPS. A published Docker port maps a host address and port to a container port. Binding it to loopback differs from binding it on every interface.

<a id="registry"></a>

## Registry

<!-- aliases: registry -->

A registry stores downloadable container images or software packages. Docker Hub and ghcr.io are image registries used by Mandala projects. Registry access is a dependency when pulling an image; an existing local image can still be available when the registry is unreachable.

<a id="regression-test"></a>

## Regression test

<!-- aliases: regression, regression test -->

A test protecting against the return of a previously identified bug. For example, Yukti's failed-build test checks that incomplete output cannot replace the working site. Passing it establishes that behavior, not that every possible input and deployment situation has been tested.

<a id="repository"></a>

## Repository

<!-- aliases: repository, repositories, repo -->

A collection managed by a tool. A Git repository holds source history; a restic repository holds backup snapshots and encrypted data. They are different formats and purposes. A private GitHub repository is not a substitute for application database and credential backups.

<a id="rest"></a>

## REST

<!-- aliases: REST, REST API -->

REST is an architectural style often used for web APIs. In these guides it usually means structured requests to HTTP paths, such as reading tasks or creating a record. The HTTP method and authorization determine the operation; a reachable endpoint does not imply permission to change its data.

<a id="retained-message"></a>

## Retained message

<!-- aliases: retained message, retained messages, retained -->

In MQTT, a retained publication lets the broker send the latest retained value to future subscribers. Useful for sensor state, it can be dangerous for one-shot commands: a reconnecting client could receive an old command again. Follow Upavana's distinction between state and INSTALL commands.

<a id="retention"></a>

## Retention

<!-- aliases: retention -->

The policy deciding how long or how many historical recovery points or records to keep. Backup retention and an application's own message retention are separate decisions. Keeping a new backup does not inherently authorize deleting older snapshots.

<a id="rollback"></a>

## Rollback

<!-- aliases: rollback -->

Returning to a previously working state after a failed change. A complete rollback may require the old software, compatible database, configuration, and keys together. A same-disk rollback copy helps with an update mistake but does not protect against loss of that disk.

<a id="sdk"></a>

## SDK

<!-- aliases: SDK, toolchain -->

A software development kit provides tools and interfaces for building software for a platform. A toolchain is the set of tools used to turn source into a runnable artifact. Garmin's SDK still needs matching device support; merely downloading the compiler does not complete device validation.

<a id="session"></a>

## Session

<!-- aliases: session, sessions -->

A continuing application login or interaction, often represented by a browser cookie and server-side state. A session secret can sign or protect those values. Restarting with a different secret can invalidate logins without changing the underlying tasks or notes.

<a id="sideloading"></a>

## Sideloading

<!-- aliases: sideload, sideloading -->

Installing an application directly from a local development file rather than through its normal public app store. Garmin supports copying a compiled PRG to a watch's GARMIN/APPS folder for testing. This bypasses Store delivery and may also bypass conveniences such as phone-app settings; it does not remove device compatibility or signing requirements.


<a id="snapshot"></a>

## Snapshot

<!-- aliases: snapshot, snapshots -->

A snapshot is a saved recovery point for a specified set of data. A restic snapshot references stored file contents and records which paths were included. It is not necessarily a simultaneous freeze of all running applications, and excluded files remain excluded. Choose an explicit verified full snapshot ID for recovery; a partial one-off backup can otherwise be mistaken for the newest full backup.

<a id="sqlite"></a>

## SQLite

<!-- aliases: SQLite -->

An embedded database engine used inside many Mandala applications. It commonly stores data in one main file plus possible journal files. Use a supported online backup mechanism or the application's recovery procedure for a live database; copying the main file alone can omit recent changes.

<a id="time-series"></a>

## Time series

<!-- aliases: time-series, time series -->

Measurements ordered over time, such as CPU usage sampled every few seconds. Labels distinguish different devices or services. Retention and sampling determine how much history and detail remain available; weekly summaries are not identical to the original raw samples.

<a id="timezone"></a>

## Timezone

<!-- aliases: timezone, timezones -->

Rules converting an instant into local calendar date and clock time, including applicable daylight-saving transitions. A named zone such as Europe/Berlin contains those rules; a bare LocalDateTime does not identify an instant by itself. Different cities can have different local dates at the same moment.

<a id="utc"></a>

## UTC

<!-- aliases: UTC, Europe/Berlin -->

UTC is a time reference that does not change for daylight saving. Europe/Berlin is the timezone identifier used for Munich, including seasonal clock changes. A fixed Munich schedule therefore corresponds to different UTC hours in summer and winter.

<a id="viewmodel"></a>

## ViewModel

<!-- aliases: ViewModel -->

An Android component holding screen-related data across ordinary configuration changes. Its lifetime can exceed the time the screen is visible. A timer launched in its scope therefore needs an explicit subscription or lifecycle rule if it should pause when the app is backgrounded.

