import { beforeEach, describe, expect, it, vi } from 'vitest'
import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { orderService } from '@/services/orderService'
import { carePlanVersionService } from '@/services/carePlanVersionService'
import { renderPage } from '@/test/utils'
import {
  makeAllergies, makeApiError, makeOrder, makeRuleCheck, makeVersionDetail, makeVersionSummary,
} from '@/test/fixtures'
import { CONFLICT_MESSAGE } from '@/components/versions/ReviewPanel'
import type { CarePlanVersionDetail, CarePlanVersionSummary } from '@/types'
import { CarePlanVersionsPage } from './CarePlanVersionsPage'

// Boundaries: auth is a stub (no keycloak-js), the two services are the HTTP layer. The page, its hooks, the
// components and react-query run for real.
const auth = vi.hoisted(() => ({ state: { pharmacist: true } as { pharmacist: boolean; subject?: string }, useAuth: vi.fn() }))
vi.mock('@/auth/auth', () => ({ useAuth: auth.useAuth }))
vi.mock('@/services/orderService', () => ({ orderService: { getOrder: vi.fn() } }))
vi.mock('@/services/carePlanVersionService', () => ({
  carePlanVersionService: {
    getVersions: vi.fn(), getVersion: vi.fn(), getAllergies: vi.fn(), approve: vi.fn(), returnVersion: vi.fn(),
  },
}))
const orders = vi.mocked(orderService)
const service = vi.mocked(carePlanVersionService)

const APPROVED = { state: 'APPROVED' as const, reviewedBy: 'acct-2', reviewedAt: '2026-11-02T10:00:00Z' }

const V1_TEXT = 'Problem list\n- Need for therapy\nGoals\n- Complete 4-week course'
const V2_TEXT = 'Problem list\n- Need for therapy\nGoals\n- Complete 4-week course, symptoms improve'
const V3_TEXT = 'Problem list\n- Need for therapy\n- History of renal impairment\nGoals\n- Complete 4-week course'

/** Three versions, newest first: v3 undecided, v2 approved, v1 undecided (so it is superseded). */
function threeVersions(): { summaries: CarePlanVersionSummary[]; details: Record<number, CarePlanVersionDetail> } {
  const summaries = [
    makeVersionSummary({ versionNo: 3, createdAt: '2026-11-03T09:42:00Z' }),
    makeVersionSummary({ versionNo: 2, source: 'UPLOADED', createdBy: 'acct-1', review: APPROVED }),
    makeVersionSummary({ versionNo: 1 }),
  ]
  const details = {
    3: makeVersionDetail({ ...summaries[0], content: V3_TEXT }),
    2: makeVersionDetail({ ...summaries[1], content: V2_TEXT, canApprove: false, canReturn: false }),
    1: makeVersionDetail({ ...summaries[2], content: V1_TEXT, canApprove: false, canReturn: false }),
  }
  return { summaries, details }
}

/** Serve an order, its allergies, a version list and the versions in it. */
function serve(summaries: CarePlanVersionSummary[], details: Record<number, CarePlanVersionDetail>) {
  orders.getOrder.mockResolvedValue(makeOrder({
    id: 7, patientFirstName: 'Mary', patientLastName: 'Johnson', patientMrn: '123456', medicationName: 'IVIG',
  }))
  service.getAllergies.mockResolvedValue(makeAllergies({ combined: 'Penicillin; Sulfa', reportedByOrders: ['Sulfa'] }))
  service.getVersions.mockResolvedValue(summaries)
  service.getVersion.mockImplementation(async (_id, no) => details[no])
}

function renderVersions(id: string | number = 7) {
  return renderPage(<CarePlanVersionsPage />, { route: `/orders/${id}/versions`, path: '/orders/:id/versions' })
}

const tab = (name: string) => screen.getByRole('tab', { name })
const diffRows = () => screen.getAllByRole('listitem').filter((row) => row.hasAttribute('data-kind'))

beforeEach(() => {
  vi.resetAllMocks()
  auth.state = { pharmacist: true }
  auth.useAuth.mockImplementation(() => auth.state)
})

describe('CarePlanVersionsPage: loading and failures', () => {
  it('an id that is not a number: "Order not found", nothing is requested', () => {
    renderVersions('abc')

    expect(screen.getByText(/Order not found/)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Back to orders' })).toHaveAttribute('href', '/orders')
    expect(service.getVersions).not.toHaveBeenCalled()
  })

  it('an order that does not exist: "Order not found"', async () => {
    orders.getOrder.mockRejectedValue(makeApiError('missing', { code: 'ORDER_NOT_FOUND', status: 404 }))
    service.getVersions.mockRejectedValue(makeApiError('missing', { code: 'ORDER_NOT_FOUND', status: 404 }))
    service.getAllergies.mockRejectedValue(makeApiError('missing', { code: 'ORDER_NOT_FOUND', status: 404 }))
    renderVersions(999)

    expect(await screen.findByText(/Order not found/)).toBeInTheDocument()
  })

  it('shows "Loading versions…" while the list is on its way', () => {
    orders.getOrder.mockReturnValue(new Promise(() => {}))
    service.getVersions.mockReturnValue(new Promise(() => {}))
    service.getAllergies.mockReturnValue(new Promise(() => {}))
    renderVersions()

    expect(screen.getByRole('status')).toHaveTextContent('Loading versions…')
  })

  it('a list that cannot be loaded is an error with the server\'s message', async () => {
    orders.getOrder.mockResolvedValue(makeOrder())
    service.getAllergies.mockResolvedValue(makeAllergies())
    service.getVersions.mockRejectedValue(makeApiError('CarePlan not found', { status: 400 }))
    renderVersions()

    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load the versions: CarePlan not found')
  })

  it('a care plan without versions says so, and still shows the order and the allergies', async () => {
    serve([], {})
    renderVersions()

    expect(await screen.findByText('This care plan has no versions yet.')).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'Order #7 · Care plan versions' })).toBeInTheDocument()
    expect(await screen.findByText(/Penicillin; Sulfa/)).toBeInTheDocument()
  })
})

describe('CarePlanVersionsPage: the page', () => {
  it('shows the order, the patient and the allergies on file, and a way back to the order', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    renderVersions()

    expect(await screen.findByRole('heading', { name: 'Order #7 · Care plan versions' })).toBeInTheDocument()
    expect(await screen.findByText('Patient Johnson, Mary · MRN 123456 · Medication IVIG')).toBeInTheDocument()
    const strip = await screen.findByLabelText('Allergies on file')
    expect(strip).toHaveTextContent('Allergies on file: Penicillin; Sulfa')
    expect(strip).toHaveTextContent('1 reported by orders')
    expect(screen.getByRole('link', { name: '← Back to order' })).toHaveAttribute('href', '/orders/7')
  })

  it('names the signed-in account "you", in the list and on the decision', async () => {
    auth.state = { pharmacist: true, subject: 'acct-1' }
    const { summaries, details } = threeVersions()
    const mine = { ...APPROVED, reviewedBy: 'acct-1' }
    serve([summaries[0], { ...summaries[1], review: mine }, summaries[2]], { ...details, 2: { ...details[2], review: mine } })
    renderVersions()

    const list = within(await screen.findByRole('list', { name: 'Versions' }))
    expect(list.getByText('Uploaded by you')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: /^v2/ }))
    expect(await screen.findByText(/Approved by you on/)).toBeInTheDocument()
  })

  it('without the order (it failed to load) the rest of the page still works', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    orders.getOrder.mockRejectedValue(makeApiError('down', { status: 500 }))
    renderVersions()

    expect(await screen.findByRole('heading', { name: 'Order #7 · Care plan versions' })).toBeInTheDocument()
    expect(await screen.findByText('v3 (current)')).toBeInTheDocument()
    expect(screen.queryByText(/MRN/)).not.toBeInTheDocument()
  })

  it('lists the versions, the newest selected, compared with the one before it', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    renderVersions()

    const list = within(await screen.findByRole('list', { name: 'Versions' }))
    expect(list.getAllByRole('listitem')).toHaveLength(3)
    expect(list.getByText('Superseded')).toBeInTheDocument()
    expect(list.getByText('Approved')).toBeInTheDocument()
    expect(list.getByText('Pending approval')).toBeInTheDocument()
    expect(tab('Compare')).toHaveAttribute('aria-selected', 'true')
    expect(await screen.findByText('v3 compared with v2: + only in v3, − only in v2')).toBeInTheDocument()
    expect(service.getVersion).toHaveBeenCalledWith(7, 3)
    expect(service.getVersion).toHaveBeenCalledWith(7, 2)
    expect(screen.getByLabelText('Compare with')).toHaveValue('2')
  })

  it('the comparison shows what was removed and what was added, lines in reading order', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    renderVersions()

    await screen.findByText('v3 compared with v2: + only in v3, − only in v2')

    expect(diffRows().map((row) => `${row.getAttribute('data-kind')}: ${row.textContent?.replace(/^[+− ]/, '')}`)).toEqual([
      'same: Problem list',
      'same: - Need for therapy',
      'added: added: - History of renal impairment',
      'same: Goals',
      'removed: removed: - Complete 4-week course, symptoms improve',
      'added: added: - Complete 4-week course',
    ])
  })

  it('another version can be chosen to compare with', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    renderVersions()
    await screen.findByText('v3 compared with v2: + only in v3, − only in v2')

    await userEvent.selectOptions(screen.getByLabelText('Compare with'), 'v1')

    expect(await screen.findByText('v3 compared with v1: + only in v3, − only in v1')).toBeInTheDocument()
    expect(service.getVersion).toHaveBeenCalledWith(7, 1)
  })

  it('the Content tab shows the text of the version', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    renderVersions()
    await screen.findByText('v3 (current)')

    await userEvent.click(tab('Content'))

    expect(tab('Content')).toHaveAttribute('aria-selected', 'true')
    expect((await screen.findByRole('tabpanel')).textContent).toBe(V3_TEXT)
  })

  it('the Checks tab shows the rule check result of the version, with the time it was created', async () => {
    const { summaries, details } = threeVersions()
    details[3] = { ...details[3], ruleCheck: makeRuleCheck({ allergy: { ...makeRuleCheck().allergy, status: 'REVIEW_NEEDED',
      totalFindings: 1, findings: [{ kind: 'CONFLICT', allergy: 'Penicillin', term: 'amoxicillin', location: 'PLAN',
        line: 3 }] } }) }
    serve(summaries, details)
    renderVersions()
    await screen.findByText('v3 (current)')

    await userEvent.click(tab('Checks'))

    const panel = within(await screen.findByRole('tabpanel'))
    expect(await panel.findByText(/Checked when this version was created/)).toBeInTheDocument()
    expect(panel.getByText(/Line 3: "amoxicillin"/)).toBeInTheDocument()
    expect(panel.getByText('- History of renal impairment')).toBeInTheDocument()
  })

  it('a single version opens on its content, and has nothing to compare with', async () => {
    const { summaries, details } = threeVersions()
    serve([summaries[2]], { 1: { ...details[1], canApprove: true, canReturn: true } })
    renderVersions()

    await waitFor(() => expect(screen.getByRole('tabpanel').textContent).toBe(V1_TEXT))
    expect(tab('Content')).toHaveAttribute('aria-selected', 'true')

    await userEvent.click(tab('Compare'))
    expect(screen.getByText('There is no other version to compare with.')).toBeInTheDocument()
  })

  it('choosing an older version shows it with the one before it; the first one is compared with the next', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    renderVersions()
    await screen.findByText('v3 compared with v2: + only in v3, − only in v2')

    await userEvent.click(screen.getByRole('button', { name: /^v2/ }))
    expect(await screen.findByText('v2 compared with v1: + only in v2, − only in v1')).toBeInTheDocument()
    expect(screen.getByText('Only the current version can be returned.')).toBeInTheDocument()

    await userEvent.click(screen.getByRole('button', { name: /^v1/ }))
    expect(await screen.findByText('v1 compared with v2: + only in v1, − only in v2')).toBeInTheDocument()
    expect(screen.getByText('Only the current version can be approved or returned.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Approve this version' })).not.toBeInTheDocument()
  })

  it('a version that cannot be loaded says so', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    service.getVersion.mockImplementation(async (_id, no) => {
      if (no === 3) throw makeApiError('Care plan version not found', { status: 404 })
      return details[no]
    })
    renderVersions()

    expect(await screen.findByText('Could not load this version: Care plan version not found')).toBeInTheDocument()
  })

  it('a version to compare with that cannot be loaded says so, and the rest stays', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    service.getVersion.mockImplementation(async (_id, no) => {
      if (no === 2) throw makeApiError('Care plan version not found', { status: 404 })
      return details[no]
    })
    renderVersions()

    expect(await screen.findByText('Could not load v2: Care plan version not found')).toBeInTheDocument()
    expect(screen.getByLabelText('Compare with')).toBeInTheDocument()
  })

  it('while a version loads, says so', async () => {
    const { summaries } = threeVersions()
    serve(summaries, {})
    service.getVersion.mockReturnValue(new Promise(() => {}))
    renderVersions()

    expect(await screen.findByText('Loading version…')).toBeInTheDocument()
  })

  it('while the version to compare with loads, says so', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    service.getVersion.mockImplementation((_id, no) => (no === 2 ? new Promise(() => {}) : Promise.resolve(details[no])))
    renderVersions()

    expect(await screen.findByText('Loading v2…')).toBeInTheDocument()
  })
})

describe('CarePlanVersionsPage: deciding', () => {
  it('a pharmacist approves the current version; the page then shows what the server says', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    service.approve.mockResolvedValue(APPROVED as never)
    renderVersions()
    await screen.findByText('v3 (current)')
    expect(await screen.findByText('The approved version (v2) is not the current plan.')).toBeInTheDocument()

    // after the approval the server answers with the new state
    service.getVersions.mockResolvedValue([{ ...summaries[0], review: APPROVED }, summaries[1], summaries[2]])
    service.getVersion.mockImplementation(async (_id, no) => no === 3
      ? { ...details[3], review: APPROVED, canApprove: false, canReturn: true } : details[no])
    await userEvent.click(await screen.findByRole('button', { name: 'Approve this version' }))

    expect(service.approve).toHaveBeenCalledWith(7, 3, false)
    expect(await screen.findByText(/Approved by acct-2 on/)).toBeInTheDocument()
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Approve this version' })).not.toBeInTheDocument())
    expect(screen.queryByText('The approved version (v2) is not the current plan.')).not.toBeInTheDocument()
    expect(within(screen.getByRole('list', { name: 'Versions' })).getAllByText('Approved')).toHaveLength(2)
  })

  it('a check that needs review: the box must be ticked first; the page says the allergy record changed', async () => {
    const { summaries, details } = threeVersions()
    details[3] = { ...details[3], allergyStatus: 'REVIEW_NEEDED', allergyRecordChanged: true }
    serve(summaries, details)
    service.approve.mockResolvedValue(APPROVED as never)
    renderVersions()
    const approve = await screen.findByRole('button', { name: 'Approve this version' })
    expect(approve).toBeDisabled()

    await userEvent.click(screen.getByRole('tab', { name: 'Checks' }))
    expect(await screen.findByText('The allergy record changed after this check. The result may be out of date.'))
      .toBeInTheDocument()

    await userEvent.click(screen.getByRole('checkbox', { name: 'I have seen the check results above.' }))
    await userEvent.click(approve)

    expect(service.approve).toHaveBeenCalledWith(7, 3, true)
  })

  it('a second approval that is refused with 409: the page refreshes and says it in fixed words, not as a crash', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    service.approve.mockRejectedValue(makeApiError('This version cannot be decided on in its current state',
      { code: 'CAREPLAN_VERSION_STATE_INVALID', status: 409, type: 'block' }))
    renderVersions()
    await screen.findByText('v3 (current)')

    // meanwhile another pharmacist approved it: this is what the refresh will bring
    service.getVersions.mockResolvedValue([{ ...summaries[0], review: APPROVED }, summaries[1], summaries[2]])
    service.getVersion.mockImplementation(async (_id, no) => no === 3
      ? { ...details[3], review: APPROVED, canApprove: false, canReturn: true } : details[no])
    await userEvent.click(await screen.findByRole('button', { name: 'Approve this version' }))

    expect(await screen.findByRole('alert')).toHaveTextContent(CONFLICT_MESSAGE)
    expect(await screen.findByText(/Approved by acct-2 on/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Approve this version' })).not.toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'Order #7 · Care plan versions' })).toBeInTheDocument()
  })

  it('returning needs a reason; it is sent in the body and the version then shows as returned', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    service.returnVersion.mockResolvedValue({ state: 'RETURNED' } as never)
    renderVersions()
    await userEvent.click(await screen.findByRole('button', { name: 'Return this version' }))

    service.getVersions.mockResolvedValue([
      { ...summaries[0], review: { state: 'RETURNED', reviewedBy: 'acct-9', reviewedAt: '2026-11-03T12:00:00Z' } },
      summaries[1], summaries[2]])
    service.getVersion.mockImplementation(async (_id, no) => no === 3
      ? { ...details[3], canApprove: false, canReturn: false,
        review: { state: 'RETURNED', reviewedBy: 'acct-9', reviewedAt: '2026-11-03T12:00:00Z',
          returnReason: 'Zqreason: dose' } } : details[no])
    await userEvent.type(screen.getByLabelText('Reason (required)'), 'Zqreason: dose')
    await userEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Return this version' }))

    expect(service.returnVersion).toHaveBeenCalledWith(7, 3, 'Zqreason: dose')
    expect(await screen.findByText(/Reason: Zqreason: dose/)).toBeInTheDocument()
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(within(screen.getByRole('list', { name: 'Versions' })).getByText('Returned')).toBeInTheDocument()
  })

  it('an assistant sees the page, the checks and the state, but no way to decide', async () => {
    auth.state = { pharmacist: false }
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    renderVersions()

    expect(await screen.findByText('Only pharmacists can approve or return a version.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Approve this version' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Return this version' })).not.toBeInTheDocument()
    expect(screen.getByRole('list', { name: 'Versions' })).toBeInTheDocument()
  })

  it('no text of the page reads as a clearance', async () => {
    const { summaries, details } = threeVersions()
    serve(summaries, details)
    const { container } = renderVersions()
    await screen.findByText('v3 compared with v2: + only in v3, − only in v2')
    await userEvent.click(tab('Checks'))
    await screen.findByText(/Checked when this version was created/)

    // the plan text itself is not the page's own words: look at the lists, the checks and the review only
    const own = ['Versions', 'Review'].map((name) => screen.queryByRole(name === 'Versions' ? 'list' : 'region', { name }))
    const text = [...own, screen.getByRole('tabpanel')].map((element) => element?.textContent).join(' ')
    expect(text).not.toMatch(/\b(safe|pass|passed|clear|cleared|ok|okay|fine|good)\b/i)
    expect(container.textContent).toMatch(/No issue found by the current rules/)
  })
})
