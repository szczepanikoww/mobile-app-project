# Project instructions for AI coding agents

These instructions apply to the entire repository. The team develops different screens in parallel; every screen must feel like part of the same application. Reuse the shared design system and interaction patterns before introducing new ones.

## 1. Read before making changes

1. Read this file, especially [§10 How the app is put together](#10-how-the-app-is-put-together), and [docs/context.md](docs/context.md).
2. Read the relevant sections of [docs/initial-architecture.md](docs/initial-architecture.md) and the feature plan of the area you touch ([docs/plans/](docs/plans/), [docs/features/](docs/features/)). The trainer side follows [docs/plans/trainer-redesign.md](docs/plans/trainer-redesign.md).
3. Inspect the current project structure, shared theme, reusable components, navigation, and a neighboring screen before implementing a view.
4. Follow the current task's scope. The full product vision is not a requirement to build every feature on every screen.

Project references:

- [Original product requirements](https://docs.google.com/document/d/1XUDMV4pDoRUby3vLS8j193C49wSvSukPWTFc7P4oNYQ/edit?tab=t.0).
- [Stitch UI reference](https://stitch.google.com/projects/10185753988111686080).
- [Trainer home reference](https://stitch.google.com/preview/10185753988111686080?node-id=9acd328f840f4cadb3c924fe2a4600da).
- [Client home reference](https://stitch.google.com/preview/10185753988111686080?node-id=dc7266cd82054bb29fee2f24aa0c5029).

**Repository status (2026-11-30):** a working Kotlin Multiplatform app (Android and a desktop runner), a Ktor server with PostgreSQL, shared DTOs and tests. §10 describes how the pieces fit and how to run them; [README.md](README.md) has the full command list. Inspect the repository again on each task: teammates work in parallel and the code changes.

**Decision status:** `initial-architecture.md` is a draft, including proposals, alternatives, open questions G1–G15, and placeholder targets. Use it as the proposed technical direction, not evidence that every choice has been agreed. Follow explicit task requirements and later recorded team decisions; report material conflicts. Do not silently decide unresolved product policies while implementing a view.

## 2. Product context and scope

An Android-first personal-training application for trainers, clients (trainees), and guests, with iOS planned later. A user may eventually hold both trainer and client roles; screens must use the active role and relationship context rather than assuming one global role.

| Audience | Main responsibilities |
| --- | --- |
| Trainer | Calendar and availability; session requests, rescheduling, cancellation and attendance; own clients and coaching notes; exercise library, plans and templates; planned versus completed workouts; progress; one-to-one chat and technique videos; finance. |
| Client | Upcoming sessions and requests; today's plan and workout logging; previous results and rest timer; history, records and measurements; chat and technique videos; payments, invoices, profile, health questionnaire and consents. |
| Guest | Browse public trainers, gyms and prices. Authentication is required for booking requests, workout logging, private messaging and account management. |

Technique video is a core workflow, not an optional decorative extra. Workout logging is inspired by Hevy's practical set-entry workflow; it does not establish our visual identity.

The architecture proposes an initial end-to-end slice: browse a trainer → sign up/connect → request/confirm a session → assign a plan → log sets offline → upload technique video → trainer check-in → cancellation fee/cash settlement. Implement only the part assigned in the task, preserving its integration points.

Health integrations (Garmin/Health Connect and Apple Health) and iOS are later work. Other features may also be deferred by the team's current scope. Do not add nutrition plans, ratings, verification systems, promotional sections, estimated calories, or other features merely because a Stitch mockup contains them. Placeholder brand names such as “Kinetic Apex” and “Kinetic Horizon” are not a finalized product name.

## 3. Design principles

**The target is a minimal, calm, practical fitness app. Users should immediately understand what matters and what they can do next.**

- Stitch establishes the visual direction, not a screen-by-screen implementation specification. Keep its light surfaces, calm teal accents (changed from the reference orange), strong hierarchy, and rounded components; simplify its content, oversized imagery, repeated controls and decorative effects.
- Give each screen one clear purpose and one dominant next action where appropriate. Repeated row actions are allowed; competing full-width primary actions are not the default.
- Show essential information first. Put advanced fields and secondary actions in detail views, expandable sections, menus or sheets.
- Use whitespace, typography and grouping before adding containers, borders or shadows. Do not wrap every row in a separate card or nest cards unnecessarily.
- Home screens prioritize the next session, today's workout, or items requiring attention. Additional metrics and discovery content belong only where the task calls for them.
- Trainer, client and guest views share one visual language. Role differences change content and permissions, not the theme.
- Do not introduce a screen-specific palette, font, icon family, corner-radius system, navigation bar, or custom button style.

## 4. Shared visual baseline

The values below are a repository baseline derived from the linked Stitch references, with mobile sizing and accessibility rules added for implementation. They are not an existing code API or a pixel-perfect translation of all mockups. Once implemented, consume them through one shared theme; record agreed changes here and update shared components together.

### Colors

| Semantic role | Light baseline | Usage |
| --- | --- | --- |
| Background | `#F8F9FA` | Main screen background. |
| Surface | `#FFFFFF` | Cards, sheets and elevated content. |
| Subtle surface | `#F8FAFC` | Secondary grouping and neutral controls. |
| Main text | `#0F172A` | Titles and primary content. |
| Secondary text | `#565E74` | Supporting information. |
| Outline | `#E2E8F0` | Subtle separators and boundaries. |
| Brand accent | `#14B8A6` | Highlights, selected accents and accent containers. |
| Strong brand | `#0F766E` | Readable brand text and filled primary controls. |
| Soft accent / text | `#CCFBF1` / `#134E4A` | Tinted brand surfaces with dark text. |
| Success / container | `#15803D` / `#DCFCE7` | Confirmed, completed or successfully saved states. |
| Warning | `#D97706` | Attention indicators; check contrast for text. |
| Error accent | `#EF4444` | Error indicators; not an automatic text/background pair. |
| Error container / text | `#FFDAD6` / `#93000A` | Readable error messages and destructive context. |

- Use semantic theme roles rather than hard-coded hex values inside feature screens. Centralize any additional foreground/container pairs.
- The bright brand accent with small white text does not provide sufficient contrast. Use white on the strong brand color, or dark text on a suitable tinted container, verified for contrast.
- Status must have a label or icon as well as color. Keep brand emphasis distinct from warning and error semantics.
- Start with the light reference. If the app supports dark mode, use the shared dark theme consistently; do not invent it separately for a feature.

### Typography, spacing and shape

- Reference typeface: **IBM Plex Sans**, with regular, semibold and bold weights. Use the shared font resource and support Polish characters. Until it is bundled, use one shared system-sans fallback; do not download fonts at screen runtime or choose a different family per view.
- Define named typography styles centrally. Baseline font size/line height in `sp`: screen title `26/32`, section title `20/26`, item title `17/22`, body `16/24`, compact body `14/20`, supporting label `12/16`. Use semibold/bold for hierarchy and regular for body copy.
- Reserve larger headlines for onboarding or a truly prominent value. Do not copy the reference's tiny uppercase labels for essential instructions or form values.
- Use `dp` for layout and `sp` for text. Shared spacing scale: **4, 8, 12, 16, 20, 24, 32 dp**. Default screen gutter: **20 dp**; card padding: **16 dp**; section gap: **24 dp**; related-item gap: **8–12 dp**.
- Baseline radii: **16 dp** for cards and inputs; **24–32 dp** for larger sheets or feature cards; pill shapes for chips and rounded buttons. Expose these through shared shape tokens, not local constants.
- Prefer flat surfaces and subtle borders or low elevation. Avoid heavy shadows, glow effects, glass effects and ornamental gradients.
- Recorded decision (2026-11-26, trainer redesign, [docs/plans/trainer-redesign.md](docs/plans/trainer-redesign.md)): one **hero card** per screen may use the strong-brand fill with two soft decorative circles (`HeroCard`); routine cards are white and borderless with a 20–24 dp radius on the light background; widgets lead with a coloured icon tile (`IconTile`); people are shown with their profile photo (`Portrait`). The active bottom-navigation tab sits on a soft-accent pill (shared with the client shell).
- Use one Material-style icon set, generally outlined, at a consistent size (usually **24 dp**) with at least **48 × 48 dp** interactive targets. Use actual vector icons, not icon-font ligature strings or emoji as interface controls.
- Use photos and video thumbnails only when they convey identity or exercise content. Keep aspect ratios and placeholders consistent; avoid large stock-photo sections on routine task screens.

## 5. Shared components and navigation

Before building a feature, reuse or extend the shared equivalent of:

- App scaffold, top app bar, role-aware navigation and content insets.
- Primary, secondary, text, icon and destructive buttons.
- Text inputs, numeric inputs, search, selectors and validation messages.
- Cards/list rows, session summaries, avatars and status chips.
- Dialogs, bottom sheets, snackbars and inline feedback.
- Loading, empty, error, offline and synchronization states.
- Workout set rows, media thumbnails and upload progress where relevant.

These are component responsibilities, not prescribed class names or an instruction to build an unused component library. Follow established naming and placement once code exists. Introduce a missing shared primitive when the current feature needs it, with a small reusable API.

- The application shell owns global navigation and top-level destinations. Feature screens must not render their own competing bottom navigation or recreate the entire shell.
- Top-level navigation is role-aware and stable. Recorded decision (2026-11-26): the trainer has exactly four tabs, **Start, Kalendarz, Podopieczni, Plany** (no Finance tab; the plus adds a session, blocks time or invites a trainee; chat and profile are in the top bar). The client tabs follow the client shell. Follow the implemented navigation contract (§10) and recorded team decisions.
- Detail screens use the shared back-navigation pattern. Render titles, avatars and actions once; do not copy the mockups' duplicated headers or notification controls.
- Use sheets/dialogs for short contextual decisions, and full screens for longer editing tasks. Preserve input when validation or a request fails.
- Keep actions reachable above the keyboard and system bars. Scroll content clear of fixed buttons and bottom navigation. Do not reproduce the browser preview's phone frame or fixed viewport height.

## 6. Interaction, content and accessibility

- Each data screen needs appropriate loading, populated, empty and recoverable error states. Add offline, submitting, pending, permission-denied and conflict states where the workflow requires them.
- Empty states give a short explanation and an applicable next action. Errors explain what failed and offer retry where safe. Avoid raw exception messages.
- Prevent duplicate submissions while an action is running. Keep the distinction between local save, queued sync, request sent and server confirmation visible.
- Explain destructive or fee-bearing actions before confirmation. Show the session, consequence, quoted amount and currency; label the confirmation specifically, such as “Cancel session (60 zł)”.
- Keep user-facing copy concise and consistent. English code and documentation do not imply English-only UI. Reuse the app's selected locale and extract user-facing text into localization resources; the product targets Polish and English.
- Format dates, times, numbers, currencies and units using shared locale-aware formatters. Store instants in UTC with the relevant IANA time zone; display times in context. Do not hard-code mockup dates or rely on the device's time for policy decisions.
- Use clear domain terms consistently: a booked coaching **session**, an exercise **workout log**, a **plan**, a **booking request**, and a **reschedule request** are different concepts.
- Support font scaling, small screens, long names and Polish text without clipping essential information. Inputs need persistent labels, appropriate keyboards and inline validation.
- Provide screen-reader semantics, meaningful descriptions for icon-only actions, sensible focus order and visible focus. Decorative imagery should not be announced as actionable content.
- Target contrast of at least **4.5:1** for normal text and **3:1** for large text and essential control graphics. Never rely on color alone or reduce font size just to make a layout fit.
- Keep motion subtle and respect reduced-motion preferences where available. Prioritize fast set entry and reliable feedback during workouts.

## 7. Domain rules the UI must preserve

The following are implementation guardrails from the requirements and proposed architecture. Check the relevant architecture section and current contracts when implementing a workflow; unresolved policy details remain team decisions.

- **Scheduling:** a client's request is not a confirmed booking. During reschedule negotiation, the original session stays confirmed until acceptance succeeds. Show requested, confirmed, rejected, cancelled and completed states accurately; the server resolves availability conflicts.
- **Cancellation:** policies belong to trainers and are versioned. Show a fresh server quote before fee-bearing actions; do not hard-code a universal 24-hour rule. Trainer cancellation does not charge the client. The trainer may waive fees according to the supported workflow.
- **Payments:** money uses integer minor units plus a currency code. Charges, money received, outstanding debt and payouts are different values. A client-side success callback does not prove settlement; show pending until authoritative confirmation. Use test mode during the university phase.
- **Client list:** recorded decision (2026-11-26, enforced 2026-11-30: the booking sheet has no cash option and the server refuses a client cash booking): every session is paid by card when it is booked, so the trainer's client list shows no payment flag; the weekly sum of payments is a widget on the trainer's Start. Detailed financial amounts still belong in an authorized finance flow, not the general client list. Archiving a client is the trainer's own, reversible list state; it does not end the relationship.
- **Plans:** assigned plan versions and completed workout logs are separate. Editing a template must not rewrite historical assignments or actual results. Independent workouts need not have a booked session.
- **Workout logging:** persist every set locally and survive process death. Cached plans, history and logging support offline work. Show pending/failed/conflicting synchronization; retry must not duplicate sets. The rest timer is based on a stored end time.
- **Server-dependent actions:** bookings, payments and fee-bearing changes need server confirmation. An offline attempt is unsent/pending, never silently successful.
- **Chat and media:** show delivery/upload progress and recoverable failures. Media can be uploading, processing, ready or failed; never present an unfinished upload as playable. Technique-video capture, attachment and review must remain accessible in the relevant flows.
- **Privacy:** guest browsing exposes only public profiles. Private records require role and trainer–client relationship checks on the server. Health questionnaires, injuries, measurements, coaching notes, chat and technique videos are private; never place them in logs, analytics, push text, public fixtures or calendar-feed descriptions.
- Use synthetic examples in previews and tests. UI hiding is not authorization. Do not implement a new policy for package expiry, rollover, subscription renewal or relationship access just to fill a mockup.

## 8. Technical direction

The draft proposes Kotlin Multiplatform (`shared`, `androidApp`, later `iosApp`) and Compose with APIs compatible with future shared UI. Presentation follows MVVM/unidirectional data flow: `ViewModel` + `StateFlow`, immutable UI state and explicit events.

- Screens render state and emit actions. Put business decisions in use cases/domain rules, and persistence/network work behind repositories. Do not call databases, payment SDKs or backend endpoints directly from composables.
- Separate a navigation/DI-aware route from reusable screen content where useful. Keep screen content previewable with state and callbacks rather than requiring live services.
- Keep Android-only APIs behind platform boundaries; do not introduce Android-only dependencies into `commonMain`.
- Draft choices include Koin, Ktor, kotlinx.serialization, kotlinx-datetime, SQLDelight (Room remains an alternative), a Ktor modular backend and PostgreSQL, and shared DTOs/rules in `:contract`. Inspect actual build files and team decisions before adding any dependency; do not pin versions copied from the draft.
- Reuse domain models, DTOs, repositories and shared state machines. Avoid independent copies of booking status enums, fee calculations or money/date formatting inside different views.
- Use deterministic fixtures for previews or an explicit demo data source. Keep fixtures separate from production repositories and do not imply an unconnected screen has live integration.

## 9. Team workflow and completion checks

1. Identify the assigned view, active role, entry/exit routes, required states, shared components and data contracts before editing.
2. Reuse the closest implemented screen and central tokens. If shared foundations are absent and needed, establish the minimal shared theme/scaffold first instead of a feature-local substitute.
3. Keep changes within the feature and necessary integration points. Preserve teammates' uncommitted work and avoid unrelated formatting, dependency updates or restructuring.
4. Changes to shared theme tokens, component APIs, navigation or domain contracts affect other views: make them explicit in the change summary, keep compatibility where practical, and update affected callers. Significant product/design changes should be recorded as team decisions rather than introduced silently in one feature.
5. Validate the view against another screen for color, typography, padding, shapes, action hierarchy, navigation and state feedback. Check small-screen layout, larger font settings, keyboard/insets and long localized text when runnable tooling is available.
6. Run the build/lint/tests actually configured in the repository and relevant to the change (§10, "Build, run and test"). Cover meaningful behavior such as state transitions, validation, offline persistence or duplicate submission; do not add tests that merely restate layout constants. Report failures as they are: never claim a check you did not run.
7. In the handoff, state the implemented role/view, shared changes, routes/contracts used, validation performed, and any remaining integration gaps. Include a screenshot or preview when the UI can be rendered. Clearly distinguish verified behavior from assumptions.

## 10. How the app is put together

A map for anyone building or connecting a component. It describes the code as of 2026-11-30; check the files named here before relying on a detail.

### Modules

| Module | What lives there |
| --- | --- |
| `:contract` | DTOs and enums shared by app and server (`com.trainingapp.contract.*`). Trainer API types are in `contract/api/TrainerApi.kt`. Add fields with defaults so older clients and servers keep working. |
| `:shared:domain`, `:shared:data` | Platform-free domain (plans, workouts, exercises) and data plumbing (`ApiClient`, auth config, token providers). |
| `:shared` | The trainer views (`pl.trainer.*`: `domain`, `data`, `presentation`, `ui`) and the trainer shell plus shared features (`pl.trainerapp.*`: `shell`, `feature/chat`, `feature/trainerprofile`, `feature/trainerfinance`, `core`). Also the trainer visual primitives in `pl/trainer/ui/Visuals.kt`. |
| `:shared:designsystem` | Theme and components used by the client, guest and workout modules. It depends on `:shared`, so `:shared` cannot use it; the trainer side has equivalent primitives in `Visuals.kt` and `Components.kt`. |
| `:shared:feature:{guest,client,workout-builder,workout-logging}` | Sign-in and guest browsing; the client shell; the plan editor and exercise library; workout logging. |
| `:shared:app` | Glue: `App.kt` (navigation graph and role shells), `AppModule.kt` (Koin bindings, remote vs demo), `TrainerShell.kt` (builds the trainer integrations), `TrainerPlans.kt` (Plany tab and plan sections). Cross-module wiring belongs here, not inside a feature. |
| `:androidApp`, `desktopApp` | Platform entry points. `MainActivity` also handles `trainingapp://join/CODE` invite links. |
| `:server` | One Ktor process: client/guest API under `/v1/...`, trainer API under `/api/v1/trainer/...`; Exposed + Flyway on PostgreSQL. |

### Trainer side: from tab to server

- **Shell** (`pl/trainerapp/shell/AppShell.kt`): the four tabs, the plus and the full-screen views above the tabs (chats, one chat, profile, technique video). Start, Kalendarz and Podopieczni are the trainer feature; Plany is the app's `TrainerPlansTab`.
- **Trainer feature** (`pl/trainer/ui/TrainerApp.kt`): one `TrainerViewModel` (`presentation/TrainerViewModel.kt`) with an immutable `TrainerUiState` and a `Route` back stack (`SessionDetail`, `ClientDetail`, `Requests`, `History`, `Payments`, `Workout`, editors). Screens get state and callbacks; they never call repositories.
- **What the trainer views need from outside** is one object, `TrainerIntegrations` (`pl/trainer/ui/TrainerIntegrations.kt`): open chats/a chat/the profile/a technique video, the plan section (from the workout builder), the share sheet, the trainer's name. Every member is optional so screens stay previewable; a missing one hides its control. To connect something new, add an optional member there and fill it in `shared/app/.../TrainerShell.kt` (shell links come from `TrainerShellLinks`).
- **Data**: `TrainerRepository` (`pl/trainer/domain/Models.kt`) with `RemoteTrainerRepository` (calls `/api/v1/trainer/...`, maps DTOs in `TrainerApiMappers.kt`) and `DemoTrainerRepository` (synthetic data for previews and tests, `DemoProgress.kt`, `DemoSchedulingStore`). New repository methods get a default that throws `TrainerException(Failure.Load)` so other implementations keep compiling; implement both remote and demo. Errors map to `Failure` (`Denied` = not allowed or not shared, `Offline`, `Conflict`, ...).
- **Dashboard** (`GET trainer/dashboard`, `TrainerCalendar.dashboard`): clients, sessions, blocks, notes, session comments, `serverNow` and technique videos waiting for a reply. "Next"/"past" use `serverNow`, never the device clock.

| Trainer feature | Screens | Server |
| --- | --- | --- |
| Start: next session, Wymaga reakcji (requests + unanswered videos), weekly payments, session history (attendance ✓/✗, correctable) | `StartScreen.kt` | `trainer/dashboard`, `trainer/finance`, `sessions/{id}/complete\|no-show\|attendance` |
| Kalendarz: day/week, inline accept/reject, free gaps, blocks | `CalendarScreen.kt`, `EditorScreens.kt` | `trainer/sessions`, `trainer/blocks` |
| Podopieczni: list/archive, invite link, client card (info, notes, plan, history of sessions and workouts, records, measurements) | `ClientsScreen.kt`, `DetailScreens.kt`, `ProgressScreens.kt` | `trainer/clients/...`, `trainer/invites`, `clients/{id}/workouts\|records\|measurements` |
| Workout details: plan vs result set by set | `ProgressScreens.kt` (`WorkoutResult.compare()` in `domain/Progress.kt`) | `clients/{id}/workouts` (carries the plan day) |
| Session details: attendance, plan for the session, private comment | `DetailScreens.kt` + `TrainerPlanSection` | `sessions/{id}/...`, `clients/{id}/assigned-plan` |
| Plany: my plans, editor, library with "Od trenera" note/video | `TrainerPlans.kt`, `:shared:feature:workout-builder` | `trainer/plans`, `trainer/exercises` |
| Profile: data, gallery, gyms, working hours | `feature/trainerprofile`, `app/photos/ProfileGallery.kt` | `trainer/profile`, `trainer/gyms`, `trainer/availability`, `v1/me/gallery` |
| Chat and technique-video review | `feature/chat` (`TechniqueVideoRoute`) | `v1/conversations/...`, media endpoints |
| Client payments: pay when booking (card, BLIK, Przelewy24; no cash), wallet, automatic refunds | `:shared:feature:client` (booking sheet, wallet), `pl.trainer.ui.ProviderPaymentSheet`, `androidApp/.../StripePaymentSheetHost.kt` | `v1/client/booking-requests` (`payNow`), `v1/client/charges/...`, `v1/webhooks/stripe`; see [docs/features/stripe-payments.md](docs/features/stripe-payments.md) |

### Rules learned the hard way

- **Private reads need the trainee's grant.** Workouts, records, measurements and the health questionnaire check `identity.access_grant` scopes on the server (`WORKOUT_HISTORY`, `MEASUREMENTS`, `TECHNIQUE_VIDEOS`, `HEALTH_QUESTIONNAIRE`). A refusal is `403` → `Failure.Denied`; show it as "not shared" in that section, never as an error with retry.
- **Plans vs results:** a session plan is stored as `SESSION` beside the client's `ACTIVE` plan; a workout log links to the plan version, plan day, planned exercise and planned set. The trainee may log less or differently; compare, never enforce. Version numbers stay on the server and are not shown to the trainer.
- **Technique videos** arrive as chat messages. A trainer reply that attaches the same media marks the video answered; "Oznacz jako przejrzane" is device-local only. The shared video card (`DemoVideoCard`) labels a trainee's recording with `technique = true`. The client's chat post waits in a persistent queue (`technique_post`, `RemoteTechniqueVideoOutbox`); the set link reaches the server through the message or the workout sync, whichever comes second. The trainer opens a set's video from the workout history with `TrainerIntegrations.onOpenWorkoutVideo` / `TrainerShellLinks.onOpenWorkoutVideo` (A5 then works even without the chat message). Preview frames: `LocalVideoThumbnails` (`v1/media/{id}/thumbnail`). Videos are MP4 only (`MediaLimits.allowedContentTypes`). See [docs/plans/client-technique-video.md](docs/plans/client-technique-video.md).
- **Trainer catalogue entry:** registration as a trainer creates a public `trainer_listing` and the Standard policy v1 (`TrainerListingWrites.provisionTrainer`; `V13` backfills older trainers). A trainer is bookable once they also set a price (a public `SINGLE_SESSION` offer) and working hours. A signed-in client's "Znajdź trenera" opens `FindTrainerDestination` (trainer list without the guest shell), never `GuestHomeDestination`.
- **Back handling:** the shell's back handler is composed only while a full-screen view is open, so it wins over the tabs' handlers. Keep it that way when adding shell routes.
- **Strings:** each module has its own `composeResources`. Trainer strings: `values` (English) and `values-pl` (Polish) in `:shared`; new trainer keys go into `redesign_strings.xml` in both. Some modules (`workout-builder`, `trainer_strings.xml`, `:shared:app`) are Polish-only. The Android app forces English for now (`MainActivity`, team request), so Polish-only screens look mixed: add both languages for new text.
- **Database:** add a new `V<n>__name.sql` migration; never edit an applied one. `R__grants.sql` gives the app role rights on existing tables and default privileges for future ones; it re-runs only when its text changes. Server tests run as the owner, so they do not catch missing grants: check new tables against a long-lived local database too. Stripe's prepaid-session migration is `V12` (it was `V4` on the old `feature/stripe-payments` branch).

### Build, run and test

- **Server**: `docker compose -f server/docker-compose.yml up -d`, then `./gradlew -Ptrainer.ui=false :server:run` (port 8080; `DB_URL` selects another database). Dev auth: `Bearer dev.<subject>`; demo subjects `demo-trainer`, `demo-client`.
- **App against the server**: `"-Ptrainer.backend=local"` (in `gradle.properties` locally, do not commit it); the emulator reaches the computer at `10.0.2.2`. Sign in with `trener@example.com` or `klient@example.com` and any password of 8+ characters (dev auth checks none). Default without it: demo data.
- **Tests**: `./gradlew :server:test` (Docker running; trainer API tests use Testcontainers), `:shared:desktopTest`, `:shared:app:desktopTest`, feature `desktopTest`s, `:androidApp:assembleDebug`. Desktop UI tests write screenshots to `shared/build/reports/screenshots/` — use them to check visuals. Known failing before the redesign: `GuestIntegrationTest` ×2 and `TrainerFinanceViewModelTest` (number formatting).
- **Emulator**: if the app shows an empty screen while it still responds, force-stop and relaunch it (an emulator rendering glitch, seen on API 37). `adb shell uiautomator dump` shows what is on screen even then. If installs fail with "Broken pipe", cold-boot the emulator.

### Deployment (AWS showcase)

[docs/aws-setup-guide.md](docs/aws-setup-guide.md) and [docs/infrastructure-aws.md](docs/infrastructure-aws.md) describe it; the task definition is `server/aws/task-api.json` (image built from `server/Dockerfile`).

- **Releasing `main`:** build and push the image, then force a new ECS deployment. The task runs with `TRAINER_PROFILE=local`, so Flyway migrates on start (as `trainer_owner`; the API connects as `trainer_app`) and the demo seed is on; sign-in is Firebase only (`AUTH_MODE=firebase`, `FIREBASE_PROJECT_ID`, decision 2026-12-02).
- **Media** goes to S3 when the task sets `MEDIA_BUCKET` (`S3ObjectStorage` for client/chat media, `S3MediaStorage` for trainer uploads; local disk is only staging and cache). Without it, media lives on the task's disk and is lost on every deployment.
- **Schema changes** need nothing else: a new `V<n>` migration runs on the next deployment, and `R__grants` covers new tables. A database migrated from a branch whose migration numbers differ from `main` (e.g. the old Stripe `V4`) fails Flyway validation and has to be recreated.
- **New settings** go into the task definition, secrets into Parameter Store (never the repository); add them to the guide's environment table. Without `PAYMENT_PROVIDER` the server uses the fake provider, which confirms payments by itself, so every payment flow works without Stripe. Stripe test mode needs `PAYMENT_PROVIDER=stripe`, `STRIPE_SECRET_KEY`, `STRIPE_PUBLISHABLE_KEY`, `STRIPE_WEBHOOK_SECRET` and a webhook to `<server>/v1/webhooks/stripe` (Stripe may require HTTPS).
- **The app against a deployed server:** build with `"-Ptrainer.backend=http://<server address>"` (or `trainer.backend=` in `local.properties`); on a real phone see [docs/plans/real-device.md](docs/plans/real-device.md) and README "On a real phone". A shared signing key (`signing.*` in `local.properties`) makes APKs from every computer update each other and pass Google sign-in.

**Maintenance:** `AGENTS.md` is identical to `CLAUDE.md`. Update §10 when you change a module boundary, a shell or integration contract, a route, or a rule above.

