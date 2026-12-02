# Trainer app

Android-first Kotlin Multiplatform / Compose application. The Android app combines main’s trainer home, finance, chat, notifications and profile with the **calendar and trainee views**. The desktop runner previews the shared calendar/trainee UI, plan builder and exercise library.

## Run

Requirements: JDK 17. Android builds additionally require Android SDK Platform 35 and Build Tools 35.0.0. Configure the SDK in Android Studio or an untracked `local.properties` (`sdk.dir=/absolute/path/to/sdk`). The Gradle wrapper is included.

```sh
./gradlew :desktopApp:run
./gradlew :androidApp:assembleDebug
```

To open scenario controls in a **separate developer window**, use:

```sh
./gradlew :desktopApp:runPreview
```

The ordinary app has no preview banner or developer controls.

The debug APK is written to `androidApp/build/outputs/apk/debug/androidApp-debug.apk`. Open the repository in Android Studio to run it on a device or emulator.

## Validate

```sh
./gradlew :shared:feature:guest:desktopTest :shared:desktopTest :shared:app:desktopTest :shared:feature:workout-logging:desktopTest :shared:feature:client:desktopTest :contract:jvmTest :shared:domain:jvmTest :shared:data:jvmTest :desktopApp:classes
./gradlew :androidApp:testDebugUnitTest :androidApp:assembleDebug :androidApp:lintDebug
```

Desktop tests render the shared Compose UI without requiring an unlocked desktop. Reports and screenshots are in `shared/build/reports/`. UI tests use Polish and cover a 390 × 844 viewport and a 320 × 720 viewport at 200% font scaling. UI resources also include English; the app follows the platform locale.

## Backend

`:server` is one Ktor process (PostgreSQL, Flyway, Exposed) that serves the client/guest API under `/v1/...` (plus `GET /health`) and the trainer API under `/api/v1/...`. See [server/README.md](server/README.md) and [trainer backend](docs/features/trainer-backend.md).

```sh
docker compose -f server/docker-compose.yml up -d     # PostgreSQL with the trainer_owner and trainer_app roles
./gradlew -Ptrainer.ui=false :server:run              # http://localhost:8080
```

Payments use the synthetic `fake` provider by default; `"-Ppayment.provider=stripe"` switches to Stripe test mode with the keys from `local.properties` ([Stripe payments](docs/features/stripe-payments.md)).

Reset the database with `docker compose -f server/docker-compose.yml down -v`. Tests: `./gradlew -Ptrainer.ui=false :server:test` (both suites; the trainer API tests use Testcontainers, so Docker must be running).

The app uses the demo data by default. With a running server, `-Ptrainer.backend=local` connects it (quoted, because PowerShell splits the argument at the dot):

```sh
./gradlew :desktopApp:run "-Ptrainer.backend=local"        # server at localhost:8080
./gradlew :androidApp:installDebug "-Ptrainer.backend=local"   # emulator reaches the computer at 10.0.2.2:8080
./gradlew :androidApp:installDebug "-Ptrainer.backend=local" "-Ptrainer.auth=firebase"   # real Firebase project
```

Any `http(s)://` URL works instead of `local`. Connected: sign-in (dev accounts), the public catalogue, every trainer view (calendar, requests, clients, policy, home, finance, profile, notifications, chat, plans, exercises, media) and every client view (sessions, booking/reschedule/cancel with quotes, wallet, today's workout, workout and measurement sync, chat, technique videos). Log in with `trener@example.com` (trainer), `klient@example.com` (client) or `trener-klient@example.com` (both roles), any password of at least 8 characters; they map to the server's `demo-trainer` and `demo-client` accounts.

**On a real phone** ([plan](docs/plans/real-device.md)): Android Studio is not needed, only JDK 17/21 and the Android SDK (`sdk.dir` in `local.properties`). Point the build at the deployed server instead of `local` (`10.0.2.2` exists only in the emulator), either with `-Ptrainer.backend=...` or `trainer.backend=...` in `local.properties`:

```sh
./gradlew :androidApp:assembleDebug "-Ptrainer.backend=http://<alb-dns-name>" "-Ptrainer.auth=firebase"
```

The APK is `androidApp/build/outputs/apk/debug/androidApp-debug.apk`. Copy it to the phone and open it (allow "install unknown apps"), or with USB debugging on: `adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk`. The debug build is signed with the building computer's debug key: Google sign-in works only if that key's SHA-1 (`./gradlew :androidApp:signingReport`) is added to the Firebase Android app, and an APK from another computer cannot update an installed one (uninstall first; local data is lost).

**Firebase sign-in** ([plan](docs/plans/firebase-auth.md)): `-Ptrainer.auth` selects `dev` (default, above), or `firebase` (the real project). Run the server with the matching `AUTH_MODE`. For `firebase`, put the project's settings in `local.properties` (not committed): `firebase.apiKey=<Web API key>`, `firebase.projectId=<Project ID>` (read by `:server:run`) and, for Google sign-in, `firebase.webClientId=<Web client ID>`. `trainer.auth` can live there too; the app build and `:server:run` both read it. Without an API key the build falls back to `dev`. Desktop supports `firebase` without Google sign-in and keeps the session in memory only.

## Guest views and demo accounts

Signed out, the app opens on **Zaloguj się / Załóż konto**. "Przeglądaj bez logowania" leads to the guest shell: Start, Trenerzy, Siłownie and Zaloguj się ([plan](docs/plans/guest-views.md), [handoff](docs/features/guest-views.md)). Signing in replaces the back stack with the role shell.

Sign-in is an in-memory demo until an identity provider is chosen. Reserved accounts (any password; registration needs at least 8 characters):

| E-mail | Opens |
|---|---|
| `trener@example.com` | The existing trainer shell with the demo trainer's data |
| `klient@example.com` | The client shell as Katarzyna Nowak (synthetic), the demo trainer's client |
| `trener-klient@example.com` | The client shell with both roles: the avatar menu offers "Przełącz na trenera" |

Registering a new e-mail signs in with the chosen starting role. Nothing is stored on a server and no password is kept. Tests pass a demo session to `App(initialSession = …)` to start directly in a role shell.

## Current scope

- Day/week calendar, date selection, session and reschedule requests.
- Session creation, trainer cancellation, completion and one-time availability blocks.
- Current trainees and archive, search, overdue-payment indicators, profile, private client information and trainer notes.
- Loading, empty, recoverable error, offline and permission-denied previews.
- Plan library/editor, exercise library and technique/demo-video attachment, using the existing local repositories.
- Shared theme, shell, components, resources, state and repository boundaries.
- Client workout logging, summary and progress (A1–A3), trainer session check-in (A4), technique-video review (A5) and the client chat (A6): see the [feature plan](docs/features/workout-logging-video.md#10-implementation-status-2026-11-04).
- Client shell, start, calendar with booking/reschedule requests and cancellation quotes, wallet (B0–B3), trainer request details with fee waiver (B4) and the versioned cancellation policy editor (B5): see the [feature plan](docs/features/client-shell-sessions-wallet.md#10-implementation-status-2026-11-05). One demo scheduling store serves the trainer and client views.

**All people and sessions are synthetic. Calendar/trainee changes are in memory and reset on restart; plans/exercises use the workout feature’s local SQLite store.** The app does not send invitations, book sessions, settle payments or store private notes on a server. Use `:desktopApp:runPreview` to switch sample states in a separate window. “Today” refers to the fixed fixture date, 28 October 2026.

See [implementation and integration notes](docs/trainer-ui.md), [project context](docs/context.md), and the [draft architecture](docs/initial-architecture.md).

The [design alignment report](docs/main-design-alignment.md) compares the current views with main, includes before/after previews, and provides a proposed palette/surface patch for main's existing screens.

The [shared design/integration decision](docs/design-standardization.md) records the common theme, navigation and build baseline. Android uses one `pl.trainerapp` launcher and one bottom bar; the calendar and trainee feature renders under that host.

PR merge order: merge calendar/trainee PR #1 before workout PR #2. Workout-plan contains the calendar integration so the combined Android app has one host; its diff against main shrinks when #1 is merged. Both branches preserve main’s existing home, finance, chat, notification and profile screens. The Android `TrainingApplication` still initializes the workout repository/SQLite driver; video FileProvider and network permissions are retained.

## Backend (trainer API)

The trainer API (`/api/v1/...`) is served by the same `:server` process as the client API; run and test it as described under Backend above. The app connects with `-Ptrainer.backend=local`. See [trainer backend](docs/features/trainer-backend.md).

## Modules

| Module | Contents | Targets |
|---|---|---|
| `:server` | Ktor + Exposed + Flyway backend: client/guest and trainer APIs, PostgreSQL schema, demo seed ([docs](docs/features/trainer-backend.md)). | JVM |
| `:shared` | Canonical trainer theme/navigation and calendar/trainee feature. | Android, desktop |
| `:contract` | DTOs and rules shared with the server: exercise and plan DTOs, enums, `PlanValidator`, `ExerciseValidator`, `SearchText`, `Money`, cancellation policy rules and `FeeCalculator`. | JVM (Android uses it too) |
| `:shared:domain` | Models, plan-draft reducers, set-input parsing, search, use cases, locale formats. | JVM |
| `:shared:data` | SQLDelight database (drafts, cached plan versions, own exercises), repositories, fake remotes. | JVM |
| `:shared:designsystem` | Workout component API; colours, Material theme, spacing, shapes and navigation delegate to `:shared`. | Android, desktop |
| `:shared:feature:workout-builder` | Plan library, plan editor, exercise library/picker, exercise detail, exercise form ([plan](docs/features/plan-creator.md)). | Android, desktop |
| `:shared:feature:guest` | Guest views: welcome, start, trainers, trainer profile, gyms, gym detail, log in / register, login-required sheet; demo catalogue and demo sign-in. | Android, desktop |
| `:shared:feature:client` | Client shell, start, calendar with requests and cancellation, wallet ([plan](docs/features/client-shell-sessions-wallet.md)). | Android, desktop |
| `:shared:feature:workout-logging` | Client live workout, workout summary, progress, rest-timer notification ([plan](docs/features/workout-logging-video.md)). | Android, desktop |
| `:shared:app` | App shell: theme, session-based start, trainer navigation, navigation host, Koin wiring, bundled exercise seed. | Android, desktop |
| `:androidApp` | The Android application. | Android |
| `:desktopApp` | A phone-sized desktop preview for development. Android remains the product target. | Desktop JVM |
| `tools/exercise-seed` | Builds the bundled exercise library from `free-exercise-db` and `curation.tsv`. | Python 3 |

The domain, data and contract modules have no Android or Compose dependencies, so they also build on a plain JVM (for example on a backend machine).


Pure Kotlin validation can still run without an Android SDK:

```sh
./gradlew -Ptrainer.ui=false :contract:jvmTest :shared:domain:jvmTest :shared:data:jvmTest
```

The calendar/trainee resources support Polish and English; the workout feature retains its existing Polish UI and hides untranslated dataset instructions. The exercise seed can be regenerated with `tools/exercise-seed/build_seed.py`; its `--images` option requires Pillow.

## Third-party content

- Exercise data and photos: [free-exercise-db](https://github.com/yuhonas/free-exercise-db), public domain (Unlicense). The bundled photos are resized copies. Polish names and aliases in `tools/exercise-seed/curation.tsv` are ours.
- Font: IBM Plex Sans, SIL Open Font License 1.1 (`shared/designsystem/FONT-LICENSE-IBM-Plex.txt`).
