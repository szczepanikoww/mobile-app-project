package com.trainingapp.server.http

import com.trainingapp.contract.account.CreateAccountRequest
import com.trainingapp.contract.account.PushTokenRequest
import com.trainingapp.contract.account.UpdateMeRequest
import com.trainingapp.contract.catalog.AvailabilityBucketDto
import com.trainingapp.contract.catalog.GoalDto
import com.trainingapp.contract.catalog.PriceRangeDto
import com.trainingapp.contract.catalog.TrainerSortDto
import com.trainingapp.contract.chat.ReadRequest
import com.trainingapp.contract.chat.SendMessageRequest
import com.trainingapp.contract.media.CreateUploadSessionRequest
import com.trainingapp.contract.schedule.BookingRequestDto
import com.trainingapp.contract.schedule.CancelRequestDto
import com.trainingapp.contract.schedule.ProposalAnswerDto
import com.trainingapp.contract.schedule.RescheduleRequestDto
import com.trainingapp.contract.schedule.RevisionDto
import com.trainingapp.contract.sync.MeasurementUpsertDto
import com.trainingapp.contract.sync.WorkoutSyncRequest
import com.trainingapp.contract.wallet.PayRequestDto
import com.trainingapp.server.Services
import com.trainingapp.server.catalogue.TrainerQuery
import com.trainingapp.server.common.ApiException
import com.trainingapp.server.common.ApiJson
import com.trainingapp.server.common.ErrorCode
import com.trainingapp.server.common.invalid
import com.trainingapp.server.common.notFound
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.application
import com.trainingapp.server.identity.ProfilePhotoService
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.acceptLanguage
import io.ktor.server.request.contentType
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondFile
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.websocket.Frame
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.time.Instant

val PublicRateLimit = RateLimitName("public")

private fun ApplicationCall.locale(): String =
    if (request.acceptLanguage()?.lowercase()?.startsWith("en") == true) "en" else "pl"

private fun ApplicationCall.instantParam(name: String): Instant? =
    request.queryParameters[name]?.let { runCatching { Instant.parse(it) }.getOrNull() ?: throw invalid(name) }

private inline fun <reified E : Enum<E>> ApplicationCall.enumSet(name: String): Set<E> =
    request.queryParameters.getAll(name).orEmpty().flatMap { it.split(',') }.filter { it.isNotBlank() }
        .map { v -> enumValues<E>().firstOrNull { it.name.equals(v, ignoreCase = true) } ?: throw invalid(name) }.toSet()

/**
 * Public, cacheable JSON: `Cache-Control: public, max-age=60` and an ETag over the body; a matching
 * `If-None-Match` gets `304` (plan §5 caching).
 */
private suspend fun <T> ApplicationCall.respondPublic(serializer: KSerializer<T>, value: T) {
    val body = ApiJson.encodeToString(serializer, value)
    val etag = "\"" + MessageDigest.getInstance("SHA-256").digest(body.encodeToByteArray()).take(12).joinToString("") { "%02x".format(it) } + "\""
    response.header(HttpHeaders.CacheControl, "public, max-age=60")
    response.header(HttpHeaders.ETag, etag)
    if (request.headers[HttpHeaders.IfNoneMatch] == etag) {
        respond(HttpStatusCode.NotModified)
        return
    }
    respondBytes(body.encodeToByteArray(), ContentType.Application.Json.withCharset(Charsets.UTF_8))
}

fun Route.publicRoutes(s: Services) = rateLimit(PublicRateLimit) {
    route("/v1/public") {
        get("/home") { call.respondPublic(com.trainingapp.contract.catalog.GuestHomeDto.serializer(), s.catalogue.home(call.locale())) }
        get("/trainers") {
            val q = call.request.queryParameters
            val query = TrainerQuery(
                text = q["text"].orEmpty().take(100),
                goals = call.enumSet<GoalDto>("goal"),
                gymId = q["gymId"]?.let { runCatching { kotlin.uuid.Uuid.parse(it) }.getOrNull() ?: throw invalid("gymId") },
                priceRange = q["price"]?.let { v -> PriceRangeDto.entries.firstOrNull { it.name.equals(v, true) } ?: throw invalid("price") },
                districts = q.getAll("district").orEmpty().flatMap { it.split(',') }.filter { it.isNotBlank() }.toSet(),
                availability = call.enumSet<AvailabilityBucketDto>("availability"),
                sort = q["sort"]?.let { v -> TrainerSortDto.entries.firstOrNull { it.name.equals(v, true) } ?: throw invalid("sort") }
                    ?: TrainerSortDto.PRICE_ASCENDING,
            )
            call.respondPublic(kotlinx.serialization.builtins.ListSerializer(com.trainingapp.contract.catalog.TrainerSummaryDto.serializer()), s.catalogue.trainers(query))
        }
        get("/trainers/filters") { call.respondPublic(com.trainingapp.contract.catalog.FilterOptionsDto.serializer(), s.catalogue.filterOptions()) }
        get("/trainers/{id}") {
            val profile = s.catalogue.trainer(call.pathUuid("id", "trainer"), call.locale()) ?: throw notFound("trainer")
            call.respondPublic(com.trainingapp.contract.catalog.TrainerProfileDto.serializer(), profile)
        }
        get("/gyms") {
            val q = call.request.queryParameters
            val districts = q.getAll("district").orEmpty().flatMap { it.split(',') }.filter { it.isNotBlank() }.toSet()
            call.respondPublic(
                kotlinx.serialization.builtins.ListSerializer(com.trainingapp.contract.catalog.GymSummaryDto.serializer()),
                s.catalogue.gyms(q["text"].orEmpty().take(100), districts, call.locale()),
            )
        }
        get("/gyms/{id}") {
            val gym = s.catalogue.gym(call.pathUuid("id", "gym"), call.locale()) ?: throw notFound("gym")
            call.respondPublic(com.trainingapp.contract.catalog.GymDetailDto.serializer(), gym)
        }
    }
}

fun Route.accountRoutes(s: Services) = authenticate(AUTH_API) {
    get("/v1/me") {
        val user = call.currentUser(s.identity)
        call.copyGooglePicture(s, user.id)
        call.respond(user.toMe())
    }
    post("/v1/accounts") {
        val body = call.receive<CreateAccountRequest>()
        val user = s.identity.createAccount(call.token(), body)
        call.copyGooglePicture(s, user.id)
        call.respond(HttpStatusCode.Created, user.toMe())
    }
    // Profile photos: the caller's own upload, and any visible user's photo (ProfilePhotoService decides who sees it).
    put("/v1/me/photo") {
        val user = call.currentUser(s.identity)
        val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (length != null && length > ProfilePhotoService.MAX_BYTES) throw invalid("photo")
        s.photos.upload(user.id, call.receive<ByteArray>())
        call.respond(HttpStatusCode.NoContent)
    }
    get("/v1/me/photo") {
        val me = call.currentUser(s.identity).id
        call.respondPhoto(s.photos.photo(me, me))
    }
    // The gallery ("Zdjęcia"): the same visibility as the profile photo.
    get("/v1/users/{id}/gallery") {
        call.respond(s.photos.gallery(call.currentUser(s.identity).id, call.pathUuid("id", "user")))
    }
    get("/v1/users/{id}/gallery/{photoId}") {
        call.respondPhoto(s.photos.galleryPhoto(call.currentUser(s.identity).id, call.pathUuid("id", "user"), call.pathUuid("photoId", "photo")))
    }
    get("/v1/me/gallery") {
        val me = call.currentUser(s.identity).id
        call.respond(s.photos.gallery(me, me))
    }
    get("/v1/me/gallery/{photoId}") {
        val me = call.currentUser(s.identity).id
        call.respondPhoto(s.photos.galleryPhoto(me, me, call.pathUuid("photoId", "photo")))
    }
    post("/v1/me/gallery") {
        val user = call.currentUser(s.identity)
        val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (length != null && length > ProfilePhotoService.MAX_BYTES) throw invalid("photo")
        call.respond(HttpStatusCode.Created, mapOf("id" to s.photos.addToGallery(user.id, call.receive<ByteArray>())))
    }
    delete("/v1/me/gallery/{photoId}") {
        s.photos.removeFromGallery(call.currentUser(s.identity).id, call.pathUuid("photoId", "photo"))
        call.respond(HttpStatusCode.NoContent)
    }
    get("/v1/users/{id}/photo") {
        call.respondPhoto(s.photos.photo(call.currentUser(s.identity).id, call.pathUuid("id", "photo")))
    }
    patch("/v1/me") { call.respond(s.identity.updateMe(call.currentUser(s.identity), call.receive<UpdateMeRequest>()).toMe()) }
    post("/v1/me/roles/client") { call.respond(s.identity.addClientRole(call.currentUser(s.identity)).toMe()) }
    put("/v1/me/push-tokens/{token}") {
        s.identity.putPushToken(call.currentUser(s.identity), call.parameters["token"].orEmpty(), call.receive<PushTokenRequest>().platform)
        call.respond(HttpStatusCode.NoContent)
    }
    delete("/v1/me/push-tokens/{token}") {
        s.identity.deletePushToken(call.currentUser(s.identity), call.parameters["token"].orEmpty())
        call.respond(HttpStatusCode.NoContent)
    }
    get("/v1/policies/{versionId}") {
        val policy = s.scheduling.policy(call.currentUser(s.identity), call.pathUuid("versionId", "policy"))
        call.response.header(HttpHeaders.CacheControl, "private, max-age=31536000, immutable")
        call.respond(policy)
    }
    get("/v1/exercises") {
        val ids = call.request.queryParameters["ids"]?.split(',')?.filter { it.isNotBlank() }?.map {
            runCatching { kotlin.uuid.Uuid.parse(it) }.getOrNull() ?: throw invalid("ids")
        }
        if ((ids?.size ?: 0) > 500) throw invalid("ids")
        call.respond(s.training.exercises(call.currentUser(s.identity), ids, call.instantParam("updatedSince")))
    }
}

fun Route.clientRoutes(s: Services) = authenticate(AUTH_API) {
    route("/v1/client") {
        // Scheduling (B1, B2)
        get("/schedule") { call.respond(s.scheduling.schedule(call.currentClient(s.identity), call.instantParam("from"), call.instantParam("to"))) }
        get("/trainers/{trainerId}/booking-options") {
            call.respond(s.scheduling.bookingOptions(call.currentClient(s.identity), call.pathUuid("trainerId", "trainer")))
        }
        get("/trainers/{trainerId}/slots") {
            val date = call.request.queryParameters["date"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: throw invalid("date")
            val exclude = call.request.queryParameters["excludeSessionId"]?.let { runCatching { kotlin.uuid.Uuid.parse(it) }.getOrNull() ?: throw invalid("excludeSessionId") }
            call.respond(s.scheduling.availableSlots(call.currentClient(s.identity), call.pathUuid("trainerId", "trainer"), date, exclude))
        }
        // "Moje siłownie": the gyms the client attends; their trainers see them in the client card.
        get("/gyms") { call.respond(s.identity.clientGyms(call.currentClient(s.identity))) }
        put("/gyms") {
            call.respond(s.identity.saveClientGyms(call.currentClient(s.identity), call.receive<com.trainingapp.contract.account.SaveClientGymsRequest>()))
        }
        // "Mam kod od trenera": joins the trainer of an invite code (docs/plans/trainer-redesign.md).
        post("/invites/{code}/redeem") {
            call.respond(s.identity.redeemInvite(call.currentClient(s.identity), call.parameters["code"].orEmpty()))
        }
        post("/booking-requests") {
            val body = call.receive<BookingRequestDto>()
            call.respond(HttpStatusCode.Created, s.scheduling.requestBooking(call.currentClient(s.identity), body, call.operationId(body.operationId)))
        }
        post("/sessions/{id}/withdraw") {
            call.respond(s.scheduling.withdraw(call.currentClient(s.identity), call.pathUuid("id", "session"), call.receive<RevisionDto>().revision))
        }
        get("/sessions/{id}/reschedule-fee") {
            val revision = call.request.queryParameters["revision"]?.toIntOrNull() ?: throw invalid("revision")
            val preview = s.scheduling.previewRescheduleFee(call.currentClient(s.identity), call.pathUuid("id", "session"), revision)
            if (preview == null) call.respond(HttpStatusCode.NoContent) else call.respond(preview)
        }
        post("/sessions/{id}/reschedule-requests") {
            call.respond(HttpStatusCode.Created, s.scheduling.requestReschedule(call.currentClient(s.identity), call.pathUuid("id", "session"), call.receive<RescheduleRequestDto>()))
        }
        post("/sessions/{id}/proposal/answer") {
            call.respond(s.scheduling.answerProposal(call.currentClient(s.identity), call.pathUuid("id", "session"), call.receive<ProposalAnswerDto>()))
        }
        post("/sessions/{id}/cancellation-quotes") {
            call.respond(HttpStatusCode.Created, s.scheduling.quoteCancellation(call.currentClient(s.identity), call.pathUuid("id", "session"), call.receive<RevisionDto>().revision))
        }
        post("/sessions/{id}/cancel") {
            call.respond(s.scheduling.cancel(call.currentClient(s.identity), call.pathUuid("id", "session"), call.receive<CancelRequestDto>()))
        }

        // Wallet (B3)
        get("/wallet") { call.respond(s.billing.wallet(call.currentClient(s.identity))) }
        post("/charges/{id}/payments") {
            val body = call.receive<PayRequestDto>()
            call.respond(HttpStatusCode.Created, s.billing.pay(call.currentClient(s.identity), call.pathUuid("id", "charge"), body.method, call.operationId()))
        }
        // The provider's sheet was closed without paying (PayResponseDto).
        post("/payments/{id}/cancel") {
            call.respond(s.billing.abandon(call.currentClient(s.identity), call.pathUuid("id", "payment")))
        }

        // Today, plans, workout sync, measurements (B1, A1–A3)
        get("/today") {
            val today = s.training.today(call.currentClient(s.identity))
            if (today == null) call.respond(HttpStatusCode.NoContent) else call.respond(today)
        }
        get("/assigned-plans") { call.respond(s.training.assignedPlans(call.currentClient(s.identity))) }
        post("/workout-sync") { call.respond(s.workoutSync.sync(call.currentClient(s.identity), call.receive<WorkoutSyncRequest>())) }
        get("/workouts") { call.respond(s.training.changes(call.currentClient(s.identity), call.instantParam("since"))) }
        get("/measurements") { call.respond(s.training.measurements(call.currentClient(s.identity), call.instantParam("since"))) }
        put("/measurements/{id}") {
            call.respond(s.training.putMeasurement(call.currentClient(s.identity), call.pathUuid("id", "measurement"), call.receive<MeasurementUpsertDto>()))
        }
        delete("/measurements/{id}") {
            s.training.deleteMeasurement(call.currentClient(s.identity), call.pathUuid("id", "measurement"))
            call.respond(HttpStatusCode.NoContent)
        }

        // Chat (A6)
        get("/conversations") { call.respond(s.messaging.conversations(call.currentClient(s.identity))) }
    }
}

/** Shared by both parties: access is checked per relationship. */
fun Route.conversationRoutes(s: Services) = authenticate(AUTH_API) {
    route("/v1/conversations/{relationshipId}") {
        get("/messages") {
            val after = call.request.queryParameters["afterSeq"]?.toLongOrNull() ?: 0
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 200
            call.respond(s.messaging.messages(call.currentUser(s.identity), call.pathUuid("relationshipId", "conversation"), after, limit))
        }
        post("/messages") {
            call.respond(HttpStatusCode.Created, s.messaging.send(call.currentUser(s.identity), call.pathUuid("relationshipId", "conversation"), call.receive<SendMessageRequest>()))
        }
        post("/read") {
            s.messaging.markRead(call.currentUser(s.identity), call.pathUuid("relationshipId", "conversation"), call.receive<ReadRequest>().upToSeq)
            call.respond(HttpStatusCode.NoContent)
        }
    }
    webSocket("/v1/ws") {
        val user = call.currentUser(s.identity)
        val job = launch {
            s.realtime.subscribe(user.id).collect { event ->
                send(Frame.Text(ApiJson.encodeToString(com.trainingapp.contract.chat.LiveEventDto.serializer(), event)))
            }
        }
        try {
            for (frame in incoming) Unit // the socket is server → client only
        } finally {
            job.cancel()
        }
    }
}

/** Media upload (tus-style) and status. Playback links are signed and need no token. */
fun Route.mediaRoutes(s: Services) {
    authenticate(AUTH_API) {
        post("/v1/media/upload-sessions") {
            call.respond(HttpStatusCode.Created, s.media.createUploadSession(call.currentUser(s.identity), call.receive<CreateUploadSessionRequest>()))
        }
        head("/v1/media/uploads/{id}") {
            val (offset, length) = s.media.uploadOffset(call.currentUser(s.identity), call.pathUuid("id", "media"))
            call.response.header("Tus-Resumable", "1.0.0")
            call.response.header("Upload-Offset", offset.toString())
            call.response.header("Upload-Length", length.toString())
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(HttpStatusCode.OK)
        }
        patch("/v1/media/uploads/{id}") {
            val offset = call.request.headers["Upload-Offset"]?.toLongOrNull() ?: throw invalid("Upload-Offset")
            val newOffset = s.media.appendChunk(call.currentUser(s.identity), call.pathUuid("id", "media"), offset, call.receiveChannel().toInputStream())
            call.response.header("Tus-Resumable", "1.0.0")
            call.response.header("Upload-Offset", newOffset.toString())
            call.respond(HttpStatusCode.NoContent)
        }
        get("/v1/media/{id}") { call.respond(s.media.status(call.currentUser(s.identity), call.pathUuid("id", "media"))) }
        put("/v1/media/{id}/thumbnail") {
            val type = call.request.contentType().withoutParameters()
            if (type != ContentType.Image.JPEG) throw invalid("contentType")
            s.media.putThumbnail(call.currentUser(s.identity), call.pathUuid("id", "media"), call.receiveChannel().toInputStream())
            call.respond(HttpStatusCode.NoContent)
        }
        get("/v1/media/{id}/thumbnail") {
            val bytes = s.media.thumbnail(call.currentUser(s.identity), call.pathUuid("id", "media"))
            call.response.header(HttpHeaders.CacheControl, "private, max-age=300")
            call.respondBytes(bytes, ContentType.Image.JPEG)
        }
    }
    get("/v1/media/{id}/content") {
        val expires = call.request.queryParameters["exp"]?.toLongOrNull() ?: throw notFound("media")
        val signature = call.request.queryParameters["sig"] ?: throw notFound("media")
        val (file, type) = s.media.playbackFile(call.pathUuid("id", "media"), expires, signature) ?: throw notFound("media")
        call.response.header(HttpHeaders.CacheControl, "private, max-age=300")
        call.response.header(HttpHeaders.ContentType, type)
        call.respondFile(file)
    }
}

/** Provider webhooks: signature checked over the raw body, each event processed once. */
fun Route.webhookRoutes(s: Services) {
    post("/v1/webhooks/{provider}") {
        val providerName = call.parameters["provider"]
        if (providerName != s.paymentProvider.name) throw notFound("provider")
        val body = call.receiveText()
        val event = s.paymentProvider.parseWebhook(body) { call.request.headers[it] }
            ?: throw ApiException(401, ErrorCode.UNAUTHENTICATED, "bad signature")
        // Events that are not about a payment intent (e.g. Stripe's charge.*) are acknowledged and not stored.
        if (event.paymentRef != null) {
            val stored = JsonObject(mapOf("id" to JsonPrimitive(event.id), "type" to JsonPrimitive(event.type), "paymentRef" to JsonPrimitive(event.paymentRef)))
            s.billing.handleProviderEvent(providerName, event.id, event.type, event.paymentRef, stored)
        }
        call.respond(HttpStatusCode.OK, mapOf("received" to true))
    }
}

/** Copies the Google account picture in the background, once, if the user has no photo yet. Never delays the call. */
private fun ApplicationCall.copyGooglePicture(s: Services, userId: kotlin.uuid.Uuid) {
    val picture = token().picture ?: return
    application.launch { s.photos.copyGooglePicture(userId, picture) }
}

private suspend fun ApplicationCall.respondPhoto(photo: com.trainingapp.server.identity.ProfilePhoto) {
    response.header(HttpHeaders.CacheControl, "private, max-age=300")
    response.header(HttpHeaders.ETag, "\"${photo.version}\"")
    respondBytes(photo.bytes, ContentType.parse(photo.contentType))
}
