import { useMutation } from '@tanstack/react-query'
import { useNavigate } from '@tanstack/react-router'
import { lazy, Suspense, useRef, useState } from 'react'

import {
  LoginFailure,
  loginFailureMessage,
  loginReasonMessage,
  safeRedirect,
  sessionMutations,
  type LoginReason,
} from '@/domains/session'
import type { Platform } from '@/shared/lib/platform'
import { BrandMark, Button, PasswordField, TextField } from '@/shared/ui'

// The product panel only shows on wide screens; the form never waits for it.
const LoginShowcase = lazy(() => import('./LoginShowcase').then((module) => ({ default: module.LoginShowcase })))

export interface LoginPageProps {
  platform: Platform
  /** The page to open after signing in; only same-site paths are honoured. */
  redirect?: string | undefined
  /** Why the application sent the user here. */
  reason?: LoginReason | undefined
}

type FieldName = 'username' | 'password'

const REQUIRED: Readonly<Record<FieldName, string>> = {
  username: '请输入用户名',
  password: '请输入密码',
}

/** Sign-in: the only page reachable without a session. */
export function LoginPage({ platform, redirect, reason }: LoginPageProps): React.JSX.Element {
  const navigate = useNavigate()
  const login = useMutation(sessionMutations.login(platform))
  const [values, setValues] = useState<Record<FieldName, string>>({ username: '', password: '' })
  const [errors, setErrors] = useState<Record<FieldName, string | undefined>>({
    username: undefined,
    password: undefined,
  })
  const usernameRef = useRef<HTMLInputElement>(null)
  const passwordRef = useRef<HTMLInputElement>(null)
  const notice = loginReasonMessage(reason)

  const missing = (field: FieldName): string | undefined => (values[field].trim() === '' ? REQUIRED[field] : undefined)

  const change = (field: FieldName, value: string): void => {
    setValues((current) => ({ ...current, [field]: value }))
    setErrors((current) => ({ ...current, [field]: undefined }))
  }

  const submit = (event: { preventDefault: () => void }): void => {
    event.preventDefault()
    if (login.isPending) return
    const found = { username: missing('username'), password: missing('password') }
    setErrors(found)
    if (found.username !== undefined) {
      usernameRef.current?.focus()
      return
    }
    if (found.password !== undefined) {
      passwordRef.current?.focus()
      return
    }
    // Callbacks given to mutate run only while this page is mounted, so a late result never navigates.
    login.mutate(
      { username: values.username.trim(), password: values.password },
      {
        onSuccess: () => {
          void navigate({ href: safeRedirect(redirect), replace: true })
        },
      },
    )
  }

  const failure = login.error instanceof LoginFailure ? loginFailureMessage(login.error) : undefined

  return (
    <div className="lg:grid lg:min-h-dvh lg:grid-cols-[minmax(0,7fr)_minmax(25rem,5fr)]">
      <Suspense fallback={<div aria-hidden="true" className="hidden border-r border-rule bg-ink-0 lg:block" />}>
        <LoginShowcase />
      </Suspense>

      <main className="flex min-h-dvh flex-col items-center bg-ink-1 px-4 py-12 sm:justify-center sm:px-10 lg:min-h-0">
        <div className="flex w-full max-w-[380px] flex-col gap-[22px]">
          <div className="flex items-center gap-3 lg:hidden">
            <BrandMark />
            <div>
              <p className="text-md font-semibold text-text-1">CryptoGuard</p>
              <p className="text-xs text-text-3">多源行情风控终端</p>
            </div>
          </div>
          <div className="flex flex-col gap-1.5">
            <h1 className="text-xl font-semibold tracking-tight text-text-1">登录</h1>
            <p className="text-text-2">使用你的工作账号进入值守终端。</p>
          </div>
          {notice !== undefined && (
            <output className="rounded-control border border-rule bg-ink-2 px-3 py-2 text-sm text-text-1">
              {notice}
            </output>
          )}
          <form noValidate onSubmit={submit} className="flex flex-col gap-4">
            <TextField
              ref={usernameRef}
              label="用户名"
              name="username"
              autoComplete="username"
              value={values.username}
              error={errors.username}
              onChange={(event) => {
                change('username', event.target.value)
              }}
              onBlur={() => {
                setErrors((current) => ({ ...current, username: missing('username') }))
              }}
            />
            <PasswordField
              ref={passwordRef}
              label="密码"
              name="password"
              autoComplete="current-password"
              value={values.password}
              error={errors.password}
              onChange={(event) => {
                change('password', event.target.value)
              }}
              onBlur={() => {
                setErrors((current) => ({ ...current, password: missing('password') }))
              }}
            />
            {failure !== undefined && (
              <p role="alert" className="text-sm text-critical-fg">
                {failure}
              </p>
            )}
            <Button type="submit" variant="primary" size="lg" disabled={login.isPending} className="mt-1 w-full">
              {login.isPending ? '正在登录…' : '登录'}
            </Button>
          </form>
        </div>
      </main>
    </div>
  )
}
