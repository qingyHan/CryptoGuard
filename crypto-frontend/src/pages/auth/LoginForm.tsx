import { useMutation } from '@tanstack/react-query'
import { useRef, useState } from 'react'

import { LoginFailure, loginFailureMessage, sessionMutations } from '@/domains/session'
import type { Platform } from '@/shared/lib/platform'
import { Button, PasswordField, TextField } from '@/shared/ui'

type FieldName = 'username' | 'password'

const REQUIRED: Readonly<Record<FieldName, string>> = {
  username: '请输入用户名',
  password: '请输入密码',
}

export interface LoginFormProps {
  platform: Platform
  /** Called once signed in; the page decides where to go. */
  onSignedIn: () => void
  /** A note above the form: why the user is here, or that their new account is ready. */
  notice: string | undefined
  /** Prefills the username, e.g. right after creating the account. */
  initialUsername: string
  onCreateAccount: () => void
}

export function LoginForm({
  platform,
  onSignedIn,
  notice,
  initialUsername,
  onCreateAccount,
}: LoginFormProps): React.JSX.Element {
  const login = useMutation(sessionMutations.login(platform))
  const [values, setValues] = useState<Record<FieldName, string>>({ username: initialUsername, password: '' })
  const [errors, setErrors] = useState<Record<FieldName, string | undefined>>({
    username: undefined,
    password: undefined,
  })
  const usernameRef = useRef<HTMLInputElement>(null)
  const passwordRef = useRef<HTMLInputElement>(null)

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
    // Callbacks given to mutate run only while this form is mounted, so a late result never navigates.
    login.mutate(
      { username: values.username.trim(), password: values.password },
      {
        onSuccess: () => {
          onSignedIn()
        },
      },
    )
  }

  const failure = login.error instanceof LoginFailure ? loginFailureMessage(login.error) : undefined

  return (
    <form noValidate onSubmit={submit} className="flex flex-col gap-4">
      {notice !== undefined && (
        <output className="rounded-control bg-brand/10 px-3 py-2.5 text-sm text-text-1">{notice}</output>
      )}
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
      <p className="flex items-center justify-center gap-1 text-sm text-text-3">
        还没有账号？
        <button type="button" onClick={onCreateAccount} className="font-semibold text-brand hover:underline">
          创建账号
        </button>
      </p>
    </form>
  )
}
