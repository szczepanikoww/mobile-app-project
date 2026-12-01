# Plan: the client adds a technique video during an exercise (camera or gallery)

Status: implemented on `client_video` (decisions V1–V4 in §10, deviations in §11) · 2026-12-01 · branch `client_video` · roles: **client** (records and sends), **trainer** (receives in chat and in the trainee's workout history)

This plan builds on [docs/features/workout-logging-video.md](../features/workout-logging-video.md) (A1 live workout, A5 review, A6 chat) and on CLAUDE.md §7 "Chat and media".

**Goal in one sentence:** while doing an exercise in the live workout, the client taps **"+ Dodaj nagranie"**, records a video with the camera or picks one from the gallery; the trainer receives it **in the chat** and sees it **in the trainee's workout history**, on the set it was recorded for, with a **thumbnail** of the video.

---

## 1. How the trainer displays a client's video today

The trainer never reads the client's device. A video reaches the trainer through two server records that both carry the media id:

```
client device                          server                                   trainer app
─────────────                          ──────                                   ───────────
picker → app-private copy
MediaRepository.import(TECHNIQUE_VIDEO)
  → POST v1/media/upload-sessions      media_asset (relationshipId)
  → PATCH v1/media/uploads/{id} …      UPLOADING → PROCESSING → READY/FAILED
TechniqueVideoOutbox.send                                                       (1) CHAT
  → POST v1/conversations/{rel}/messages  message + attachment ──────────────→ chat bubble, "Wymaga reakcji"
      { id = mediaId, text = caption, mediaId }
WorkoutSyncer (after "Zapisz trening")                                          (2) WORKOUT HISTORY
  → set_log.techniqueMediaId           workout log + sets ───────────────────→ client card → workout → set row 🎥
                                       GET v1/media/{id} (trainer token) ────→ READY + signed playbackUrl → player
```

| Step | Code |
|---|---|
| Chat bubble | `ChatScreens.kt` `VideoAttachment`: exercise and set from the caption, upload state, clickable only when READY. |
| "Wymaga reakcji" | `GET trainer/dashboard` → `PendingVideoDto` (`server/.../scheduling/TrainerCalendar.kt`) → `StartScreen.kt` `VideoCard`. Unanswered = no trainer message carrying the same media. |
| Exercise / set context in chat | The first line of the message text is a caption: `TechniqueCaption.format/parse` (`"Martwy ciąg · seria 3/4 · 110 kg × 5"`); the rest is the client's note. |
| Workout history | `SetLogDto.techniqueMediaId` (`contract/api/TrainerApi.kt`) → `TrainerApiMappers.kt` (`videoId`) → `ProgressScreens.kt`: `WorkoutRow` shows "n nagrań", `SetLine` shows a video icon and calls `onOpenVideo(mediaId)`. Needs the trainee's `WORKOUT_HISTORY` grant. |
| Review screen (A5) | `TechniqueVideoRoute` / `TechniqueVideoViewModel` (`pl/trainerapp/feature/chat/TechniqueVideoReview.kt`), route `TrainerRoute.TechniqueVideo(mediaId)` in `AppShell.kt`. It finds the video by scanning the chat (`RemoteTechniqueVideoReviews.findVideo`). |
| Media state + player | `RemoteChatMediaSource` polls `GET v1/media/{id}` until READY/FAILED; slot `AppTechniqueVideoCard` (`TrainerShell.kt`) = `DemoVideoCard(technique = true)`, plays only a READY `playbackUrl`. No thumbnail on the trainer side. |
| Access | `MediaService`: a TECHNIQUE_VIDEO upload needs an active relationship where the caller is the client; reading is allowed to the owner and the other party of the relationship. Only MP4 duration is read (`Mp4Duration`); other containers end as `FAILED (UNSUPPORTED_TYPE)`. |

**Consequences:**
- The trainer sees the video in chat only when the message exists, and can play it only when the upload is READY.
- In the workout history the set shows the video only after the workout is synced (after A2 "Zapisz trening"). Opening it goes through the review screen, which looks the video up **in the chat**: a video linked to a set whose chat message was never posted shows "not found". Both records must therefore be delivered reliably.

---

## 2. What the client already has

| Piece | Where | State |
|---|---|---|
| Camera + gallery picker | `workout-builder/.../media/VideoPlatform.kt` (`rememberVideoPicker`: `CaptureVideo` into `filesDir/videos` via FileProvider; `PickVisualMedia(VideoOnly)` copied into app storage; duration + thumbnail via `MediaMetadataRetriever`) | Works (trainer demos); desktop = file only |
| "Nagraj technikę" button in A1 | `LiveWorkoutScreen.kt` (secondary button, `LiveDialog.VideoSource` sheet: Nagraj / Wybierz z galerii), `LiveWorkoutViewModel.attachVideo` | Links the video to the last ticked set (or the current one) without saying which; one video per set |
| Upload with resume | `LocalMediaRepository` + `RemoteClientMediaRemoteDataSource` | Persistent job, survives process death |
| Posting to chat | `RemoteTechniqueVideoOutbox` (remote), `ChatStoreVideoOutbox` (demo) | Retry **in memory only**: lost on process death |
| Set ↔ video in the workout sync | `WorkoutSyncMapping.kt` (`techniqueMediaId`) | Mapped; to verify end to end |
| Status on the set | `TechniqueVideoStatus` chip with retry | Works |

So the base exists. This plan turns it into the agreed "+" flow, makes delivery to both places reliable, and makes the trainer's history open the video.

---

## 3. Scope

**In scope**
1. A1: a **"+ Dodaj nagranie"** action on the current exercise; source sheet **Aparat / Galeria**; the client sees (and can change) which set the video belongs to.
2. Reliable delivery to the **chat** (persistent outbox) and to the **workout history** (set link synced with the workout).
3. Trainer: the video is **visible and playable from the trainee's workout history**, also when the chat lookup fails.
4. Picker hardening: limits of the right kind, **MP4 only** (the server does not support `.mov`).
5. **Thumbnail for the trainer:** the client uploads the JPEG frame it already makes; the trainer sees it in the chat bubble, the review screen and the workout history.

**Out of scope:** attaching videos from the chat composer, adding videos after the workout (A2/history), more than one video per set, trainer correction videos, photos, trimming/compression, server-side frame extraction, a server "reviewed" marker.

---

## 4. Client design (A1 live workout)

### 4.1 The "+" action

- On the current exercise card, under the set rows, replace the "Nagraj technikę" button with a secondary button **"+ Dodaj nagranie"** (icon `Add` or `VideoCall`, text label, 48 dp target). It stays next to "Dodaj serię"; it is not a primary action and does not compete with "Zakończ".
- Tap → `AppBottomSheet` **"Dodaj nagranie"**:
  - **Seria:** chips "Seria 1 … n" of the current exercise; preselected = the last ticked set, else the current set. **A set has at most one video** (decision V2, matches `SetLog.techniqueMediaId`): a set that already has one shows a small video icon, and choosing it asks "Zastąpić nagranie serii 2?".
  - **Nagraj aparatem** (shown only when `picker.canRecord`).
  - **Wybierz z galerii**.
  - Hint: "Do 60 s i 100 MB. Trener dostanie nagranie w czacie i zobaczy je w historii treningu."
- After picking: the set row shows the `TechniqueVideoStatus` chip (Czeka na połączenie / Wysyłanie n% / Przetwarzanie / Wysłano trenerowi / Nie udało się + Ponów).
- While a video is imported the button shows progress and is disabled (no duplicate imports). The rest timer and set entry keep working during upload.
- No trainer relationship → the button is hidden and the exercise card shows one line "Połącz się z trenerem, aby wysyłać nagrania".

### 4.2 Domain: one use case

Move the body of `LiveWorkoutViewModel.attachVideo` into `shared/domain/.../workout/SendTechniqueVideo.kt`, so the ViewModel only renders state:

```kotlin
class SendTechniqueVideo(media: MediaRepository, workouts: WorkoutRepository, outbox: TechniqueVideoOutbox, client: CurrentClient) {
    /** Validates, imports, links the set, queues the chat post. Never reports Sent before the server accepts the message. */
    suspend operator fun invoke(video: PickedVideo, workoutLogId: String, setLogId: String): Result
}

sealed interface Result {
    data object Sent : Result      // the server accepted the chat message
    data object Queued : Result    // stored; upload and/or post finish later
    data class Rejected(val problem: VideoProblem) : Result
}
```

- `LiveWorkoutViewModel`: `onAddVideoClick()` opens the sheet with the default set; `onVideoTargetSet(setId)`; `onVideoPicked(result)` calls the use case with the chosen set (replacing `videoTargetSetId` as the only rule).
- `TechniqueVideoContext` gets `setLogId: String? = null` (default-compatible).
- Replacing a set's video: the old media stays on the server and in the chat (history is not rewritten); the set points to the new one.

### 4.3 Delivery to the chat (persistent outbox)

Today a video recorded offline followed by an app kill is uploaded but never posted, so the trainer never sees it and the history link opens "not found".

- SQLDelight table in `shared/data` (`Media.sq`, new migration): `technique_post(media_id PK, relationship_id, caption, workout_log_id, set_log_id, state, attempts, next_attempt_at)`.
- `send()` writes the row first, then tries once. A drain runs on app start, when the network returns and after `MediaRepository.uploadPending()`. The message id stays the media id, so retries never duplicate a message.
- Send the structured fields the contract already has: `SendMessageRequest(mediaId, workoutLogId, setLogId)` (`contract/chat/ChatDtos.kt`). The caption stays for the current readers.
- Demo mode keeps `ChatStoreVideoOutbox`.

### 4.4 Delivery to the workout history

- `WorkoutLogReducer.attachTechniqueVideo` stores `techniqueMediaId` on the set locally at once (survives process death, as every set does).
- The link reaches the server with the workout sync after "Zapisz trening" (`WorkoutSyncer`, `WorkoutSyncMapping.techniqueMediaId`). Verify on the server that `set_log.technique_media_id` is stored and returned in `GET trainer/clients/{id}/workouts` (`SetLogDto.techniqueMediaId`), and that it may point to media still UPLOADING/PROCESSING (no FK failure when the sync arrives before the upload ends).
- A2 summary shows a video icon on sets with a video, so the client knows what the trainer will see.

### 4.5 Picker hardening (shared with the trainer's demo videos)

- Pass the kind: `rememberVideoPicker(kind = MediaKind.EXERCISE_DEMO, onResult)`; A1 passes `TECHNIQUE_VIDEO`. Trainer callers unchanged.
- **MP4 only** (decision V1: the server does not support `.mov`):
  - Gallery: launch `PickVisualMedia(SingleMimeType("video/mp4"))` instead of `VideoOnly`, so other formats are not offered.
  - After the copy (gallery) or the recording (camera), check the real container: `MediaMetadataRetriever.METADATA_KEY_MIMETYPE` must be `video/mp4` (some cameras write `.3gp`). Otherwise delete the copy and report `VideoProblem.UNSUPPORTED_FORMAT` (new value) → "Ten format nie jest obsługiwany. Wybierz plik MP4.".
  - Desktop file dialog: `.mp4` only.
  - The trainer's demo-video picker gets the same rule, since the server rejects other formats for demos too.
- `CaptureVideo` needs no `CAMERA` permission while the manifest does not declare it (it does not). Note it in a code comment: declaring `CAMERA` later makes `CaptureVideo` throw `SecurityException` unless granted.

### 4.6 Thumbnail (client side)

- The Android picker already writes a JPEG next to the video (`inspect()` → `thumbnailPath`). Change it to: a frame at ~1 s (or the middle of a shorter video; frame 0 is often black), scaled to max 480 px on the long side, JPEG quality 80, target ≤ 200 KB.
- Upload: after the video upload session exists, the media upload job sends `PUT v1/media/{id}/thumbnail` (`image/jpeg`). It is part of the same persistent job in `LocalMediaRepository`, with a `thumbnail_uploaded` flag in `Media.sq` (new SQLDelight migration), so it is retried after process death. A failed thumbnail never fails the video: the trainer then sees the placeholder.
- Desktop makes no thumbnail; its videos show the placeholder.
- The client's own views keep using the local file.

---

## 5. Trainer design

### 5.1 Chat (no UI change)

The video arrives as today: a client bubble with exercise and set, upload state, playable when READY, and an entry in Start → "Wymaga reakcji". The trainer replies from the review screen (A5); the reply marks it answered.

### 5.2 Trainee's workout history

Path: Podopieczni → client card → history → workout → exercise → set.

- `WorkoutRow`: keep "n nagrań" (already from `videoCount`).
- `SetLine`: the video icon becomes a clear tap target ("Obejrzyj nagranie", 48 dp, content description with the set: "Nagranie serii 3, Martwy ciąg"). It opens `TrainerRoute.TechniqueVideo(mediaId)`.
- **Fallback in A5:** when the chat lookup returns nothing (message not posted yet, or older than the scanned pages), the review screen still shows the player from `ChatMediaSource.observe(mediaId)` with the context passed from the workout (client, exercise, set, date) instead of `NotFound`. The reply field is then hidden or explains "Odpowiedz w czacie". Implementation: an optional `context: VideoOpenContext?` on `TrainerRoute.TechniqueVideo` / `TechniqueVideoRoute`, filled by `WorkoutDetailScreen`.
- States: video not READY → the card shows processing/uploading, never a player; media refused (`403`/`404`, e.g. the relationship ended; the history itself needs only `WORKOUT_HISTORY`, see V3) → "Nagranie nie jest udostępnione", not an error with retry (CLAUDE.md §10 "Private reads").

### 5.3 Thumbnail (trainer side)

- **Server:** `PUT v1/media/{id}/thumbnail` (owner only, `image/jpeg`, ≤ 512 KB, media must exist) stores the file in the media storage and sets `media_asset.thumbnail_key` (**the column already exists**, no migration). `GET v1/media/{id}/thumbnail` returns the image with the same access rule as the video (owner or the other party of the relationship), `404` when there is none. `MediaStatusDto` gets `hasThumbnail: Boolean = false` (default, so older clients keep working). Thumbnails are private: never in logs, push text or public URLs.
- **App:** a `VideoThumbnails` loader in `:shared:app`, built like `AppPhotos` (authenticated Ktor `GET`, `decodeToImageBitmap`, in-memory cache, `404` cached as "none"). `RemoteChatMediaSource` keeps `thumbnailPath = null`; the card asks the loader when there is no local file.
- **Card:** `DemoVideoCard` gets an optional `thumbnail: ImageBitmap?` beside `thumbnailPath` (default `null`, trainer demo callers unchanged); `AppTechniqueVideoCard` fills it from the loader.
- **Where the trainer sees it:**
  - chat bubble (`VideoAttachment`): a small 16:9 thumbnail (e.g. 120 dp wide, 16 dp radius) above the exercise/set text, with the play icon only when READY;
  - review screen (A5): the thumbnail behind the state until the player starts;
  - workout history (`SetLine`): a small thumbnail (48 dp target) instead of the bare video icon;
  - Start → "Wymaga reakcji" keeps its `IconTile` (recorded design decision: widgets lead with an icon tile).
- A thumbnail may show before READY, always with the state label over it ("Przetwarzanie"), so it never looks playable early (CLAUDE.md §7).

---

## 6. States the client sees

| State | Set row chip | Copy |
|---|---|---|
| Importing | "+ Dodaj nagranie" loading | — |
| Queued (offline / no relationship yet) | `CloudOff` "Czeka na połączenie" | never "Wysłano" |
| Uploading n% | `CloudUpload` "Wysyłanie n%" | existing string |
| Processing | `HourglassTop` "Przetwarzanie" | existing string |
| Ready + message accepted | `Videocam` "Wysłano trenerowi" | snackbar "Wysłano trenerowi" |
| Failed | error chip + "Ponów" | reason when known (too long, format) |
| Rejected at pick | nothing imported | inline: too long / too large / not MP4 / unreadable |

New strings go into the module's `values` **and** `values-pl` (CLAUDE.md §10 "Strings").

---

## 7. Changes by module

| Module / file | Change | Shared? |
|---|---|---|
| `:contract` | `MediaStatusDto.hasThumbnail = false`; `MediaLimits.allowedContentTypes = setOf("video/mp4")`, `MAX_THUMBNAIL_BYTES` | additive, defaults |
| `:shared:domain` | `SendTechniqueVideo`; `TechniqueVideoContext.setLogId` (default); `VideoProblem.UNSUPPORTED_FORMAT`; `VideoValidator` checks the content type | additive |
| `:shared:data` | `technique_post` table, `thumbnail_uploaded` flag (one migration); local post queue; thumbnail step in the upload job; `MediaRemoteDataSource.uploadThumbnail` (default no-op) | additive |
| `workout-builder/.../media/VideoPlatform*.kt` | `kind` parameter, MP4-only picking and container check, better thumbnail frame | API with default |
| `workout-builder/.../media/DemoVideoCard.kt` | optional `thumbnail: ImageBitmap?` | API with default |
| `workout-logging/logger` | "+ Dodaj nagranie", sheet with set chips, ViewModel uses the use case | — |
| `workout-logging/summary` | video icon on sets with a video (read-only) | — |
| `:shared` `pl/trainer/ui/ProgressScreens.kt` | `SetLine` tap target + accessibility label, passes context | trainer view |
| `:shared` `feature/chat/TechniqueVideoReview.kt`, `shell/TrainerRoute.kt`, `AppShell.kt` | optional open context; player fallback when the chat lookup fails | shell route: additive, update CLAUDE.md §10 |
| `:shared` `feature/chat/ChatScreens.kt` | thumbnail in `VideoAttachment` (via an optional loader/slot) | trainer and client bubble |
| `:shared:app` | `RemoteTechniqueVideoOutbox` → persistent queue; `VideoThumbnails` loader; `RemoteClientMediaRemoteDataSource.uploadThumbnail`; `AppTechniqueVideoCard` with the thumbnail; Koin bindings in `AppModule.kt` | glue |
| `:server` | `PUT`/`GET v1/media/{id}/thumbnail` in `MediaService` + routes, `hasThumbnail` in the status; verify set-log media link (stored, returned, no FK on unfinished media) | new endpoints, no migration |
| `docs` | update `workout-logging-video.md` §10 and CLAUDE.md §10 (route change) | — |

---

## 8. Delivery slices

1. **Use case + persistent outbox:** behaviour of A1 unchanged, but a killed app still posts the video later. Tests first.
2. **"+ Dodaj nagranie" in A1:** button, sheet with set chips, replace confirmation, status chips; MP4-only picker.
3. **Workout history:** verify the sync end to end; A2 icon; trainer `SetLine` tap target; A5 fallback with the workout context.
4. **Thumbnail:** server endpoints and `hasThumbnail`; client frame + upload step; `VideoThumbnails` loader; thumbnail in the bubble, A5 and `SetLine`.
5. **Device check + docs:** emulator against the local server (`-Ptrainer.backend=local`), screenshots, doc updates.

---

## 9. Tests

- `SendTechniqueVideo` (commonTest, fakes): a rejected video imports nothing; a valid one links `techniqueMediaId` to the chosen set and queues one post; a double tap posts once; offline → `Queued`, never `Sent`; replacing a set's video keeps one link.
- `LiveWorkoutViewModel`: the sheet preselects the last ticked set, else the current set; choosing a set with a video asks before replacing.
- Persistent queue (jvmTest, in-memory SQLite): a queued post survives recreating the repository; the drain retries `409 DEPENDENCY_MISSING`, stops on a 4xx refusal, keeps message id = media id.
- `RemoteClientChatTest` / `RemoteClientMediaTest`: the message carries `mediaId`, `workoutLogId`, `setLogId` and the caption.
- Trainer (`desktopTest`): a workout set with `videoId` opens the video route; with the chat lookup empty, A5 shows the player with the workout context instead of NotFound.
- Server (`WorkoutAndChatTest`): a synced set with `techniqueMediaId` is returned to the trainer; sync before the upload finishes is accepted.
- Server (`FinanceChatMediaTest` or a new media test): the owner uploads a thumbnail; the relationship's trainer reads it; another trainer gets `404`; a non-JPEG or oversized thumbnail is refused; `hasThumbnail` flips to true.
- `VideoValidator`: a non-MP4 content type → `UNSUPPORTED_FORMAT`.
- Upload job (jvmTest): a failed thumbnail upload leaves the video READY and is retried after recreating the repository; a successful one is not sent again.
- Manual on a device: record with the camera, pick an MP4 from the gallery (a `.mov` is not offered or is refused with the message), the trainer sees the thumbnail in the chat and in the history; offline → record → kill the app → online → the trainer sees it in the chat, in "Wymaga reakcji" and on the set in the workout history, and can play it once READY.

Commands: `./gradlew :shared:domain:jvmTest :shared:data:jvmTest :shared:desktopTest :shared:app:desktopTest :shared:feature:workout-logging:desktopTest :server:test :androidApp:assembleDebug`.

---

## 10. Decisions and open questions

Decided on 2026-12-01:

| # | Decision |
|---|---|
| V1 | The server supports **MP4 only**, not `.mov`. The picker offers and accepts only `video/mp4` (§4.5). |
| V2 | **One video per set.** Choosing a set that has one asks before replacing it (§4.1). |
| V3 | **`WORKOUT_HISTORY` alone is enough** for the trainer to see a technique video on a set in the workout history; `TECHNIQUE_VIDEOS` is not required for this flow. Reason: the trainee sent the video to the trainer on purpose, and the same video is in the chat anyway. Without `WORKOUT_HISTORY` the trainer sees no history at all (the existing "not shared" state); the video itself and its thumbnail stay readable by the relationship's trainer through `v1/media/{id}` (§1 "Access"). |
| V4 | **The trainer sees a thumbnail**: uploaded by the client, shown in the chat bubble, the review screen and the workout history (§4.6, §5.3). |

No open questions remain for this plan.

---

## 11. Implementation notes (2026-12-01)

Where the code differs from the text above, and why. Summary of what was built: [workout-logging-video.md §10](../features/workout-logging-video.md).

- **The server ignored `SetLogDto.techniqueMediaId` in the workout sync** (found while verifying §4.4), and a chat message naming a set that was not synced yet got `409`, so a video sent during the workout would have waited for "Zapisz trening". Now the sync stores the media id when it is the client's own technique video (no FK failure otherwise), and the message is accepted without the set link when the set is not synced. Either order links the set.
- `SendTechniqueVideo` takes an `attach(mediaId)` callback instead of `WorkoutRepository`, so the live-workout ViewModel stays the only writer of its log (it saves every change in order). It also returns `Busy` for a second call while one runs (double tap).
- The open context is not part of the `TrainerRoute.TechniqueVideo` key: the shell keeps it in memory by media id, so saved route keys stay compatible. After process death the review screen falls back to the chat lookup.
- The replace question is asked when the client picks camera or gallery for a set that has a video (also when that set was preselected), not on the chip tap.
- The A2 summary lists the sets with a video per exercise ("Nagranie dla trenera: seria 2, 3"), since A2 shows exercises, not set rows.
- The server's upload check still accepts QuickTime and WebM (other clients may send them); the apps offer and accept MP4 only.
- The set-row chip still says "Wysłano trenerowi" when the media is READY, not only after the message is accepted; the banner after adding a video makes that distinction (`VideoSent` vs `VideoQueued`).

