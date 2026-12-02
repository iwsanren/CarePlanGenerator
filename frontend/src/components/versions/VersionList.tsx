import { Chip } from '@/components/versions/Chip'
import { cn, formatDateTime } from '@/utils/utils'
import { reviewStateText, reviewTone, versionOriginText } from '@/utils/ruleCheckText'
import type { CarePlanVersionSummary } from '@/types'

interface VersionListProps {
    /** Newest first, as the server sends them. */
    versions: CarePlanVersionSummary[]
    selectedNo: number
    onSelect: (versionNo: number) => void
    /** The signed-in account, to say "you" for it. */
    viewer?: string
}

/** The versions of a care plan: number, when, where from, and where it stands with the pharmacists. */
export function VersionList({ versions, selectedNo, onSelect, viewer }: VersionListProps) {
    const currentNo = Math.max(...versions.map((version) => version.versionNo))
    return (
        <ul className="space-y-2" aria-label="Versions">
            {versions.map((version) => {
                const current = version.versionNo === currentNo
                const selected = version.versionNo === selectedNo
                return (
                    <li key={version.versionNo}>
                        <button
                            type="button"
                            onClick={() => onSelect(version.versionNo)}
                            aria-current={selected ? 'true' : undefined}
                            className={cn(
                                'w-full rounded-lg border p-3 text-left text-sm transition-colors',
                                selected ? 'border-blue-600 bg-blue-50' : 'border-gray-200 bg-white hover:bg-gray-50',
                            )}
                        >
                            <span className="flex items-start justify-between gap-2">
                                <span className="font-semibold">
                                    v{version.versionNo}{current ? ' (current)' : ''}
                                </span>
                                <Chip tone={reviewTone(version.review.state, current)}>
                                    {reviewStateText(version.review.state, current)}
                                </Chip>
                            </span>
                            <span className="mt-1 block text-gray-600">{formatDateTime(version.createdAt)}</span>
                            <span className="block text-gray-600">{versionOriginText(version, viewer)}</span>
                        </button>
                    </li>
                )
            })}
        </ul>
    )
}
