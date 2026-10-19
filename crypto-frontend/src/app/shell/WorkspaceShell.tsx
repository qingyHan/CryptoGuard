import { ListIcon } from '@phosphor-icons/react/dist/csr/List'
import { MagnifyingGlassIcon } from '@phosphor-icons/react/dist/csr/MagnifyingGlass'
import { useQuery } from '@tanstack/react-query'
import { useMatches, useNavigate } from '@tanstack/react-router'
import { lazy, Suspense, useEffect, useState, type ReactNode } from 'react'

import { SignOutDialog, sessionQueries } from '@/domains/session'
import { AppearanceProvider, createAppearanceController, type ThemePreference } from '@/shared/lib/appearance'
import type { Platform } from '@/shared/lib/platform'
import { createRealtimeHub, RealtimeProvider, stompConnections } from '@/shared/lib/realtime'
import { Dialog, IconButton, Kbd, preloadDialogs } from '@/shared/ui'

import { AccountSummary } from './AccountSummary'
import { NAVIGATION, navigationFor, type NavigationEntry } from './navigation'
import { PulseStrip } from './PulseStrip'
import { BrandBlock, NavigationLinks, Sidebar } from './Sidebar'

// The account menu and the command palette are separate chunks: the page renders first, and the
// overlays (Base UI, cmdk) follow. The account menu loads straight away behind a look-alike summary;
// the palette loads when first opened, or shortly after the page is up.
const AccountMenu = lazy(() => import('./AccountMenu').then((module) => ({ default: module.AccountMenu })))
const loadCommandPalette = () => import('./CommandPalette')
/** Long enough for the page's own requests to go first. */
const PRELOAD_DELAY_MS = 1500
const CommandPalette = lazy(() => loadCommandPalette().then((module) => ({ default: module.CommandPalette })))

/** The backend's SockJS endpoint `/ws` also serves plain WebSocket at `/ws/websocket`, same origin. */
function realtimeUrl(): string {
  return `${location.protocol === 'https:' ? 'wss:' : 'ws:'}//${location.host}/ws/websocket`
}

export interface WorkspaceShellProps {
  platform: Platform
  children: ReactNode
}

/**
 * The frame around every signed-in workspace: the named sidebar with the account card, the top bar
 * with the breadcrumb and the command palette, and the page itself in `main`.
 */
export function WorkspaceShell({ platform, children }: WorkspaceShellProps): React.JSX.Element {
  const navigate = useNavigate()
  const profile = useQuery(sessionQueries.me(platform))
  const title = useMatches({ select: (matches) => matches.at(-1)?.staticData.title })
  const [drawerOpen, setDrawerOpen] = useState(false)
  const [paletteOpen, setPaletteOpen] = useState(false)
  const [paletteRequested, setPaletteRequested] = useState(false)
  const [signOutOpen, setSignOutOpen] = useState(false)

  const navigation = navigationFor(NAVIGATION, profile.data?.roles ?? [])
  const reachable = [
    ...navigation.groups.flatMap((group) => group.entries),
    ...navigation.footer,
    ...navigation.paletteOnly,
  ]

  const openPalette = (): void => {
    setPaletteRequested(true)
    setPaletteOpen(true)
  }

  // Ctrl/⌘ K opens the command palette from anywhere in the workspace.
  useEffect(() => {
    const toggle = (event: KeyboardEvent): void => {
      if ((event.ctrlKey || event.metaKey) && !event.altKey && event.key.toLowerCase() === 'k') {
        event.preventDefault()
        setPaletteRequested(true)
        setPaletteOpen((open) => !open)
      }
    }
    window.addEventListener('keydown', toggle)
    return () => {
      window.removeEventListener('keydown', toggle)
    }
  }, [])

  // This browser's appearance, kept in step with other tabs and the system while a workspace is open.
  const [appearance] = useState(createAppearanceController)
  useEffect(() => appearance.watch(), [appearance])

  // The realtime link lives as long as the workspace: it needs a session, which the login page lacks.
  const [realtime] = useState(() =>
    createRealtimeHub({
      open: platform.openRealtime ?? stompConnections(realtimeUrl()),
      token: () => platform.session.token(),
      renew: () => platform.session.refreshOnce(),
    }),
  )
  useEffect(() => {
    realtime.start()
    return () => {
      realtime.stop()
    }
  }, [realtime])

  // Fetch the overlays after the page is up, so the first Ctrl/⌘ K or sign-out opens without a wait.
  useEffect(() => {
    const timer = setTimeout(() => {
      void loadCommandPalette()
      preloadDialogs()
    }, PRELOAD_DELAY_MS)
    return () => {
      clearTimeout(timer)
    }
  }, [])

  const openPage = (entry: NavigationEntry): void => {
    setPaletteOpen(false)
    void navigate({ to: entry.to })
  }
  const chooseTheme = (theme: ThemePreference): void => {
    setPaletteOpen(false)
    appearance.set({ ...appearance.current().appearance, theme })
  }
  const askToSignOut = (): void => {
    setPaletteOpen(false)
    setSignOutOpen(true)
  }

  const account = (
    <Suspense fallback={<AccountSummary profile={profile} />}>
      <AccountMenu
        profile={profile}
        onOpenSettings={() => {
          setDrawerOpen(false)
          void navigate({ to: '/settings' })
        }}
        onSignOut={() => {
          setDrawerOpen(false)
          setSignOutOpen(true)
        }}
      />
    </Suspense>
  )

  return (
    <AppearanceProvider value={appearance}>
      <RealtimeProvider value={realtime}>
        <a
          href="#main-content"
          className="fixed top-2 left-2 z-50 -translate-y-16 rounded-control bg-brand px-3 py-2 text-sm font-medium text-on-brand focus:translate-y-0"
        >
          跳到主要内容
        </a>
        <div className="grid min-h-dvh md:grid-cols-[236px_minmax(0,1fr)]">
          <Sidebar navigation={navigation} account={account} />
          <div className="flex min-w-0 flex-col">
            <header className="sticky top-0 z-20 flex h-15 shrink-0 items-center gap-3.5 border-b border-rule bg-ink-0/90 px-4 backdrop-blur-md md:px-[22px]">
              <IconButton
                label="打开导航"
                className="md:hidden"
                onClick={() => {
                  setDrawerOpen(true)
                }}
              >
                <ListIcon size={20} aria-hidden="true" />
              </IconButton>
              <p className="flex min-w-0 items-center gap-2 text-sm whitespace-nowrap text-text-3">
                工作台
                {title !== undefined && (
                  <>
                    <span aria-hidden="true">/</span>
                    <span className="truncate font-medium text-text-1">{title}</span>
                  </>
                )}
              </p>
              <PulseStrip platform={platform} />
              <button
                type="button"
                aria-keyshortcuts="Control+K Meta+K"
                onClick={openPalette}
                className="ml-auto flex h-[34px] items-center gap-2 rounded-control border border-rule bg-ink-1 pr-2 pl-3 text-sm whitespace-nowrap text-text-3 transition-colors duration-150 ease-out hover:border-rule-strong hover:text-text-2 lg:min-w-60"
              >
                <MagnifyingGlassIcon size={16} aria-hidden="true" />
                {/* Read by screen readers at every width; shown from lg up. */}
                <span className="sr-only lg:not-sr-only">搜索页面与操作</span>
                <span className="ml-auto hidden items-center gap-0.5 sm:flex" aria-hidden="true">
                  <Kbd>Ctrl</Kbd>
                  <Kbd>K</Kbd>
                </span>
              </button>
            </header>
            <main id="main-content" tabIndex={-1} className="flex-1 outline-none">
              {children}
            </main>
          </div>
        </div>

        <Dialog open={drawerOpen} onOpenChange={setDrawerOpen} title="导航" hideTitle placement="left" width="rail">
          <BrandBlock />
          <nav aria-label="主导航" className="flex min-h-0 flex-1 flex-col">
            <NavigationLinks
              navigation={navigation}
              onNavigate={() => {
                setDrawerOpen(false)
              }}
            />
          </nav>
          <div className="p-2.5">{account}</div>
        </Dialog>
        {paletteRequested && (
          <Suspense fallback={null}>
            <CommandPalette
              open={paletteOpen}
              onOpenChange={setPaletteOpen}
              entries={reachable}
              onNavigate={openPage}
              onSignOut={askToSignOut}
              onTheme={chooseTheme}
            />
          </Suspense>
        )}
        <SignOutDialog platform={platform} open={signOutOpen} onOpenChange={setSignOutOpen} />
      </RealtimeProvider>
    </AppearanceProvider>
  )
}
