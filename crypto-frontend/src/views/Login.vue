<template>
  <div
    class="login"
    :class="{ 'is-ready': mounted }"
  >
    <!-- 背景层：栅格 + 扫描线 + 辉光 -->
    <div
      class="bg"
      aria-hidden="true"
    >
      <div class="bg-grid" />
      <div class="bg-scan" />
      <div class="bg-glow bg-glow--blue" />
      <div class="bg-glow bg-glow--amber" />
    </div>

    <!-- ════════ 左：量化终端驾驶舱 ════════ -->
    <aside
      class="cockpit"
      aria-hidden="true"
    >
      <header class="brand">
        <span class="brand-mark">
          <svg
            viewBox="0 0 32 32"
            width="34"
            height="34"
          >
            <defs>
              <linearGradient
                id="markGrad"
                x1="0"
                y1="0"
                x2="1"
                y2="1"
              >
                <stop
                  offset="0"
                  stop-color="#60a5fa"
                />
                <stop
                  offset="1"
                  stop-color="#f59e0b"
                />
              </linearGradient>
            </defs>
            <path
              d="M16 2 L28 7 V16 C28 23 22.5 28.5 16 30.5 C9.5 28.5 4 23 4 16 V7 Z"
              fill="none"
              stroke="url(#markGrad)"
              stroke-width="1.6"
            />
            <polyline
              points="9,18 12.5,18 14.5,12 17.5,22 19.5,16 23,16"
              fill="none"
              stroke="url(#markGrad)"
              stroke-width="1.8"
              stroke-linejoin="round"
              stroke-linecap="round"
            />
          </svg>
        </span>
        <span class="brand-word">CryptoGuard</span>
        <span class="brand-rule" />
        <span class="brand-kicker">QUANT&nbsp;SENTINEL&nbsp;TERMINAL</span>
      </header>

      <div class="cockpit-body">
        <h1 class="headline">
          为加密市场异常<br>
          架设<em>实时哨兵</em>
        </h1>
        <p class="dek">
          Lambda 架构 · 多源融合定价 · ReAct 智能追因 · ONNX 在线推理
        </p>

        <!-- 信号示波：异常检测的具象化 -->
        <figure class="scope">
          <figcaption class="scope-cap">
            <span class="dot dot--live" />SIGNAL&nbsp;/&nbsp;ANOMALY&nbsp;DETECTION
          </figcaption>
          <svg
            class="scope-svg"
            viewBox="0 0 460 120"
            preserveAspectRatio="none"
          >
            <polyline
              class="scope-line"
              points="0,82 28,74 56,86 84,60 112,70 140,52 168,64 196,40 224,58 252,46 280,66 308,34 336,54 364,30 392,62 420,44 460,56"
              fill="none"
            />
            <circle
              class="scope-anomaly"
              cx="364"
              cy="30"
              r="5"
            />
            <circle
              class="scope-anomaly-ring"
              cx="364"
              cy="30"
              r="5"
            />
          </svg>
          <!-- 蜡烛动机（抽象、无数字） -->
          <div class="candles">
            <i
              v-for="(c, i) in candles"
              :key="i"
              :class="['candle', c.up ? 'up' : 'down']"
              :style="{ height: c.h + '%', bottom: c.b + '%', animationDelay: (i * 60) + 'ms' }"
            />
          </div>
        </figure>

        <!-- 启动日志 -->
        <ul class="bootlog">
          <li
            v-for="(line, i) in bootlog"
            :key="i"
            :style="{ animationDelay: (420 + i * 110) + 'ms' }"
          >
            <span class="prompt">›</span>{{ line }}
            <span class="ok">OK</span>
          </li>
        </ul>
      </div>

      <footer class="cockpit-foot">
        <span class="dot dot--live" />SECURE CHANNEL · TLS
        <span class="foot-sep">/</span>
        <span class="mono">{{ buildStamp }}</span>
      </footer>
    </aside>

    <!-- ════════ 右：访问面板 ════════ -->
    <main class="access">
      <div class="access-inner">
        <p class="eyebrow">
          <span class="bracket">[</span> ACCESS TERMINAL <span class="bracket">]</span>
        </p>
        <h2 class="access-title">
          登录
        </h2>
        <p class="access-sub">
          输入凭证以进入监控控制台
        </p>

        <form
          class="form"
          novalidate
          @submit.prevent="submitLogin"
        >
          <div
            class="field"
            :class="{ 'has-error': errors.username }"
          >
            <label for="login-user">身份凭证 <span class="lbl-en">USERNAME</span></label>
            <div class="control">
              <svg
                class="ctrl-icon"
                viewBox="0 0 24 24"
                width="16"
                height="16"
                fill="none"
                stroke="currentColor"
                stroke-width="1.8"
              >
                <circle
                  cx="12"
                  cy="8"
                  r="3.5"
                /><path
                  d="M5 20c0-3.6 3.1-6 7-6s7 2.4 7 6"
                  stroke-linecap="round"
                />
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
              >
            </div>
            <span
              v-if="errors.username"
              class="err"
            >{{ errors.username }}</span>
          </div>

          <div
            class="field"
            :class="{ 'has-error': errors.password }"
          >
            <label for="login-pass">访问密码 <span class="lbl-en">PASSWORD</span></label>
            <div class="control">
              <svg
                class="ctrl-icon"
                viewBox="0 0 24 24"
                width="16"
                height="16"
                fill="none"
                stroke="currentColor"
                stroke-width="1.8"
              >
                <rect
                  x="5"
                  y="10.5"
                  width="14"
                  height="9"
                  rx="2"
                /><path
                  d="M8 10.5V8a4 4 0 0 1 8 0v2.5"
                  stroke-linecap="round"
                />
              </svg>
              <input
                id="login-pass"
                v-model="form.password"
                :type="showPassword ? 'text' : 'password'"
                autocomplete="current-password"
                placeholder="请输入密码"
                @blur="validateField('password')"
                @input="errors.password = ''"
                @keyup.enter="submitLogin"
              >
              <button
                type="button"
                class="reveal"
                :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                @click="showPassword = !showPassword"
              >
                <svg
                  v-if="showPassword"
                  viewBox="0 0 24 24"
                  width="16"
                  height="16"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="1.7"
                >
                  <path
                    d="M2 12s3.6-7 10-7 10 7 10 7-3.6 7-10 7-10-7-10-7z"
                    stroke-linejoin="round"
                  /><circle
                    cx="12"
                    cy="12"
                    r="2.8"
                  />
                </svg>
                <svg
                  v-else
                  viewBox="0 0 24 24"
                  width="16"
                  height="16"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="1.7"
                >
                  <path
                    d="M3 3l18 18"
                    stroke-linecap="round"
                  /><path
                    d="M10.6 6.2A10.6 10.6 0 0 1 12 6c6.4 0 10 6 10 6a17 17 0 0 1-3.4 3.9M6.2 7.4A17 17 0 0 0 2 12s3.6 7 10 7a10.4 10.4 0 0 0 3.3-.5"
                    stroke-linecap="round"
                    stroke-linejoin="round"
                  />
                </svg>
              </button>
            </div>
            <span
              v-if="errors.password"
              class="err"
            >{{ errors.password }}</span>
          </div>

          <button
            type="submit"
            class="submit"
            :class="{ 'is-loading': loading }"
            :disabled="loading"
          >
            <span class="submit-label">{{ loading ? '认证中…' : '进入控制台' }}</span>
            <svg
              v-if="!loading"
              class="submit-arrow"
              viewBox="0 0 24 24"
              width="18"
              height="18"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
            >
              <path
                d="M5 12h14M13 6l6 6-6 6"
                stroke-linecap="round"
                stroke-linejoin="round"
              />
            </svg>
            <span
              v-else
              class="spinner"
              aria-hidden="true"
            />
          </button>
        </form>

        <p class="to-register">
          还没有账号？<router-link
            to="/register"
            class="link"
          >
            创建新账户
          </router-link>
        </p>
      </div>
    </main>
  </div>
</template>

<script setup>
import { reactive, ref, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { login } from '@/api/auth'

const router = useRouter()
const route = useRoute()
const loading = ref(false)
const mounted = ref(false)
const showPassword = ref(false)
const buildStamp = new Date().getFullYear()

const form = reactive({
  username: import.meta.env.DEV ? 'admin' : '',
  password: ''
})
const errors = reactive({ username: '', password: '' })

// 驾驶舱装饰内容（与真实能力对应，非夸大）
const bootlog = [
  '连接多源行情 OKX · BINANCE · BYBIT',
  '校验数据质量评分 DQ-SSOT',
  '加载 ONNX 信号模型 · 版本门禁',
  '就绪 ReAct 智能协同大脑'
]
// 抽象蜡烛动机（无真实价格语义，仅氛围）
const candles = [
  { h: 26, b: 30, up: true }, { h: 40, b: 18, up: true }, { h: 22, b: 44, up: false },
  { h: 52, b: 12, up: true }, { h: 30, b: 36, up: false }, { h: 46, b: 22, up: true },
  { h: 34, b: 40, up: false }, { h: 58, b: 16, up: true }, { h: 28, b: 48, up: false },
  { h: 44, b: 26, up: true }, { h: 38, b: 34, up: true }, { h: 24, b: 52, up: false }
]

const validateField = (key) => {
  if (!form[key]?.trim()) {
    errors[key] = key === 'username' ? '身份凭证不能为空' : '安全访问密码不能为空'
    return false
  }
  errors[key] = ''
  return true
}

const submitLogin = async () => {
  const okUser = validateField('username')
  const okPass = validateField('password')
  if (!okUser || !okPass) return
  if (loading.value) return
  loading.value = true

  try {
    const authData = await login(form.username, form.password)
    if (authData?.accessToken) {
      ElMessage.success('认证成功，欢迎回来')
      const redirect = route.query.redirect || '/dashboard'
      setTimeout(() => router.replace(redirect), 300)
    } else {
      ElMessage.error(authData?.message || '认证失败：后端未返回令牌')
    }
  } catch (error) {
    const detail = error.response?.data?.message || error.message || '网络连接异常'
    ElMessage.error('登录失败: ' + detail)
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  requestAnimationFrame(() => { mounted.value = true })
})
</script>

<style scoped lang="scss">
/* ─────────────────────────────────────────────
   Quant Terminal · 暗色编辑/Bloomberg 终端登录
   本页自带暗色调，局部变量不污染全局 token
   ───────────────────────────────────────────── */
.login {
  --ink:    #05070e;
  --ink-2:  #0a0f1c;
  --panel:  rgba(13, 20, 36, 0.72);
  --line:   rgba(148, 163, 184, 0.12);
  --line-2: rgba(148, 163, 184, 0.22);
  --txt:    #e7ecf4;
  --muted:  #7d8aa3;
  --faint:  #4a5670;
  --blue:   #4d8dff;
  --blue-2: #2563eb;
  --amber:  #f5a524;
  --up:     #16c784;
  --down:   #ea3943;

  position: fixed;
  inset: 0;
  display: grid;
  grid-template-columns: 1.08fr 0.92fr;
  background: var(--ink);
  color: var(--txt);
  font-family: var(--font-sans);
  overflow: hidden;
}

/* ───── 背景层 ───── */
.bg { position: absolute; inset: 0; z-index: 0; pointer-events: none; }
.bg-grid {
  position: absolute; inset: -2px;
  background-image:
    linear-gradient(var(--line) 1px, transparent 1px),
    linear-gradient(90deg, var(--line) 1px, transparent 1px);
  background-size: 44px 44px;
  mask-image: radial-gradient(ellipse 80% 75% at 30% 35%, #000 30%, transparent 100%);
  opacity: 0.6;
}
.bg-scan {
  position: absolute; left: 0; right: 0; height: 28%;
  background: linear-gradient(180deg, transparent, rgba(77, 141, 255, 0.05), transparent);
  animation: scan 7s linear infinite;
}
.bg-glow { position: absolute; border-radius: 50%; filter: blur(90px); opacity: 0.5; }
.bg-glow--blue  { width: 520px; height: 520px; top: -180px; left: -120px; background: radial-gradient(circle, rgba(37,99,235,0.5), transparent 70%); }
.bg-glow--amber { width: 360px; height: 360px; bottom: -140px; right: 32%; background: radial-gradient(circle, rgba(245,165,36,0.22), transparent 70%); }

@keyframes scan { 0% { top: -28%; } 100% { top: 100%; } }

/* ───── 左：驾驶舱 ───── */
.cockpit {
  position: relative; z-index: 1;
  display: flex; flex-direction: column;
  padding: clamp(32px, 5vw, 64px);
  border-right: 1px solid var(--line);
  background:
    radial-gradient(ellipse 120% 80% at 0% 0%, rgba(37,99,235,0.10), transparent 55%),
    linear-gradient(180deg, rgba(10,15,28,0.4), rgba(5,7,14,0.2));
}

.brand { display: flex; align-items: center; gap: 12px; }
.brand-mark { display: inline-flex; filter: drop-shadow(0 0 10px rgba(77,141,255,0.35)); }
.brand-word {
  font-family: var(--font-display);
  font-weight: 700; font-size: 22px; letter-spacing: 0.3px; color: #fff;
}
.brand-rule { flex: 0 0 auto; width: 1px; height: 18px; background: var(--line-2); margin: 0 2px; }
.brand-kicker { font-family: var(--font-mono); font-size: 10px; letter-spacing: 2px; color: var(--faint); }

.cockpit-body { flex: 1; display: flex; flex-direction: column; justify-content: center; max-width: 540px; }

.headline {
  font-family: var(--font-display);
  font-weight: 600;
  font-size: clamp(34px, 4.4vw, 56px);
  line-height: 1.08;
  letter-spacing: -0.5px;
  margin: 0 0 18px;
  color: #f3f6fb;
  em {
    font-style: normal;
    background: linear-gradient(100deg, var(--blue), var(--amber));
    -webkit-background-clip: text; background-clip: text; color: transparent;
  }
}
.dek {
  font-family: var(--font-mono);
  font-size: 13px; letter-spacing: 0.2px; color: var(--muted);
  margin: 0 0 36px; line-height: 1.7;
}

/* 示波器 */
.scope {
  position: relative; margin: 0 0 30px;
  border: 1px solid var(--line); border-radius: 12px;
  background: rgba(5, 9, 18, 0.55);
  padding: 14px 16px 10px; overflow: hidden;
}
.scope-cap {
  font-family: var(--font-mono); font-size: 10px; letter-spacing: 1.6px; color: var(--faint);
  display: flex; align-items: center; gap: 8px; margin-bottom: 6px;
}
.scope-svg { display: block; width: 100%; height: 96px; }
.scope-line {
  stroke: url(#markGrad); stroke: var(--blue);
  stroke-width: 2; stroke-linecap: round; stroke-linejoin: round;
  filter: drop-shadow(0 0 6px rgba(77,141,255,0.5));
  stroke-dasharray: 1200; stroke-dashoffset: 1200;
  animation: draw 2.2s var(--ease-out, ease) 0.5s forwards;
}
.scope-anomaly { fill: var(--amber); filter: drop-shadow(0 0 6px rgba(245,165,36,0.9)); opacity: 0; animation: pop 0.4s ease 2.4s forwards; }
.scope-anomaly-ring { fill: none; stroke: var(--amber); stroke-width: 1.5; opacity: 0; transform-origin: 364px 30px; animation: ring 1.8s ease-out 2.6s infinite; }

.candles { position: absolute; inset: auto 16px 10px 16px; height: 40px; display: flex; gap: 6px; align-items: flex-end; opacity: 0.28; }
.candle { flex: 1; border-radius: 1px; position: relative; transform-origin: bottom; animation: candle 3.6s ease-in-out infinite; }
.candle.up { background: var(--up); }
.candle.down { background: var(--down); }

/* 启动日志 */
.bootlog { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 9px; }
.bootlog li {
  font-family: var(--font-mono); font-size: 12.5px; color: var(--muted);
  display: flex; align-items: center; gap: 9px;
  opacity: 0; transform: translateX(-8px);
  animation: bootline 0.5s var(--ease-out, ease) forwards;
}
.bootlog .prompt { color: var(--blue); font-weight: 600; }
.bootlog .ok {
  margin-left: auto; font-size: 10px; letter-spacing: 1px; color: var(--up);
  border: 1px solid rgba(22,199,132,0.3); border-radius: 4px; padding: 1px 6px;
  background: rgba(22,199,132,0.08);
}

.cockpit-foot {
  font-family: var(--font-mono); font-size: 11px; letter-spacing: 0.6px; color: var(--faint);
  display: flex; align-items: center; gap: 8px;
}
.foot-sep { opacity: 0.4; }

.dot { width: 7px; height: 7px; border-radius: 50%; display: inline-block; flex: none; }
.dot--live { background: var(--up); box-shadow: 0 0 0 0 rgba(22,199,132,0.6); animation: pulse 2s infinite; }

/* ───── 右：访问面板 ───── */
.access {
  position: relative; z-index: 1;
  display: flex; align-items: center; justify-content: center;
  padding: clamp(28px, 4vw, 56px);
  background: linear-gradient(215deg, rgba(13,20,36,0.5), rgba(5,7,14,0.85));
  backdrop-filter: blur(2px);
}
.access-inner {
  width: 100%; max-width: 380px;
  opacity: 0; transform: translateY(14px);
  transition: opacity 0.6s var(--ease-out, ease) 0.25s, transform 0.6s var(--ease-out, ease) 0.25s;
}
.is-ready .access-inner { opacity: 1; transform: none; }

.eyebrow { font-family: var(--font-mono); font-size: 11px; letter-spacing: 2px; color: var(--blue); margin: 0 0 14px; }
.eyebrow .bracket { color: var(--faint); }
.access-title { font-family: var(--font-display); font-weight: 700; font-size: 30px; color: #fff; margin: 0; letter-spacing: -0.3px; }
.access-sub { font-size: 13px; color: var(--muted); margin: 8px 0 30px; }

.form { display: flex; flex-direction: column; gap: 18px; }
.field label {
  display: flex; align-items: baseline; gap: 8px;
  font-size: 12px; font-weight: 600; color: #c4cee0; margin-bottom: 8px;
  .lbl-en { font-family: var(--font-mono); font-size: 9.5px; letter-spacing: 1.5px; color: var(--faint); font-weight: 500; }
}
.control {
  display: flex; align-items: center; gap: 10px;
  height: 48px; padding: 0 14px;
  background: rgba(5, 9, 18, 0.6);
  border: 1px solid var(--line-2); border-radius: 10px;
  transition: border-color var(--duration-base, .2s) ease, box-shadow var(--duration-base, .2s) ease, background var(--duration-base, .2s) ease;
  .ctrl-icon { color: var(--faint); flex: none; transition: color .2s ease; }
  input {
    flex: 1; min-width: 0; height: 100%;
    background: transparent; border: none; outline: none;
    color: var(--txt); font-size: 14px; font-family: var(--font-sans);
    letter-spacing: 0.2px;
    &::placeholder { color: var(--faint); }
  }
}
.control:focus-within {
  border-color: var(--blue);
  background: rgba(37, 99, 235, 0.06);
  box-shadow: 0 0 0 3px rgba(77, 141, 255, 0.14);
  .ctrl-icon { color: var(--blue); }
}
.reveal {
  display: inline-flex; align-items: center; justify-content: center;
  background: none; border: none; cursor: pointer; color: var(--faint); padding: 4px;
  transition: color .15s ease;
  &:hover { color: var(--txt); }
}
.field.has-error .control { border-color: var(--down); box-shadow: 0 0 0 3px rgba(234, 57, 67, 0.12); }
.err { display: block; margin-top: 7px; font-size: 11.5px; color: var(--down); font-family: var(--font-mono); }

.submit {
  position: relative; overflow: hidden;
  margin-top: 6px; height: 50px; width: 100%;
  display: inline-flex; align-items: center; justify-content: center; gap: 10px;
  border: none; border-radius: 10px; cursor: pointer;
  font-family: var(--font-sans); font-weight: 700; font-size: 14.5px; letter-spacing: 0.3px;
  color: #061021;
  background: linear-gradient(100deg, var(--blue) 0%, #6ea8ff 50%, var(--amber) 130%);
  background-size: 180% 100%;
  box-shadow: 0 8px 24px -8px rgba(77, 141, 255, 0.6);
  transition: background-position .5s ease, transform .15s ease, box-shadow .25s ease;
  .submit-arrow { transition: transform .25s ease; }
  &:hover:not(:disabled) { background-position: 100% 0; transform: translateY(-1px); box-shadow: 0 12px 30px -8px rgba(77,141,255,0.7); }
  &:hover:not(:disabled) .submit-arrow { transform: translateX(4px); }
  &:active:not(:disabled) { transform: translateY(0); }
  &::after {
    content: ''; position: absolute; top: 0; left: -60%; width: 40%; height: 100%;
    background: linear-gradient(110deg, transparent, rgba(255,255,255,0.45), transparent);
    transform: skewX(-18deg); animation: shimmer 4.5s ease-in-out infinite;
  }
  &.is-loading { color: #cfe0ff; cursor: progress; }
  &:disabled { cursor: not-allowed; }
}
.spinner {
  width: 17px; height: 17px; border-radius: 50%;
  border: 2px solid rgba(255,255,255,0.3); border-top-color: #fff;
  animation: spin .7s linear infinite;
}

.to-register { margin: 24px 0 0; font-size: 13px; color: var(--muted); text-align: center; }
.link {
  color: var(--blue); text-decoration: none; font-weight: 600;
  border-bottom: 1px solid transparent; transition: border-color .2s ease;
  &:hover { border-bottom-color: var(--blue); }
}

/* ───── 动画 ───── */
@keyframes draw { to { stroke-dashoffset: 0; } }
@keyframes pop { from { opacity: 0; transform: scale(0); } to { opacity: 1; transform: scale(1); } }
@keyframes ring { 0% { opacity: 0.8; transform: scale(1); } 100% { opacity: 0; transform: scale(3.4); } }
@keyframes candle { 0%,100% { transform: scaleY(1); } 50% { transform: scaleY(0.7); } }
@keyframes bootline { to { opacity: 1; transform: none; } }
@keyframes pulse { 0% { box-shadow: 0 0 0 0 rgba(22,199,132,0.55); } 70% { box-shadow: 0 0 0 7px rgba(22,199,132,0); } 100% { box-shadow: 0 0 0 0 rgba(22,199,132,0); } }
@keyframes shimmer { 0%, 60% { left: -60%; } 100% { left: 130%; } }
@keyframes spin { to { transform: rotate(360deg); } }

/* ───── 响应式：窄屏隐藏驾驶舱，仅留访问面板 ───── */
@media (max-width: 880px) {
  .login { grid-template-columns: 1fr; }
  .cockpit { display: none; }
  .access { background: linear-gradient(180deg, rgba(10,15,28,0.6), rgba(5,7,14,0.9)); }
}

@media (prefers-reduced-motion: reduce) {
  .bg-scan, .candle, .dot--live, .scope-anomaly-ring, .submit::after { animation: none; }
  .scope-line { stroke-dashoffset: 0; animation: none; }
  .scope-anomaly { opacity: 1; animation: none; }
  .bootlog li { opacity: 1; transform: none; animation: none; }
  .access-inner { transition: none; }
}
</style>
