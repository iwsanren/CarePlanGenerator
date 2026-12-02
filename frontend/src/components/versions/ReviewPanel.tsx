import { useState } from 'react'
import { Button } from '@/components/ui/Button'
import { ReturnVersionModal } from '@/components/modals/ReturnVersionModal'
import { isReviewConflictError, useApproveVersion, useReturnVersion } from '@/hooks/useCarePlanVersions'
import { accountText, checksNeedAcknowledgement } from '@/utils/ruleCheckText'
import { formatDateTime } from '@/utils/utils'
import type { CarePlanVersionDetail } from '@/types'

/** What the page says when another pharmacist, a new version or a regeneration got there first. */
export const CONFLICT_MESSAGE =
    'This version changed since you opened the page, so nothing was recorded. The page now shows its current state.'

interface ReviewPanelProps {
    orderId: number
    version: CarePlanVersionDetail
    pharmacist: boolean
    /** The newest older version that was approved, if any: it is not what the care plan says now. */
    earlierApprovedNo?: number
    /** The signed-in account, to say "you" for it. */
    viewer?: string
}

/**
 * Where a version stands with the pharmacists, and the two decisions. What is offered comes from the server
 * (canApprove, canReturn); the buttons are hidden for assistants, and the server refuses them anyway. When a check
 * needs review, was only partly done, failed, or the allergy record changed after it, approving first asks for the
 * reviewer's confirmation that they have seen the results; the server only records that.
 */
export function ReviewPanel({ orderId, version, pharmacist, earlierApprovedNo, viewer }: ReviewPanelProps) {
    const approve = useApproveVersion(orderId)
    const returnVersion = useReturnVersion(orderId)
    const [acknowledged, setAcknowledged] = useState(false)
    const [returnOpen, setReturnOpen] = useState(false)

    const { review, canApprove, canReturn } = version
    const needsAcknowledgement = canApprove && checksNeedAcknowledgement(version)
    const reviewer = accountText(review.reviewedBy, viewer)
    const returnConflict = isReviewConflictError(returnVersion.error)
    const shownError = approve.error ?? (returnConflict ? returnVersion.error : null)

    function decide() {
        approve.mutate({ versionNo: version.versionNo, checksAcknowledged: needsAcknowledgement && acknowledged })
    }

    function submitReturn(reason: string) {
        returnVersion.mutate({ versionNo: version.versionNo, reason }, {
            onSuccess: () => setReturnOpen(false),
            // a conflict is answered in this panel, in fixed words; any other refusal stays in the dialog
            onError: (error) => { if (isReviewConflictError(error)) setReturnOpen(false) },
        })
    }

    return (
        <section aria-label="Review" className="space-y-3 rounded-lg bg-white p-4 shadow">
            {review.state === 'APPROVED' && (
                <p className="text-sm">
                    Approved by {reviewer} on {formatDateTime(review.reviewedAt as string)}.
                    {review.checksAcknowledged === true
                        && ` ${reviewer === 'you' ? 'You' : 'They'} confirmed having seen the check results.`}
                </p>
            )}
            {review.state === 'RETURNED' && (
                <div className="text-sm">
                    <p>Returned by {reviewer} on {formatDateTime(review.reviewedAt as string)}.</p>
                    <p className="mt-1 whitespace-pre-wrap break-words">Reason: {review.returnReason}</p>
                    <p className="mt-1 text-gray-600">
                        A returned version stays returned. To continue, regenerate the care plan or upload a new
                        version.
                    </p>
                </div>
            )}
            {review.state === 'UNREVIEWED' && !canApprove && !canReturn && (
                <p className="text-sm text-gray-600">Only the current version can be approved or returned.</p>
            )}
            {review.state === 'APPROVED' && !canReturn && (
                <p className="text-sm text-gray-600">Only the current version can be returned.</p>
            )}
            {earlierApprovedNo !== undefined && (canApprove || canReturn) && review.state !== 'APPROVED' && (
                <p role="note" className="text-sm text-amber-800">
                    The approved version (v{earlierApprovedNo}) is not the current plan.
                </p>
            )}

            {!pharmacist && (canApprove || canReturn) && (
                <p className="text-sm text-gray-600">Only pharmacists can approve or return a version.</p>
            )}

            {pharmacist && needsAcknowledgement && (
                <label className="flex items-center gap-2 text-sm">
                    <input
                        type="checkbox"
                        checked={acknowledged}
                        onChange={(event) => setAcknowledged(event.target.checked)}
                    />
                    I have seen the check results above.
                </label>
            )}

            {shownError && (
                <p role="alert" className="text-sm text-red-700">
                    {isReviewConflictError(shownError) ? CONFLICT_MESSAGE : shownError.message}
                </p>
            )}

            {pharmacist && (canApprove || canReturn) && (
                <div className="flex flex-wrap gap-2">
                    {canReturn && (
                        <Button
                            variant="outline"
                            onClick={() => { returnVersion.reset(); setReturnOpen(true) }}
                            disabled={approve.isPending}
                        >
                            Return this version
                        </Button>
                    )}
                    {canApprove && (
                        <Button
                            onClick={decide}
                            disabled={(needsAcknowledgement && !acknowledged) || approve.isPending}
                        >
                            {approve.isPending ? 'Approving…' : 'Approve this version'}
                        </Button>
                    )}
                </div>
            )}

            <ReturnVersionModal
                open={returnOpen}
                submitting={returnVersion.isPending}
                error={returnVersion.error && !returnConflict ? returnVersion.error.message : undefined}
                onClose={() => setReturnOpen(false)}
                onSubmit={submitReturn}
            />
        </section>
    )
}
