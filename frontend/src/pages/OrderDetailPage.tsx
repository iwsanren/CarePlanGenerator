import { useAuth } from '@/auth/auth'
import { useEffect, useState } from 'react'
import { Link, useLocation, useParams } from 'react-router-dom'
import { useQueryClient } from '@tanstack/react-query'
import { Download, Loader2, RefreshCw, Upload } from 'lucide-react'

import {
    useOrder,
    useCarePlanStatus,
    useRegenerateCarePlan,
    useUploadCarePlan,
    isNotFoundError,
} from '@/hooks/useOrders'
import { useCarePlanVersions } from '@/hooks/useCarePlanVersions'
import { orderService } from '@/services/orderService'
import { approvalHintText } from '@/utils/ruleCheckText'
import { UploadCarePlanModal } from '@/components/modals/UploadCarePlanModal'
import { Button } from '@/components/ui/Button'
import { cn, getStatusColor } from '@/utils/utils'
import type { CarePlanVersionSummary, OrderResponse } from '@/types'
import { ordersListPath } from '@/utils/orderSearchUrl'

/* ------------------------------------------------------------------ */
/* Small building blocks                                               */
/* ------------------------------------------------------------------ */

/**
 * "← Back to orders". When the order was opened from the list, the router state holds the list's query, so this
 * returns to the same filtered, sorted page. Opened directly (no state), it goes to the bare /orders.
 * It does not touch the in-memory patient name / MRN: those are cleared only by the "Orders" nav link.
 */
function BackToOrdersLink({ className }: { className: string }) {
    const { state } = useLocation()
    return (
        <Link to={ordersListPath(state)} className={className}>
            ← Back to orders
        </Link>
    )
}

/** A white rounded panel used for each section of the page. */
function Card({ title, children }: { title: string; children: React.ReactNode }) {
    return (
        <section className="rounded-lg bg-white p-6 shadow">
            <h2 className="mb-3 text-sm font-semibold uppercase tracking-wide text-gray-500">
                {title}
            </h2>
            {children}
        </section>
    )
}

/** One "label: value" row inside a card. */
function Field({ label, value }: { label: string; value: React.ReactNode }) {
    return (
        <div className="flex gap-3 py-1 text-sm">
            <span className="w-28 shrink-0 text-gray-500">{label}</span>
            <span className="text-gray-900">{value}</span>
        </div>
    )
}

/** Shown while the request is in flight — grey bars that mirror the real layout. */
function DetailSkeleton() {
    return (
        <div className="animate-pulse space-y-4">
            <div className="h-8 w-40 rounded bg-gray-200" />
            {[0, 1, 2].map((i) => (
                <div key={i} className="rounded-lg bg-white p-6 shadow">
                    <div className="mb-3 h-3 w-24 rounded bg-gray-200" />
                    <div className="mb-2 h-4 w-64 rounded bg-gray-200" />
                    <div className="h-4 w-48 rounded bg-gray-200" />
                </div>
            ))}
        </div>
    )
}

/** Shown when the id is not a number, or the backend says the order does not exist. */
function NotFoundCard() {
    return (
        <div className="rounded-lg bg-white p-8 text-center shadow">
            <p className="mb-4 text-gray-500">Order not found</p>
            <BackToOrdersLink className="text-blue-600 hover:underline" />
        </div>
    )
}

/** The body of the "Care Plan" card — one branch per order status. */
function CarePlanSection({
    order,
    statusPreview,
    newestVersion,
    onRegenerate,
    onOpenUpload,
    regenerating,
}: {
    order: OrderResponse
    statusPreview?: string
    /** The newest version: where it stands with the pharmacists is shown next to Download, which it does not change. */
    newestVersion?: CarePlanVersionSummary
    onRegenerate: () => void
    onOpenUpload: () => void
    regenerating: boolean
}) {
    const auth = useAuth()
    const [downloadError, setDownloadError] = useState<string>()
    const download = async () => {
        try { await orderService.downloadCarePlan(order.id) }
        catch (error) { setDownloadError((error as Error).message || 'Download failed. Please try again.') }
    }
    switch (order.status) {
        case 'pending':
            return (
                <p className="text-sm text-gray-500">
                    Queued — the care plan has not been generated yet.
                </p>
            )
        case 'processing':
            return (
                <div className="flex items-start gap-2 text-sm text-blue-600">
                    <Loader2 className="mt-0.5 h-4 w-4 shrink-0 animate-spin" />
                    <div>
                        <p>Generating care plan…</p>
                        {statusPreview && (
                            <p className="mt-1 text-xs text-gray-500">{statusPreview}</p>
                        )}
                    </div>
                </div>
            )
        case 'completed':
            return (
                <div className="space-y-4">
                    {order.carePlanContent ? (
                        <pre className="whitespace-pre-wrap break-words rounded bg-gray-50 p-4 text-sm font-mono">
                            {order.carePlanContent}
                        </pre>
                    ) : (
                        <p className="text-sm text-gray-500">
                            Marked complete, but no content was returned.
                        </p>
                    )}
                    {downloadError && <p role="alert">{downloadError}</p>}
                    <div className="flex flex-wrap gap-2">
                        <Button
                            variant="outline"
                            size="sm"
                            onClick={() => { void download() }}
                        >
                            <Download className="mr-2 h-4 w-4" />
                            Download
                        </Button>
                        {newestVersion && <span role="note" className="self-center text-sm text-gray-600">
                            {approvalHintText(newestVersion, auth.subject)}
                        </span>}
                        {auth.pharmacist && <Button variant="outline" size="sm" onClick={onRegenerate} disabled={regenerating}>
                            <RefreshCw className="mr-2 h-4 w-4" />
                            {regenerating ? 'Regenerating…' : 'Regenerate'}
                        </Button>}
                        {auth.pharmacist && <Button variant="outline" size="sm" onClick={onOpenUpload}>
                            <Upload className="mr-2 h-4 w-4" />
                            Upload New
                        </Button>}
                    </div>
                </div>
            )
        case 'failed':
            return (
                <div className="space-y-4">
                    <p className="text-sm text-red-600">
                        {order.message ?? 'Care plan generation failed.'}
                    </p>
                    <div className="flex flex-wrap gap-2">
                        {auth.pharmacist && <Button variant="outline" size="sm" onClick={onRegenerate} disabled={regenerating}>
                            <RefreshCw className="mr-2 h-4 w-4" />
                            {regenerating ? 'Retrying…' : 'Retry'}
                        </Button>}
                        {auth.pharmacist && <Button variant="outline" size="sm" onClick={onOpenUpload}>
                            <Upload className="mr-2 h-4 w-4" />
                            Upload Manual
                        </Button>}
                    </div>
                </div>
            )
        default:
            // status was something outside the known union — render nothing rather than crash.
            return null
    }
}

/* ------------------------------------------------------------------ */
/* Page                                                                */
/* ------------------------------------------------------------------ */

export function OrderDetailPage() {
    // useParams() reads the ":id" segment from the URL. It is always a string
    // (or undefined), so we convert it to a number for the hook.
    const { id: idParam } = useParams()
    const id = Number(idParam)
    const queryClient = useQueryClient()

    // Both hooks must run unconditionally, before any early `return` below —
    // React requires hooks to be called in the same order on every render.
    const { data, isLoading, isError, error } = useOrder(id)
    const { data: statusData } = useCarePlanStatus(id)
    // One more read, only for a completed plan: the newest version tells where the plan stands with the pharmacists.
    // It is a hint next to Download; if it cannot be read there is no hint and nothing else changes.
    const versions = useCarePlanVersions(id, data?.status === 'completed')
    const regenerateCarePlan = useRegenerateCarePlan()
    const uploadCarePlan = useUploadCarePlan()
    const [uploadModalOpen, setUploadModalOpen] = useState(false)

    // Once polling reports a terminal state, refetch the full order so
    // carePlanContent (only present on GET /orders/{id}, not on the status
    // endpoint) shows up without the user manually reloading.
    useEffect(() => {
        if (statusData?.status === 'completed' || statusData?.status === 'failed') {
            queryClient.invalidateQueries({ queryKey: ['order', id] })
        }
    }, [statusData?.status, id, queryClient])

    // 1) The route param wasn't a number at all (e.g. /orders/abc): nothing to fetch.
    if (!Number.isFinite(id)) return <NotFoundCard />

    // 2) Request in flight.
    if (isLoading) return <DetailSkeleton />

    // 3) Request failed.
    if (isError) {
        // A missing order is an expected outcome, not a real failure.
        if (isNotFoundError(error)) return <NotFoundCard />
        return (
            <div className="rounded-lg border border-red-200 bg-red-50 p-4">
                <p className="text-red-700">
                    Something went wrong loading this order: {error?.message}
                </p>
                <BackToOrdersLink className="mt-2 inline-block text-sm text-blue-600 hover:underline" />
            </div>
        )
    }

    // 4) Success. (isLoading / isError are both false, but TS doesn't narrow
    //    react-query's `data` from that, so guard once more.)
    if (!data) return null
    const order = data

    // GET /orders/{id} actually returns `warnings: null` (the backend mapper never
    // sets it), so guard before calling array methods on it.
    const warnings = order.warnings ?? []

    return (
        <div className="space-y-4">
            {(regenerateCarePlan.error || uploadCarePlan.error) && <p role="alert" className="text-red-700">
                {(regenerateCarePlan.error || uploadCarePlan.error)?.message}
            </p>}
            {/* Header: back link + order number + status badge */}
            <div>
                <BackToOrdersLink className="text-sm text-blue-600 hover:underline" />
                <div className="mt-1 flex items-center gap-3">
                    <h1 className="text-2xl font-bold">Order #{order.id}</h1>
                    <span
                        className={cn(
                            'rounded-full px-2 py-1 text-xs font-medium',
                            getStatusColor(order.status),
                        )}
                    >
                        {order.status}
                    </span>
                </div>
            </div>

            {/* Card A: Order */}
            <Card title="Order">
                <Field label="Medication" value={order.medicationName} />
                <Field label="Result" value={order.resultType} />
                {order.message && <Field label="Message" value={order.message} />}
                {warnings.length > 0 && (
                    <div className="mt-2">
                        <p className="text-sm text-gray-500">Warnings</p>
                        <ul className="mt-1 list-disc pl-5">
                            {warnings.map((w) => (
                                <li
                                    key={w.code}
                                    className={cn('text-sm', w.actionRequired ? 'text-amber-700' : 'text-blue-700')}
                                >
                                    {w.message}
                                </li>
                            ))}
                        </ul>
                    </div>
                )}
            </Card>

            {/* Card B: Care Plan */}
            <Card title="Care Plan">
                <Link
                    to={`/orders/${order.id}/versions`}
                    className="mb-3 inline-block text-sm text-blue-600 hover:underline"
                >
                    Version history
                </Link>
                <CarePlanSection
                    order={order}
                    statusPreview={statusData?.carePlanPreview}
                    newestVersion={versions.data?.[0]}
                    onRegenerate={() => regenerateCarePlan.mutate(order.id)}
                    onOpenUpload={() => setUploadModalOpen(true)}
                    regenerating={regenerateCarePlan.isPending}
                />
            </Card>

            {/* Card C: Patient */}
            <Card title="Patient">
                <Field label="Name" value={`${order.patientFirstName} ${order.patientLastName}`} />
                <Field label="MRN" value={order.patientMrn} />
                <Field label="DOB" value={order.patientDateOfBirth ?? 'Not provided'} />
            </Card>

            {/* Card D: Provider */}
            <Card title="Provider">
                <Field label="Name" value={order.providerName} />
                <Field label="NPI" value={order.providerNpi} />
            </Card>

            <UploadCarePlanModal
                open={uploadModalOpen}
                submitting={uploadCarePlan.isPending}
                onClose={() => setUploadModalOpen(false)}
                onSubmit={(upload) =>
                    uploadCarePlan.mutate(
                        { id: order.id, upload },
                        { onSuccess: () => setUploadModalOpen(false) },
                    )
                }
            />
        </div>
    )
}
