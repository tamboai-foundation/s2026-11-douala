@file:OptIn(ExperimentalJsExport::class)

package ai.tambo.foundation.ngoma.moduls.conversations

import ai.tambo.foundation.ngoma.NGomaCore
import ai.tambo.foundation.ngoma.models.conversations.Conversation
import ai.tambo.foundation.ngoma.models.conversations.ConversationMember
import ai.tambo.foundation.ngoma.models.conversations.HiddenMessage
import ai.tambo.foundation.ngoma.models.conversations.Message
import ai.tambo.foundation.ngoma.models.conversations.Reaction
import ai.tambo.foundation.ngoma.models.utilisateurs.User
import ai.tambo.foundation.ngoma.moduls.utilisateurs.all
import ai.tambo.foundation.ngoma.moduls.utilisateurs.arr
import ai.tambo.foundation.ngoma.moduls.utilisateurs.error
import ai.tambo.foundation.ngoma.moduls.utilisateurs.guard
import ai.tambo.foundation.ngoma.moduls.utilisateurs.n
import ai.tambo.foundation.ngoma.moduls.utilisateurs.notReady
import ai.tambo.foundation.ngoma.moduls.utilisateurs.obj
import ai.tambo.foundation.ngoma.moduls.utilisateurs.refId
import ai.tambo.foundation.ngoma.moduls.utilisateurs.rows
import ai.tambo.tmodeler.ms.ext.delete
import ai.tambo.tmodeler.ms.ext.save
import ai.tambo.tmodeler.scheduler.TGate
import ai.tambo.tmodeler.scheduler.TmsScope
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.js.ExperimentalJsExport
import kotlin.js.JsExport
import kotlin.js.JsName

private fun checkReady(): String? = if (!NGomaCore.ready_) error("NOT_READY") else null

// =============================================================================
// Conversations
// =============================================================================

/**
 * Retourne les conversations d'un utilisateur.
 * RG-C7 : épinglées en premier, puis par lastMessageAt décroissant.
 *         Les archivées sont masquées sauf si showArchived = true.
 */
@JsExport
@JsName("ngomaConversations")
fun ngomaConversations(userId: String, showArchived: Boolean): String {
    checkReady()?.let { return it }
    return try {
        val uid     = userId.toLongOrNull() ?: return error("INVALID_ID")
        // Une seule lecture par table, sans charger les relations (voir rows / refId)
        val members = rows(ConversationMember.tms)
        val convs   = rows(Conversation.tms).associateBy { it._id_ }
        val users   = rows(User.tms).associateBy { it._id_ }

        val mine = members
            .filter { refId(it.user) == uid }
            .filter { !it.hidden_ }   // conversations supprimées par cet utilisateur masquées
            .filter { if (showArchived) true else !it.archived_ }
            .mapNotNull { m -> convs[refId(m.conversation)]?.let { m to it } }
            .sortedWith(compareByDescending<Pair<ConversationMember, Conversation>> { it.first.pinned_ }
                .thenByDescending { n { it.second.lastMessageAt_?.toString() } ?: "" })

        val list = mine.map { (member, conv) ->
            // RG-C4 : titre = nom de l'autre participant
            val other = members.firstOrNull { refId(it.conversation) == conv._id_ && refId(it.user) != uid }
            val titre = users[refId(other?.user)]?.name_ ?: ""
            obj(
                "id"            to conv._id_.toString(),
                "titre"         to titre,
                "pinned"        to member.pinned_,
                "muted"         to member.muted_,
                "archived"      to member.archived_,
                "unread"        to member.unread_,
                "lastMessageAt" to (n { conv.lastMessageAt_?.toString() } ?: "")
            )
        }
        arr(list)
    } catch (_: Throwable) { error("READ_FAILED") }
}

/**
 * Crée une conversation entre deux utilisateurs.
 * RG-C1 : exactement 2 participants distincts.
 * RG-C2 : une seule conversation entre deux mêmes personnes.
 * RG-C3 : crée la Conversation et ses deux ConversationMember.
 */
@JsExport
@JsName("ngomaCreateConversation")
fun ngomaCreateConversation(creatorId: String, otherIdentifier: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("CREATE_FAILED") { createConversation(creatorId, otherIdentifier) }) }
}

context(TmsScope)
private fun createConversation(creatorId: String, otherIdentifier: String): String {
    val cid  = creatorId.toLongOrNull() ?: return error("INVALID_ID")
    val creator = all(User.tms).firstOrNull { it._id_ == cid } ?: return error("USER_NOT_FOUND")

    // RG-C3 : l'interlocuteur doit avoir un compte non supprimé
    val other = all(User.tms).firstOrNull { it.identifier_ == otherIdentifier.trim() && !it.deleted_ }
        ?: return error("USER_NOT_FOUND")

    // RG-C1 : pas de conversation avec soi-même
    if (creator._id_ == other._id_) return error("CANNOT_SELF_CONVERSE")

    // RG-C2 : si une conversation existe déjà entre les deux, on la rouvre
    // (et elle réapparaît si le créateur l'avait supprimée de son côté)
    val existing = findConversationBetween(cid, other._id_)
    if (existing != null) {
        val myMember = all(ConversationMember.tms)
            .firstOrNull { n { it.conversation_?._id_ } == existing._id_ && n { it.user_?._id_ } == cid }
        if (myMember != null && myMember.hidden_) {
            myMember.hidden_ = false
            ConversationMember.tms.save(myMember)
        }
        return obj("id" to existing._id_.toString(), "existing" to true)
    }

    val now  = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
    val conv = Conversation().apply {
        creator_       = creator
        createdAt_     = now
        lastMessageAt_ = now
    }
    Conversation.tms.save(conv)

    ConversationMember.tms.save(ConversationMember().apply {
        conversation_ = conv; user_ = creator
    })
    ConversationMember.tms.save(ConversationMember().apply {
        conversation_ = conv; user_ = other
    })

    return obj("id" to conv._id_.toString(), "existing" to false)
}

@JsExport @JsName("ngomaSetPinned")
fun ngomaSetPinned(conversationId: String, userId: String, value: Boolean, done: (String) -> Unit) =
    patchMember(conversationId, userId, done) { it.pinned_ = value }

@JsExport @JsName("ngomaSetMuted")
fun ngomaSetMuted(conversationId: String, userId: String, value: Boolean, done: (String) -> Unit) =
    patchMember(conversationId, userId, done) { it.muted_ = value }

@JsExport @JsName("ngomaSetArchived")
fun ngomaSetArchived(conversationId: String, userId: String, value: Boolean, done: (String) -> Unit) =
    patchMember(conversationId, userId, done) { it.archived_ = value }

/**
 * Marque la conversation comme lue pour cet utilisateur.
 * RG-M9 : remet unread à 0 et met à jour lastReadAt.
 */
@JsExport
@JsName("ngomaMarkRead")
fun ngomaMarkRead(conversationId: String, userId: String, done: (String) -> Unit) =
    patchMember(conversationId, userId, done) {
        it.unread_    = 0
        it.lastReadAt_ = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
    }

// =============================================================================
// Messages
// =============================================================================

/**
 * Retourne les messages d'une conversation dans l'ordre chronologique (RG-C8).
 * RG-M11 : deletedForMe = true pour les messages que cet utilisateur a supprimés pour lui.
 */
@JsExport
@JsName("ngomaMessages")
fun ngomaMessages(conversationId: String, userId: String): String {
    checkReady()?.let { return it }
    return try {
        val cid  = conversationId.toLongOrNull() ?: return error("INVALID_ID")
        val uid  = userId.toLongOrNull()
        // Une seule lecture par table, sans charger les relations (voir rows / refId)
        val hidden = rows(HiddenMessage.tms)
            .filter { refId(it.user) == uid }
            .mapNotNull { refId(it.message) }
            .toSet()
        val users     = rows(User.tms).associateBy { it._id_ }
        val reactions = rows(Reaction.tms).groupBy { refId(it.message) }
        val list = rows(Message.tms)
            .filter { refId(it.conversation) == cid }
            .sortedBy { n { it.sentAt_?.toString() } ?: "" }
            .map { msg ->
                // Compteurs de réactions groupés par emoji
                val reacts = (reactions[msg._id_] ?: emptyList())
                    .groupBy { it.emoji_ }
                    .map { (emoji, list2) -> "\"${emoji}\":${list2.size}" }
                    .joinToString(",", "{", "}")
                val authorId = refId(msg.author)

                obj(
                    "id"            to msg._id_.toString(),
                    "authorId"      to (authorId?.toString() ?: ""),
                    "authorName"    to (users[authorId]?.name_ ?: ""),
                    "text"          to msg.text_,
                    "sentAt"        to (n { msg.sentAt_?.toString() } ?: ""),
                    "replyToId"     to (refId(msg.replyTo)?.toString() ?: "0"),
                    "attachment"    to msg.attachment_,
                    "edited"        to msg.edited_,
                    "deleted"       to msg.deleted_,
                    "deletedForMe"  to (msg._id_ in hidden),
                    "reactions"     to reacts
                )
            }
        arr(list)
    } catch (_: Throwable) { error("READ_FAILED") }
}

/**
 * Envoie un message.
 * RG-M2 : texte ou pièce jointe obligatoire.
 * RG-M3 : auteur doit être participant.
 * RG-M4 : au plus une pièce jointe, dont on enregistre le nom de fichier.
 * RG-M9 : met à jour lastMessageAt et incrémente unread de l'autre participant.
 */
@JsExport
@JsName("ngomaSend")
fun ngomaSend(
    conversationId: String,
    authorId: String,
    text: String,
    replyToId: String,
    attachment: String,
    done: (String) -> Unit,
) {
    if (notReady(done)) return
    TGate.data { done(guard("SEND_FAILED") { send(conversationId, authorId, text, replyToId, attachment) }) }
}

context(TmsScope)
private fun send(conversationId: String, authorId: String, text: String, replyToId: String, attachment: String): String {
    if (text.isBlank() && attachment.isBlank()) return error("EMPTY_MESSAGE")
    val cid  = conversationId.toLongOrNull() ?: return error("INVALID_ID")
    val aid  = authorId.toLongOrNull()        ?: return error("INVALID_ID")

    val conv   = all(Conversation.tms).firstOrNull { it._id_ == cid } ?: return error("CONV_NOT_FOUND")
    val author = all(User.tms).firstOrNull { it._id_ == aid }         ?: return error("USER_NOT_FOUND")

    // RG-M3 : vérifier que l'auteur est participant
    val members = all(ConversationMember.tms).filter { n { it.conversation_?._id_ } == cid }
    if (members.none { n { it.user_?._id_ } == aid }) return error("NOT_PARTICIPANT")

    // replyTo optionnel
    val replyMsg = if (replyToId != "0") {
        val rid = replyToId.toLongOrNull()
        if (rid != null) all(Message.tms).firstOrNull { it._id_ == rid } else null
    } else null

    val now = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
    val msg = Message().apply {
        conversation_ = conv
        author_       = author
        text_         = text
        attachment_   = attachment.trim()
        sentAt_       = now
    }
    if (replyMsg != null) {
        // RG-M8 : le message cité doit être de la même conversation
        if (n { replyMsg.conversation_?._id_ } != cid) return error("REPLY_WRONG_CONV")
        msg.replyTo_ = replyMsg
    }
    Message.tms.save(msg)

    // RG-M9 : lastMessageAt + unread de l'autre participant
    conv.lastMessageAt_ = now
    Conversation.tms.save(conv)
    // Si l'autre avait supprimé la conversation de son côté, elle réapparaît
    members.filter { n { it.user_?._id_ } != aid }.forEach { m ->
        m.unread_ = m.unread_ + 1
        m.hidden_ = false
        ConversationMember.tms.save(m)
    }

    return obj("id" to msg._id_.toString())
}

/**
 * Modifie un message (RG-M5, RG-M7).
 */
@JsExport
@JsName("ngomaEditMessage")
fun ngomaEditMessage(messageId: String, authorId: String, newText: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("UPDATE_FAILED") { editMessage(messageId, authorId, newText) }) }
}

context(TmsScope)
private fun editMessage(messageId: String, authorId: String, newText: String): String {
    val mid = messageId.toLongOrNull() ?: return error("INVALID_ID")
    val aid = authorId.toLongOrNull()  ?: return error("INVALID_ID")
    val msg = all(Message.tms).firstOrNull { it._id_ == mid } ?: return error("NOT_FOUND")
    if (n { msg.author_?._id_ } != aid) return error("FORBIDDEN")  // RG-M5
    if (msg.deleted_)                   return error("ALREADY_DELETED") // RG-M7
    // RG-M2 : le message reste non vide (texte ou pièce jointe) ; RG-M5 : la pièce jointe n'est pas modifiable
    if (newText.isBlank() && msg.attachment_.isBlank()) return error("EMPTY_MESSAGE")
    msg.text_   = newText
    msg.edited_ = true
    Message.tms.save(msg)
    return obj("ok" to true)
}

/**
 * Suppression douce d'un message pour tout le monde (RG-M6).
 * Seul l'auteur peut supprimer.
 */
@JsExport
@JsName("ngomaDeleteMessage")
fun ngomaDeleteMessage(messageId: String, authorId: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("DELETE_FAILED") { deleteMessage(messageId, authorId) }) }
}

context(TmsScope)
private fun deleteMessage(messageId: String, authorId: String): String {
    val mid = messageId.toLongOrNull() ?: return error("INVALID_ID")
    val aid = authorId.toLongOrNull()  ?: return error("INVALID_ID")
    val msg = all(Message.tms).firstOrNull { it._id_ == mid } ?: return error("NOT_FOUND")
    if (n { msg.author_?._id_ } != aid) return error("FORBIDDEN")
    msg.text_       = ""
    msg.attachment_ = ""
    msg.deleted_    = true
    Message.tms.save(msg)
    return obj("ok" to true)
}

/**
 * « Supprimer pour moi » (RG-M11) : le message disparaît pour cet utilisateur seulement,
 * l'autre participant le voit toujours. Possible sur ses messages comme sur ceux reçus.
 */
@JsExport
@JsName("ngomaRemoveForMe")
fun ngomaRemoveForMe(messageId: String, userId: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("HIDE_FAILED") { removeForMe(messageId, userId) }) }
}

context(TmsScope)
private fun removeForMe(messageId: String, userId: String): String {
    val mid  = messageId.toLongOrNull() ?: return error("INVALID_ID")
    val uid  = userId.toLongOrNull()    ?: return error("INVALID_ID")
    val msg  = all(Message.tms).firstOrNull { it._id_ == mid } ?: return error("NOT_FOUND")
    val cid  = n { msg.conversation_?._id_ } ?: return error("CONV_NOT_FOUND")
    val isParticipant = all(ConversationMember.tms)
        .any { n { it.conversation_?._id_ } == cid && n { it.user_?._id_ } == uid }
    if (!isParticipant) return error("NOT_PARTICIPANT")
    // Déjà masqué : rien à faire
    if (all(HiddenMessage.tms).any { n { it.message_?._id_ } == mid && n { it.user_?._id_ } == uid })
        return obj("ok" to true)
    val user = all(User.tms).firstOrNull { it._id_ == uid } ?: return error("USER_NOT_FOUND")
    HiddenMessage.tms.save(HiddenMessage().apply { message_ = msg; user_ = user })
    return obj("ok" to true)
}

/**
 * Supprime la conversation du côté de cet utilisateur seulement : hidden = true sur son
 * ConversationMember. L'autre participant la garde ; si l'autre écrit, elle réapparaît (voir ngomaSend).
 * Les messages ne sont pas effacés : RG-C2 (une seule conversation par paire) reste respectée.
 */
@JsExport
@JsName("ngomaDeleteConversation")
fun ngomaDeleteConversation(conversationId: String, userId: String, done: (String) -> Unit) =
    patchMember(conversationId, userId, done) { it.hidden_ = true }

// =============================================================================
// Réactions
// =============================================================================

/**
 * Toggle réaction sur un message.
 * RG-R1 : emoji parmi 👍 ❤️ 😂 😮.
 * RG-R2 : au plus une réaction par user par message.
 *          Même emoji → retire. Autre emoji → remplace.
 * RG-R3 : seuls les participants peuvent réagir.
 * RG-R4 : impossible de réagir à un message supprimé.
 */
@JsExport
@JsName("ngomaReact")
fun ngomaReact(messageId: String, userId: String, emoji: String, done: (String) -> Unit) {
    if (notReady(done)) return
    TGate.data { done(guard("REACT_FAILED") { react(messageId, userId, emoji) }) }
}

context(TmsScope)
private fun react(messageId: String, userId: String, emoji: String): String {
    val validEmojis = setOf("👍", "❤️", "😂", "😮")
    if (emoji !in validEmojis) return error("INVALID_EMOJI")  // RG-R1
    val mid = messageId.toLongOrNull() ?: return error("INVALID_ID")
    val uid = userId.toLongOrNull()    ?: return error("INVALID_ID")
    val msg = all(Message.tms).firstOrNull { it._id_ == mid } ?: return error("NOT_FOUND")

    if (msg.deleted_) return error("MESSAGE_DELETED")  // RG-R4

    // RG-R3 : vérifier participation
    val cid = n { msg.conversation_?._id_ } ?: return error("CONV_NOT_FOUND")
    val isParticipant = all(ConversationMember.tms)
        .any { n { it.conversation_?._id_ } == cid && n { it.user_?._id_ } == uid }
    if (!isParticipant) return error("NOT_PARTICIPANT")

    val existing = all(Reaction.tms).firstOrNull {
        n { it.message_?._id_ } == mid && n { it.user_?._id_ } == uid
    }

    when {
        existing == null -> {
            // Pas encore de réaction → ajouter
            val user = all(User.tms).firstOrNull { it._id_ == uid } ?: return error("USER_NOT_FOUND")
            Reaction.tms.save(Reaction().apply { message_ = msg; user_ = user; emoji_ = emoji })
        }
        existing.emoji_ == emoji -> {
            // Même emoji → retirer (toggle OFF)
            Reaction.tms.delete(existing)
        }
        else -> {
            // Autre emoji → remplacer (RG-R2)
            existing.emoji_ = emoji
            Reaction.tms.save(existing)
        }
    }
    return obj("ok" to true)
}

// =============================================================================
// Helpers privés
// =============================================================================

private fun findConversationBetween(uid1: Long, uid2: Long): Conversation? {
    // RG-C2 : une seule conversation possible entre deux personnes.
    val members  = all(ConversationMember.tms)
    val convIds1 = members.filter { n { it.user_?._id_ } == uid1 }
        .mapNotNull { n { it.conversation_?._id_ } }.toSet()
    val convIds2 = members.filter { n { it.user_?._id_ } == uid2 }
        .mapNotNull { n { it.conversation_?._id_ } }.toSet()
    val commonId = (convIds1 intersect convIds2).firstOrNull() ?: return null
    return all(Conversation.tms).firstOrNull { it._id_ == commonId }
}

/** Modifie le ConversationMember (conversation, utilisateur) dans TGate.data puis l'enregistre. */
private fun patchMember(
    conversationId: String,
    userId: String,
    done: (String) -> Unit,
    f: (ConversationMember) -> Unit,
) {
    if (notReady(done)) return
    TGate.data {
        done(guard("UPDATE_FAILED") {
            val cid = conversationId.toLongOrNull()
            val uid = userId.toLongOrNull()
            val member = if (cid == null || uid == null) null else all(ConversationMember.tms)
                .firstOrNull { n { it.conversation_?._id_ } == cid && n { it.user_?._id_ } == uid }
            if (member == null) error("NOT_FOUND")
            else { f(member); ConversationMember.tms.save(member); obj("ok" to true) }
        })
    }
}
