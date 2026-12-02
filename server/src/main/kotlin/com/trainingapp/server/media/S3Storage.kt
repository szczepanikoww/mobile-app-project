package com.trainingapp.server.media

import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.core.sync.ResponseTransformer
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/**
 * Where media bytes live (docs/plans/real-device.md §2.3). Without [bucket] they stay on the local disk, which on ECS
 * Fargate is lost on every deployment; with it they go to that private S3 bucket. Credentials come from the default
 * AWS chain (on ECS: the task role, which may only use this bucket).
 */
data class MediaBucket(val bucket: String, val region: String) {
    companion object {
        /** `MEDIA_BUCKET` switches S3 on; the region is `AWS_REGION` (set by ECS) or Frankfurt. */
        fun fromEnv(env: Map<String, String>): MediaBucket? =
            env["MEDIA_BUCKET"]?.trim()?.takeIf { it.isNotEmpty() }?.let {
                MediaBucket(it, env["AWS_REGION"]?.takeIf { r -> r.isNotBlank() } ?: env["AWS_DEFAULT_REGION"]?.takeIf { r -> r.isNotBlank() } ?: "eu-central-1")
            }
    }
}

/** The handful of object calls the storages need, so they can be tested without AWS. Keys are opaque (`media/<id>`). */
interface BlobStore {
    /** Size in bytes, or null when the object does not exist. */
    fun size(key: String): Long?
    fun upload(key: String, file: File)
    /** Writes the object to [target]; false when it does not exist. */
    fun download(key: String, target: File): Boolean
    fun open(key: String): InputStream?
    fun delete(key: String)

    companion object {
        private val clients = ConcurrentHashMap<MediaBucket, BlobStore>()

        /** One client per bucket for the whole process: the client and trainer media services share it. */
        fun s3(bucket: MediaBucket): BlobStore = clients.computeIfAbsent(bucket) { AwsS3BlobStore(it) }
    }
}

private class AwsS3BlobStore(private val target: MediaBucket) : BlobStore {
    private val client: S3Client = S3Client.builder()
        .region(Region.of(target.region))
        .httpClientBuilder(UrlConnectionHttpClient.builder())
        .build()

    private fun <T> orNullIfMissing(block: () -> T): T? = try {
        block()
    } catch (e: S3Exception) {
        if (e.statusCode() == 404) null else throw e
    }

    override fun size(key: String): Long? = orNullIfMissing {
        client.headObject(HeadObjectRequest.builder().bucket(target.bucket).key(key).build()).contentLength()
    }

    override fun upload(key: String, file: File) {
        client.putObject(PutObjectRequest.builder().bucket(target.bucket).key(key).build(), RequestBody.fromFile(file))
    }

    override fun download(key: String, target: File): Boolean = orNullIfMissing {
        Files.deleteIfExists(target.toPath())
        client.getObject(GetObjectRequest.builder().bucket(this.target.bucket).key(key).build(), ResponseTransformer.toFile(target.toPath()))
        true
    } ?: false

    override fun open(key: String): InputStream? = orNullIfMissing {
        client.getObject(GetObjectRequest.builder().bucket(target.bucket).key(key).build())
    }

    override fun delete(key: String) {
        client.deleteObject(DeleteObjectRequest.builder().bucket(target.bucket).key(key).build())
    }
}

/**
 * [ObjectStorage] on S3. S3 cannot append, so a resumable upload grows in a local staging file and goes to S3 in one
 * piece on [commit]. A task restart in the middle of an upload loses only the staging file: the app asks for the
 * offset again, gets 0 and sends the file again. Reads that need a [File] (duration check, playback) use a local cache
 * of at most [cacheLimitBytes].
 */
class S3ObjectStorage(
    private val blobs: BlobStore,
    root: String,
    private val cacheLimitBytes: Long = 2L * 1024 * 1024 * 1024,
) : ObjectStorage {
    private val staging = LocalDiskStorage(File(root, "staging").path)
    private val cache = File(root, "cache").absoluteFile.also { it.mkdirs() }

    private fun cached(key: String): File {
        ObjectStorage.requireValidKey(key)
        return File(cache, key.replace('/', '_'))
    }

    override fun size(key: String): Long? = staging.size(key) ?: blobs.size(key)

    override fun append(key: String, offset: Long, bytes: InputStream, maxBytes: Long): Long =
        staging.append(key, offset, bytes, maxBytes)

    override fun commit(key: String) {
        val file = staging.file(key) ?: return
        try {
            blobs.upload(key, file)
        } catch (e: Exception) {
            // Forget the bytes, so the app's next offset query answers 0 and it uploads again.
            staging.delete(key)
            throw e
        }
        cached(key).delete()
        staging.delete(key)
    }

    @Synchronized
    override fun file(key: String): File? {
        staging.file(key)?.let { return it }
        val target = cached(key)
        if (target.exists()) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }
        val temp = File(cache, "${target.name}.part")
        if (!blobs.download(key, temp)) return null
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        trimCache(keep = target)
        return target
    }

    override fun read(key: String, maxBytes: Int): ByteArray? =
        staging.read(key, maxBytes) ?: blobs.open(key)?.use { it.readNBytes(maxBytes) }

    override fun delete(key: String) {
        staging.delete(key)
        cached(key).delete()
        blobs.delete(key)
    }

    /** Oldest first, until the cache fits its limit again. */
    private fun trimCache(keep: File) {
        val files = cache.listFiles { f -> f.isFile && !f.name.endsWith(".part") }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= cacheLimitBytes) break
            if (f == keep) continue
            total -= f.length()
            f.delete()
        }
    }
}

/** [MediaStorage] on S3: the upload is checked against its size limit in a temporary file, then stored in one piece. */
class S3MediaStorage(private val blobs: BlobStore, tempDir: String) : MediaStorage {
    private val temp = File(tempDir).absoluteFile.also { it.mkdirs() }

    override fun write(key: String, input: InputStream, maxBytes: Long): Long {
        val file = Files.createTempFile(temp.toPath(), "upload-", ".part").toFile()
        try {
            var total = 0L
            file.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw TooLargeException()
                    out.write(buffer, 0, n)
                }
            }
            blobs.upload(key, file)
            return total
        } finally {
            file.delete()
        }
    }

    override fun read(key: String): InputStream? = blobs.open(key)

    override fun exists(key: String): Boolean = blobs.size(key) != null
}
