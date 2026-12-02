import { useState } from 'react'
import { Button } from '@/components/ui/Button'
import { Textarea } from '@/components/ui/Textarea'

/** The same limit as the server (RETURN_REASON_TOO_LONG). */
export const MAX_REASON_LENGTH = 1000

interface ReturnVersionModalProps {
    open: boolean
    submitting?: boolean
    /** A refusal the pharmacist can act on (for example the reason is too long), in the server's own words. */
    error?: string
    onClose: () => void
    onSubmit: (reason: string) => void
}

/**
 * Asks why a version is returned. The reason is required. It can contain patient data: it is kept only in this
 * component's state and sent in the request body; nothing here puts it in a URL, a log or a message.
 */
export function ReturnVersionModal({ open, submitting, error, onClose, onSubmit }: ReturnVersionModalProps) {
    const [reason, setReason] = useState('')
    if (!open) return null

    const length = reason.trim().length
    const tooLong = length > MAX_REASON_LENGTH
    return (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/40 p-4">
            <div
                role="dialog"
                aria-modal="true"
                aria-labelledby="return-version-title"
                className="w-full max-w-lg rounded-lg bg-white p-6 shadow-xl"
            >
                <h2 id="return-version-title" className="mb-2 text-lg font-semibold">Return this version</h2>
                <p className="mb-3 text-sm text-gray-600">
                    A returned version stays returned. To continue, regenerate the care plan or upload a new version.
                </p>
                <label htmlFor="return-reason" className="mb-1 block text-sm font-medium">Reason (required)</label>
                <Textarea
                    id="return-reason"
                    rows={5}
                    value={reason}
                    error={tooLong}
                    onChange={(event) => setReason(event.target.value)}
                    placeholder="Why is this version returned?"
                />
                <p className={tooLong ? 'mt-1 text-xs text-red-700' : 'mt-1 text-xs text-gray-500'}>
                    {length}/{MAX_REASON_LENGTH}{tooLong ? ' — the reason is too long' : ''}
                </p>
                {error && <p role="alert" className="mt-2 text-sm text-red-700">{error}</p>}
                <div className="mt-6 flex justify-end gap-3">
                    <Button variant="outline" onClick={onClose} disabled={submitting}>Cancel</Button>
                    <Button
                        variant="destructive"
                        onClick={() => onSubmit(reason.trim())}
                        disabled={length === 0 || tooLong || submitting}
                    >
                        {submitting ? 'Returning…' : 'Return this version'}
                    </Button>
                </div>
            </div>
        </div>
    )
}
