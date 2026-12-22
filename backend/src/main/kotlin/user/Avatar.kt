package user

import api.Cache
import api.Error
import features.competition.competitionsFor
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.utils.io.readRemaining
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable

/** Largest upload accepted, before it's shrunk. */
private const val MAX_UPLOAD_BYTES = 10L * 1024 * 1024

/** Most pixels an upload may decode to, so a small file can't expand into a huge image. */
private const val MAX_PIXELS = 50_000_000L

/** Side of the square every picture is stored at. */
const val AVATAR_SIZE = 384

/** Response to an upload: the new version, for the picture's URL. */
@Serializable data class AvatarResponse(val avatarVersion: Long)

/** The API as the world reaches it, for links that leave the server: `API_URL`, or production's. */
private val publicApiUrl = (System.getenv("API_URL") ?: "https://beacc.app/api").trimEnd('/')

/** A public URL of [user]'s profile picture, or null if they have none. */
fun avatarUrl(user: User): String? =
    user.avatarVersion?.let { "$publicApiUrl/avatars/${user.id}?v=$it" }

/**
 * [bytes] as the stored picture: the middle square of the image, [AVATAR_SIZE] on a side, as a
 * JPEG. Saving it afresh drops everything but the pixels, metadata such as a photo's location
 * included. A 400 if it isn't a JPEG, PNG, GIF or BMP, or decodes to too many pixels.
 */
fun avatarJpeg(bytes: ByteArray): ByteArray {
    val image = decode(bytes) ?: Error.text("picture must be a JPEG or PNG image")

    val side = minOf(image.width, image.height)
    val square = image.getSubimage((image.width - side) / 2, (image.height - side) / 2, side, side)
    return encodeJpeg(shrink(square, AVATAR_SIZE, AVATAR_SIZE))
}

/** Longest side a workout's proof photo is stored at. */
const val PHOTO_MAX_SIDE = 1600

/**
 * [bytes] as a stored proof photo: the whole image, no more than [PHOTO_MAX_SIDE] on its longer
 * side, as a JPEG. Like [avatarJpeg], saving it afresh drops its metadata, location included.
 */
fun photoJpeg(bytes: ByteArray): ByteArray {
    val image = decode(bytes) ?: Error.text("photo must be a JPEG or PNG image")
    val scale = minOf(1.0, PHOTO_MAX_SIDE.toDouble() / maxOf(image.width, image.height))
    val width = maxOf(1, (image.width * scale).toInt())
    val height = maxOf(1, (image.height * scale).toInt())
    return encodeJpeg(shrink(image, width, height))
}

private fun encodeJpeg(small: BufferedImage): ByteArray {
    val out = ByteArrayOutputStream()
    val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
    try {
        MemoryCacheImageOutputStream(out).use { stream ->
            writer.output = stream
            val params =
                writer.defaultWriteParam.apply {
                    compressionMode = ImageWriteParam.MODE_EXPLICIT
                    compressionQuality = 0.85f
                }
            writer.write(null, IIOImage(small, null, null), params)
        }
    } finally {
        writer.dispose()
    }
    return out.toByteArray()
}

/** [bytes] decoded, after checking its size from the header; null if it isn't an image. */
private fun decode(bytes: ByteArray): BufferedImage? {
    ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { input ->
        val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
        try {
            reader.input = input
            val pixels = reader.getWidth(0).toLong() * reader.getHeight(0)
            if (pixels > MAX_PIXELS) Error.text("picture is too large")
            return runCatching { reader.read(0) }.getOrNull()
        } finally {
            reader.dispose()
        }
    }
}

/**
 * [image] scaled to [width] by [height] on an opaque background, halving first while it's more than
 * twice too big: one big bilinear step skips most of the pixels and looks grainy.
 */
private fun shrink(image: BufferedImage, width: Int, height: Int): BufferedImage {
    var current = image
    var w = image.width
    var h = image.height
    while (w / 2 >= width && h / 2 >= height) {
        w /= 2
        h /= 2
        current = draw(current, w, h)
    }
    return draw(current, width, height)
}

private fun draw(image: BufferedImage, width: Int, height: Int): BufferedImage {
    val out = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val g = out.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        // A transparent PNG goes onto white rather than JPEG's black.
        g.color = Color.WHITE
        g.fillRect(0, 0, width, height)
        g.drawImage(image, 0, 0, width, height, null)
    } finally {
        g.dispose()
    }
    return out
}

/**
 * The picture in this multipart upload as it's stored: its first file, at most [MAX_UPLOAD_BYTES],
 * through [avatarJpeg]. A 400 if it's too big, absent or not an image.
 */
internal suspend fun RoutingCall.receivePictureJpeg(): ByteArray =
    withContext(Dispatchers.IO) { avatarJpeg(receivePicture()) }

/** The first file in the multipart upload, up to [MAX_UPLOAD_BYTES]; a 400 if too big or absent. */
private suspend fun RoutingCall.receivePicture(): ByteArray =
    receiveUpload().file ?: Error.text("missing picture")

/** A multipart upload: its form fields by name, and its files in the order they came. */
class Upload(val fields: Map<String, String>, val files: List<ByteArray>) {
    /** Its first file, if it has one. */
    val file: ByteArray?
        get() = files.firstOrNull()
}

/**
 * A multipart upload with files of at most [MAX_UPLOAD_BYTES] each; a 400 if one is too big. With
 * the default of one file, any after the first are ignored; with more allowed, going past
 * [maxFiles] is a 400.
 */
internal suspend fun RoutingCall.receiveUpload(maxFiles: Int = 1): Upload {
    val files = mutableListOf<ByteArray>()
    val fields = mutableMapOf<String, String>()
    receiveMultipart(formFieldLimit = MAX_UPLOAD_BYTES + 1).forEachPart { part ->
        if (part is PartData.FileItem) {
            if (files.size < maxFiles) {
                val bytes = part.provider().readRemaining(MAX_UPLOAD_BYTES + 1).readByteArray()
                if (bytes.size > MAX_UPLOAD_BYTES) {
                    part.dispose()
                    Error.text("picture must be at most 10 MB")
                }
                files += bytes
            } else if (maxFiles > 1) {
                part.dispose()
                Error.text("at most $maxFiles photos")
            }
        }
        if (part is PartData.FormItem) part.name?.let { fields[it] = part.value }
        part.dispose()
    }
    return Upload(fields, files)
}

/** Every cached view that shows [userID]'s picture or name. */
internal suspend fun invalidateViewsOf(userID: UUID) {
    competitionsFor(userID).forEach { Cache.invalidateCompetition(it.id) }
    Cache.invalidateUser(userID)
}

fun Route.avatarRoutes() {
    authenticate("jwt") {
        // PUT /api/user/avatar: multipart with the picture as its file.
        put("/user/avatar") {
            val userID = call.principal<JWTPrincipal>()!!.subject?.let(UUID::fromString)
                ?: Error.text("invalid token")

            val jpeg = call.receivePictureJpeg()
            val version = System.currentTimeMillis()
            withContext(Dispatchers.IO) { Images.storage.put(ImageKind.AVATAR, userID, jpeg) }
            if (!setAvatarVersion(userID, version)) Error.notFound("user")
            invalidateViewsOf(userID)
            call.respond(AvatarResponse(version))
        }

        delete("/user/avatar") {
            val userID = call.principal<JWTPrincipal>()!!.subject?.let(UUID::fromString)
                ?: Error.text("invalid token")

            if (!setAvatarVersion(userID, null)) Error.notFound("user")
            withContext(Dispatchers.IO) { Images.storage.delete(ImageKind.AVATAR, userID) }
            invalidateViewsOf(userID)
            call.respond(HttpStatusCode.NoContent)
        }
    }

    // GET /api/avatars/{userID}?v={avatarVersion} and /api/images/competitions/{id}?v={version}.
    // Open, so an <Image> can load them without a token; the IDs are only known to those who share
    // a competition. With the version the URL changes on every upload, so it's cached for good.
    get("/avatars/{id}") { call.respondImage(ImageKind.AVATAR) }
    get("/images/competitions/{id}") { call.respondImage(ImageKind.COMPETITION) }
    // A workout's proof photo, by its own random ID: only those who can see the card learn it, and
    // a new photo gets a new ID, so it's cached for good too.
    get("/images/workouts/{id}") { call.respondImage(ImageKind.WORKOUT, immutable = true) }
    // A written update's or a comment's photo, the same way.
    get("/images/posts/{id}") { call.respondImage(ImageKind.POST, immutable = true) }
}

/**
 * The stored picture of [kind] for the `id` in the path. A plain 404 if there isn't one, rather
 * than the JSON API's 400: it's an image URL.
 */
private suspend fun RoutingCall.respondImage(kind: ImageKind, immutable: Boolean = false) {
    val id = parameters["id"]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
    val jpeg = id?.let { withContext(Dispatchers.IO) { Images.storage.get(kind, it) } }
    if (jpeg == null) {
        respond(HttpStatusCode.NotFound)
        return
    }
    val versioned = immutable || request.queryParameters["v"] != null
    response.header(
        HttpHeaders.CacheControl,
        if (versioned) "public, max-age=31536000, immutable" else "no-cache",
    )
    respondBytes(jpeg, ContentType.Image.JPEG)
}
