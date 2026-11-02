import { useNavigate } from '@tanstack/react-router'
import { lazy, Suspense, useEffect, useId, useState } from 'react'

import { loginReasonMessage, safeRedirect, type LoginReason } from '@/domains/session'
import type { Platform } from '@/shared/lib/platform'
import { BrandMark, Button, Dialog, preloadDialogs } from '@/shared/ui'

// The forms show only in the dialog, so they load with it.
const LoginForm = lazy(() => import('./LoginForm').then((module) => ({ default: module.LoginForm })))
const RegisterForm = lazy(() => import('./RegisterForm').then((module) => ({ default: module.RegisterForm })))

// The live market scene is the page's backdrop; the top bar and the forms never wait for it.
const MarketScene = lazy(() => import('./MarketScene').then((module) => ({ default: module.MarketScene })))

type AuthMode = 'login' | 'register'

export interface AuthPageProps {
  platform: Platform
  /** Which form the page opens with. */
  mode: AuthMode
  /** The page to open after signing in; only same-site paths are honoured. */
  redirect?: string | undefined
  /** Why the application sent the user here. */
  reason?: LoginReason | undefined
}

// The product introduction loads the first time someone reaches for it.
const AboutPanel = lazy(() => import('./AboutPanel').then((module) => ({ default: module.AboutPanel })))

/**
 * What CryptoGuard is: opened by clicking (or tapping) the button, and by a mouse hovering over it.
 * Escape hides it without moving the pointer, until the pointer has left.
 */
function About(): React.JSX.Element {
  const [pinned, setPinned] = useState(false)
  const [hovered, setHovered] = useState(false)
  const [dismissed, setDismissed] = useState(false)
  const panelId = useId()
  const shown = !dismissed && (pinned || hovered)
  // Once asked for, the panel stays loaded.
  const [wanted, setWanted] = useState(false)
  if (shown && !wanted) setWanted(true)

  // Escape works wherever the focus is, since the panel may be open under the pointer only.
  useEffect(() => {
    if (!shown) return undefined
    const onKeyDown = (event: KeyboardEvent): void => {
      if (event.key !== 'Escape') return
      setDismissed(true)
      setPinned(false)
    }
    document.addEventListener('keydown', onKeyDown)
    return () => {
      document.removeEventListener('keydown', onKeyDown)
    }
  }, [shown])

  return (
    <div
      className="relative"
      onPointerEnter={(event) => {
        if (event.pointerType === 'mouse') setHovered(true)
      }}
      onPointerLeave={() => {
        setHovered(false)
        setDismissed(false)
      }}
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) setPinned(false)
      }}
    >
      <Button
        variant="ghost"
        aria-expanded={shown}
        aria-controls={panelId}
        onClick={() => {
          // A mouse has usually opened the panel by hovering before it clicks; the click keeps it open.
          setDismissed(pinned)
          setPinned(!pinned)
        }}
      >
        了解 CryptoGuard
      </Button>
      <div
        id={panelId}
        hidden={!shown}
        className="absolute top-full right-0 z-20 w-[22rem] pt-2 max-sm:fixed max-sm:inset-x-4 max-sm:top-16 max-sm:w-auto"
      >
        {wanted && (
          <Suspense fallback={null}>
            <AboutPanel />
          </Suspense>
        )}
      </div>
    </div>
  )
}

/**
 * Sign-in and sign-up: the live fused prices of the coins the product follows, full screen, with the forms in
 * a dialog. Someone sent here to sign in (a redirect or a reason) gets the sign-in form at once, and
 * /register opens the sign-up form; a visitor sees the scene first and opens a form from the top bar.
 */
export function AuthPage({ platform, mode, redirect, reason }: AuthPageProps): React.JSX.Element {
  const navigate = useNavigate()
  const [open, setOpen] = useState(mode === 'register' || redirect !== undefined || reason !== undefined)
  const [form, setForm] = useState<AuthMode>(mode)
  const [created, setCreated] = useState<string | undefined>(undefined)
  const reasonNotice = loginReasonMessage(reason)
  const notice = created === undefined ? reasonNotice : `账号 ${created} 已创建，请登录。`

  const show = (next: AuthMode): void => {
    setForm(next)
    setOpen(true)
  }

  // The dialog and the form it holds would load one after the other on the first open; fetching both
  // as the page mounts lets a visitor sent here to sign in see the form without waiting twice.
  useEffect(() => {
    preloadDialogs()
    void (mode === 'register' ? import('./RegisterForm') : import('./LoginForm'))
  }, [mode])

  return (
    <div className="relative isolate min-h-dvh overflow-hidden bg-ink-0">
      <main className="absolute inset-0">
        <Suspense fallback={null}>
          <MarketScene platform={platform} paused={open} />
        </Suspense>
      </main>

      <header className="pointer-events-none relative z-10 flex items-center justify-between gap-4 px-4 pt-5 sm:px-8">
        <div className="flex items-center gap-3">
          <BrandMark size="lg" />
          <div className="sr-only sm:not-sr-only">
            <h1 className="text-lg leading-tight font-bold tracking-tight text-text-1">
              Crypto<span className="text-brand">Guard</span>
            </h1>
            <p className="text-xs tracking-wider text-text-3">多源行情风控终端</p>
          </div>
        </div>
        <nav aria-label="登录与注册" className="pointer-events-auto flex items-center gap-1.5">
          <About />
          <Button
            variant="ghost"
            onClick={() => {
              show('login')
            }}
          >
            登录
          </Button>
          <Button
            variant="primary"
            onClick={() => {
              show('register')
            }}
          >
            免费注册
          </Button>
        </nav>
      </header>

      <Dialog open={open} onOpenChange={setOpen} title={form === 'login' ? '登录' : '创建账号'} hideTitle width="sm">
        <div className="flex flex-col gap-6 px-7 pt-7 pb-7">
          <div aria-hidden="true" className="flex items-center gap-3">
            <BrandMark size="lg" />
            <p className="text-xl leading-tight font-bold tracking-tight text-text-1">
              {form === 'login' ? '欢迎回来' : '创建账号'}
            </p>
          </div>
          <Suspense fallback={<p className="py-10 text-center text-sm text-text-3">正在准备表单…</p>}>
            {form === 'login' ? (
              <LoginForm
                key={created ?? 'login'}
                platform={platform}
                onSignedIn={() => {
                  void navigate({ href: safeRedirect(redirect), replace: true })
                }}
                notice={notice}
                initialUsername={created ?? ''}
                onCreateAccount={() => {
                  setForm('register')
                }}
              />
            ) : (
              <RegisterForm
                platform={platform}
                onRegistered={(username) => {
                  setCreated(username)
                  setForm('login')
                }}
                onSignIn={() => {
                  setForm('login')
                }}
              />
            )}
          </Suspense>
        </div>
      </Dialog>
    </div>
  )
}
