import { CheckCircleIcon } from '@phosphor-icons/react/dist/csr/CheckCircle'
import { QuestionIcon } from '@phosphor-icons/react/dist/csr/Question'
import { SirenIcon } from '@phosphor-icons/react/dist/csr/Siren'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'

import { TONE_CLASS } from './tone'
import type { Criterion, CriterionTone, Verdict } from './verdict'

const ICON: Readonly<Record<CriterionTone, typeof CheckCircleIcon>> = {
  ok: CheckCircleIcon,
  warning: WarningIcon,
  critical: SirenIcon,
  unknown: QuestionIcon,
}

/** Where each criterion is shown in full on the page. */
const ANCHOR: Readonly<Record<Criterion['id'], string>> = {
  pipeline: '#dashboard-pipeline',
  quality: '#dashboard-quality',
  sources: '#dashboard-pipeline',
  alerts: '#dashboard-alerts',
}

/**
 * The page's answer first: one headline over the four criteria, each linking to where it is shown in
 * full. A criterion that is not fine is said in words, not only in colour.
 */
export function VerdictBand({ verdict }: { verdict: Verdict }): React.JSX.Element {
  const Icon = ICON[verdict.tone]
  const tone = TONE_CLASS[verdict.tone]
  return (
    <section aria-labelledby="dashboard-verdict" className="flex flex-col gap-6 lg:flex-row lg:items-center lg:gap-10">
      <div className="flex min-w-0 items-center gap-4 lg:w-[34%] lg:shrink-0">
        <span className={`relative grid size-14 shrink-0 place-items-center rounded-full ${tone.soft}`}>
          {verdict.tone !== 'ok' && verdict.tone !== 'unknown' && (
            <span
              aria-hidden="true"
              className={`absolute inset-0 rounded-full ${tone.fill} opacity-30 motion-safe:animate-pulse`}
            />
          )}
          <Icon size={30} weight="fill" aria-hidden="true" className={`relative ${tone.text}`} />
        </span>
        <div className="min-w-0">
          <h2
            id="dashboard-verdict"
            className="text-xl leading-tight font-bold tracking-tight text-balance text-text-1"
          >
            {verdict.headline}
          </h2>
          {verdict.detail !== '' && <p className="mt-1 text-sm text-text-2">{verdict.detail}</p>}
        </div>
      </div>
      <ul aria-label="判据" className="grid flex-1 grid-cols-2 gap-x-6 gap-y-4 xl:grid-cols-4">
        {verdict.criteria.map((criterion) => (
          <li key={criterion.id}>
            <a
              href={ANCHOR[criterion.id]}
              aria-label={`${criterion.label}：${criterion.state}，${criterion.figure}`}
              className="group flex gap-3 rounded-control py-1 pr-2 transition-colors duration-150 ease-out"
            >
              <span aria-hidden="true" className={`w-1 shrink-0 rounded-full ${TONE_CLASS[criterion.tone].fill}`} />
              <span className="flex min-w-0 flex-col">
                <span className="text-xs text-text-3">{criterion.label}</span>
                <span
                  className={`text-md font-semibold text-balance ${TONE_CLASS[criterion.tone].text} group-hover:underline`}
                >
                  {criterion.state}
                </span>
                <span className="text-xs text-text-2 tabular">{criterion.figure}</span>
              </span>
            </a>
          </li>
        ))}
      </ul>
    </section>
  )
}
