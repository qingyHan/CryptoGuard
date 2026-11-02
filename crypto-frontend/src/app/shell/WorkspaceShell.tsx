import { ListIcon } from '@phosphor-icons/react/dist/csr/List'
import { MagnifyingGlassIcon } from '@phosphor-icons/react/dist/csr/MagnifyingGlass'
import { SparkleIcon } from '@phosphor-icons/react/dist/csr/Sparkle'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { Link, useNavigate, useRouterState } from '@tanstack/react-router'
import { lazy, Suspense, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'

import { CopilotLaunchContext, type CopilotLaunch } from '@/domains/cognition'
import { SignOutDialog, sessionQueries } from '@/domains/session'
import type { Conversation } from '@/pages/copilot'
import { AppearanceProvider, createAppearanceController, type ThemePreference } from '@/shared/lib/appearance'
import { useMediaQuery } from '@/shared/lib/media'
import type { Platform } from '@/shared/lib/platform'
import { createRealtimeHub, RealtimeProvider } from '@/shared/lib/realtime'
import { readDockWidth, readSidebar, saveDockWidth, saveSidebar, type SidebarPreference } from '@/shared/lib/storage'
import {
  BrandMark,
  Dialog,
  DockHostContext,
  IconButton,
  Kbd,
  ModifierKbd,
  preloadDialogs,
  type DockHost,
  type DockTopicEntry,
} from '@/shared/ui'

import { AccountSummary } from './AccountSummary'
import { ConversationHostContext } from './conversation-host'
import type { DockTab } from './EvidenceDock'
import { NAVIGATION, navigationFor, type NavigationEntry } from './navigation'
import { PulseStrip } from './PulseStrip'
import { Sidebar, SidebarNav } from './Sidebar'

// The account menu and the command palette are separate chunks: the page renders first, and the
// overlays (Base UI, cmdk) follow. The account menu loads straight away behind a look-alike summary;
// the palette loads when first opened, or shortly after the page is up.
// The dock is drawn only once something is put in it or it is opened: most visits never need it.
const EvidenceDock = lazy(() => import('./EvidenceDock').then((module) => ({ default: module.EvidenceDock })))
const AccountMenu = lazy(() => import('./AccountMenu').then((module) => ({ default: module.AccountMenu })))
const loadCommandPalette = () => import('./CommandPalette')
/** Long enough for the page's own requests to go first. */
const PRELOAD_DELAY_MS = 1500
const CommandPalette = lazy(() => loadCommandPalette().then((module) => ({ default: module.CommandPalette })))

/** The investigation conversation's chunk: its controller and its panel. */
const loadCopilot = () => import('@/pages/copilot')
/** From this width the evidence dock sits beside the page instead of over it. */
const WIDE_DOCK = '(min-width: 1280px)'
/** Below this width the sidebar starts folded, until the reader chooses. */
const ROOMY_SIDEBAR = '(min-width: 1280px)'
/** Where the sidebar shows (`lg`); narrower, the pages are in the drawer. */
const SIDEBAR_SHOWN = '(min-width: 1024px)'

/** Ends a workspace's conversation once it exists: the workspace closed. */
async function disposeWhenLoaded(load: Promise<Conversation> | undefined): Promise<void> {
  ;(await load)?.dispose()
}

export interface WorkspaceShellProps {
  platform: Platform
  children: ReactNode
}

/** The product's mark and name; leads to the default workspace. */
function BrandLink(): React.JSX.Element {
  return (
    <Link to="/" className="flex shrink-0 items-center gap-2.5 rounded-control pr-2">
      <BrandMark size="sm" />
      <span className="text-md font-bold tracking-tight text-text-1">
        Crypto<span className="text-brand">Guard</span>
      </span>
    </Link>
  )
}

/**
 * The frame around every signed-in workspace: the navigation sidebar on the left (wide screens), a
 * one-row top bar (the pulse ribbon, search, the evidence dock and the account) and the page itself in
 * `main`. Narrow screens open the pages from a drawer instead of the sidebar.
 */
export function WorkspaceShell({ platform, children }: WorkspaceShellProps): React.JSX.Element {
  const navigate = useNavigate()
  const profile = useQuery(sessionQueries.me(platform))
  const [drawerOpen, setDrawerOpen] = useState(false)
  // Any change of page closes the drawer, whichever link or history step caused it.
  const pathname = useRouterState({ select: (state) => state.location.pathname })
  // A page whose code or data is still on its way after a link was followed.
  const loadingPage = useRouterState({ select: (state) => state.status === 'pending' })
  const [drawerPathname, setDrawerPathname] = useState(pathname)
  if (drawerPathname !== pathname) {
    setDrawerPathname(pathname)
    setDrawerOpen(false)
  }
  // The sidebar: folded or open and how wide, as this browser keeps it; a fold never chosen follows the screen.
  const [sidebar, setSidebar] = useState<SidebarPreference>(readSidebar)
  const roomy = useMediaQuery(ROOMY_SIDEBAR)
  const folded = sidebar.folded ?? !roomy
  // From the latest preference: a fold and a width can change in one gesture.
  const keepSidebar = (change: (current: SidebarPreference) => SidebarPreference): void => {
    setSidebar((current) => {
      const next = change(current)
      saveSidebar(next)
      return next
    })
  }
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
      // A key pressed while an input method is composing belongs to the input method.
      if (event.isComposing) return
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

  // Ctrl/⌘ B folds and unfolds the sidebar from anywhere in the workspace, text fields included (there
  // is no rich text to make bold). Not while the sidebar is hidden, where it would change a preference
  // with nothing to show for it, nor while a dialog is open, which owns the keyboard until it closes.
  const sidebarShown = useMediaQuery(SIDEBAR_SHOWN)
  useEffect(() => {
    if (!sidebarShown) return undefined
    const toggle = (event: KeyboardEvent): void => {
      if (event.isComposing) return
      if (document.querySelector('[role="dialog"], [role="alertdialog"]') !== null) return
      if ((event.ctrlKey || event.metaKey) && !event.altKey && !event.shiftKey && event.key.toLowerCase() === 'b') {
        event.preventDefault()
        setSidebar((current) => {
          const next = { ...current, folded: !folded }
          saveSidebar(next)
          return next
        })
      }
    }
    window.addEventListener('keydown', toggle)
    return () => {
      window.removeEventListener('keydown', toggle)
    }
  }, [folded, sidebarShown])

  // This browser's appearance, kept in step with other tabs and the system while a workspace is open.
  const [appearance] = useState(createAppearanceController)
  useEffect(() => appearance.watch(), [appearance])

  // The realtime link lives as long as the workspace: it needs a session, which the login page lacks.
  const [realtime] = useState(() =>
    createRealtimeHub({
      open: platform.openRealtime,
      token: () => platform.session.token(),
      renew: () => platform.session.renew(),
    }),
  )
  useEffect(() => {
    realtime.start()
    return () => {
      realtime.stop()
    }
  }, [realtime])

  // The evidence dock and its conversation: the conversation is created the first time the dock is
  // wanted and then lives as long as the workspace, so a turn in flight survives moving between pages.
  const queryClient = useQueryClient()
  const wideDock = useMediaQuery(WIDE_DOCK)
  const [dockOpen, setDockOpen] = useState(false)
  const [dockWidth, setDockWidth] = useState(readDockWidth)
  const [conversation, setConversation] = useState<Conversation | undefined>(undefined)
  // The conversation's creation, started the first time it is wanted (a lazily loaded resource, not a
  // copy of state). Created once, so the function stays the same across renders.
  const [conversationLoader] = useState(() => {
    let load: Promise<Conversation> | undefined
    return {
      ensure: (): Promise<Conversation> => {
        load ??= loadCopilot().then((module) => {
          const created = module.workspaceConversation(queryClient, platform)
          setConversation(created)
          return created
        })
        return load
      },
      loaded: (): Promise<Conversation> | undefined => load,
    }
  })
  const ensureConversation = conversationLoader.ensure
  useEffect(
    () => () => {
      void disposeWhenLoaded(conversationLoader.loaded())
    },
    [conversationLoader],
  )
  // A context value: a new object on every render of the shell would re-render every consumer.
  const conversationHost = useMemo(
    () => ({
      conversation,
      ensure: () => {
        void conversationLoader.ensure()
      },
    }),
    [conversation, conversationLoader],
  )
  // On the investigation page the conversation is the page itself; the dock keeps only page topics.
  const onCopilotPage = pathname === '/copilot'
  // A page's own topic in the dock (an alert's detail, say), and which tab the dock shows.
  const [pageTopic, setPageTopic] = useState<DockTopicEntry | undefined>(undefined)
  const [dockTab, setDockTab] = useState<DockTab>('copilot')
  // The page topic's own element, made once and kept for the life of the workspace: a topic renders
  // into it whether or not the dock shows it, so collapsing the dock or switching its tab only hides
  // the topic (its state, its reads and its usage events go on); the dock takes the element in while
  // it shows the topic.
  const [topicElement] = useState(() => {
    const element = document.createElement('div')
    element.className = 'flex min-h-0 flex-1 flex-col'
    return element
  })
  const showsPage = pageTopic !== undefined && dockTab === 'page'
  const openDock = (open: boolean): void => {
    if (open && !showsPage && !onCopilotPage) void ensureConversation()
    setDockOpen(open)
  }
  const openCopilotPage = (): void => {
    setDockOpen(false)
    void navigate({ to: '/copilot' })
  }
  const chooseTab = (tab: DockTab): void => {
    if (tab === 'copilot') void ensureConversation()
    setDockTab(tab)
  }
  // Created once, from setters only: the host must stay the same across renders, or every page topic
  // would register itself again on each render of the shell.
  const [showTopic] = useState(() => (topic: DockTopicEntry): (() => void) => {
    setPageTopic(topic)
    return () => {
      setPageTopic((current) => (current === topic ? undefined : current))
    }
  })
  // A topic with a new label (a page put a new subject there) opens the dock on it.
  const [shownLabel, setShownLabel] = useState<string | undefined>(undefined)
  if (pageTopic?.label !== shownLabel) {
    setShownLabel(pageTopic?.label)
    if (pageTopic !== undefined) {
      setDockTab('page')
      setDockOpen(true)
    }
  }
  // A context value, for the same reason: every page topic reads it.
  const dockHost = useMemo((): DockHost => ({ slot: topicElement, show: showTopic }), [topicElement, showTopic])
  const launchCopilot = (launch: CopilotLaunch): void => {
    if (!onCopilotPage) {
      setDockTab('copilot')
      setDockOpen(true)
    }
    const offer = async (): Promise<void> => {
      ;(await ensureConversation()).offer(launch)
    }
    void offer()
  }
  const resizeDock = (width: number): void => {
    setDockWidth(width)
    saveDockWidth(width)
  }
  // The dock stays under the sticky top bar, whose height follows the pulse ribbon's content; the
  // observer reports the height once when it starts observing, and on every change after.
  const header = useRef<HTMLElement>(null)
  const [headerHeight, setHeaderHeight] = useState(0)
  useEffect(() => {
    const observer = new ResizeObserver(([entry]) => {
      if (entry !== undefined) setHeaderHeight(entry.target.getBoundingClientRect().height)
    })
    if (header.current !== null) observer.observe(header.current)
    return () => {
      observer.disconnect()
    }
  }, [])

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
        <CopilotLaunchContext value={launchCopilot}>
          <ConversationHostContext value={conversationHost}>
            <DockHostContext value={dockHost}>
              <a
                href="#main-content"
                className="fixed top-2 left-2 z-50 -translate-y-16 rounded-control bg-brand px-3 py-2 text-sm font-medium text-on-brand focus:translate-y-0"
              >
                跳到主要内容
              </a>
              <div className="flex min-h-dvh">
                <Sidebar
                  navigation={navigation}
                  folded={folded}
                  onFold={(next) => {
                    keepSidebar((current) => ({ ...current, folded: next }))
                  }}
                  width={sidebar.width}
                  onWidth={(width) => {
                    keepSidebar((current) => ({ ...current, width }))
                  }}
                />
                <div className="flex min-w-0 flex-1 flex-col">
                  <header ref={header} className="sticky top-0 z-20 border-b border-rule bg-ink-1/90 backdrop-blur-md">
                    {/* Shown once a page has taken a moment to come, so a quick one does not flicker. */}
                    <div
                      aria-hidden="true"
                      className={`pointer-events-none absolute inset-x-0 -bottom-px h-0.5 overflow-hidden transition-opacity duration-150 ${loadingPage ? 'opacity-100 delay-200' : 'opacity-0'}`}
                    >
                      {loadingPage && (
                        <span className="block h-full w-2/5 bg-brand motion-safe:animate-page-loading motion-reduce:w-full motion-reduce:opacity-60" />
                      )}
                    </div>
                    <div className="flex h-14 items-center gap-2 pr-3 pl-2 lg:pr-5 lg:pl-1">
                      <IconButton
                        label="打开导航"
                        className="lg:hidden"
                        onClick={() => {
                          setDrawerOpen(true)
                        }}
                      >
                        <ListIcon size={20} aria-hidden="true" />
                      </IconButton>
                      <Link to="/" aria-label="CryptoGuard 首页" className="shrink-0 rounded-control lg:hidden">
                        <BrandMark size="sm" />
                      </Link>
                      <div className="min-w-0 flex-1">
                        <PulseStrip platform={platform} />
                      </div>
                      <div className="flex shrink-0 items-center gap-1.5">
                        <button
                          type="button"
                          aria-keyshortcuts="Control+K Meta+K"
                          onClick={openPalette}
                          className="flex h-9 items-center gap-2 rounded-control bg-ink-2 pr-2 pl-3 text-sm whitespace-nowrap text-text-3 transition-colors duration-150 ease-out hover:text-text-1 2xl:min-w-56"
                        >
                          <MagnifyingGlassIcon size={16} aria-hidden="true" />
                          {/* Read by screen readers at every width; shown from 2xl up, where the strip has room. */}
                          <span className="sr-only 2xl:not-sr-only">搜索页面与操作</span>
                          <span className="ml-auto hidden items-center gap-0.5 sm:flex" aria-hidden="true">
                            <ModifierKbd />
                            <Kbd>K</Kbd>
                          </span>
                        </button>
                        {!onCopilotPage && (
                          <IconButton
                            label={dockOpen ? '收起证据坞' : '打开证据坞'}
                            aria-expanded={dockOpen}
                            onClick={() => {
                              openDock(!dockOpen)
                            }}
                          >
                            <SparkleIcon size={20} weight={dockOpen ? 'fill' : 'regular'} aria-hidden="true" />
                          </IconButton>
                        )}
                        <div className="hidden lg:block">{account}</div>
                      </div>
                    </div>
                  </header>
                  <div className="flex flex-1">
                    <main
                      id="main-content"
                      tabIndex={-1}
                      aria-busy={loadingPage}
                      className="min-w-0 flex-1 outline-none"
                    >
                      <div className="mx-auto w-full max-w-[1680px]">{children}</div>
                    </main>
                    {(onCopilotPage
                      ? pageTopic !== undefined
                      : dockOpen || conversation !== undefined || pageTopic !== undefined) && (
                      <Suspense fallback={null}>
                        <EvidenceDock
                          open={dockOpen}
                          onOpenChange={openDock}
                          wide={wideDock}
                          width={dockWidth}
                          onWidth={resizeDock}
                          top={headerHeight}
                          conversation={conversation}
                          pageLabel={pageTopic?.label}
                          tab={dockTab}
                          onTab={chooseTab}
                          topicElement={topicElement}
                          conversationElsewhere={onCopilotPage}
                          onOpenPage={openCopilotPage}
                        />
                      </Suspense>
                    )}
                  </div>
                </div>
              </div>

              <Dialog
                open={drawerOpen}
                onOpenChange={setDrawerOpen}
                title="导航"
                hideTitle
                placement="left"
                width="rail"
              >
                <div className="flex h-14 shrink-0 items-center border-b border-rule px-4">
                  <BrandLink />
                </div>
                <nav aria-label="主导航" className="min-h-0 flex-1 overflow-y-auto">
                  <SidebarNav
                    navigation={navigation}
                    folded={false}
                    withFooter
                    onNavigate={() => {
                      setDrawerOpen(false)
                    }}
                  />
                </nav>
                <div className="border-t border-rule p-3">{account}</div>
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
            </DockHostContext>
          </ConversationHostContext>
        </CopilotLaunchContext>
      </RealtimeProvider>
    </AppearanceProvider>
  )
}
