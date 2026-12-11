import { AccountBridgeMock, MessagingBridgeMock, VideoBridgeMock, ME } from './mock'
import type { AccountBridge, MessagingBridge, VideoBridge, User, Conversation, Message, Post, PostComment } from './types'
import { getCore, type NGomaCore } from './tm'

// =============================================================================
// Utilisateur connecté et identifiant « ME » des écrans Foundation
// =============================================================================

/** Identifiant réel (_id TModeler) de l'utilisateur connecté ; null si personne n'est connecté. */
let currentUserId: number | null = null

/**
 * Les écrans Foundation reconnaissent l'utilisateur connecté par la constante ME (= 1).
 * Pour ne pas modifier les écrans, on échange son identifiant réel avec ME dans tout ce que
 * les bridges utilisateurs et publications renvoient (et inversement pour ce qu'ils reçoivent).
 * L'échange est symétrique : la même fonction sert dans les deux sens.
 */
function swapMe(id: number): number {
  if (currentUserId == null || currentUserId === ME) return id
  if (id === currentUserId) return ME
  if (id === ME) return currentUserId
  return id
}

/** Avertit les écrans abonnés et relit l'état toutes les 5 s (simule les notifications sans serveur). */
class Poller {
  private listeners = new Set<() => void>()
  private timer: ReturnType<typeof setInterval> | null = null
  constructor(private readonly onTick: () => void = () => undefined) {}

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener)
    if (!this.timer) this.timer = setInterval(() => { this.onTick(); this.emit() }, 5000)
    return () => {
      this.listeners.delete(listener)
      if (this.listeners.size === 0 && this.timer) { clearInterval(this.timer); this.timer = null }
    }
  }

  emit(): void { this.listeners.forEach((l) => l()) }
}

/** Lance une écriture du core (TGate.data, asynchrone) et attend son résultat JSON. */
function write(call: (done: (json: string) => void) => void): Promise<string> {
  return new Promise((resolve) => call(resolve))
}

/** Affiche dans la console une opération refusée par le core et indique si elle a réussi. */
function report(raw: string, action: string): boolean {
  if (raw.includes('"error"')) { console.error(`[NGoma] ${action} refusé :`, raw); return false }
  return true
}

function toUser(r: any): User {
  return {
    id:        swapMe(Number(r.id)),
    name:      r.name as string,
    bio:       (r.bio as string) ?? '',
    joinedAt:  r.joinedAt ? parseDate(r.joinedAt as string) : undefined,
    avatarUrl: (r.avatarUrl as string) || undefined,
  }
}

// =============================================================================
// Helpers
// =============================================================================

/** Les emojis UI restent tels quels — le core accepte directement les emojis Unicode. */
function parse<T>(json: string): T {
  const obj = JSON.parse(json) as { error?: string } & T
  if (obj.error) throw new Error(obj.error)
  return obj
}

function parseSoft<T>(json: string): T | null {
  try {
    const obj = JSON.parse(json) as { error?: string } & T
    if (obj.error) return null
    return obj
  } catch { return null }
}

function hashPassword(password: string): string {
  return btoa(password)
}

function parseDate(dateStr: string): number {
  if (!dateStr) return Date.now()
  try { return new Date(dateStr.replace('T', ' ')).getTime() || Date.now() }
  catch { return Date.now() }
}

/** reactions du core : {"👍":2,"❤️":1,...} → Record<emoji, number> */
function parseReactions(raw: string): Record<string, number> {
  if (!raw || raw === '{}') return {}
  try {
    const parsed = JSON.parse(raw) as Record<string, number>
    const result: Record<string, number> = {}
    for (const [k, v] of Object.entries(parsed)) {
      if (v > 0) result[k] = v
    }
    return result
  } catch { return {} }
}

// =============================================================================
// AccountBridgeCore
// =============================================================================

class AccountBridgeCore implements AccountBridge {

  async restoreSession(): Promise<User | null> {
    const c = getCore()
    if (!c) return null
    const result = parseSoft<{ id: string; name: string }>(c.ngomaRestoreSession())
    if (!result) return null
    currentUserId = Number(result.id)
    return { id: Number(result.id), name: result.name }
  }

  async login(identifier: string, password: string): Promise<User> {
    const c = getCore()
    if (!c) return new AccountBridgeMock().login(identifier, password)
    const result = parse<{ id: string; name: string }>(
      await write((done) => c.ngomaLogin(identifier, hashPassword(password), done))
    )
    currentUserId = Number(result.id)
    return { id: Number(result.id), name: result.name }
  }

  async register(name: string, identifier: string, password: string): Promise<User> {
    const c = getCore()
    if (!c) return new AccountBridgeMock().register(name, identifier, password)
    const result = parse<{ id: string; name: string }>(
      await write((done) => c.ngomaRegister(name, identifier, hashPassword(password), done))
    )
    currentUserId = Number(result.id)
    return { id: Number(result.id), name: result.name }
  }

  async logout(): Promise<void> {
    const c = getCore()
    if (c) report(await write((done) => c.ngomaLogout(done)), 'déconnexion')
    currentUserId = null
  }

  // Gestion des utilisateurs (M1 SI, module 1) : ?crans livr?s par Foundation avec le mock du mod?le.
  // ? brancher sur votre core : ngomaSearchUsers, ngomaGetUser, ngomaUpdateProfile, ngomaSetActive.
  // Lecture branchée sur le core (nécessaire aux noms d'auteurs des publications) ;
  // updateProfile et deleteAccount restent sur le mock pour l'instant.
  private readonly usersMock = new AccountBridgeMock()
  private readonly poller = new Poller()

  subscribe(listener: () => void): () => void {
    if (!getCore()) return this.usersMock.subscribe(listener)
    return this.poller.subscribe(listener)
  }

  users(query = ''): User[] {
    const c = getCore()
    if (!c) return this.usersMock.users(query)
    return (parseSoft<any[]>(c.ngomaUsers(query)) ?? []).map(toUser)
  }

  user(id: number): User | undefined {
    const c = getCore()
    if (!c) return this.usersMock.user(id)
    const r = parseSoft<any>(c.ngomaGetUser(String(swapMe(id))))
    return r ? toUser(r) : undefined
  }
  /** Modifie le nom et/ou la description de l'utilisateur connecté (RG-U8, RG-U9). */
  updateProfile(patch: { name?: string; bio?: string }): void {
    const c = getCore()
    if (!c) return this.usersMock.updateProfile(patch)
    if (currentUserId == null) return
    const me = parseSoft<any>(c.ngomaGetUser(String(currentUserId)))
    if (!me) return
    // Un champ absent du patch garde sa valeur ; un nom vide garde l'ancien nom (géré par le core)
    const name = patch.name ?? ''
    const bio  = patch.bio ?? (me.bio as string) ?? ''
    write((done) => c.ngomaUpdateProfile(String(currentUserId), name, bio, done)).then((raw) => {
      report(raw, 'modification du profil')
      this.poller.emit()
    })
  }

  /** Met à jour la photo de profil (base64). */
  updateAvatar(dataUrl: string): void {
    const c = getCore()
    if (!c) return this.usersMock.updateAvatar(dataUrl)
    if (currentUserId == null) return
    write((done) => c.ngomaUpdateAvatar(String(currentUserId), dataUrl, done)).then((raw) => {
      report(raw, 'mise à jour photo')
      this.poller.emit()
    })
  }

  /** Supprime définitivement le compte de l'utilisateur connecté (RG-U12), puis ferme la session. */
  async deleteAccount(): Promise<void> {
    const c = getCore()
    if (!c) return this.usersMock.deleteAccount()
    if (currentUserId == null) return
    const userId = String(currentUserId)
    report(await write((done) => c.ngomaDeleteAccount(userId, done)), 'suppression du compte')
    currentUserId = null
    this.poller.emit()
  }
}

// =============================================================================
// MessagingBridgeCore
// =============================================================================

class MessagingBridgeCore implements MessagingBridge {

  private listeners      = new Set<() => void>()
  private soundListeners = new Set<() => void>()
  private currentUserId: string
  private _conversations: Conversation[] = []
  private _messages: Map<number, Message[]> = new Map()
  private _pollTimer: ReturnType<typeof setInterval> | null = null
  /**
   * Identifiants provisoires des conversations créées : l'écran attend l'identifiant tout de suite,
   * alors que l'écriture TModeler (TGate.data) se fait plus tard. Provisoire → identifiant réel.
   */
  private _aliases = new Map<number, number>()
  private static _nextProvisionalId = 1_000_000_000
  /** Nombre de messages reçus connus, par conversation (pour le son de notification). */
  private _knownReceived = new Map<number, number>()

  constructor(userId: string) {
    this.currentUserId = userId
    this.reload()
    this._knownReceived = this._countReceived()
    // Polling 2s — ne s'arrête jamais tant que le bridge est actif
    this._pollTimer = setInterval(() => {
      const prev = this._knownReceived
      this.reload()
      const next = this._countReceived()
      this._knownReceived = next
      // Son seulement si le nouveau message arrive dans une conversation qui n'est pas en sourdine
      const ring = this._conversations.some((conv) =>
        !conv.muted && (next.get(conv.id) ?? 0) > (prev.get(conv.id) ?? 0))
      if (ring) this.emitSound()
      this.emit()
    }, 2000)
  }

  /** Messages reçus (non supprimés) par conversation. */
  private _countReceived(): Map<number, number> {
    const counts = new Map<number, number>()
    for (const [convId, msgs] of this._messages) {
      counts.set(convId, msgs.filter((m) =>
        String(m.authorId) !== this.currentUserId && !m.deleted).length)
    }
    return counts
  }

  // ---------------------------------------------------------------------------
  // Abonnement
  // ---------------------------------------------------------------------------

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener)
    // Ne jamais arrêter le polling ici — destroy() s'en charge à la déconnexion
    return () => { this.listeners.delete(listener) }
  }

  subscribeSound(listener: () => void): () => void {
    this.soundListeners.add(listener)
    return () => this.soundListeners.delete(listener)
  }

  destroy(): void {
    if (this._pollTimer !== null) { clearInterval(this._pollTimer); this._pollTimer = null }
  }

  private emit(): void { this.listeners.forEach((l) => l()) }
  private emitSound(): void { this.soundListeners.forEach((l) => l()) }

  private reload(): void {
    const c = getCore()
    if (!c) return
    const rawConvs = parseSoft<unknown[]>(c.ngomaConversations(this.currentUserId, true))
    this._conversations = (rawConvs ?? []).map((r: any) => ({
      id:       this._shown(Number(r.id)),
      title:    r.titre as string,
      unread:   Number(r.unread),
      pinned:   Boolean(r.pinned),
      muted:    Boolean(r.muted),
      archived: Boolean(r.archived),
    }))
    for (const conv of this._conversations) {
      this._loadMessages(conv.id)
    }
  }

  private _loadMessages(cid: number): void {
    const c = getCore()
    if (!c) return
    const raw = parseSoft<unknown[]>(c.ngomaMessages(this._cid(cid), this.currentUserId))
    this._messages.set(
      cid,
      (raw ?? []).map((r: any) => ({
        id:             Number(r.id),
        conversationId: cid,
        authorId:       Number(r.authorId),
        text:           r.text as string,
        time:           parseDate(r.sentAt as string),
        replyToId:      r.replyToId && r.replyToId !== '0' ? Number(r.replyToId) : undefined,
        attachment:     r.attachment ? (r.attachment as string) : undefined,
        edited:         Boolean(r.edited),
        deleted:        Boolean(r.deleted),
        deletedForMe:   Boolean(r.deletedForMe),
        reactions:      parseReactions(r.reactions as string),
      }))
    )
  }

  // ---------------------------------------------------------------------------
  // Lecture
  // ---------------------------------------------------------------------------

  conversations(): Conversation[] { return this._conversations }

  messages(conversationId: number): Message[] {
    return this._messages.get(conversationId) ?? []
  }

  lastMessage(conversationId: number): Message | undefined {
    return [...this.messages(conversationId)].reverse().find((m) => !m.deleted)
  }

  // ---------------------------------------------------------------------------
  // Écriture
  // ---------------------------------------------------------------------------

  send(conversationId: number, text: string, opts?: { replyToId?: number; attachment?: string }): void {
    const c = getCore()
    if (!c) return
    const attachment = opts?.attachment ?? ''
    const meta = parseAttachment(attachment)

    // L'écran fournit une adresse blob: qui ne vit que dans l'onglet d'envoi.
    // On enregistre donc le contenu du fichier (data URL), limité à 500 Ko (RG-M4, RG-F3).
    if (meta && meta.url.startsWith('blob:')) {
      if (meta.size > MAX_MEDIA_BYTES) {
        console.error(`[NGoma] pièce jointe refusée : ${Math.round(meta.size / 1024)} Ko, maximum 500 Ko.`)
        return
      }
      fetch(meta.url)
        .then((r) => r.blob())
        .then(readAsDataUrl)
        .then((dataUrl) => this._sendNow(conversationId, text, opts?.replyToId,
          JSON.stringify({ ...meta, url: dataUrl })))
        .catch((e) => console.error('[NGoma] lecture de la pièce jointe impossible :', e))
      return
    }
    this._sendNow(conversationId, text, opts?.replyToId, attachment)
  }

  private _sendNow(conversationId: number, text: string, replyToId: number | undefined, attachment: string): void {
    const c = getCore()
    if (!c) return
    this._write((done) => c.ngomaSend(
      this._cid(conversationId),
      this.currentUserId,
      text,
      String(replyToId ?? 0),
      attachment,
      done,
    ), 'envoi du message')
  }

  edit(messageId: number, text: string): void {
    const c = getCore()
    if (!c) return
    this._write((done) => c.ngomaEditMessage(String(messageId), this.currentUserId, text, done), 'modification du message')
  }

  remove(messageId: number): void {
    const c = getCore()
    if (!c) return
    this._write((done) => c.ngomaDeleteMessage(String(messageId), this.currentUserId, done), 'suppression du message')
  }

  /** « Supprimer pour moi » (RG-M11) : masque le message pour l'utilisateur connecté seulement. */
  removeForMe(messageId: number): void {
    const c = getCore()
    if (!c) return
    this._write((done) => c.ngomaRemoveForMe(String(messageId), this.currentUserId, done), 'suppression pour moi')
  }

  react(messageId: number, emoji: string): void {
    const c = getCore()
    if (!c) return
    // Les emojis passent directement (👍 ❤️ 😂 😮) — le core les accepte tels quels
    this._write((done) => c.ngomaReact(String(messageId), this.currentUserId, emoji, done), 'réaction')
  }

  /** Conversations dont la remise à zéro des non-lus est en cours d'écriture. */
  private _marking = new Set<number>()

  /**
   * RG-M9 : remet les non-lus à 0. L'écran rappelle markRead à chacun de ses rendus (son effet dépend
   * d'un objet bridge recréé à chaque rendu) : sans garde, chaque écriture relance un rendu, qui relance
   * une écriture… On n'écrit donc que s'il y a vraiment des non-lus, et une seule fois à la fois.
   */
  markRead(conversationId: number): void {
    const c = getCore()
    if (!c) return
    const conv = this._conversations.find((x) => x.id === conversationId)
    if (!conv || conv.unread === 0 || this._marking.has(conversationId)) return
    this._marking.add(conversationId)
    conv.unread = 0   // affichage immédiat, sans attendre l'écriture
    write((done) => c.ngomaMarkRead(this._cid(conversationId), this.currentUserId, done))
      .then((raw) => {
        report(raw, 'lecture')
        this._marking.delete(conversationId)
        this.reload()
        this.emit()
      })
  }

  setPinned(conversationId: number, value: boolean): void {
    this._patchConv((c, done) =>
      c.ngomaSetPinned(this._cid(conversationId), this.currentUserId, value, done))
  }

  setMuted(conversationId: number, value: boolean): void {
    this._patchConv((c, done) =>
      c.ngomaSetMuted(this._cid(conversationId), this.currentUserId, value, done))
  }

  setArchived(conversationId: number, value: boolean): void {
    this._patchConv((c, done) =>
      c.ngomaSetArchived(this._cid(conversationId), this.currentUserId, value, done))
  }

  /** Supprime la conversation du côté de l'utilisateur connecté seulement. */
  deleteConversation(conversationId: number): void {
    const c = getCore()
    if (!c) return
    this._write((done) => c.ngomaDeleteConversation(this._cid(conversationId), this.currentUserId, done), 'suppression de la conversation')
  }

  /**
   * Crée une conversation, ou rouvre celle qui existe déjà (RG-C2).
   * title = identifiant (téléphone ou e-mail) de l'interlocuteur (RG-C3).
   * L'écran attend l'identifiant de la conversation tout de suite, mais l'écriture (TGate.data) est
   * asynchrone : on vérifie l'interlocuteur par une lecture, on renvoie un identifiant provisoire,
   * et la conversation apparaît sous cet identifiant dès qu'elle est enregistrée.
   * Renvoie -1 si l'interlocuteur n'existe pas (l'écran affiche alors son message d'erreur).
   */
  createConversation(title: string): number {
    const c = getCore()
    if (!c) return new MessagingBridgeMock().createConversation(title)

    const identifier = title.trim()
    const found = parseSoft<any[]>(c.ngomaSearchUsers(identifier, this.currentUserId)) ?? []
    if (!found.some((u) => u.identifier === identifier)) return -1

    const provisional = MessagingBridgeCore._nextProvisionalId++
    write((done) => c.ngomaCreateConversation(this.currentUserId, identifier, done)).then((raw) => {
      const result = parseSoft<{ id: string; existing: boolean }>(raw)
      if (result) {
        const real = Number(result.id)
        this._aliases.set(provisional, real)
        // Conversation rouverte : ses messages déjà connus ne doivent pas déclencher le son
        const known = this._knownReceived.get(real)
        if (known !== undefined) this._knownReceived.set(provisional, known)
      } else report(raw, 'création de la conversation')
      this.reload()
      this.emit()
    })
    return provisional
  }

  // ---------------------------------------------------------------------------
  // Helpers privés
  // ---------------------------------------------------------------------------

  /** Identifiant réel (core) d'une conversation affichée, sous forme de chaîne. */
  private _cid(shownId: number): string {
    return String(this._aliases.get(shownId) ?? shownId)
  }

  /** Identifiant affiché d'une conversation : le provisoire si l'écran l'a reçu à la création. */
  private _shown(realId: number): number {
    for (const [provisional, real] of this._aliases) if (real === realId) return provisional
    return realId
  }

  private _patchConv(action: (c: NGomaCore, done: (json: string) => void) => void): void {
    const c = getCore()
    if (!c) return
    this._write((done) => action(c, done), 'modification de la conversation')
  }

  /** Écriture puis relecture des conversations et des messages, une fois l'enregistrement fait. */
  private _write(call: (done: (json: string) => void) => void, action: string): void {
    write(call).then((raw) => {
      report(raw, action)
      this.reload()
      this.emit()
    })
  }
}

// =============================================================================
// VideoBridgeCore : publications, likes, commentaires et réponses (module 3)
// =============================================================================

/** RG-F3 : taille maximale d'une photo ou d'une vidéo enregistrée sans serveur (500 Ko). */
const MAX_MEDIA_BYTES = 500 * 1024

/** Contenu des médias déjà lus (data URL) : un média ne change jamais, on ne le lit qu'une fois (RG-F5). */
const mediaCache = new Map<number, string>()

function mediaUrl(mediaId: number): string {
  let url = mediaCache.get(mediaId)
  if (url === undefined) {
    const c = getCore()
    const r = c ? parseSoft<{ data: string }>(c.ngomaMediaData(String(mediaId))) : null
    url = r?.data ?? ''
    mediaCache.set(mediaId, url)
  }
  return url
}

/** Pièce jointe telle que l'écran de conversation l'envoie : { url, name, type, size } en JSON. */
type AttachmentMeta = { url: string; name: string; type: string; size: number }

function parseAttachment(raw: string): AttachmentMeta | null {
  if (!raw.startsWith('{')) return null
  try {
    const p = JSON.parse(raw)
    return typeof p?.url === 'string' ? { ...p, size: Number(p.size) || 0 } : null
  } catch { return null }
}

function readAsDataUrl(file: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload  = () => resolve(reader.result as string)
    reader.onerror = () => reject(reader.error)
    reader.readAsDataURL(file)
  })
}

function toPost(r: any): Post {
  const type = r.mediaType === 'image' || r.mediaType === 'video' ? (r.mediaType as 'image' | 'video') : undefined
  return {
    id:        Number(r.id),
    authorId:  swapMe(Number(r.authorId)),
    caption:   r.caption as string,
    mediaUrl:  r.mediaId ? mediaUrl(Number(r.mediaId)) : '',
    mediaType: type,
    time:      parseDate(r.publishedAt as string),
    edited:    Boolean(r.edited),
    likes:     ((r.likes as number[]) ?? []).map(swapMe),
  }
}

function toComment(r: any, postId: number): PostComment {
  return {
    id:       Number(r.id),
    postId,
    authorId: swapMe(Number(r.authorId)),
    text:     r.text as string,
    time:     parseDate(r.createdAt as string),
    parentId: r.parentId ? Number(r.parentId) : undefined,
    edited:   Boolean(r.edited),
    deleted:  Boolean(r.deleted),
    likes:    ((r.likes as number[]) ?? []).map(swapMe),
  }
}

class VideoBridgeCore implements VideoBridge {

  private readonly mock   = new VideoBridgeMock()
  private readonly poller = new Poller(() => this.invalidate())
  // Cache relu à chaque changement et toutes les 5 s : les écrans relisent le bridge à chaque affichage.
  private postsCache: Post[] | null = null
  private commentsCache = new Map<number, PostComment[]>()

  subscribe(listener: () => void): () => void {
    if (!getCore()) return this.mock.subscribe(listener)
    return this.poller.subscribe(listener)
  }

  private invalidate(): void {
    this.postsCache = null
    this.commentsCache.clear()
  }

  private changed(): void {
    this.invalidate()
    this.poller.emit()
  }

  /** Écriture du core puis relecture du fil, une fois l'enregistrement fait. */
  private write(call: (done: (json: string) => void) => void, action: string): void {
    write(call).then((raw) => {
      report(raw, action)
      this.changed()
    })
  }

  /** Identifiant réel de l'utilisateur connecté, ou null (l'action est alors ignorée). */
  private me(): string | null {
    if (currentUserId == null) { console.warn('[NGoma] aucun utilisateur connecté'); return null }
    return String(currentUserId)
  }

  // ── Lecture ────────────────────────────────────────────────────────────────

  posts(): Post[] {
    const c = getCore()
    if (!c) return this.mock.posts()
    if (!this.postsCache) this.postsCache = (parseSoft<any[]>(c.ngomaPosts()) ?? []).map(toPost)
    return this.postsCache
  }

  userPosts(userId: number): Post[] {
    const c = getCore()
    if (!c) return this.mock.userPosts(userId)
    return (parseSoft<any[]>(c.ngomaUserPosts(String(swapMe(userId)))) ?? []).map(toPost)
  }

  comments(postId: number): PostComment[] {
    const c = getCore()
    if (!c) return this.mock.comments(postId)
    let list = this.commentsCache.get(postId)
    if (!list) {
      list = (parseSoft<any[]>(c.ngomaComments(String(postId))) ?? []).map((r) => toComment(r, postId))
      this.commentsCache.set(postId, list)
    }
    return list
  }

  // ── Publications ───────────────────────────────────────────────────────────

  /**
   * Publie une légende et/ou une photo ou vidéo de 500 Ko maximum (RG-P1, RG-F2, RG-F3, RG-F6).
   * La lecture du fichier est asynchrone : la publication apparaît dans le fil dès qu'elle est enregistrée.
   * L'écran n'utilise pas la valeur renvoyée ; on renvoie une publication provisoire.
   */
  publish(input: { caption: string; file?: File }): Post {
    const c = getCore()
    if (!c) return this.mock.publish(input)
    const pending: Post = { id: -1, authorId: ME, caption: input.caption, mediaUrl: '', time: Date.now(), likes: [] }
    const me = this.me()
    if (!me) return pending

    const file = input.file
    if (!file) {
      this.write((done) => c.ngomaCreatePost(me, input.caption, '', '', '0', done), 'publication')
      return pending
    }
    const type = file.type.startsWith('image/') ? 'image' : file.type.startsWith('video/') ? 'video' : ''
    if (!type) { console.error('[NGoma] publication refusée : seules les photos et les vidéos sont acceptées.'); return pending }
    if (file.size > MAX_MEDIA_BYTES) {
      console.error(`[NGoma] publication refusée : le fichier fait ${Math.round(file.size / 1024)} Ko, le maximum est 500 Ko.`)
      return pending
    }
    readAsDataUrl(file)
      .then((data) => this.write((done) => c.ngomaCreatePost(me, input.caption, type, data, String(file.size), done), 'publication'))
      .catch((e) => console.error('[NGoma] lecture du fichier impossible :', e))
    return pending
  }

  editPost(postId: number, caption: string): void {
    const c = getCore(); const me = this.me()
    if (!c) return this.mock.editPost(postId, caption)
    if (!me) return
    this.write((done) => c.ngomaEditPost(String(postId), me, caption, done), 'modification de la publication')
  }

  removePost(postId: number): void {
    const c = getCore(); const me = this.me()
    if (!c) return this.mock.removePost(postId)
    if (!me) return
    this.write((done) => c.ngomaDeletePost(String(postId), me, done), 'suppression de la publication')
  }

  toggleLike(postId: number): void {
    const c = getCore(); const me = this.me()
    if (!c) return this.mock.toggleLike(postId)
    if (!me) return
    this.write((done) => c.ngomaToggleLike(String(postId), me, done), 'like')
  }

  // ── Commentaires et réponses ───────────────────────────────────────────────

  addComment(postId: number, text: string, parentId?: number): void {
    const c = getCore(); const me = this.me()
    if (!c) return this.mock.addComment(postId, text, parentId)
    if (!me) return
    this.write((done) => c.ngomaAddComment(String(postId), me, text, String(parentId ?? 0), done), 'commentaire')
  }

  editComment(commentId: number, text: string): void {
    const c = getCore(); const me = this.me()
    if (!c) return this.mock.editComment(commentId, text)
    if (!me) return
    this.write((done) => c.ngomaEditComment(String(commentId), me, text, done), 'modification du commentaire')
  }

  removeComment(commentId: number): void {
    const c = getCore(); const me = this.me()
    if (!c) return this.mock.removeComment(commentId)
    if (!me) return
    this.write((done) => c.ngomaRemoveComment(String(commentId), me, done), 'suppression du commentaire')
  }

  toggleCommentLike(commentId: number): void {
    const c = getCore(); const me = this.me()
    if (!c) return this.mock.toggleCommentLike(commentId)
    if (!me) return
    this.write((done) => c.ngomaToggleCommentLike(String(commentId), me, done), 'like du commentaire')
  }
}

// =============================================================================
// Point de bascule : TModeler si disponible, mock sinon
// =============================================================================

export function makeMessagingBridge(userId: number): MessagingBridge {
  if (getCore()) return new MessagingBridgeCore(String(userId))
  return new MessagingBridgeMock()
}

export function subscribeToSound(bridge: MessagingBridge, cb: () => void): () => void {
  if (bridge instanceof MessagingBridgeCore) return bridge.subscribeSound(cb)
  return () => {}
}

export function destroyBridge(bridge: MessagingBridge): void {
  if (bridge instanceof MessagingBridgeCore) bridge.destroy()
}

export const accountBridge: AccountBridge = new AccountBridgeCore()
export const messagingBridge: MessagingBridge = new MessagingBridgeMock()
// Publications (M1 SI, module 3) : ?crans livr?s par Foundation avec le mock du mod?le.
// ? brancher sur votre core : ngomaPosts, ngomaUserPosts, ngomaCreatePost, ngomaLikePost, ngomaComments...
// Branché : VideoBridgeCore (TModeler si le core est chargé, mock sinon).
export const videoBridge: VideoBridge = new VideoBridgeCore()

export * from './types'
export { ME } from './mock'
export { makeMessagingBridge as createMessagingBridge }
