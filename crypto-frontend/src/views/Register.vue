<template>
  <div class="register-container">
    <div class="background-decor">
      <div class="circle circle-1"></div>
      <div class="circle circle-2"></div>
    </div>

    <el-card class="auth-card register-card" shadow="always">
      <div class="auth-header">
        <div class="logo-icon">
          <svg viewBox="0 0 24 24" width="36" height="36" fill="currentColor">
            <path d="M12 2L2 7l10 5 10-5-10-5zM2 17l10 5 10-5M2 12l10 5 10-5" />
          </svg>
        </div>
        <h2 class="auth-title">创建新账户</h2>
        <p class="auth-subtitle">加入 CryptoGuard，开启智能资产监控之旅</p>
      </div>

      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        class="auth-form"
      >
        <el-form-item label="用户名" prop="username">
          <el-input v-model="form.username" placeholder="3-20位英文字符" size="large" />
        </el-form-item>

        <el-form-item label="电子邮箱" prop="email">
          <el-input v-model="form.email" placeholder="接收异常报警邮件" size="large" />
        </el-form-item>

        <el-form-item label="设置密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            placeholder="5-20位安全密码"
            show-password
            size="large"
          />
        </el-form-item>

        <el-form-item label="确认密码" prop="confirmPassword">
          <el-input
            v-model="form.confirmPassword"
            type="password"
            placeholder="请再次输入密码"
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
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElNotification } from 'element-plus'
import { login } from '@/api/auth'
import request from '@/utils/request'

const router = useRouter()
const formRef = ref(null)
const loading = ref(false)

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
  confirmPassword: [
    { required: true, validator: validatePass2, trigger: 'blur' }
  ]
}

const handleRegister = async () => {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  loading.value = true
  try {
    const res = await request({
      url: '/v2/auth/register',
      method: 'post',
      data: {
        username: form.username,
        password: form.password,
        email: form.email,
        displayName: form.username
      }
    })
    
    ElNotification({
      title: '账户创建成功',
      message: '恭喜！您的账号 ' + form.username + ' 已就绪',
      type: 'success'
    })
    
    setTimeout(() => {
      router.push('/login')
    }, 1000)
    
  } catch (error) {
    const errorMsg = error.response?.data?.message || '注册请求遭遇阻断'
    ElMessage.error({
      message: '注册失败: ' + errorMsg,
      duration: 5000
    })
  } finally {
    loading.value = false
  }
}
</script>

<style scoped lang="scss">
.register-container {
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
    width: 450px;
    height: 450px;
    background: rgba(37, 99, 235, 0.12);
    top: -150px;
    right: -100px;
  }
  
  .circle-2 {
    width: 350px;
    height: 350px;
    background: rgba(139, 92, 246, 0.08);
    bottom: -100px;
    left: -50px;
  }
}

.auth-card {
  width: 460px;
  border-radius: 16px;
  border: none;
  z-index: 1;
  padding: 10px;
}

.auth-header {
  text-align: center;
  margin-bottom: 24px;
  
  .logo-icon {
    display: inline-flex;
    padding: 10px;
    background: linear-gradient(135deg, #6366f1 0%, #4f46e5 100%);
    color: white;
    border-radius: 12px;
    margin-bottom: 12px;
  }
  
  .auth-title {
    font-size: 24px;
    font-weight: 800;
    color: #1e293b;
    margin: 0;
  }
  
  .auth-subtitle {
    font-size: 13px;
    color: #64748b;
    margin-top: 6px;
  }
}

.auth-form {
  :deep(.el-form-item__label) {
    font-weight: 600;
    padding-bottom: 4px;
    color: #475569;
  }
  
  .submit-btn {
    width: 100%;
    height: 48px;
    font-weight: 600;
    border-radius: 10px;
    margin-top: 12px;
  }
}

.auth-footer {
  margin-top: 20px;
  text-align: center;
  
  .guide-text {
    font-size: 14px;
    color: #475569;
    
    .link-btn {
      color: #4f46e5;
      text-decoration: none;
      font-weight: 600;
      margin-left: 4px;
      
      &:hover {
        text-decoration: underline;
      }
    }
  }
}
</style>
