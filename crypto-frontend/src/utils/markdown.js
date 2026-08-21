/**
 * 安全 Markdown 渲染：markdown-it 解析 + DOMPurify 消杀。
 *
 * 取代此前 ChatPanel 手写正则方案——后者不支持有序列表/表格/多行代码块/嵌套，
 * 且 `v-html` 直出无消杀存在 XSS 隐患。此处统一为：
 *   1. markdown-it 完整解析（关闭源码内联 HTML，避免注入）
 *   2. DOMPurify 对产出 HTML 做白名单消杀（仍渲染 LLM 输出的代码/列表/表格）
 */
import MarkdownIt from 'markdown-it'
import DOMPurify from 'dompurify'

const md = new MarkdownIt({
  html: false, // 不信任源码内联 HTML
  linkify: true, // 自动识别裸链接
  breaks: true, // 单换行 → <br>，贴近聊天直觉
  typographer: false
})

const SANITIZE_OPTIONS = {
  ADD_ATTR: ['target', 'rel'],
  FORBID_TAGS: ['style', 'iframe', 'form', 'script'],
  FORBID_ATTR: ['style', 'onerror', 'onload', 'onclick']
}

// 外链统一新窗口打开并加 noopener，避免反向标签劫持
const defaultLinkOpen =
  md.renderer.rules.link_open ||
  ((tokens, idx, options, _env, self) => self.renderToken(tokens, idx, options))
md.renderer.rules.link_open = (tokens, idx, options, env, self) => {
  tokens[idx].attrSet('target', '_blank')
  tokens[idx].attrSet('rel', 'noopener noreferrer')
  return defaultLinkOpen(tokens, idx, options, env, self)
}

/**
 * 将 Markdown 文本渲染为已消杀的 HTML 字符串。
 * @param {string} text 原始 markdown
 * @returns {string} 安全 HTML
 */
export function renderMarkdown(text) {
  if (!text) return ''
  const raw = md.render(String(text))
  return sanitizeHtml(raw)
}

/**
 * 消杀已经由受控模板生成的 HTML。只允许模板层决定标签结构，调用方不得
 * 将此函数当作允许原始 HTML 的 Markdown 配置开关。
 * @param {string} html 待消杀 HTML
 * @returns {string} 已消杀 HTML
 */
function sanitizeHtml(html) {
  if (!html) return ''
  return DOMPurify.sanitize(String(html), SANITIZE_OPTIONS)
}
