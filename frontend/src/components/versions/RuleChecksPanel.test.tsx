import { describe, expect, it } from 'vitest'
import { render, screen, within } from '@testing-library/react'
import { formatDateTime } from '@/utils/utils'
import { CHECKS_DISCLAIMER } from '@/utils/ruleCheckText'
import { makeRuleCheck, makeVersionDetail } from '@/test/fixtures'
import type { CarePlanVersionDetail, RuleCheckResult } from '@/types'
import { RuleChecksPanel } from './RuleChecksPanel'

function show(overrides: Partial<CarePlanVersionDetail> = {}) {
  return render(<RuleChecksPanel version={makeVersionDetail(overrides)} />)
}

const allergies = () => within(screen.getByRole('region', { name: 'Allergies' }))
const sections = () => within(screen.getByRole('region', { name: 'Sections' }))

function withAllergy(allergy: Partial<RuleCheckResult['allergy']>): RuleCheckResult {
  const base = makeRuleCheck()
  return { ...base, allergy: { ...base.allergy, ...allergy } }
}

describe('RuleChecksPanel', () => {
  it('says that the checks are reminders, and that they ran when the version was created', () => {
    show({ createdAt: '2026-11-01T09:42:00Z' })

    expect(screen.getByText(CHECKS_DISCLAIMER)).toBeInTheDocument()
    expect(screen.getByText(`Checked when this version was created: ${formatDateTime('2026-11-01T09:42:00Z')}`))
      .toBeInTheDocument()
  })

  it('nothing found: "No issue found by the current rules" in both checks, and each section', () => {
    show()

    expect(sections().getByText('No issue found by the current rules')).toBeInTheDocument()
    expect(allergies().getByText('No issue found by the current rules')).toBeInTheDocument()
    expect(sections().getAllByRole('listitem').map((item) => item.textContent)).toEqual([
      'Problem list: found', 'Goals: found', 'Pharmacist interventions: found', 'Monitoring plan: found',
    ])
    expect(allergies().getByText('Allergy record used by the check: Penicillin')).toBeInTheDocument()
  })

  it('a section that is missing or empty is named, with the status that needs review', () => {
    show({
      ruleCheck: makeRuleCheck({
        sections: {
          status: 'REVIEW_NEEDED',
          items: [
            { section: 'PROBLEM_LIST', result: 'FOUND' },
            { section: 'GOALS', result: 'EMPTY' },
            { section: 'INTERVENTIONS', result: 'MISSING' },
            { section: 'MONITORING_PLAN', result: 'FOUND' },
          ],
        },
      }),
    })

    expect(sections().getByText('Needs review')).toBeInTheDocument()
    expect(sections().getByText('Goals: heading found, nothing under it')).toBeInTheDocument()
    expect(sections().getByText('Pharmacist interventions: not found')).toBeInTheDocument()
  })

  it('a finding in the plan shows what it is, and the line of the plan it is on', () => {
    show({
      content: 'Goals\n- Improve symptoms\n   - Start amoxicillin 500 mg daily   \n',
      ruleCheck: withAllergy({
        status: 'REVIEW_NEEDED', totalFindings: 1,
        findings: [{ kind: 'CONFLICT', allergy: 'Penicillin', term: 'amoxicillin', location: 'PLAN', line: 3 }],
      }),
    })

    const item = allergies().getByRole('listitem')
    expect(item).toHaveTextContent('Line 3: "amoxicillin" is a drug of the allergy record entry "Penicillin"')
    expect(item).toHaveTextContent('- Start amoxicillin 500 mg daily')
    expect(allergies().getByText('Needs review')).toBeInTheDocument()
  })

  it('a long line is cut, a mention is not styled as a warning, and the order medication has no line', () => {
    const long = `Allergic to penicillin ${'x'.repeat(300)}`
    show({
      content: long,
      ruleCheck: withAllergy({
        status: 'REVIEW_NEEDED', totalFindings: 2,
        findings: [
          { kind: 'CONFLICT', allergy: 'Sulfa', term: 'bactrim', location: 'ORDER_MEDICATION', line: 0 },
          { kind: 'MENTION', allergy: 'Penicillin', term: 'penicillin', location: 'PLAN', line: 1 },
        ],
      }),
    })

    const [order, mention] = allergies().getAllByRole('listitem')
    expect(order).toHaveTextContent('Order medication: "bactrim" is a drug of the allergy record entry "Sulfa"')
    expect(order.querySelector('.font-mono')).toBeNull()
    expect(within(mention).getByText(/the plan names the allergy/)).toHaveClass('text-gray-700')
    expect(within(order).getByText(/Order medication/)).toHaveClass('text-amber-800')
    expect(mention.querySelector('.font-mono')?.textContent).toHaveLength(200)
  })

  it('a finding on a line that is not there, or an empty line, shows no line text', () => {
    show({
      content: 'only one line',
      ruleCheck: withAllergy({
        status: 'REVIEW_NEEDED', totalFindings: 2,
        findings: [
          { kind: 'CONFLICT', allergy: 'Penicillin', term: 'amoxicillin', location: 'PLAN', line: 9 },
          { kind: 'CONFLICT', allergy: 'Penicillin', term: 'amoxicillin', location: 'PLAN', line: 2 },
        ],
      }),
    })

    for (const item of allergies().getAllByRole('listitem')) expect(item.querySelector('.font-mono')).toBeNull()
  })

  it('when the list was cut it says how many of how many are shown', () => {
    show({
      ruleCheck: withAllergy({
        status: 'REVIEW_NEEDED', totalFindings: 153, truncated: true,
        findings: [{ kind: 'CONFLICT', allergy: 'Penicillin', term: 'amoxicillin', location: 'PLAN', line: 1 }],
      }),
    })

    expect(allergies().getByText('Showing 1 of 153 findings.')).toBeInTheDocument()
  })

  it('entries of the record that could not be read are counted, and the status says it is partial', () => {
    show({ ruleCheck: withAllergy({ status: 'PARTIALLY_CHECKED', unreadableEntries: 2 }) })

    expect(allergies().getByText('Partly checked: some allergy entries could not be read')).toBeInTheDocument()
    expect(allergies().getByText('Entries that could not be read: 2')).toBeInTheDocument()
  })

  it('an allergy check that had nothing to check says why; an empty record text is shown as none', () => {
    show({ ruleCheck: withAllergy({ status: 'NOT_CHECKED', reason: 'NO_ALLERGY_RECORD', checkedRecord: '' }) })

    expect(allergies().getByText('Not checked: no allergy record')).toBeInTheDocument()
    expect(allergies().getByText('Allergy record used by the check: none')).toBeInTheDocument()
  })

  it('a version written before the checks existed says so, and shows no sections or allergy record', () => {
    show({
      sectionStatus: 'NOT_CHECKED', allergyStatus: 'NOT_CHECKED', allergyRecordChanged: null,
      ruleCheck: {
        rulesVersion: 0,
        sections: { status: 'NOT_CHECKED', items: [] },
        allergy: {
          status: 'NOT_CHECKED', reason: 'CHECK_NOT_RUN', checkedRecord: '', unreadableEntries: 0,
          totalFindings: 0, truncated: false, findings: [],
        },
      },
    })

    expect(sections().getAllByText('Not checked: written before the checks existed')).toHaveLength(1)
    expect(allergies().getByText('Not checked: written before the checks existed')).toBeInTheDocument()
    expect(sections().queryAllByRole('listitem')).toHaveLength(0)
    expect(screen.queryByText(/Allergy record used by the check/)).not.toBeInTheDocument()
  })

  it('a check that failed says so', () => {
    show({
      ruleCheck: {
        ...makeRuleCheck(),
        sections: { status: 'ERROR', items: [] },
        allergy: { ...makeRuleCheck().allergy, status: 'ERROR' },
      },
    })

    expect(screen.getAllByText('The check failed')).toHaveLength(2)
  })

  it('a stored result that cannot be read is an error message, not an empty result', () => {
    show({ ruleCheck: null })

    expect(screen.getByRole('alert')).toHaveTextContent('The stored result of the checks could not be read.')
    expect(screen.queryByRole('region', { name: 'Allergies' })).not.toBeInTheDocument()
  })

  it('tells when the allergy record changed after the check, and says nothing when it did not', () => {
    const { unmount } = show({ allergyRecordChanged: true })
    expect(screen.getByRole('note')).toHaveTextContent(
      'The allergy record changed after this check. The result may be out of date.')
    unmount()

    show({ allergyRecordChanged: false })
    expect(screen.queryByRole('note')).not.toBeInTheDocument()
  })

  it('no rendered text reads as a clearance, whatever the result', () => {
    const results: CarePlanVersionDetail['ruleCheck'][] = [
      makeRuleCheck(),
      withAllergy({ status: 'NOT_CHECKED', reason: 'NO_KNOWN_ALLERGIES' }),
      withAllergy({ status: 'PARTIALLY_CHECKED', unreadableEntries: 1 }),
      null,
    ]
    for (const ruleCheck of results) {
      const { container, unmount } = show({ ruleCheck })
      expect(container.textContent).not.toMatch(/\b(safe|pass|passed|clear|cleared|ok|okay|fine|good)\b/i)
      unmount()
    }
  })
})
