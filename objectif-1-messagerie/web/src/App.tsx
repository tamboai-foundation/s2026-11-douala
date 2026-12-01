import { useEffect, useRef, useState } from 'react'
import { accountBridge, createMessagingBridge, destroyBridge, subscribeToSound, type User } from './lib/bridge'
import type { MessagingBridge } from './lib/types'
import { startTModeler } from './lib/tm'
import Splash from './components/Splash'
import Auth from './components/Auth'
import Shell from './components/Shell'
import notificationSound from './notifications/notification_theme.wav'

type Phase = 'splash' | 'auth' | 'home'

export default function App() {
  const [phase, setPhase]   = useState<Phase>('splash')
  const [user, setUser]     = useState<User | null>(null)
  const [bridge, setBridge] = useState<MessagingBridge | null>(null)
  const audioRef            = useRef<HTMLAudioElement | null>(null)

  // Initialiser l'élément audio une seule fois
  useEffect(() => {
    const audio  = new Audio(notificationSound)
    audio.volume = 0.6
    audioRef.current = audio
    return () => { audio.pause() }
  }, [])

  // Brancher le son dès qu'un bridge est disponible
  useEffect(() => {
    if (!bridge) return
    const unsub = subscribeToSound(bridge, () => {
      const audio = audioRef.current
      if (!audio) return
      audio.currentTime = 0
      audio.play().catch(() => {
        // Navigateur bloque avant la première interaction — silencieux la première fois
      })
    })
    return unsub
  }, [bridge])

  useEffect(() => {
    let alive = true
    ;(async () => {
      await startTModeler()
      const u = await accountBridge.restoreSession()
      if (!alive) return
      if (u) {
        setUser(u)
        setBridge(createMessagingBridge(u.id))
        setPhase('home')
      } else {
        setPhase('auth')
      }
    })()
    return () => { alive = false }
  }, [])

  function handleLogin(u: User) {
    setUser(u)
    setBridge(createMessagingBridge(u.id))
    setPhase('home')
  }

  async function handleLogout() {
    await accountBridge.logout()
    if (bridge) destroyBridge(bridge)
    setUser(null)
    setBridge(null)
    setPhase('auth')
  }

  if (phase === 'splash') return <Splash />

  if (phase === 'auth' || !user || !bridge) {
    return <Auth onDone={handleLogin} />
  }

  return (
    <Shell
      user={user}
      bridge={bridge}
      onLogout={handleLogout}
    />
  )
}
