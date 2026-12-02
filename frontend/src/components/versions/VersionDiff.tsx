import { useMemo } from 'react'
import { cn } from '@/utils/utils'
import { diffLines, MAX_COMPARED_LINES, type DiffLine } from '@/utils/lineDiff'

interface VersionDiffProps {
    olderNo: number
    olderContent: string
    newerNo: number
    newerContent: string
}

const SIGN: Record<DiffLine['kind'], string> = { same: ' ', added: '+', removed: '−' }
const SPOKEN: Record<DiffLine['kind'], string> = { same: '', added: 'added: ', removed: 'removed: ' }
const ROW: Record<DiffLine['kind'], string> = {
    same: 'bg-white',
    added: 'bg-green-50 text-green-900',
    removed: 'bg-red-50 text-red-900 line-through',
}

/**
 * The text of one version against another, line by line, all of it in reading order: unchanged lines plain, lines
 * only in the newer version marked "+", lines only in the older one marked "−". Calculated here, in the browser.
 */
export function VersionDiff({ olderNo, olderContent, newerNo, newerContent }: VersionDiffProps) {
    const result = useMemo(() => diffLines(olderContent, newerContent), [olderContent, newerContent])
    return (
        <div>
            <p className="mb-2 text-sm text-gray-600">
                v{newerNo} compared with v{olderNo}: + only in v{newerNo}, − only in v{olderNo}
            </p>
            {result.tooLong ? (
                <p role="status" className="rounded bg-amber-50 p-3 text-sm text-amber-800">
                    The two versions are too different and too long to compare here (more than {MAX_COMPARED_LINES}{' '}
                    changed lines). Open each version on the Content tab instead.
                </p>
            ) : (
                <ol className="overflow-hidden rounded border border-gray-200 font-mono text-sm">
                    {result.lines.map((line, index) => (
                        <li key={index} data-kind={line.kind} className={cn('flex gap-3 px-3 py-0.5', ROW[line.kind])}>
                            <span aria-hidden="true" className="w-3 shrink-0 select-none">{SIGN[line.kind]}</span>
                            <span className="whitespace-pre-wrap break-words">
                                <span className="sr-only">{SPOKEN[line.kind]}</span>
                                {line.text}
                            </span>
                        </li>
                    ))}
                </ol>
            )}
        </div>
    )
}
