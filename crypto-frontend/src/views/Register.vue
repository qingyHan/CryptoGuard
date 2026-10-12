<template>
  <div class="register-container">
    <el-card class="auth-card register-card" shadow="never">
      <div class="auth-header">
        <div class="logo-icon">
          <svg viewBox="0 0 24 24" width="36" height="36" fill="currentColor">
            <path d="M12 2L2 7l10 5 10-5-10-5zM2 17l10 5 10-5M2 12l10 5 10-5" />
          </svg>
        </div>
        <p class="auth-eyebrow">ACCOUNT PROVISIONING</p>
        <h2 class="auth-title">创建新账户</h2>
        <p class="auth-subtitle">创建 CryptoGuard 访问凭证，进入统一监控与分析工作台</p>
      </div>

      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" class="auth-form">
        <el-form-item label="用户名" prop="username">
          <el-input
            v-model="form.username"
            placeholder="3-20位英文字符"
            autocomplete="username"
            size="large"
          />
        </el-form-item>

        <el-form-item label="电子邮箱" prop="email">
          <el-input
            v-model="form.email"
            placeholder="接收异常报警邮件"
            autocomplete="email"
            size="large"
          />
        </el-form-item>

        <el-form-item label="设置密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            placeholder="5-20位安全密码"
            autocomplete="new-password"
            show-password
            size="large"
          />
        </el-form-item>

        <el-form-item label="确认密码" prop="confirmPassword">
          <el-input
            v-model="form.confirmPassword"
            type="password"
            placeholder="请再次输入密码"
            autocomplete="new-password"
            show-password
            size="large"
          />
        </el-form-item>

        <div class="form-actions">
          <el-button
            type="primary"
            :loading="loading"
            class="submit-btn"
            size="large"
            @click="handleRegister"
          >
            立即注册
          </el-button>
        </div>
      </el-form>

      <div class="auth-footer">
        <div class="guide-text">
          已有账号？
          <router-link to="/login" class="link-btn">返回登录</router-link>
        </div>
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { reactive, ref, onBeforeUnmount } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElNotification } from 'element-plus'
import { registerAccount } from '@/api/auth'

const router = useRouter()
const formRef = ref(null)
const loading = ref(false)
let disposed = false
onBeforeUnmount(() => {
  disposed = true
})

const form = reactive({
  username: '',
  email: '',
  password: '',
  confirmPassword: ''
})

const validatePass2 = (rule, value, callback) => {
  if (value === '') {
    callback(new Error('请再次输入密码以确认'))
  } else if (value !== form.password) {
    callback(new Error('两次输入的密码不一致'))
  } else {
    callback()
  }
}

const rules = {
  username: [
    { required: true, message: '请输入注册用户名', trigger: 'blur' },
    { min: 3, max: 20, message: '用户名长度需在 3-20 位之间', trigger: 'blur' }
  ],
  email: [
    { required: true, message: '请输入邮箱地址', trigger: 'blur' },
    { type: 'email', message: '邮箱格式不合法', trigger: ['blur', 'change'] }
  ],
  password: [
    { required: true, message: '请设置登录密码', trigger: 'blur' },
    { min: 5, max: 20, message: '密码长度需在 5-20 位之间', trigger: 'blur' }
  ],
  confirmPassword: [{ required: true, validator: validatePass2, trigger: 'blur' }]
}

const handleRegister = async () => {
  if (disposed || loading.value) return
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  // validate() is asynchronous; another click may have entered validation meanwhile.
  if (disposed || loading.value) return
  loading.value = true
  try {
    await registerAccount({
      username: form.username,
      password: form.password,
      email: form.email,
      displayName: form.username
    })

    if (disposed) return
    ElNotification({
      title: '账户创建成功',
      message: '恭喜！您的账号 ' + form.username + ' 已就绪',
      type: 'success'
    })

    await router.push('/login')
  } catch (error) {
    if (disposed) return
    const errorMsg = error.response?.data?.message || '注册请求遭遇阻断'
    ElMessage.error({
      message: '注册失败: ' + errorMsg,
      duration: 5000
    })
  } finally {
    if (!disposed) loading.value = false
  }
}
</script>

<style scoped lang="scss">
.register-container {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--space-6);
  background: var(--color-bg-page);
  position: relative;
  overflow: hidden;
}

.auth-card {
  width: min(100%, 460px);
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-xl);
  background: var(--color-bg-card);
  z-index: 1;
  padding: 10px;
  box-shadow: var(--shadow-sm);
}

.auth-header {
  text-align: center;
  margin-bottom: 24px;

  .logo-icon {
    display: inline-flex;
    padding: 10px;
    border: 1px solid var(--color-border-base);
    background: var(--color-bg-elevated);
    color: var(--color-brand-500);
    border-radius: var(--radius-lg);
    margin-bottom: 12px;
  }

  .auth-eyebrow {
    margin: 0 0 var(--space-2);
    color: var(--color-accent-text);
    font-family: var(--font-mono);
    font-size: var(--text-xs);
    letter-spacing: 0.12em;
  }

  .auth-title {
    font-family: var(--font-display);
    font-size: var(--text-2xl);
    font-weight: var(--font-weight-bold);
    color: var(--color-text-primary);
    margin: 0;
  }

  .auth-subtitle {
    font-size: var(--text-sm);
    color: var(--color-text-secondary);
    margin-top: 6px;
  }
}

.auth-form {
  :deep(.el-form-item__label) {
    font-weight: var(--font-weight-semibold);
    padding-bottom: 4px;
    color: var(--color-text-primary);
  }

  .submit-btn {
    width: 100%;
    height: 48px;
    font-weight: var(--font-weight-semibold);
    border-radius: var(--radius-lg);
    margin-top: 12px;
  }
}

.auth-footer {
  margin-top: 20px;
  text-align: center;

  .guide-text {
    font-size: var(--text-base);
    color: var(--color-text-secondary);

    .link-btn {
      color: var(--color-accent-text);
      text-decoration: none;
      font-weight: var(--font-weight-semibold);
      margin-left: 4px;

      &:hover {
        text-decoration: underline;
      }
    }
  }
}
</style>
