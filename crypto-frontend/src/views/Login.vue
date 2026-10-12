<template>
  <div class="login-shell">
    <aside class="product-panel" aria-label="CryptoGuard 产品能力">
      <header class="brand">
        <span class="brand-mark" aria-hidden="true">
          <svg viewBox="0 0 32 32" width="34" height="34">
            <path
              d="M16 2 L28 7 V16 C28 23 22.5 28.5 16 30.5 C9.5 28.5 4 23 4 16 V7 Z"
              fill="none"
              stroke="currentColor"
              stroke-width="1.6"
            />
            <polyline
              points="9,18 12.5,18 14.5,12 17.5,22 19.5,16 23,16"
              fill="none"
              stroke="currentColor"
              stroke-width="1.8"
              stroke-linejoin="round"
              stroke-linecap="round"
            />
          </svg>
        </span>
        <span class="brand-word">CryptoGuard</span>
        <span class="brand-rule" />
        <span class="brand-kicker">QUANT SENTINEL</span>
      </header>

      <div class="product-copy">
        <p class="section-kicker">REALTIME MARKET INTELLIGENCE</p>
        <h1 class="headline">为加密市场异常<br />架设实时哨兵</h1>
        <p class="dek">多源融合定价、数据质量门禁、智能追因与在线模型信号，在同一证据链上协同。</p>

        <figure class="signal-scope">
          <figcaption class="scope-caption">
            <span class="status-dot" />SIGNAL / ANOMALY DETECTION
          </figcaption>
          <svg class="scope-chart" viewBox="0 0 460 120" preserveAspectRatio="none">
            <polyline
              class="scope-line"
              points="0,82 28,74 56,86 84,60 112,70 140,52 168,64 196,40 224,58 252,46 280,66 308,34 336,54 364,30 392,62 420,44 460,56"
              fill="none"
            />
            <circle class="scope-anomaly" cx="364" cy="30" r="5" />
          </svg>
          <div class="candles" aria-hidden="true">
            <i
              v-for="(candle, index) in candles"
              :key="index"
              :class="['candle', candle.up ? 'up' : 'down']"
              :style="{ height: candle.h + '%', bottom: candle.b + '%' }"
            />
          </div>
        </figure>

        <ul class="capability-list">
          <li v-for="line in bootlog" :key="line">
            <span class="prompt">›</span>
            <span>{{ line }}</span>
            <span class="ready">READY</span>
          </li>
        </ul>
      </div>

      <footer class="product-footer">
        <span class="status-dot" />安全通道
        <span class="footer-separator">/</span>
        <span class="mono">{{ buildStamp }}</span>
      </footer>
    </aside>

    <main class="access-panel">
      <section class="access-card" aria-labelledby="login-title">
        <p class="eyebrow">ACCESS TERMINAL</p>
        <h2 id="login-title" class="access-title">登录</h2>
        <p v-if="route.query.reason === 'session-changed'" class="access-subtitle" role="status">
          其他标签页的登录状态已变更，本页已清空旧会话。请重新登录。
        </p>
        <p v-else class="access-subtitle">输入凭证以进入监控控制台</p>

        <form class="login-form" novalidate @submit.prevent="submitLogin">
          <div class="field" :class="{ 'has-error': errors.username }">
            <label for="login-user">身份凭证 <span>USERNAME</span></label>
            <div class="control">
              <svg
                aria-hidden="true"
                viewBox="0 0 24 24"
                width="16"
                height="16"
                fill="none"
                stroke="currentColor"
                stroke-width="1.8"
              >
                <circle cx="12" cy="8" r="3.5" />
                <path d="M5 20c0-3.6 3.1-6 7-6s7 2.4 7 6" stroke-linecap="round" />
              </svg>
              <input
                id="login-user"
                v-model="form.username"
                type="text"
                autocomplete="username"
                spellcheck="false"
                placeholder="请输入用户名"
                @blur="validateField('username')"
                @input="errors.username = ''"
              />
            </div>
            <span v-if="errors.username" class="field-error">{{ errors.username }}</span>
          </div>

          <div class="field" :class="{ 'has-error': errors.password }">
            <label for="login-pass">访问密码 <span>PASSWORD</span></label>
            <div class="control">
              <svg
                aria-hidden="true"
                viewBox="0 0 24 24"
                width="16"
                height="16"
                fill="none"
                stroke="currentColor"
                stroke-width="1.8"
              >
                <rect x="5" y="10.5" width="14" height="9" rx="2" />
                <path d="M8 10.5V8a4 4 0 0 1 8 0v2.5" stroke-linecap="round" />
              </svg>
              <input
                id="login-pass"
                v-model="form.password"
                :type="showPassword ? 'text' : 'password'"
                autocomplete="current-password"
                placeholder="请输入密码"
                @blur="validateField('password')"
                @input="errors.password = ''"
              />
              <button
                type="button"
                class="reveal-button"
                :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                @click="showPassword = !showPassword"
              >
                {{ showPassword ? '隐藏' : '显示' }}
              </button>
            </div>
            <span v-if="errors.password" class="field-error">{{ errors.password }}</span>
          </div>

          <button type="submit" class="submit-button" :disabled="loading">
            <span v-if="loading" class="spinner" aria-hidden="true" />
            <span>{{ loading ? '认证中…' : '进入控制台' }}</span>
            <span v-if="!loading" aria-hidden="true">→</span>
          </button>
        </form>

        <div v-if="showDemoAccess" class="demo-access" aria-label="本地演示入口">
          <div class="demo-divider"><span>LOCAL PREVIEW</span></div>
          <button type="button" class="demo-button" :disabled="loading" @click="enterDemo">
            <span class="demo-indicator" aria-hidden="true" />
            <span>
              <strong>进入本地演示</strong>
              <small>无需后端，仅用于查看界面与降级状态</small>
            </span>
            <span class="demo-arrow" aria-hidden="true">→</span>
          </button>
        </div>

        <p class="register-link">
          还没有账号？<router-link to="/register">创建新账户</router-link>
        </p>
      </section>
    </main>
  </div>
</template>

<script setup>
import { reactive, ref, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { login, startDevelopmentDemoSession } from '@/api/auth'

const router = useRouter()
const route = useRoute()
const loading = ref(false)
let disposed = false
onBeforeUnmount(() => {
  disposed = true
})
const showPassword = ref(false)
const showDemoAccess = import.meta.env.DEV
const buildStamp = new Date().getFullYear()

const form = reactive({
  username: import.meta.env.DEV ? 'admin' : '',
  password: ''
})
const errors = reactive({ username: '', password: '' })

const bootlog = [
  '多源行情接入：OKX · BINANCE · BYBIT',
  '数据质量评分与发布门禁',
  '模型信号与版本治理',
  '受限调查智能协同大脑'
]
const candles = [
  { h: 26, b: 30, up: true },
  { h: 40, b: 18, up: true },
  { h: 22, b: 44, up: false },
  { h: 52, b: 12, up: true },
  { h: 30, b: 36, up: false },
  { h: 46, b: 22, up: true },
  { h: 34, b: 40, up: false },
  { h: 58, b: 16, up: true },
  { h: 28, b: 48, up: false },
  { h: 44, b: 26, up: true },
  { h: 38, b: 34, up: true },
  { h: 24, b: 52, up: false }
]

const validateField = (key) => {
  if (!form[key]?.trim()) {
    errors[key] = key === 'username' ? '身份凭证不能为空' : '安全访问密码不能为空'
    return false
  }
  errors[key] = ''
  return true
}

const resolveRedirect = (value) => {
  const target = typeof value === 'string' ? value : ''
  return target.startsWith('/') && !target.startsWith('//') ? target : '/dashboard'
}

const submitLogin = async () => {
  if (disposed) return
  const usernameValid = validateField('username')
  const passwordValid = validateField('password')
  if (!usernameValid || !passwordValid || loading.value) return

  loading.value = true
  try {
    const authData = await login(form.username, form.password)
    if (disposed) return
    if (!authData?.accessToken) {
      ElMessage.error(authData?.message || '认证失败：后端未返回令牌')
      return
    }
    ElMessage.success('认证成功，欢迎回来')
    await router.replace(resolveRedirect(route.query.redirect))
  } catch (error) {
    if (disposed) return
    const detail = error.response?.data?.message || error.message || '网络连接异常'
    ElMessage.error('登录失败: ' + detail)
  } finally {
    if (!disposed) loading.value = false
  }
}

const enterDemo = async () => {
  if (disposed || loading.value) return
  loading.value = true
  try {
    startDevelopmentDemoSession()
    ElMessage.success('已进入本地演示模式')
    await router.replace(resolveRedirect(route.query.redirect))
  } catch (error) {
    if (disposed) return
    ElMessage.error(error.message || '无法创建本地演示会话')
  } finally {
    if (!disposed) loading.value = false
  }
}
</script>

<style scoped>
.login-shell {
  position: fixed;
  inset: 0;
  display: grid;
  grid-template-columns: minmax(0, 1.08fr) minmax(420px, 0.92fr);
  overflow: hidden;
  background: var(--color-bg-page);
  color: var(--color-text-primary);
  font-family: var(--font-sans);
}

.product-panel,
.access-panel {
  min-width: 0;
}

.product-panel {
  display: flex;
  flex-direction: column;
  padding: clamp(32px, 5vw, 64px);
  border-right: 1px solid var(--color-border-base);
  background: var(--color-bg-card);
}

.brand {
  display: flex;
  align-items: center;
  gap: var(--space-3);
}

.brand-mark {
  display: inline-flex;
  color: var(--color-brand-500);
}

.brand-word {
  font-family: var(--font-display);
  font-size: var(--text-xl);
  font-weight: var(--font-weight-bold);
}

.brand-rule {
  width: 1px;
  height: 18px;
  background: var(--color-border-strong);
}

.brand-kicker,
.section-kicker,
.eyebrow {
  font-family: var(--font-mono);
  font-size: var(--text-xs);
  letter-spacing: 0.14em;
}

.brand-kicker {
  color: var(--color-text-tertiary);
}

.product-copy {
  display: flex;
  flex: 1;
  flex-direction: column;
  justify-content: center;
  max-width: 560px;
}

.section-kicker,
.eyebrow {
  color: var(--color-accent-text);
}

.headline {
  margin: var(--space-3) 0 var(--space-4);
  font-family: var(--font-display);
  font-size: clamp(36px, 4.4vw, 58px);
  font-weight: var(--font-weight-semibold);
  line-height: 1.08;
  letter-spacing: -0.02em;
}

.dek {
  max-width: 520px;
  margin: 0 0 var(--space-8);
  color: var(--color-text-secondary);
  font-size: var(--text-base);
  line-height: var(--leading-loose);
}

.signal-scope {
  position: relative;
  margin: 0 0 var(--space-6);
  padding: var(--space-4);
  overflow: hidden;
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-xl);
  background: var(--color-bg-elevated);
}

.scope-caption {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  color: var(--color-text-tertiary);
  font-family: var(--font-mono);
  font-size: var(--text-xs);
  letter-spacing: 0.1em;
}

.scope-chart {
  display: block;
  width: 100%;
  height: 96px;
}

.scope-line {
  stroke: var(--color-brand-500);
  stroke-width: 2;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.scope-anomaly {
  fill: var(--color-warning);
}

.candles {
  position: absolute;
  inset: auto var(--space-4) 10px var(--space-4);
  display: flex;
  align-items: flex-end;
  height: 40px;
  gap: 6px;
  opacity: 0.24;
}

.candle {
  position: relative;
  flex: 1;
  border-radius: var(--radius-xs);
}

.candle.up {
  background: var(--color-up);
}

.candle.down {
  background: var(--color-down);
}

.capability-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  margin: 0;
  padding: 0;
  list-style: none;
}

.capability-list li {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  color: var(--color-text-secondary);
  font-family: var(--font-mono);
  font-size: var(--text-xs);
}

.prompt {
  color: var(--color-brand-500);
}

.ready {
  margin-left: auto;
  padding: 2px 6px;
  border: 1px solid var(--color-up-border);
  border-radius: var(--radius-sm);
  background: var(--color-up-bg);
  color: var(--color-success-text);
  font-size: 10px;
  letter-spacing: 0.08em;
}

.product-footer {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  color: var(--color-text-tertiary);
  font-family: var(--font-mono);
  font-size: var(--text-xs);
}

.status-dot {
  width: 7px;
  height: 7px;
  flex: none;
  border-radius: var(--radius-full);
  background: var(--color-success);
}

.footer-separator {
  color: var(--color-border-strong);
}

.access-panel {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: clamp(28px, 5vw, 64px);
  background: var(--color-bg-page);
}

.access-card {
  width: min(100%, 420px);
  padding: clamp(28px, 4vw, 40px);
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-xl);
  background: var(--color-bg-card);
  box-shadow: var(--shadow-sm);
}

.eyebrow {
  margin: 0 0 var(--space-3);
}

.access-title {
  margin: 0;
  font-family: var(--font-display);
  font-size: var(--text-2xl);
  font-weight: var(--font-weight-bold);
}

.access-subtitle {
  margin: var(--space-2) 0 var(--space-8);
  color: var(--color-text-secondary);
  font-size: var(--text-sm);
}

.login-form {
  display: flex;
  flex-direction: column;
  gap: var(--space-5);
}

.field label {
  display: flex;
  align-items: baseline;
  gap: var(--space-2);
  margin-bottom: var(--space-2);
  color: var(--color-text-primary);
  font-size: var(--text-xs);
  font-weight: var(--font-weight-semibold);
}

.field label span {
  color: var(--color-text-tertiary);
  font-family: var(--font-mono);
  font-size: 10px;
  font-weight: var(--font-weight-normal);
  letter-spacing: 0.1em;
}

.control {
  display: flex;
  align-items: center;
  height: 48px;
  gap: var(--space-3);
  padding: 0 var(--space-3);
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-lg);
  background: var(--color-bg-elevated);
  color: var(--color-text-tertiary);
  transition: border-color var(--duration-fast) var(--ease-out);
}

.control:focus-within {
  border-color: var(--color-border-focus);
  outline: 3px solid color-mix(in srgb, var(--color-border-focus) 14%, transparent);
}

.control input {
  min-width: 0;
  height: 100%;
  flex: 1;
  border: 0;
  outline: 0;
  background: transparent;
  color: var(--color-text-primary);
  font: inherit;
}

.control input::placeholder {
  color: var(--color-text-tertiary);
}

.reveal-button {
  padding: var(--space-1);
  border: 0;
  background: transparent;
  color: var(--color-text-secondary);
  cursor: pointer;
  font-size: var(--text-xs);
}

.reveal-button:hover {
  color: var(--color-brand-500);
}

.field.has-error .control {
  border-color: var(--color-danger);
}

.field-error {
  display: block;
  margin-top: var(--space-2);
  color: var(--color-danger);
  font-family: var(--font-mono);
  font-size: var(--text-xs);
}

.submit-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 48px;
  gap: var(--space-2);
  margin-top: var(--space-1);
  border: 1px solid var(--color-brand-600);
  border-radius: var(--radius-lg);
  background: var(--color-brand-600);
  color: var(--color-text-inverse);
  cursor: pointer;
  font-family: var(--font-sans);
  font-size: var(--text-base);
  font-weight: var(--font-weight-semibold);
  transition: background-color var(--duration-fast) var(--ease-out);
}

.submit-button:hover:not(:disabled) {
  background: var(--color-brand-700);
}

.submit-button:disabled {
  cursor: progress;
  opacity: 0.68;
}

.demo-access {
  margin-top: var(--space-6);
}

.demo-divider {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  color: var(--color-text-tertiary);
  font-family: var(--font-mono);
  font-size: 10px;
  letter-spacing: 0.14em;
}

.demo-divider::before,
.demo-divider::after {
  height: 1px;
  flex: 1;
  background: var(--color-border-light);
  content: '';
}

.demo-button {
  display: grid;
  grid-template-columns: auto 1fr auto;
  align-items: center;
  width: 100%;
  gap: var(--space-3);
  margin-top: var(--space-4);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-lg);
  background: var(--color-bg-sunken);
  color: var(--color-text-primary);
  cursor: pointer;
  text-align: left;
  transition:
    border-color var(--duration-fast) var(--ease-out),
    background-color var(--duration-fast) var(--ease-out);
}

.demo-button:hover:not(:disabled) {
  border-color: var(--color-brand-400);
  background: var(--color-bg-hover);
}

.demo-button:disabled {
  cursor: progress;
  opacity: 0.68;
}

.demo-button strong,
.demo-button small {
  display: block;
}

.demo-button strong {
  font-size: var(--text-sm);
  font-weight: var(--font-weight-semibold);
}

.demo-button small {
  margin-top: 2px;
  color: var(--color-text-secondary);
  font-size: var(--text-xs);
}

.demo-indicator {
  width: 9px;
  height: 9px;
  border: 2px solid var(--color-brand-400);
  border-radius: var(--radius-full);
  box-shadow: 0 0 0 4px color-mix(in srgb, var(--color-brand-400) 12%, transparent);
}

.demo-arrow {
  color: var(--color-accent-text);
  font-family: var(--font-mono);
}

.spinner {
  width: 16px;
  height: 16px;
  border: 2px solid color-mix(in srgb, var(--color-text-inverse) 35%, transparent);
  border-top-color: var(--color-text-inverse);
  border-radius: var(--radius-full);
  animation: spin var(--duration-progress) var(--ease-linear) infinite;
}

.register-link {
  margin: var(--space-6) 0 0;
  color: var(--color-text-secondary);
  font-size: var(--text-sm);
  text-align: center;
}

.register-link a {
  color: var(--color-accent-text);
  font-weight: var(--font-weight-semibold);
  text-decoration: none;
}

.register-link a:hover {
  text-decoration: underline;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 1024px) {
  .login-shell {
    grid-template-columns: 1fr;
  }

  .product-panel {
    display: none;
  }
}

@media (max-width: 640px) {
  .access-panel {
    align-items: stretch;
    padding: 0;
  }

  .access-card {
    display: flex;
    flex-direction: column;
    justify-content: center;
    border: 0;
    border-radius: 0;
    box-shadow: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .spinner {
    animation-duration: var(--duration-shimmer);
  }
}
</style>
