import { useState } from 'react'
import { Link, useParams } from 'react-router-dom'

import { useAuth } from '@/auth/auth'
import { useOrder, isNotFoundError } from '@/hooks/useOrders'
import { useCarePlanVersion, useCarePlanVersions, usePatientAllergies } from '@/hooks/useCarePlanVersions'
import { AllergyStrip } from '@/components/versions/AllergyStrip'
import { ReviewPanel } from '@/components/versions/ReviewPanel'
import { RuleChecksPanel } from '@/components/versions/RuleChecksPanel'
import { VersionDiff } from '@/components/versions/VersionDiff'
import { VersionList } from '@/components/versions/VersionList'
import { cn } from '@/utils/utils'
import type { CarePlanVersionSummary } from '@/types'

type Tab = 'content' | 'compare' | 'checks'
const TABS: { id: Tab; label: string }[] = [
    { id: 'content', label: 'Content' },
    { id: 'compare', label: 'Compare' },
    { id: 'checks', label: 'Checks' },
]

/** The version to compare with by default: the one just before, or, for the first version, the one just after. */
function defaultBase(versions: CarePlanVersionSummary[], selectedNo: number): number | undefined {
    const numbers = versions.map((version) => version.versionNo)
    const before = numbers.filter((no) => no < selectedNo)
    if (before.length > 0) return Math.max(...before)
    const after = numbers.filter((no) => no > selectedNo)
    return after.length > 0 ? Math.min(...after) : undefined
}

function Message({ children, alert }: { children: React.ReactNode; alert?: boolean }) {
    return (
        <div className="rounded-lg bg-white p-6 shadow" role={alert ? 'alert' : 'status'}>
            {children}
        </div>
    )
}

/**
 * The versions of an order's care plan: the list, the content of one, its comparison with another, the result of its
 * rule checks, and for pharmacists the decision. The patient's allergies are always shown above, because the
 * allergy findings are judged against them. Assistants see all of it but not the buttons.
 */
export function CarePlanVersionsPage() {
    const { id: idParam } = useParams()
    const id = Number(idParam)
    const auth = useAuth()

    const order = useOrder(id)
    const versions = useCarePlanVersions(id)
    const allergies = usePatientAllergies(id)

    const [chosenNo, setChosenNo] = useState<number>()
    const [chosenTab, setChosenTab] = useState<Tab>()
    const [chosenBaseNo, setChosenBaseNo] = useState<number>()

    const list = versions.data ?? []
    const latestNo = list.length > 0 ? list[0].versionNo : undefined
    const selectedNo = list.some((version) => version.versionNo === chosenNo) ? chosenNo : latestNo
    const baseNo = list.some((version) => version.versionNo === chosenBaseNo && version.versionNo !== selectedNo)
        ? chosenBaseNo
        : selectedNo === undefined ? undefined : defaultBase(list, selectedNo)
    const tab = chosenTab ?? (baseNo === undefined ? 'content' : 'compare')

    const detail = useCarePlanVersion(id, selectedNo)
    const base = useCarePlanVersion(id, tab === 'compare' ? baseNo : undefined)

    if (!Number.isFinite(id) || (order.isError && isNotFoundError(order.error))) {
        return <Message>Order not found. <Link to="/orders" className="text-blue-600 hover:underline">Back to orders</Link></Message>
    }
    if (versions.isError) {
        return <Message alert>Could not load the versions: {versions.error.message}</Message>
    }
    if (versions.isLoading) return <Message>Loading versions…</Message>

    const earlierApproved = list.find((version) => version.versionNo < (latestNo as number) && version.review.state === 'APPROVED')
    const orderData = order.data

    return (
        <div className="space-y-4">
            <div>
                <Link to={`/orders/${id}`} className="text-sm text-blue-600 hover:underline">← Back to order</Link>
                <div className="mt-1 flex flex-wrap items-baseline justify-between gap-2">
                    <h1 className="text-2xl font-bold">Order #{id} · Care plan versions</h1>
                    {orderData && (
                        <p className="text-sm text-gray-600">
                            Patient {orderData.patientLastName}, {orderData.patientFirstName} · MRN {orderData.patientMrn}
                            {' '}· Medication {orderData.medicationName}
                        </p>
                    )}
                </div>
            </div>

            <AllergyStrip allergies={allergies.data} isLoading={allergies.isLoading} isError={allergies.isError} />

            {list.length === 0 || selectedNo === undefined ? (
                <Message>This care plan has no versions yet.</Message>
            ) : (
                <div className="grid gap-4 lg:grid-cols-[18rem_1fr]">
                    <section className="rounded-lg bg-white p-4 shadow">
                        <h2 className="mb-3 text-sm font-semibold uppercase tracking-wide text-gray-500">
                            Version history
                        </h2>
                        <VersionList versions={list} selectedNo={selectedNo} onSelect={setChosenNo} viewer={auth.subject} />
                    </section>

                    <div className="space-y-4">
                        <section className="rounded-lg bg-white p-4 shadow">
                            <div role="tablist" aria-label="Version views" className="mb-4 flex gap-2 border-b">
                                {TABS.map((item) => (
                                    <button
                                        key={item.id}
                                        id={`tab-${item.id}`}
                                        type="button"
                                        role="tab"
                                        aria-selected={tab === item.id}
                                        aria-controls="version-panel"
                                        onClick={() => setChosenTab(item.id)}
                                        className={cn(
                                            'px-3 py-2 text-sm font-medium',
                                            tab === item.id ? 'border-b-2 border-blue-600 text-blue-600' : 'text-gray-500',
                                        )}
                                    >
                                        {item.label}
                                    </button>
                                ))}
                            </div>

                            <div id="version-panel" role="tabpanel" aria-labelledby={`tab-${tab}`}>
                                {detail.isError ? (
                                    <p role="alert" className="text-sm text-red-700">
                                        Could not load this version: {detail.error.message}
                                    </p>
                                ) : !detail.data ? (
                                    <p role="status" className="text-sm text-gray-500">Loading version…</p>
                                ) : tab === 'content' ? (
                                    <pre className="whitespace-pre-wrap break-words rounded bg-gray-50 p-4 font-mono text-sm">
                                        {detail.data.content}
                                    </pre>
                                ) : tab === 'checks' ? (
                                    <RuleChecksPanel version={detail.data} />
                                ) : baseNo === undefined ? (
                                    <p className="text-sm text-gray-600">There is no other version to compare with.</p>
                                ) : (
                                    <div className="space-y-3">
                                        <label className="flex items-center gap-2 text-sm">
                                            Compare v{selectedNo} with
                                            <select
                                                aria-label="Compare with"
                                                className="rounded border border-gray-300 px-2 py-1"
                                                value={baseNo}
                                                onChange={(event) => setChosenBaseNo(Number(event.target.value))}
                                            >
                                                {list.filter((version) => version.versionNo !== selectedNo).map((version) => (
                                                    <option key={version.versionNo} value={version.versionNo}>
                                                        v{version.versionNo}
                                                    </option>
                                                ))}
                                            </select>
                                        </label>
                                        {base.isError ? (
                                            <p role="alert" className="text-sm text-red-700">
                                                Could not load v{baseNo}: {base.error.message}
                                            </p>
                                        ) : !base.data ? (
                                            <p role="status" className="text-sm text-gray-500">Loading v{baseNo}…</p>
                                        ) : (
                                            <VersionDiff
                                                olderNo={baseNo}
                                                olderContent={base.data.content}
                                                newerNo={selectedNo}
                                                newerContent={detail.data.content}
                                            />
                                        )}
                                    </div>
                                )}
                            </div>
                        </section>

                        {detail.data && (
                            <ReviewPanel
                                key={detail.data.versionNo}
                                orderId={id}
                                version={detail.data}
                                pharmacist={auth.pharmacist}
                                viewer={auth.subject}
                                earlierApprovedNo={earlierApproved?.versionNo}
                            />
                        )}
                    </div>
                </div>
            )}
        </div>
    )
}
