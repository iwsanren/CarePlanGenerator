import { Chip } from '@/components/versions/Chip'
import { formatDateTime } from '@/utils/utils'
import { LINE_BREAK } from '@/utils/lineDiff'
import {
    allergyStatusText,
    CHECKS_DISCLAIMER,
    CHECKS_TIME_LABEL,
    findingText,
    sectionName,
    sectionResultText,
    sectionsStatusText,
    statusTone,
} from '@/utils/ruleCheckText'
import type { CarePlanVersionDetail } from '@/types'

const MAX_LINE_SHOWN = 200

/**
 * The two rule checks of a version: the four sections and the allergies. They are reminders: the text says what
 * the rules found, never that a plan is fine. A version written before the checks existed says so.
 */
export function RuleChecksPanel({ version }: { version: CarePlanVersionDetail }) {
    const { ruleCheck } = version
    const lines = version.content.split(LINE_BREAK)
    return (
        <div className="space-y-4 text-sm">
            <p className="text-gray-600">{CHECKS_DISCLAIMER}</p>
            <p className="text-gray-600">
                {CHECKS_TIME_LABEL}: {formatDateTime(version.createdAt)}
            </p>

            {version.allergyRecordChanged === true && (
                <p role="note" className="rounded bg-amber-50 p-3 text-amber-800">
                    The allergy record changed after this check. The result may be out of date.
                </p>
            )}

            {ruleCheck === null ? (
                <p role="alert" className="rounded bg-red-50 p-3 text-red-800">
                    The stored result of the checks could not be read.
                </p>
            ) : (
                <>
                    <section aria-label="Sections">
                        <h3 className="mb-1 flex items-center gap-2 font-semibold">
                            Required sections
                            <Chip tone={statusTone(ruleCheck.sections.status)}>
                                {sectionsStatusText(ruleCheck.sections.status)}
                            </Chip>
                        </h3>
                        {ruleCheck.sections.items.length > 0 && (
                            <ul className="list-disc pl-5">
                                {ruleCheck.sections.items.map((item) => (
                                    <li key={item.section}>
                                        {sectionName(item.section)}: {sectionResultText(item.result)}
                                    </li>
                                ))}
                            </ul>
                        )}
                    </section>

                    <section aria-label="Allergies">
                        <h3 className="mb-1 flex items-center gap-2 font-semibold">
                            Allergies
                            <Chip tone={statusTone(ruleCheck.allergy.status)}>
                                {allergyStatusText(ruleCheck.allergy.status, ruleCheck.allergy.reason)}
                            </Chip>
                        </h3>
                        {ruleCheck.rulesVersion > 0 && (
                            <p className="mb-1 text-gray-600">
                                Allergy record used by the check: {ruleCheck.allergy.checkedRecord || 'none'}
                            </p>
                        )}
                        {ruleCheck.allergy.unreadableEntries > 0 && (
                            <p className="mb-1 text-gray-600">
                                Entries that could not be read: {ruleCheck.allergy.unreadableEntries}
                            </p>
                        )}
                        {ruleCheck.allergy.findings.length > 0 && (
                            <ul className="space-y-1">
                                {ruleCheck.allergy.findings.map((finding, index) => (
                                    <li key={index}>
                                        <span className={finding.kind === 'MENTION' ? 'text-gray-700' : 'text-amber-800'}>
                                            {findingText(finding)}
                                        </span>
                                        {finding.location === 'PLAN' && lines[finding.line - 1]?.trim() && (
                                            <span className="block truncate font-mono text-xs text-gray-500">
                                                {lines[finding.line - 1].trim().slice(0, MAX_LINE_SHOWN)}
                                            </span>
                                        )}
                                    </li>
                                ))}
                            </ul>
                        )}
                        {ruleCheck.allergy.truncated && (
                            <p className="mt-1 text-gray-600">
                                Showing {ruleCheck.allergy.findings.length} of {ruleCheck.allergy.totalFindings} findings.
                            </p>
                        )}
                    </section>
                </>
            )}
        </div>
    )
}
