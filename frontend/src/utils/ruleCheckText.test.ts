import { describe, expect, it } from 'vitest'
import { formatDateTime } from './utils'
import {
  accountText,
  allergyStatusText,
  approvalHintText,
  checksNeedAcknowledgement,
  CHECKS_DISCLAIMER,
  CHECKS_TIME_LABEL,
  findingText,
  reviewStateText,
  reviewTone,
  sectionName,
  sectionResultText,
  sectionsStatusText,
  statusTone,
  versionOriginText,
} from './ruleCheckText'
import { makeVersionDetail, makeVersionSummary } from '@/test/fixtures'
import type {
  AllergyFinding,
  NotCheckedReason,
  RequiredSection,
  ReviewState,
  RuleStatus,
  SectionResult,
} from '@/types'

const STATUSES: RuleStatus[] = ['REVIEW_NEEDED', 'NO_ISSUE_FOUND', 'PARTIALLY_CHECKED', 'NOT_CHECKED', 'ERROR']
const REASONS: (NotCheckedReason | null)[] = [
  null, 'CHECK_NOT_RUN', 'NO_ALLERGY_RECORD', 'NO_KNOWN_ALLERGIES', 'UNREADABLE_RECORD',
]
const SECTIONS: RequiredSection[] = ['PROBLEM_LIST', 'GOALS', 'INTERVENTIONS', 'MONITORING_PLAN']
const RESULTS: SectionResult[] = ['FOUND', 'EMPTY', 'MISSING']
const KINDS: AllergyFinding['kind'][] = ['CONFLICT', 'MENTION', 'CONTRADICTS_RECORD']

/** Words that would turn a reminder into a clearance. */
const CLEARANCE_WORDS = /\b(safe|safely|pass|passed|passes|passing|clear|cleared|clearance|ok|okay|fine|good)\b/i

/** Every text the checks can put on the page, as they are built from the real functions. */
function everyCheckText(): string[] {
  const finding = (kind: AllergyFinding['kind'], location: AllergyFinding['location']): AllergyFinding =>
    ({ kind, allergy: 'Penicillin', term: 'amoxicillin', location, line: location === 'PLAN' ? 4 : 0 })
  return [
    ...STATUSES.map(sectionsStatusText),
    ...STATUSES.flatMap((status) => REASONS.map((reason) => allergyStatusText(status, reason))),
    ...SECTIONS.map(sectionName),
    ...RESULTS.map(sectionResultText),
    ...KINDS.flatMap((kind) => [findingText(finding(kind, 'PLAN')), findingText(finding(kind, 'ORDER_MEDICATION'))]),
    CHECKS_TIME_LABEL,
  ]
}

describe('the words of the rule checks', () => {
  it('no text of a check can read as a clearance: no "safe", "pass", "clear", "OK"', () => {
    const texts = everyCheckText()

    expect(texts.length).toBeGreaterThan(40)
    for (const text of texts) expect(text).not.toMatch(CLEARANCE_WORDS)
  })

  it('the disclaimer says the checks are reminders and not a judgement of the plan', () => {
    expect(CHECKS_DISCLAIMER).toMatch(/reminders/)
    expect(CHECKS_DISCLAIMER).toMatch(/do not show/)
  })

  it('NO_ISSUE_FOUND is "No issue found by the current rules", in both checks', () => {
    expect(sectionsStatusText('NO_ISSUE_FOUND')).toBe('No issue found by the current rules')
    expect(allergyStatusText('NO_ISSUE_FOUND', null)).toBe('No issue found by the current rules')
  })

  it('a check that did not run says so, truthfully, with the reason', () => {
    expect(sectionsStatusText('NOT_CHECKED')).toBe('Not checked: written before the checks existed')
    expect(allergyStatusText('NOT_CHECKED', 'CHECK_NOT_RUN')).toBe('Not checked: written before the checks existed')
    expect(allergyStatusText('NOT_CHECKED', 'NO_ALLERGY_RECORD')).toBe('Not checked: no allergy record')
    expect(allergyStatusText('NOT_CHECKED', 'NO_KNOWN_ALLERGIES'))
      .toBe('Not checked: the record says no known allergies')
    expect(allergyStatusText('NOT_CHECKED', 'UNREADABLE_RECORD'))
      .toBe('Not checked: the allergy record could not be read')
  })

  it('the other statuses', () => {
    expect(sectionsStatusText('REVIEW_NEEDED')).toBe('Needs review')
    expect(sectionsStatusText('PARTIALLY_CHECKED')).toBe('Partly checked')
    expect(sectionsStatusText('ERROR')).toBe('The check failed')
    expect(allergyStatusText('PARTIALLY_CHECKED', null)).toBe('Partly checked: some allergy entries could not be read')
    expect(allergyStatusText('REVIEW_NEEDED', null)).toBe('Needs review')
    expect(allergyStatusText('ERROR', null)).toBe('The check failed')
  })

  it('a section and its result', () => {
    expect(SECTIONS.map(sectionName)).toEqual(
      ['Problem list', 'Goals', 'Pharmacist interventions', 'Monitoring plan'])
    expect(RESULTS.map(sectionResultText)).toEqual(['found', 'heading found, nothing under it', 'not found'])
  })

  it('a finding says where, what, and which allergy of the record it is about', () => {
    const base = { allergy: 'Penicillin', term: 'amoxicillin' }

    expect(findingText({ ...base, kind: 'CONFLICT', location: 'PLAN', line: 12 }))
      .toBe('Line 12: "amoxicillin" is a drug of the allergy record entry "Penicillin"')
    expect(findingText({ ...base, kind: 'MENTION', location: 'PLAN', line: 3 }))
      .toBe('Line 3: the plan names the allergy "Penicillin" ("amoxicillin")')
    expect(findingText({ ...base, kind: 'CONTRADICTS_RECORD', location: 'PLAN', line: 5 }))
      .toBe('Line 5: the plan says the patient has no such allergy ("amoxicillin"), but the record has "Penicillin"')
    expect(findingText({ ...base, kind: 'CONFLICT', location: 'ORDER_MEDICATION', line: 0 }))
      .toBe('Order medication: "amoxicillin" is a drug of the allergy record entry "Penicillin"')
  })

  it('nothing found is not green: only a human decision is', () => {
    expect(statusTone('NO_ISSUE_FOUND')).not.toMatch(/green/)
    expect(statusTone('REVIEW_NEEDED')).toMatch(/amber/)
    expect(statusTone('PARTIALLY_CHECKED')).toMatch(/amber/)
    expect(statusTone('ERROR')).toMatch(/red/)
    expect(statusTone('NOT_CHECKED')).toMatch(/gray/)
    expect(reviewTone('APPROVED', true)).toMatch(/green/)
  })

  it('where a version stands: pending while current, superseded once a newer one exists', () => {
    const states: ReviewState[] = ['UNREVIEWED', 'APPROVED', 'RETURNED']
    expect(states.map((state) => reviewStateText(state, true))).toEqual(['Pending approval', 'Approved', 'Returned'])
    expect(reviewStateText('UNREVIEWED', false)).toBe('Superseded')
    expect(reviewStateText('APPROVED', false)).toBe('Approved')
    expect(reviewTone('UNREVIEWED', true)).toMatch(/amber/)
    expect(reviewTone('UNREVIEWED', false)).toMatch(/gray/)
    expect(reviewTone('RETURNED', true)).toMatch(/red/)
  })

  it('where a version came from; the LLM provider is not recorded, so it is not shown', () => {
    expect(versionOriginText({ source: 'GENERATED', versionNo: 1, createdBy: 'system' })).toBe('First generation')
    expect(versionOriginText({ source: 'GENERATED', versionNo: 3, createdBy: 'system' })).toBe('Regenerated')
    expect(versionOriginText({ source: 'UPLOADED', versionNo: 2, createdBy: 'acct-1' })).toBe('Uploaded by acct-1')
  })

  it('the signed-in account is "you"; anyone else is the account id, which is all that is stored', () => {
    expect(accountText('acct-1', 'acct-1')).toBe('you')
    expect(accountText('acct-2', 'acct-1')).toBe('acct-2')
    expect(accountText('acct-1')).toBe('acct-1')
    expect(accountText('acct-1', '')).toBe('acct-1')
    expect(accountText('system', 'acct-1')).toBe('system')

    expect(versionOriginText({ source: 'UPLOADED', versionNo: 2, createdBy: 'acct-1' }, 'acct-1'))
      .toBe('Uploaded by you')
    expect(versionOriginText({ source: 'GENERATED', versionNo: 1, createdBy: 'system' }, 'acct-1'))
      .toBe('First generation')
    expect(approvalHintText(makeVersionSummary({
      versionNo: 2, review: { state: 'APPROVED', reviewedBy: 'acct-1', reviewedAt: '2026-11-02T10:00:00Z' },
    }), 'acct-1')).toBe(`The current version (v2) was approved by you on ${formatDateTime('2026-11-02T10:00:00Z')}.`)
  })

  it('the hint next to Download says where the newest version stands', () => {
    const approved = makeVersionSummary({
      versionNo: 3,
      review: { state: 'APPROVED', reviewedBy: 'acct-9', reviewedAt: '2026-11-02T10:00:00Z' },
    })

    expect(approvalHintText(approved))
      .toBe(`The current version (v3) was approved by acct-9 on ${formatDateTime('2026-11-02T10:00:00Z')}.`)
    expect(approvalHintText(makeVersionSummary({ versionNo: 2 })))
      .toBe('The current version (v2) has not been approved.')
    expect(approvalHintText(makeVersionSummary({
      versionNo: 2, review: { state: 'RETURNED', reviewedBy: 'a', reviewedAt: '2026-11-02T10:00:00Z' },
    }))).toBe('The current version (v2) was returned and has not been approved.')
  })
})

describe('checksNeedAcknowledgement', () => {
  const needs = (overrides: Parameters<typeof makeVersionDetail>[0]) => checksNeedAcknowledgement(makeVersionDetail(overrides))

  it('nothing found, or nothing checked: no confirmation is asked for', () => {
    expect(needs({})).toBe(false)
    expect(needs({ sectionStatus: 'NOT_CHECKED', allergyStatus: 'NOT_CHECKED', allergyRecordChanged: null })).toBe(false)
  })

  it.each<RuleStatus>(['REVIEW_NEEDED', 'PARTIALLY_CHECKED', 'ERROR'])('%s in the sections asks for it', (status) => {
    expect(needs({ sectionStatus: status })).toBe(true)
  })

  it.each<RuleStatus>(['REVIEW_NEEDED', 'PARTIALLY_CHECKED', 'ERROR'])('%s in the allergies asks for it', (status) => {
    expect(needs({ allergyStatus: status })).toBe(true)
  })

  it('an allergy record that changed after the check asks for it, also when the checks found nothing', () => {
    expect(needs({ allergyRecordChanged: true })).toBe(true)
    expect(needs({ allergyRecordChanged: false })).toBe(false)
  })
})
