import { useMutation } from '@tanstack/react-query'
import { useRef, useState } from 'react'

import { accountMutations, RegisterFailure, registerFailureMessage } from '@/domains/account'
import type { Platform } from '@/shared/lib/platform'
import { Button, PasswordField, TextField } from '@/shared/ui'

type FieldName = 'username' | 'email' | 'password' | 'confirm'
type Values = Record<FieldName, string>

/** The backend's RegisterRequest rules: username 3–20, password 8–20 with letters and digits, email optional but well-formed. */
const RULES: Readonly<Record<FieldName, (values: Values) => string | undefined>> = {
  username: ({ username }) => {
    const trimmed = username.trim()
    if (trimmed === '') return '请输入用户名'
    return trimmed.length < 3 || trimmed.length > 20 ? '用户名需为 3–20 个字符' : undefined
  },
  email: ({ email }) => {
    const trimmed = email.trim()
    return trimmed === '' || /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(trimmed) ? undefined : '邮箱格式不正确'
  },
  password: ({ password }) => {
    if (password === '') return '请输入密码'
    if (password.length < 8 || password.length > 20) return '密码需为 8–20 个字符'
    // Java's RegisterRequest pattern excludes these five line terminators.
    if (/[\n\r\u0085\u2028\u2029]/.test(password)) return '密码不能包含换行字符'
    return /[A-Za-z]/.test(password) && /\d/.test(password) ? undefined : '密码需同时包含字母与数字'
  },
  confirm: ({ password, confirm }) => {
    if (confirm === '') return '请再次输入密码'
    return confirm === password ? undefined : '两次输入的密码不一致'
  },
}

const problemOf = (field: FieldName, values: Values): string | undefined => RULES[field](values)

const ORDER: readonly FieldName[] = ['username', 'email', 'password', 'confirm']

/** How varied the password is, 0–4: length, mixed case, digits with symbols. Advisory only. */
function strengthOf(password: string): number {
  if (password === '') return 0
  let score = 1
  if (password.length >= 10) score += 1
  if (/[a-z]/.test(password) && /[A-Z]/.test(password)) score += 1
  if (/\d/.test(password) && /[^\da-z]/i.test(password)) score += 1
  return score
}

const STRENGTH: readonly { label: string; bar: string }[] = [
  { label: '', bar: '' },
  { label: '弱', bar: 'bg-critical' },
  { label: '一般', bar: 'bg-warning' },
  { label: '良好', bar: 'bg-brand' },
  { label: '强', bar: 'bg-consensus' },
]

export interface RegisterFormProps {
  platform: Platform
  /** Called with the new username once the backend has created the account. */
  onRegistered: (username: string) => void
  onSignIn: () => void
}

export function RegisterForm({ platform, onRegistered, onSignIn }: RegisterFormProps): React.JSX.Element {
  const create = useMutation(accountMutations.register(platform))
  // isPending only changes on the next render; a second Enter in the same tick must not send again.
  const sending = useRef(false)
  const [values, setValues] = useState<Values>({ username: '', email: '', password: '', confirm: '' })
  const [errors, setErrors] = useState<Partial<Record<FieldName, string>>>({})
  const refs = {
    username: useRef<HTMLInputElement>(null),
    email: useRef<HTMLInputElement>(null),
    password: useRef<HTMLInputElement>(null),
    confirm: useRef<HTMLInputElement>(null),
  }

  const change = (field: FieldName, value: string): void => {
    setValues((current) => ({ ...current, [field]: value }))
    setErrors((current) => ({ ...current, [field]: undefined }))
  }
  const check = (field: FieldName): void => {
    setErrors((current) => ({ ...current, [field]: problemOf(field, values) }))
  }

  const submit = (event: { preventDefault: () => void }): void => {
    event.preventDefault()
    if (sending.current) return
    const found = Object.fromEntries(ORDER.map((field) => [field, problemOf(field, values)]))
    setErrors(found)
    const first = ORDER.find((field) => found[field] !== undefined)
    if (first !== undefined) {
      refs[first].current?.focus()
      return
    }
    const username = values.username.trim()
    sending.current = true
    // Callbacks given to mutate run only while this form is mounted, so a late result does nothing.
    create.mutate(
      { username, password: values.password, email: values.email },
      {
        onSuccess: (created) => {
          onRegistered(created)
        },
        onSettled: () => {
          sending.current = false
        },
      },
    )
  }

  const failure = create.error instanceof RegisterFailure ? registerFailureMessage(create.error) : undefined
  const strength = strengthOf(values.password)
  const field = (name: FieldName) => ({
    ref: refs[name],
    name,
    value: values[name],
    error: errors[name],
    onChange: (event: { target: { value: string } }) => {
      change(name, event.target.value)
    },
    onBlur: () => {
      check(name)
    },
  })

  return (
    <form noValidate onSubmit={submit} className="flex flex-col gap-4">
      <TextField label="用户名" autoComplete="username" maxLength={20} {...field('username')} />
      <TextField label="邮箱（可选）" type="email" autoComplete="email" {...field('email')} />
      <div className="flex flex-col gap-2">
        {/* No maxLength on passwords: a pasted password that is too long must be refused, not cut short. */}
        <PasswordField label="密码" autoComplete="new-password" {...field('password')} />
        <div className="flex items-center gap-1.5" aria-live="polite">
          {[1, 2, 3, 4].map((step) => (
            <span
              key={step}
              aria-hidden="true"
              className={`h-1 flex-1 rounded-full transition-colors duration-200 ${step <= strength ? (STRENGTH[strength]?.bar ?? '') : 'bg-ink-2'}`}
            />
          ))}
          <span className="w-16 text-right text-xs text-text-3">
            {strength === 0 ? '' : `强度：${STRENGTH[strength]?.label ?? ''}`}
          </span>
        </div>
      </div>
      <PasswordField label="确认密码" autoComplete="new-password" {...field('confirm')} />
      {failure !== undefined && (
        <p role="alert" className="text-sm text-critical-fg">
          {failure}
        </p>
      )}
      <Button type="submit" variant="primary" size="lg" disabled={create.isPending} className="mt-1 w-full">
        {create.isPending ? '正在创建…' : '创建账号'}
      </Button>
      <p className="flex items-center justify-center gap-1 text-sm text-text-3">
        已有账号？
        <button type="button" onClick={onSignIn} className="font-semibold text-brand hover:underline">
          返回登录
        </button>
      </p>
    </form>
  )
}
