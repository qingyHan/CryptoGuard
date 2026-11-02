import type { Components } from 'react-markdown'
import ReactMarkdown from 'react-markdown'
import rehypeSanitize, { defaultSchema } from 'rehype-sanitize'
import remarkGfm from 'remark-gfm'

/**
 * Text written by a model or a server, shown as Markdown: GitHub tables, lists, code, links. Raw HTML in
 * the text is not rendered and the result is sanitised, so nothing in it can run. Links open in a new
 * tab without handing it this page. Images are not loaded: a reader who wants one follows its link, so
 * no text can make the browser contact another site by itself.
 */
const COMPONENTS: Components = {
  a: ({ href, children }) => (
    <a href={href} target="_blank" rel="noopener noreferrer" className="text-brand underline underline-offset-2">
      {children}
    </a>
  ),
  img: ({ src, alt }) => {
    const label = `图片：${alt === undefined || alt === '' ? '未命名' : alt}（外部链接）`
    return typeof src === 'string' && src !== '' ? (
      <a href={src} target="_blank" rel="noopener noreferrer" className="text-brand underline underline-offset-2">
        {label}
      </a>
    ) : (
      <span>{label}</span>
    )
  },
  table: ({ children }) => (
    <div className="overflow-x-auto">
      <table className="w-full border-collapse text-sm">{children}</table>
    </div>
  ),
  th: ({ children }) => <th className="border-b border-rule px-2 py-1 text-left font-semibold">{children}</th>,
  td: ({ children }) => <td className="border-b border-rule px-2 py-1 align-top">{children}</td>,
  code: ({ children }) => <code className="rounded bg-ink-2 px-1 py-0.5 font-mono">{children}</code>,
  pre: ({ children }) => (
    <pre className="overflow-x-auto rounded-control bg-ink-2 p-3 text-xs [&_code]:bg-transparent [&_code]:p-0">
      {children}
    </pre>
  ),
  ul: ({ children }) => <ul className="list-disc pl-5">{children}</ul>,
  ol: ({ children }) => <ol className="list-decimal pl-5">{children}</ol>,
}

/** The default sanitising schema, with links limited to http and https (02 §10). */
const SCHEMA = { ...defaultSchema, protocols: { ...defaultSchema.protocols, href: ['http', 'https'] } }

export function Markdown({ children }: { children: string }): React.JSX.Element {
  return (
    <div className="flex flex-col gap-2 text-sm leading-relaxed break-words text-text-1">
      <ReactMarkdown
        remarkPlugins={[remarkGfm]}
        rehypePlugins={[[rehypeSanitize, SCHEMA]]}
        components={COMPONENTS}
        skipHtml
      >
        {children}
      </ReactMarkdown>
    </div>
  )
}
