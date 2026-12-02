package com.trainingapp.server

import com.trainingapp.server.media.BlobStore
import com.trainingapp.server.media.MediaBucket
import com.trainingapp.server.media.S3MediaStorage
import com.trainingapp.server.media.S3ObjectStorage
import com.trainingapp.server.media.TooLargeException
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The S3 storages against an in-memory bucket: what reaches S3, when, and what survives a lost local disk. */
class S3StorageTest {
    private class MemoryBlobs : BlobStore {
        val objects = mutableMapOf<String, ByteArray>()
        var downloads = 0
        var failUploads = false

        override fun size(key: String) = objects[key]?.size?.toLong()
        override fun upload(key: String, file: File) {
            if (failUploads) error("S3 unavailable")
            objects[key] = file.readBytes()
        }
        override fun download(key: String, target: File): Boolean {
            val bytes = objects[key] ?: return false
            downloads++
            target.writeBytes(bytes)
            return true
        }
        override fun open(key: String): InputStream? = objects[key]?.inputStream()
        override fun delete(key: String) { objects.remove(key) }
    }

    private val blobs = MemoryBlobs()
    private val root = Files.createTempDirectory("s3-storage-test").toFile()
    private val key = "media/${UUID.randomUUID()}"
    private val video = ByteArray(300) { it.toByte() }

    private fun storage(cacheLimit: Long = 1_000_000) = S3ObjectStorage(blobs, root.path, cacheLimit)

    @Test
    fun `chunks stay local until commit, then the whole object is in S3 and served from the cache`() {
        val storage = storage()
        assertEquals(100, storage.append(key, 0, video.copyOfRange(0, 100).inputStream(), 300))
        assertEquals(300, storage.append(key, 100, video.copyOfRange(100, 300).inputStream(), 300))
        assertTrue(blobs.objects.isEmpty())
        assertEquals(300, storage.size(key))

        storage.commit(key)
        assertContentEquals(video, blobs.objects[key])
        assertEquals(300, storage.size(key))

        assertContentEquals(video, storage.file(key)!!.readBytes())
        storage.file(key)
        assertEquals(1, blobs.downloads)
    }

    @Test
    fun `a new task with an empty disk still finds committed objects`() {
        storage().apply { append(key, 0, video.inputStream(), 300); commit(key) }
        root.deleteRecursively()

        val fresh = storage()
        assertEquals(300, fresh.size(key))
        assertContentEquals(video, fresh.file(key)!!.readBytes())
        assertContentEquals(video.copyOf(10), fresh.read(key, 10))
    }

    @Test
    fun `a failed upload to S3 forgets the bytes so the app sends the file again`() {
        val storage = storage()
        storage.append(key, 0, video.inputStream(), 300)
        blobs.failUploads = true
        assertFailsWith<IllegalStateException> { storage.commit(key) }
        assertNull(storage.size(key))
    }

    @Test
    fun `delete removes the object everywhere`() {
        val storage = storage()
        storage.append(key, 0, video.inputStream(), 300)
        storage.commit(key)
        storage.file(key)
        storage.delete(key)
        assertNull(storage.size(key))
        assertNull(storage.file(key))
    }

    @Test
    fun `the cache drops the least recently used files past its limit`() {
        val storage = storage(cacheLimit = 400)
        val keys = List(3) { "media/${UUID.randomUUID()}" }
        for (k in keys) storage.append(k, 0, video.inputStream(), 300).also { storage.commit(k) }
        keys.forEach { storage.file(it) }
        val cached = File(root, "cache").listFiles()!!.filter { it.isFile }
        assertEquals(1, cached.size)
        assertEquals(keys.last().replace('/', '_'), cached.single().name)
    }

    @Test
    fun `trainer uploads go to S3 in one piece and respect the size limit`() {
        val storage = S3MediaStorage(blobs, root.path)
        assertEquals(300, storage.write(key, video.inputStream(), 300))
        assertTrue(storage.exists(key))
        assertContentEquals(video, storage.read(key)!!.readBytes())

        val other = "media/${UUID.randomUUID()}"
        assertFailsWith<TooLargeException> { storage.write(other, video.inputStream(), 299) }
        assertTrue(!storage.exists(other))
    }

    @Test
    fun `MEDIA_BUCKET switches S3 on, with the region from ECS or Frankfurt`() {
        assertNull(MediaBucket.fromEnv(emptyMap()))
        assertEquals(MediaBucket("b", "eu-central-1"), MediaBucket.fromEnv(mapOf("MEDIA_BUCKET" to "b")))
        assertEquals(MediaBucket("b", "eu-west-1"), MediaBucket.fromEnv(mapOf("MEDIA_BUCKET" to "b", "AWS_REGION" to "eu-west-1")))
    }
}
