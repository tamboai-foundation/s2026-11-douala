@file:OptIn(ExperimentalJsExport::class)

package ai.tambo.foundation.ngoma.moduls.publications

import ai.tambo.foundation.ngoma.NGomaCore
import ai.tambo.foundation.ngoma.models.publications.Comment
import ai.tambo.foundation.ngoma.models.publications.CommentLike
import ai.tambo.foundation.ngoma.models.publications.Like
import ai.tambo.foundation.ngoma.models.publications.Media
import ai.tambo.foundation.ngoma.models.publications.Post
import ai.tambo.foundation.ngoma.models.utilisateurs.User
import ai.tambo.foundation.ngoma.moduls.utilisateurs.all
import ai.tambo.foundation.ngoma.moduls.utilisateurs.arr
import ai.tambo.foundation.ngoma.moduls.utilisateurs.error
import ai.tambo.foundation.ngoma.moduls.utilisateurs.guard
import ai.tambo.foundation.ngoma.moduls.utilisateurs.n
import ai.tambo.foundation.ngoma.moduls.utilisateurs.notReady
import ai.tambo.foundation.ngoma.moduls.utilisateurs.now
import ai.tambo.foundation.ngoma.moduls.utilisateurs.obj
import ai.tambo.foundation.ngoma.moduls.utilisateurs.refId
import ai.tambo.foundation.ngoma.moduls.utilisateurs.rows
import ai.tambo.tmodeler.ms.ext.delete
import ai.tambo.tmodeler.ms.ext.save
import ai.tambo.tmodeler.scheduler.TGate
import ai.tambo.tmodeler.scheduler.TmsScope
import kotlin.js.ExperimentalJsExport
import kotlin.js.JsExport
import kotlin.js.JsName

private fun checkReady(): String? = if (!NGomaCore.ready_) error("NOT_READY") else null

/** RG-F3 : taille maximale d'une photo ou d'une vidéo enregistrée sans serveur (500 Ko). */
private const val MAX_MEDIA_BYTES = 500L * 1024

/** Erreur inattendue : renvoie le code et le détail de l'exception (affichés dans la console par bridge.ts). */
private fun fail(code: String, e: Throwable): String {
    println("[NGoma] $code : $e")
    return obj("error" to code, "detail" to e.toString(), "trace" to e.stackTraceToString().take(600))
}

private fun findPost(postId: String): Post? {
    val pid = postId.toLongOrNull() ?: return null
    return all(Post.tms).firstOrNull { it._id_ == pid }
}

private fun findComment(commentId: String): Comment? {
    val cid = commentId.toLongOrNull() ?: return null
    return all(Comment.tms).firstOrNull { it._id_ == cid }
}

private fun findActiveUser(userId: String): User? {
    val uid = userId.toLongOrNull() ?: return null
    return all(User.tms).firstOrNull { it._id_ == uid && !it.deleted_ }
}

// =============================================================================
// Publications
// =============================================================================

/** Fil : publications de tous les utilisateurs, la plus récente en premier (RG-P4). */
@JsExport
@JsName("ngomaPosts")
fun ngomaPosts(): String {
    checkReady()?.let { return it }
    return try {
        feedJson { true }
    } catch (e: Throwable) { fail("READ_FAILED", e) }
}

/** Publications d'un utilisateur, pour son profil (RG-P5). */
@JsExport
@JsName("ngomaUserPosts")
fun ngomaUserPosts(authorId: String): String {
    checkReady()?.let { return it }
    return try {
        val aid = authorId.toLongOrNull() ?: return error("INVALID_ID")
        feedJson { refId(it.author) == aid }
    } catch (e: Throwable) { fail("READ_FAILED", e) }
}

/**
 * Publie une légende seule.
 * RG-P1 : au moins une légende ou un média. L'envoi du fichier (photo ou vidéo) n'est pas encore
 * branché : sans média, la légende est donc obligatoire.
 */
@JsExport
@JsName("ngomaCreatePost")
fun ngomaCreatePost(authorId: String, caption: String, mediaType: String, mediaData: String, sizeBytes: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("CREATE_FAILED") { createPost(authorId, caption, mediaType, mediaData, sizeBytes) }) }
}

context(TmsScope)
private fun createPost(authorId: String, caption: String, mediaType: String, mediaData: String, sizeBytes: String): String {
    val hasMedia = mediaData.isNotBlank()
    if (!hasMedia && caption.isBlank()) return error("CAPTION_REQUIRED")             // RG-P1
    if (hasMedia && mediaType !in setOf("image", "video")) return error("INVALID_MEDIA_TYPE") // RG-F2
    val size = sizeBytes.toLongOrNull() ?: 0L
    if (hasMedia && size > MAX_MEDIA_BYTES) return error("MEDIA_TOO_LARGE")       // RG-F3
    val author = findActiveUser(authorId) ?: return error("USER_NOT_FOUND")
    val post = Post().apply {
        author_      = author
        caption_     = caption.trim()
        publishedAt_ = now()
    }
    if (hasMedia) {
        val media = Media().apply {
            dataUrl_      = mediaData
            type_      = mediaType
            sizeBytes_ = size
        }
        Media.tms.save(media)
        post.media_ = media
    }
    Post.tms.save(post)
    return obj("ok" to true, "id" to post._id_.toString())
}

/** Contenu d'un média (data URL), lu seulement au moment de l'afficher (RG-F5). */
@JsExport
@JsName("ngomaMediaData")
fun ngomaMediaData(mediaId: String): String {
    checkReady()?.let { return it }
    return try {
        val mid   = mediaId.toLongOrNull() ?: return error("INVALID_ID")
        val media = all(Media.tms).firstOrNull { it._id_ == mid } ?: return error("NOT_FOUND")
        obj("type" to media.type_, "data" to media.dataUrl_)
    } catch (e: Throwable) { fail("READ_FAILED", e) }
}

/** Média réellement présent sur une publication (une relation vide peut renvoyer null ou une instance vide). */
private fun mediaOf(post: Post): Media? = n { post.media_ }?.takeIf { it.dataUrl_.isNotEmpty() }

/**
 * Modifie la légende (RG-P6) : seul l'auteur ; une publication sans média garde une légende non vide.
 */
@JsExport
@JsName("ngomaEditPost")
fun ngomaEditPost(postId: String, authorId: String, newCaption: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("UPDATE_FAILED") { editPost(postId, authorId, newCaption) }) }
}

context(TmsScope)
private fun editPost(postId: String, authorId: String, newCaption: String): String {
    val post = findPost(postId) ?: return error("NOT_FOUND")
    if (n { post.author_?._id_ }?.toString() != authorId) return error("FORBIDDEN")
    val hasMedia = mediaOf(post) != null
    if (!hasMedia && newCaption.isBlank()) return error("CAPTION_REQUIRED")
    post.caption_ = newCaption.trim()
    post.edited_  = true
    Post.tms.save(post)
    return obj("ok" to true)
}

/** Supprime une publication et tout ce qui y est rattaché (RG-P7) ; seul l'auteur. */
@JsExport
@JsName("ngomaDeletePost")
fun ngomaDeletePost(postId: String, authorId: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("DELETE_FAILED") { deletePost(postId, authorId) }) }
}

context(TmsScope)
private fun deletePost(postId: String, authorId: String): String {
    val post = findPost(postId) ?: return error("NOT_FOUND")
    if (n { post.author_?._id_ }?.toString() != authorId) return error("FORBIDDEN")
    deletePostCascade(post)
    return obj("ok" to true)
}

/** RG-P7 : likes, commentaires et réponses, likes de ces commentaires, média, puis la publication. */
context(TmsScope)
internal fun deletePostCascade(post: Post) {
    val pid = post._id_
    all(Like.tms).filter { n { it.post_?._id_ } == pid }.forEach { Like.tms.delete(it) }
    val comments = all(Comment.tms).filter { n { it.post_?._id_ } == pid }
    val commentIds = comments.map { it._id_ }.toSet()
    all(CommentLike.tms).filter { n { it.comment_?._id_ } in commentIds }.forEach { CommentLike.tms.delete(it) }
    // Réponses d'abord, puis commentaires principaux (une réponse référence son parent)
    comments.sortedByDescending { if (n { it.parent_?._id_ } != null) 1 else 0 }.forEach { Comment.tms.delete(it) }
    val media = mediaOf(post)
    Post.tms.delete(post)
    if (media != null) Media.tms.delete(media)
}

// =============================================================================
// Likes sur les publications
// =============================================================================

/** « J'aime » en bascule : un seul par utilisateur et par publication (RG-L1, RG-L2). */
@JsExport
@JsName("ngomaToggleLike")
fun ngomaToggleLike(postId: String, userId: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("LIKE_FAILED") { toggleLike(postId, userId) }) }
}

context(TmsScope)
private fun toggleLike(postId: String, userId: String): String {
    val post = findPost(postId)       ?: return error("NOT_FOUND")
    val user = findActiveUser(userId) ?: return error("USER_NOT_FOUND")
    val existing = all(Like.tms).firstOrNull {
        n { it.post_?._id_ } == post._id_ && n { it.user_?._id_ } == user._id_
    }
    if (existing != null) Like.tms.delete(existing)
    else Like.tms.save(Like().apply { post_ = post; user_ = user; createdAt_ = now() })
    return obj("ok" to true, "liked" to (existing == null))
}

// =============================================================================
// Commentaires et réponses
// =============================================================================

/**
 * Commentaires d'une publication (réponses comprises, avec leur parentId),
 * du plus ancien au plus récent (RG-K6).
 */
@JsExport
@JsName("ngomaComments")
fun ngomaComments(postId: String): String {
    checkReady()?.let { return it }
    return try {
        val pid = postId.toLongOrNull() ?: return error("INVALID_ID")
        val likes = all(CommentLike.tms)
        val list = all(Comment.tms)
            .filter { n { it.post_?._id_ } == pid }
            .sortedBy { n { it.createdAt_?.toString() } ?: "" }
            .map { c -> commentJson(c, likes.filter { n { it.comment_?._id_ } == c._id_ }) }
        arr(list)
    } catch (e: Throwable) { fail("READ_FAILED", e) }
}

/**
 * Ajoute un commentaire, ou une réponse si parentId ≠ "0".
 * RG-K1 : non vide. RG-K2 : répondre à une réponse rattache au commentaire principal.
 * RG-K8 : pas de réponse à un commentaire supprimé.
 */
@JsExport
@JsName("ngomaAddComment")
fun ngomaAddComment(postId: String, authorId: String, text: String, parentId: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("COMMENT_FAILED") { addComment(postId, authorId, text, parentId) }) }
}

context(TmsScope)
private fun addComment(postId: String, authorId: String, text: String, parentId: String): String {
    if (text.isBlank()) return error("EMPTY_COMMENT")
    val post   = findPost(postId)         ?: return error("NOT_FOUND")
    val author = findActiveUser(authorId) ?: return error("USER_NOT_FOUND")
    var parent: Comment? = null
    if (parentId != "0" && parentId.isNotBlank()) {
        val target = findComment(parentId) ?: return error("NOT_FOUND")
        if (n { target.post_?._id_ } != post._id_) return error("WRONG_POST")
        parent = n { target.parent_ } ?: target          // RG-K2 : un seul niveau
        if (parent.deleted_) return error("COMMENT_DELETED") // RG-K8
    }
    val comment = Comment().apply {
        post_      = post
        author_    = author
        text_      = text.trim()
        createdAt_ = now()
    }
    if (parent != null) comment.parent_ = parent
    Comment.tms.save(comment)
    return obj("ok" to true, "id" to comment._id_.toString())
}

/** Modifie son commentaire (RG-K3, RG-K8). */
@JsExport
@JsName("ngomaEditComment")
fun ngomaEditComment(commentId: String, authorId: String, text: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("UPDATE_FAILED") { editComment(commentId, authorId, text) }) }
}

context(TmsScope)
private fun editComment(commentId: String, authorId: String, text: String): String {
    if (text.isBlank()) return error("EMPTY_COMMENT")
    val c = findComment(commentId) ?: return error("NOT_FOUND")
    if (n { c.author_?._id_ }?.toString() != authorId) return error("FORBIDDEN")
    if (c.deleted_) return error("COMMENT_DELETED")
    c.text_   = text.trim()
    c.edited_ = true
    Comment.tms.save(c)
    return obj("ok" to true)
}

/** Supprime son commentaire : suppression douce (RG-K4). */
@JsExport
@JsName("ngomaRemoveComment")
fun ngomaRemoveComment(commentId: String, authorId: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("DELETE_FAILED") { removeComment(commentId, authorId) }) }
}

context(TmsScope)
private fun removeComment(commentId: String, authorId: String): String {
    val c = findComment(commentId) ?: return error("NOT_FOUND")
    if (n { c.author_?._id_ }?.toString() != authorId) return error("FORBIDDEN")
    c.text_    = ""
    c.deleted_ = true
    Comment.tms.save(c)
    return obj("ok" to true)
}

/** « J'aime » en bascule sur un commentaire (RG-K7, RG-K8). */
@JsExport
@JsName("ngomaToggleCommentLike")
fun ngomaToggleCommentLike(commentId: String, userId: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("LIKE_FAILED") { toggleCommentLike(commentId, userId) }) }
}

context(TmsScope)
private fun toggleCommentLike(commentId: String, userId: String): String {
    val c    = findComment(commentId)  ?: return error("NOT_FOUND")
    val user = findActiveUser(userId)  ?: return error("USER_NOT_FOUND")
    if (c.deleted_) return error("COMMENT_DELETED")
    val existing = all(CommentLike.tms).firstOrNull {
        n { it.comment_?._id_ } == c._id_ && n { it.user_?._id_ } == user._id_
    }
    if (existing != null) CommentLike.tms.delete(existing)
    else CommentLike.tms.save(CommentLike().apply { comment_ = c; user_ = user; createdAt_ = now() })
    return obj("ok" to true, "liked" to (existing == null))
}

// =============================================================================
// Helpers privés : JSON au format attendu par l'interface Foundation (Post, PostComment)
// =============================================================================

private fun idList(ids: List<Long>): String = ids.joinToString(",", "[", "]")

/**
 * Fil au format de l'interface : une seule lecture des publications, des likes et des médias,
 * sans charger les relations (voir rows / refId), la plus récente en premier (RG-P4).
 */
private fun feedJson(keep: (Post) -> Boolean): String {
    val likes  = rows(Like.tms).groupBy { refId(it.post) }
    val medias = rows(Media.tms).associateBy { it._id_ }
    return arr(rows(Post.tms)
        .filter(keep)
        .sortedByDescending { n { it.publishedAt_?.toString() } ?: "" }
        .map { post ->
            val media  = medias[refId(post.media)]?.takeIf { it.dataUrl_.isNotEmpty() }
            val likers = likes[post._id_].orEmpty().mapNotNull { refId(it.user) }
            postJson(post, media, likers)
        })
}

private fun postJson(post: Post, media: Media?, likers: List<Long>): String {
    val base = obj(
        "id"          to post._id_.toString(),
        "authorId"    to (refId(post.author)?.toString() ?: ""),
        "caption"     to post.caption_,
        "mediaType"   to (media?.type_ ?: ""),
        "mediaId"     to (media?._id_?.toString() ?: ""),
        "edited"      to post.edited_,
        "publishedAt" to (n { post.publishedAt_?.toString() } ?: ""),
    )
    return base.dropLast(1) + ",\"likes\":${idList(likers)}}"
}

private fun commentJson(c: Comment, likes: List<CommentLike>): String {
    val base = obj(
        "id"        to c._id_.toString(),
        "authorId"  to (n { c.author_?._id_?.toString() } ?: ""),
        "parentId"  to (n { c.parent_?._id_?.toString() } ?: ""),
        "text"      to c.text_,
        "edited"    to c.edited_,
        "deleted"   to c.deleted_,
        "createdAt" to (n { c.createdAt_?.toString() } ?: ""),
    )
    return base.dropLast(1) + ",\"likes\":${idList(likes.mapNotNull { n { it.user_?._id_ } })}}"
}
