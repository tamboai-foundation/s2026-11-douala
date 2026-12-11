// Chargement du core Kotlin/Wasm (TModeler).
// Construit par `npm run core:build` puis copié par `npm run sync:core` dans src/core.
// Sans lui, l'interface fonctionne avec les mocks.
import { DB_NAME } from './config'

/**
 * Les écritures du core passent par TGate.data, qui est asynchrone : elles ne renvoient rien
 * et transmettent leur résultat JSON au callback `done` une fois l'enregistrement fait.
 * Les lectures restent synchrones et renvoient leur JSON directement.
 */
export type Done = (json: string) => void

export type NGomaCore = {
  ngomaInit(dbName: string): boolean

  // ── Module utilisateurs ──────────────────────────────────────────────────
  ngomaRegister(name: string, identifier: string, passwordHash: string, done: Done): void
  ngomaLogin(identifier: string, passwordHash: string, done: Done): void
  ngomaRestoreSession(): string
  ngomaLogout(done: Done): void
  ngomaUsers(query: string): string
  ngomaSearchUsers(query: string, currentUserId: string): string
  ngomaGetUser(userId: string): string
  ngomaUpdateProfile(userId: string, newName: string, newBio: string, done: Done): void
  ngomaUpdateAvatar(userId: string, avatarData: string, done: Done): void
  ngomaDeleteAccount(userId: string, done: Done): void

  // ── Module conversations ─────────────────────────────────────────────────
  ngomaConversations(userId: string, showArchived: boolean): string
  ngomaCreateConversation(creatorId: string, otherIdentifier: string, done: Done): void
  ngomaSetPinned(conversationId: string, userId: string, value: boolean, done: Done): void
  ngomaSetMuted(conversationId: string, userId: string, value: boolean, done: Done): void
  ngomaSetArchived(conversationId: string, userId: string, value: boolean, done: Done): void
  ngomaMarkRead(conversationId: string, userId: string, done: Done): void
  ngomaMessages(conversationId: string, userId: string): string
  ngomaSend(conversationId: string, authorId: string, text: string, replyToId: string, attachment: string, done: Done): void
  ngomaEditMessage(messageId: string, authorId: string, newText: string, done: Done): void
  ngomaDeleteMessage(messageId: string, authorId: string, done: Done): void
  ngomaRemoveForMe(messageId: string, userId: string, done: Done): void
  ngomaDeleteConversation(conversationId: string, userId: string, done: Done): void
  ngomaReact(messageId: string, userId: string, emoji: string, done: Done): void

  // ── Module publications ──────────────────────────────────────────────────
  ngomaPosts(): string
  ngomaUserPosts(authorId: string): string
  ngomaCreatePost(authorId: string, caption: string, mediaType: string, mediaData: string, sizeBytes: string, done: Done): void
  ngomaMediaData(mediaId: string): string
  ngomaEditPost(postId: string, authorId: string, newCaption: string, done: Done): void
  ngomaDeletePost(postId: string, authorId: string, done: Done): void
  ngomaToggleLike(postId: string, userId: string, done: Done): void
  ngomaComments(postId: string): string
  ngomaAddComment(postId: string, authorId: string, text: string, parentId: string, done: Done): void
  ngomaEditComment(commentId: string, authorId: string, text: string, done: Done): void
  ngomaRemoveComment(commentId: string, authorId: string, done: Done): void
  ngomaToggleCommentLike(commentId: string, userId: string, done: Done): void
}

let core: NGomaCore | null = null

export async function startTModeler(): Promise<boolean> {
  try {
    const load = Object.values(
      import.meta.glob<{ default?: unknown }>('../core/ngoma-core-web-wasm-js.mjs')
    )[0]
    if (!load) return false
    const mod = await load()
    const c   = (mod.default ?? mod) as NGomaCore
    if (!c.ngomaInit(DB_NAME)) return false
    core = c
    return true
  } catch {
    return false
  }
}

export function getCore(): NGomaCore | null {
  return core
}
