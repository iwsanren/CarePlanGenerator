import type {
    AllergyFinding,
    CarePlanVersionDetail,
    CarePlanVersionSummary,
    NotCheckedReason,
    RequiredSection,
    ReviewState,
    RuleStatus,
    SectionResult,
} from '@/types'
import { formatDateTime } from '@/utils/utils'

/**
 * Every word the page says about a rule check, in one place. The checks are reminders for the pharmacist: nothing here
 * may read as a clearance. There is no "passed", "safe" or "OK"; NO_ISSUE_FOUND is "No issue found by the current
 * rules", which says exactly what it is. A test scans all of these texts for such words.
 */

export const CHECKS_DISCLAIMER =
    'These checks are reminders. They do not show that a plan is correct or suitable for the patient.'

/** The time shown with a result is the creation time of the version: the checks run when it is written. */
export const CHECKS_TIME_LABEL = 'Checked when this version was created'

const NOT_CHECKED_BEFORE_CHECKS = 'Not checked: written before the checks existed'

/** The status of the section check, or of any check that has no reason. */
export function sectionsStatusText(status: RuleStatus): string {
    switch (status) {
        case 'REVIEW_NEEDED': return 'Needs review'
        case 'NO_ISSUE_FOUND': return 'No issue found by the current rules'
        case 'PARTIALLY_CHECKED': return 'Partly checked'
        case 'NOT_CHECKED': return NOT_CHECKED_BEFORE_CHECKS
        case 'ERROR': return 'The check failed'
    }
}

const NOT_CHECKED_REASONS: Record<NotCheckedReason, string> = {
    CHECK_NOT_RUN: NOT_CHECKED_BEFORE_CHECKS,
    NO_ALLERGY_RECORD: 'Not checked: no allergy record',
    NO_KNOWN_ALLERGIES: 'Not checked: the record says no known allergies',
    UNREADABLE_RECORD: 'Not checked: the allergy record could not be read',
}

/** The status of the allergy check; a check that did not run says why. */
export function allergyStatusText(status: RuleStatus, reason: NotCheckedReason | null): string {
    if (status === 'NOT_CHECKED' && reason) return NOT_CHECKED_REASONS[reason]
    if (status === 'PARTIALLY_CHECKED') return 'Partly checked: some allergy entries could not be read'
    return sectionsStatusText(status)
}

const SECTION_NAMES: Record<RequiredSection, string> = {
    PROBLEM_LIST: 'Problem list',
    GOALS: 'Goals',
    INTERVENTIONS: 'Pharmacist interventions',
    MONITORING_PLAN: 'Monitoring plan',
}

export function sectionName(section: RequiredSection): string {
    return SECTION_NAMES[section]
}

const SECTION_RESULTS: Record<SectionResult, string> = {
    FOUND: 'found',
    EMPTY: 'heading found, nothing under it',
    MISSING: 'not found',
}

export function sectionResultText(result: SectionResult): string {
    return SECTION_RESULTS[result]
}

/** What a finding says, without the line text. */
export function findingText(finding: AllergyFinding): string {
    const where = finding.location === 'ORDER_MEDICATION' ? 'Order medication' : `Line ${finding.line}`
    switch (finding.kind) {
        case 'CONFLICT':
            return `${where}: "${finding.term}" is a drug of the allergy record entry "${finding.allergy}"`
        case 'MENTION':
            return `${where}: the plan names the allergy "${finding.allergy}" ("${finding.term}")`
        case 'CONTRADICTS_RECORD':
            return `${where}: the plan says the patient has no such allergy ("${finding.term}"), `
                + `but the record has "${finding.allergy}"`
    }
}

/** Colours of a status chip. NO_ISSUE_FOUND is deliberately not green: nothing found is not a clearance. */
export function statusTone(status: RuleStatus): string {
    switch (status) {
        case 'REVIEW_NEEDED':
        case 'PARTIALLY_CHECKED':
            return 'bg-amber-100 text-amber-800'
        case 'ERROR':
            return 'bg-red-100 text-red-800'
        case 'NO_ISSUE_FOUND':
            return 'bg-blue-50 text-blue-800'
        case 'NOT_CHECKED':
            return 'bg-gray-100 text-gray-700'
    }
}

/** A version nobody decided on is waiting while it is the current one, and superseded once a newer one exists. */
export function reviewStateText(state: ReviewState, current: boolean): string {
    switch (state) {
        case 'APPROVED': return 'Approved'
        case 'RETURNED': return 'Returned'
        case 'UNREVIEWED': return current ? 'Pending approval' : 'Superseded'
    }
}

export function reviewTone(state: ReviewState, current: boolean): string {
    switch (state) {
        case 'APPROVED': return 'bg-green-100 text-green-800'
        case 'RETURNED': return 'bg-red-100 text-red-800'
        case 'UNREVIEWED': return current ? 'bg-amber-100 text-amber-800' : 'bg-gray-100 text-gray-600'
    }
}

/**
 * Who uploaded or decided, as the page names them: "you" for the signed-in account, otherwise the account id, which is
 * all that is stored. `viewer` is the subject of the signed-in account's token.
 */
export function accountText(account: string | null, viewer?: string): string {
    return viewer && account === viewer ? 'you' : String(account)
}

/** Where a version came from. The provider of the LLM is not recorded, so it is not shown. */
export function versionOriginText(
    version: Pick<CarePlanVersionSummary, 'source' | 'versionNo' | 'createdBy'>,
    viewer?: string,
): string {
    if (version.source === 'UPLOADED') return `Uploaded by ${accountText(version.createdBy, viewer)}`
    return version.versionNo === 1 ? 'First generation' : 'Regenerated'
}

/**
 * The hint next to the Download button of an order: where the newest version stands. Downloads and exports do not
 * depend on it; it only tells the person who downloads.
 */
export function approvalHintText(
    newest: Pick<CarePlanVersionSummary, 'versionNo' | 'review'>,
    viewer?: string,
): string {
    const { versionNo, review } = newest
    switch (review.state) {
        case 'APPROVED':
            return `The current version (v${versionNo}) was approved by ${accountText(review.reviewedBy, viewer)} on `
                + `${formatDateTime(review.reviewedAt as string)}.`
        case 'RETURNED':
            return `The current version (v${versionNo}) was returned and has not been approved.`
        case 'UNREVIEWED':
            return `The current version (v${versionNo}) has not been approved.`
    }
}

const NEEDS_A_LOOK: RuleStatus[] = ['REVIEW_NEEDED', 'PARTIALLY_CHECKED', 'ERROR']

/**
 * Whether approving asks the reviewer to confirm having seen the check results: when either check needs review, was
 * only partly done or failed, or the allergy record changed after the check. A check that did not run (NOT_CHECKED)
 * has nothing to see, and is shown as it is.
 */
export function checksNeedAcknowledgement(
    version: Pick<CarePlanVersionDetail, 'sectionStatus' | 'allergyStatus' | 'allergyRecordChanged'>,
): boolean {
    return NEEDS_A_LOOK.includes(version.sectionStatus)
        || NEEDS_A_LOOK.includes(version.allergyStatus)
        || version.allergyRecordChanged === true
}
