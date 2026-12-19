package com.anoncracy.android

import android.content.Context
import coil.ImageLoader
import coil.request.CachePolicy
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal data class PostImage(
    val preview: String,
    val full: String,
    val alt: String,
    val caption: String,
)

internal data class Post(
    val id: Int,
    val community: String,
    val communityId: Int,
    val authorId: Int,
    val viewerIsAuthor: Boolean,
    val sensitive: Boolean,
    val protectShareTitle: Boolean,
    val title: String,
    val body: String,
    val images: List<PostImage>,
    val author: String,
    val authorIsModerator: Boolean,
    val vote: Vote,
    val bookmarked: Boolean,
    val article: ArticleLink?,
    val poll: JSONObject?,
    val reactions: JSONObject?,
    val commentCount: Int = 0,
    val createdAt: String = "",
    val federationPublishable: Boolean = false,
    val deleted: Boolean = false,
    val markedByModerator: Boolean = false,
)

internal data class FeedPage(val posts: List<Post>, val next: String?, val sort: String, val rawCount: Int, val lastDate: String)

internal data class Member(
    val id: Int,
    val name: String,
    val verifiedSession: Boolean,
    val emailVerified: Boolean,
    val siteAdmin: Boolean = false,
    val sensitiveChoice: SensitiveChoice = SensitiveChoice.Hide,
)

internal data class Comment(
    val id: Int,
    val editedAt: String?,
    val authorId: Int,
    val author: String,
    val authorIsModerator: Boolean,
    val body: String,
    val hasReplies: Boolean,
    val vote: Vote,
    val visible: Boolean,
    val reactions: JSONObject?,
)

internal data class Comments(val comments: List<Comment>, val next: String?)

internal data class Discussion(
    val post: Post,
    val roots: Comments,
    val branches: Map<Int, Comments>,
)

internal data class CommentContext(val post: Post, val comment: Comment, val ancestors: List<Comment>, val nextParent: Int?)

internal class HttpFailure(val status: Int) : IOException("Request failed ($status)")

internal class PublicReader(context: Context, base: String) {
    private val origin = base.toHttpUrl()
    val vault = Vault(context, if (origin.isHttps) "anon-member-v1" else "anon-qa-v1")
    val jar = SessionJar(origin, vault)
    private val client =
        OkHttpClient.Builder()
            .cookieJar(jar)
            .addInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                val api = url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port &&
                    url.encodedPath.startsWith("/api/v1/")
                chain.proceed(if (api) request.newBuilder().header("X-Anoncracy-Federation", "1").build() else request)
            }
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    val images =
        ImageLoader.Builder(context)
            .okHttpClient(client)
            .diskCachePolicy(CachePolicy.DISABLED)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .build()

    internal suspend fun call(
        path: String,
        query: Map<String, String> = emptyMap(),
        body: JSONObject? = null,
        method: String = "POST",
        arrayResponse: Boolean = false,
        emptyPost: Boolean = false,
    ): JSONObject =
        withContext(Dispatchers.IO) {
            val url =
                origin
                    .newBuilder()
                    .addPathSegments("api/v1/$path")
                    .apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }
                    .build()
            val request = Request.Builder().url(url).header("Accept", "application/json")
            if (path == "posts" && body != null) request.header("Prefer", "respond-async")
            if (body != null || emptyPost) {
                request.header("Origin", origin.toString().trimEnd('/'))
                jar.loadForRequest(url)
                    .find { it.name == "csrf_token" }
                    ?.let { request.header("X-CSRF-Token", it.value) }
                request.method(
                    method,
                    body?.toString()?.toRequestBody("application/json".toMediaType()) ?: ByteArray(0).toRequestBody(),
                )
            }
            client.newCall(request.build()).execute().use {
                if (!it.isSuccessful) throw HttpFailure(it.code)
                val data = it.body?.string().orEmpty()
                if (arrayResponse) JSONObject().put("items", JSONArray(data))
                else if (data.isBlank()) JSONObject() else JSONObject(data)
            }
        }

    suspend fun markNSFW(member: Member, post: Post): String {
        require(member.canMarkNSFW(post))
        val seats = call("me/moderating", arrayResponse = true).getJSONArray("items").objects()
        val moderates = seats.map { it.getInt("community_id") }.contains(post.communityId)
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val result = if (moderates) call(
            "communities/${post.communityId}/mod/posts/${post.id}/marks",
            body = JSONObject().put("is_sensitive", true), method = "PUT"
        ) else call("site/content/post/${post.id}/nsfw", emptyPost = true)
        require(result.getInt("post_id") == post.id)
        val message = result.text("message").takeIf { it.isNotBlank() }
        if (moderates && result.optBoolean("held")) return message ?: "Held for moderation. The mark is pending."
        require(result.getBoolean("is_sensitive"))
        return message ?: if (moderates && result.optJSONArray("changed")?.length() == 0)
            "This post is already marked NSFW." else "Post marked NSFW."
    }

    suspend fun uploadImage(
        context: Context,
        uri: android.net.Uri,
        purpose: String? = null,
    ): String =
        withContext(Dispatchers.IO) {
            require(uri.scheme == "content")
            val mime = context.contentResolver.getType(uri)
            val ext =
                mapOf(
                    "image/jpeg" to "jpg",
                    "image/png" to "png",
                    "image/webp" to "webp",
                    "image/gif" to "gif",
                )[mime] ?: throw IOException("Choose a JPEG, PNG, WebP or GIF")
            val data = java.io.ByteArrayOutputStream()
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(16384)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (data.size() + n > 10 * 1024 * 1024) throw IOException("Image exceeds 10 MB")
                    data.write(buffer, 0, n)
                }
            } ?: throw IOException("Image unavailable")
            val url =
                origin
                    .newBuilder()
                    .addPathSegments("api/v1/uploads")
                    .apply {
                        purpose?.let {
                            require(it == "icon" || it == "banner")
                            addQueryParameter("purpose", it)
                        }
                    }
                    .build()
            val token =
                jar.loadForRequest(url).firstOrNull { it.name == "csrf_token" }
                    ?: throw IOException("Sign in again")
            val body =
                MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart(
                        "file",
                        "image.$ext",
                        data.toByteArray().toRequestBody(mime!!.toMediaType()),
                    )
                    .build()
            val request =
                Request.Builder()
                    .url(url)
                    .header("Origin", origin.toString().trimEnd('/'))
                    .header("X-CSRF-Token", token.value)
                    .post(body)
                    .build()
            client.newCall(request).execute().use {
                if (!it.isSuccessful) throw HttpFailure(it.code)
                JSONObject(it.body?.string().orEmpty()).getString("url")
            }
        }

    fun history(member: Member?): List<Int> {
        val array = JSONArray(vault.get("recent-" + (member?.id ?: "guest")) ?: "[]")
        return (0 until array.length()).map { array.getInt(it) }
    }

    fun storeHistory(member: Member?, ids: List<Int>) {
        vault.put(
            "recent-" + (member?.id ?: "guest"),
            if (ids.isEmpty()) null else JSONArray(ids.distinct().take(30)).toString(),
        )
    }

    private fun JSONObject.member() =
        Member(
            getInt("user_id"),
            getString("user_name"),
            optJSONObject("second_factor")?.optBoolean("session_verified", true) != false,
            optBoolean("is_verified"),
            optBoolean("is_site_admin"),
            sensitiveChoice(),
        )

    suspend fun restore() = call("auth/me").member()

    suspend fun register(details: JSONObject): Member {
        jar.clear()
        jar.remember = true
        return call("auth/register", body = details).member()
    }

    suspend fun login(user: String, password: String, remember: Boolean): Member {
        jar.clear()
        jar.remember = remember
        return call(
                "auth/login",
                body =
                    JSONObject()
                        .put("username", user.trim())
                        .put("password", password)
                        .put("remember_me", remember),
            )
            .member()
    }

    suspend fun verify(code: String, recovery: Boolean) =
        call(
                "auth/second-factor/" + if (recovery) "recovery" else "verify",
                body = JSONObject().put("code", code.trim()),
            )
            .member()

    suspend fun logout() {
        try {
            call("auth/logout", body = JSONObject())
        } catch (e: HttpFailure) {
            if (e.status != 401) throw e
        }
        jar.clear()
    }

    private fun JSONObject.text(key: String) = if (isNull(key)) "" else getString(key)

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    internal fun JSONObject.visible(choice: SensitiveChoice = SensitiveChoice.Hide) =
        listOf(
                "is_deleted",
                "is_filtered",
                "held",
                "removed_by_site",
                "is_spoiler",
                "spoiler_by_mod",
            )
            .none { optBoolean(it) } &&
            (choice != SensitiveChoice.Hide || !isMature())

    fun imagePreview(raw: String): String? = media(raw)

    private fun media(raw: String, size: String = "feed"): String? {
        val path = origin.resolve(raw)?.encodedPath ?: return null
        val upload = Regex("/api/v1/media/images/[a-f0-9]{48}\\.webp").matches(path)
        if (
            !upload &&
                !Regex(
                        "/api/v1/media/previews/v1/links/[0-9]{1,10}-[a-f0-9]{24}(?:-feed\\.webp|-card\\.jpg|\\.webp)"
                    )
                    .matches(path)
        )
            return null
        return origin
            .newBuilder()
            .encodedPath(path)
            .apply { if (upload) addQueryParameter("size", size) }
            .build()
            .toString()
    }

    internal fun JSONObject.post(): Post {
        val urls = optJSONArray("image_urls") ?: JSONArray()
        val descriptions = items("image_descriptions").associateBy { it.string("url") }
        val photos =
            (0 until urls.length()).mapNotNull {
                val raw = urls.optString(it)
                val preview = media(raw) ?: return@mapNotNull null
                val metadata = descriptions[raw]
                PostImage(
                    preview,
                    media(raw, "full") ?: preview,
                    metadata?.string("alt_text").orEmpty(),
                    metadata?.string("caption").orEmpty(),
                )
            }
        val article = articleLink()
        val metadata = optJSONObject("link")
        val preview = if (article?.ready == true && !optBoolean("is_spoiler")) {
            val path = metadata?.string("image_url").orEmpty().ifBlank {
                metadata?.optJSONObject("embed")?.string("poster_url").orEmpty()
            }
            media(path)?.let { PostImage(it, it, metadata?.string("image_alt").orEmpty(), "") }
        } else null
        return Post(
            getInt("post_id"),
            optJSONObject("community")?.text("community_name").orEmpty(),
            optInt("community_id", optJSONObject("community")?.optInt("community_id") ?: 0),
            optInt("author_id"),
            optBoolean("viewer_is_author"),
            isMature(),
            !visible(),
            getString("title"),
            text("content").ifBlank { text("excerpt_plain") },
            photos.ifEmpty { listOfNotNull(preview) },
            if (optBoolean("is_anonymous")) ""
            else optJSONObject("author")?.text("user_name").orEmpty(),
            visible(SensitiveChoice.Show) && !optBoolean("is_anonymous") && optBoolean("author_is_moderator"),
            vote(),
            optBoolean("is_bookmarked"),
            article,
            optJSONObject("poll"),
            optJSONObject("reactions"),
            optInt("comment_count"),
            text("created_at"),
            visible() && !optBoolean("is_sensitive") && optBoolean("federation_publishable"),
            optBoolean("is_deleted"), optBoolean("sensitive_by_mod"),
        )
    }

    // The startup request overlaps session restore. Decode rows only when that session is known.
    inner class FeedResponse(private val page: JSONObject, private val fallback: String) {
        fun forViewer(member: Member?) = FeedPage(
            page.getJSONArray("items").objects().filter { it.visible(member.nsfw) }.map { it.post() },
            page.text("next_cursor").ifBlank { null },
            page.text("sort").ifBlank { fallback },
            page.getJSONArray("items").length(),
            page.items().lastOrNull()?.string("created_at").orEmpty(),
        )
    }

    suspend fun feed(cursor: String?, mode: String, effectiveSort: String?, previous: List<Post>): FeedResponse {
        val fallback = if (mode == "Popular") "hot" else "best"
        val order = effectiveSort ?: fallback
        val q = mutableMapOf("limit" to if (cursor == null) "16" else "30")
        if (mode != "Popular") q["following"] = "true"
        if (mode == "Home") q["home_fill"] = "true"
        if (cursor == null) q["default_sort"] = fallback
        else {
            q["sort"] = order
            q["cursor"] = cursor
            if (order !in listOf("new", "saved", "relevance")) {
                val seen = previous.map { it.id }.filter { it in 1..999999999 }.takeLast(200)
                if (seen.isNotEmpty()) q["after_ids"] = seen.joinToString(",")
            }
        }
        return FeedResponse(call("feed", q), order)
    }

    private fun JSONObject.comment(): Comment {
        val visible = visible()
        return Comment(
            getInt("comment_id"),
            text("edited_at").ifBlank { null },
            optInt("author_id"),
            if (visible && !optBoolean("is_anonymous"))
                optJSONObject("author")?.text("user_name").orEmpty()
            else "",
            visible && !optBoolean("is_anonymous") && optBoolean("author_is_moderator"),
            if (visible) text("content") else "[Unavailable]",
            optBoolean("has_replies"),
            vote(),
            visible,
            if (visible) optJSONObject("reactions") else null,
        )
    }

    private fun JSONObject.comments() =
        Comments(getJSONArray("items").objects().map { it.comment() }, text("next_cursor").ifBlank { null })

    suspend fun commentContext(postId: Int?, commentId: Int, member: Member?): CommentContext {
        val context = call("comments/$commentId/context")
        val post = context.getJSONObject("post")
        val comment = context.getJSONObject("comment")
        if (post.optInt("post_id") <= 0 || (postId != null && post.optInt("post_id") != postId) || comment.optInt("comment_id") != commentId ||
            !post.visible(member.nsfw) || !comment.visible(member.nsfw)) throw IOException("Comment unavailable")
        return CommentContext(
            post.post(), comment.comment(), context.items("ancestors").map { it.comment() },
            context.optInt("next_parent_id").takeIf { it > 0 },
        )
    }

    suspend fun discussion(id: Int, sort: String, member: Member?): Discussion {
        val post = call("posts/$id")
        if (!post.visible(member.nsfw)) throw IOException("Discussion unavailable")
        val tree = call("posts/$id/comment-tree", mapOf("sort" to sort, "limit" to "30"))
        return Discussion(
            post.post(),
            tree.getJSONObject("roots").comments(),
            tree.getJSONArray("branches").objects().associate {
                it.getInt("parent_id") to it.comments()
            },
        )
    }

    suspend fun more(id: Int, parent: Int?, cursor: String?, sort: String = "best"): Comments {
        val query = mutableMapOf("sort" to sort, "limit" to "30")
        parent?.let { query["parent_id"] = it.toString() }
        cursor?.let { query["cursor"] = it }
        return call("posts/$id/comments", query).comments()
    }

    suspend fun reply(post: Int, parent: Int?, text: String, key: String): String {
        val result =
            call(
                "posts/$post/comments",
                body =
                    JSONObject()
                        .put("content", text)
                        .put("parent_id", parent)
                        .put("client_key", key),
            )
        if (result.has("comment_id")) return "Reply posted"
        if (result.has("id") && result.has("state"))
            return result.optString("message", "Reply submitted")
        throw IOException("Unrecognized submission response")
    }
}
