<template>
  <div class="login-container">
    <div class="background-decor">
      <div class="circle circle-1"></div>
      <div class="circle circle-2"></div>
    </div>
    
    <el-card class="auth-card login-card" shadow="always">
      <div class="auth-header">
        <div class="logo-icon">
          <svg viewBox="0 0 24 24" width="36" height="36" fill="currentColor">
            <path d="M12 2L2 7l10 5 10-5-10-5zM2 17l10 5 10-5M2 12l10 5 10-5" />
          </svg>
        </div>
        <h2 class="auth-title">CryptoGuard</h2>
        <p class="auth-subtitle">实时监控 · 智能预警 · 安全鉴权</p>
      </div>

      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        class="auth-form"
        @keyup.enter="submitLogin"
      >
        <el-form-item prop="username">
          <el-input
            v-model="form.username"
            placeholder="请输入用户名"
            prefix-icon="User"
            size="large"
          />
        </el-form-item>
        
        <el-form-item prop="password">
          <el-input
            v-model="form.password"
            type="password"
            placeholder="请输入密码"
            prefix-icon="Lock"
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
            @click="submitLogin"
          >
            立即登录
          </el-button>
        </div>
      </el-form>

      <div class="auth-footer">
        <div class="guide-text">
          还没有 CryptoGuard 账号？
          <router-link to="/register" class="link-btn">创建一个新账户</router-link>
        </div>
        <div v-if="showDevHint" class="demo-hint">
          本地开发环境会预填管理员用户名，管理员密码以服务端 `APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD` 配置为准。
        </div>
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { User, Lock } from '@element-plus/icons-vue'
import { login } from '@/api/auth'

const router = useRouter()
const route = useRoute()
const formRef = ref(null)
const loading = ref(false)
const showDevHint = import.meta.env.DEV

const form = reactive({
  username: import.meta.env.DEV ? 'admin' : '',
  password: ''
})

const rules = {
  username: [{ required: true, message: '身份凭证不能为空', trigger: 'blur' }],
  password: [{ required: true, message: '安全访问密码不能为空', trigger: 'blur' }]
}

const submitLogin = async () => {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  if (loading.value) return
  loading.value = true

  try {
    console.log('--- [AUTH] 发起认证请求 ---')
    // login 内部现在能正确提取并存储 Token 了 (根据 api/auth.js 修复版)
    const authData = await login(form.username, form.password)
    console.log('--- [AUTH] 登录成功 ---', authData)
    
    if (authData?.accessToken) {
      ElMessage.success('认证成功，欢迎回来')
      const redirect = route.query.redirect || '/dashboard'
      setTimeout(() => router.replace(redirect), 300)
    } else {
      // 处理后端返回 200 但业务上报错的情况
      ElMessage.error(authData?.message || '认证失败：后端未返回令牌')
    }
  } catch (error) {
    console.error('--- [AUTH] 异常 ---', error)
    const errorDetail = error.response?.data?.message || error.message || '网络连接异常'
    ElMessage.error('登录失败: ' + errorDetail)
  } finally {
    loading.value = false
  }
}
</script>

<style scoped lang="scss">
.login-container {
  height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background-color: #f4f7fa;
  position: relative;
  overflow: hidden;
}

.background-decor {
  position: absolute;
  width: 100%;
  height: 100%;
  z-index: 0;
  
  .circle {
    position: absolute;
    border-radius: 50%;
    filter: blur(80px);
  }
  
  .circle-1 {
    width: 400px;
    height: 400px;
    background: rgba(59, 130, 246, 0.15);
    top: -100px;
    left: -100px;
  }
  
  .circle-2 {
    width: 300px;
    height: 300px;
    background: rgba(16, 185, 129, 0.1);
    bottom: -50px;
    right: -50px;
  }
}

.auth-card {
  width: 420px;
  border-radius: 16px;
  border: none;
  z-index: 1;
  padding: 10px;
}

.auth-header {
  text-align: center;
  margin-bottom: 32px;
  
  .logo-icon {
    display: inline-flex;
    padding: 12px;
    background: linear-gradient(135deg, #3b82f6 0%, #2563eb 100%);
    color: white;
    border-radius: 12px;
    box-shadow: 0 4px 12px rgba(37, 99, 235, 0.3);
    margin-bottom: 16px;
  }
  
  .auth-title {
    font-size: 26px;
    font-weight: 800;
    color: #1e293b;
    margin: 0;
    letter-spacing: -0.5px;
  }
  
  .auth-subtitle {
    font-size: 14px;
    color: #64748b;
    margin-top: 8px;
  }
}

.auth-form {
  .submit-btn {
    width: 100%;
    height: 48px;
    font-weight: 600;
    border-radius: 10px;
    margin-top: 8px;
  }
}

.auth-footer {
  margin-top: 24px;
  text-align: center;
  
  .guide-text {
    font-size: 14px;
    color: #475569;
    margin-bottom: 12px;
    
    .link-btn {
      color: #2563eb;
      text-decoration: none;
      font-weight: 600;
      margin-left: 4px;
      
      &:hover {
        text-decoration: underline;
      }
    }
  }
  
  .demo-hint {
    font-size: 12px;
    color: #94a3b8;
    background: #f8fafc;
    padding: 8px;
    border-radius: 6px;
    
    .code {
      font-family: monospace;
      color: #475569;
      font-weight: bold;
    }
  }
}
</style>
