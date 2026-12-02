import { beforeEach, describe, expect, it, vi } from 'vitest'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { carePlanVersionService } from '@/services/carePlanVersionService'
import { createTestQueryClient } from '@/test/utils'
import { makeApiError, makeVersionDetail } from '@/test/fixtures'
import { formatDateTime } from '@/utils/utils'
import type { CarePlanVersionDetail } from '@/types'
import { CONFLICT_MESSAGE, ReviewPanel } from './ReviewPanel'

vi.mock('@/services/carePlanVersionService', () => ({
  carePlanVersionService: { approve: vi.fn(), returnVersion: vi.fn() },
}))
const service = vi.mocked(carePlanVersionService)

const DECIDED = { state: 'APPROVED' as const, reviewedBy: 'acct-2', reviewedAt: '2026-11-02T10:00:00Z' }

function renderPanel(
  version: Partial<CarePlanVersionDetail> = {},
  props: { pharmacist?: boolean; earlierApprovedNo?: number; viewer?: string } = {},
) {
  return render(
    <QueryClientProvider client={createTestQueryClient()}>
      <ReviewPanel orderId={7} version={makeVersionDetail(version)} pharmacist={props.pharmacist ?? true}
        earlierApprovedNo={props.earlierApprovedNo} viewer={props.viewer} />
    </QueryClientProvider>,
  )
}

const approveButton = () => screen.getByRole('button', { name: 'Approve this version' })
const returnButton = () => screen.getByRole('button', { name: 'Return this version' })
const acknowledgement = () => screen.getByRole('checkbox', { name: 'I have seen the check results above.' })

beforeEach(() => {
  vi.resetAllMocks()
})

describe('approving', () => {
  it('with nothing for the reviewer to confirm, Approve is open at once and records "not acknowledged"', async () => {
    service.approve.mockResolvedValue(DECIDED as never)
    renderPanel()

    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument()
    await userEvent.click(approveButton())

    expect(service.approve).toHaveBeenCalledWith(7, 1, false)
  })

  it.each<[string, Partial<CarePlanVersionDetail>]>([
    ['a check needs review', { allergyStatus: 'REVIEW_NEEDED' }],
    ['a section check needs review', { sectionStatus: 'REVIEW_NEEDED' }],
    ['a check was only partly done', { allergyStatus: 'PARTIALLY_CHECKED' }],
    ['a check failed', { sectionStatus: 'ERROR' }],
    ['the allergy record changed after the check', { allergyRecordChanged: true }],
  ])('%s: the reviewer confirms first, Approve stays shut until then, and the box is sent', async (_name, overrides) => {
    service.approve.mockResolvedValue(DECIDED as never)
    renderPanel(overrides)

    expect(approveButton()).toBeDisabled()
    await userEvent.click(acknowledgement())
    expect(approveButton()).toBeEnabled()
    await userEvent.click(approveButton())

    expect(service.approve).toHaveBeenCalledWith(7, 1, true)
  })

  it('unticking the box closes Approve again', async () => {
    renderPanel({ allergyStatus: 'REVIEW_NEEDED' })

    await userEvent.click(acknowledgement())
    await userEvent.click(acknowledgement())

    expect(approveButton()).toBeDisabled()
  })

  it('"not checked" asks for nothing: it is shown as it is', () => {
    renderPanel({ sectionStatus: 'NOT_CHECKED', allergyStatus: 'NOT_CHECKED', allergyRecordChanged: null })

    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument()
    expect(approveButton()).toBeEnabled()
  })

  it('while the request is out, Approve and Return cannot be pressed again', async () => {
    service.approve.mockReturnValue(new Promise(() => {}))
    renderPanel()

    await userEvent.click(approveButton())

    expect(screen.getByRole('button', { name: 'Approving…' })).toBeDisabled()
    expect(returnButton()).toBeDisabled()
  })

  it('409 (someone else got there first): fixed words, never the server\'s text, and the page is told to refresh', async () => {
    service.approve.mockRejectedValue(
      makeApiError('This version cannot be decided on in its current state',
        { code: 'CAREPLAN_VERSION_STATE_INVALID', status: 409, type: 'block' }))
    renderPanel()

    await userEvent.click(approveButton())

    expect(await screen.findByRole('alert')).toHaveTextContent(CONFLICT_MESSAGE)
    expect(screen.getByRole('alert')).not.toHaveTextContent('cannot be decided on')
  })

  it('any other refusal shows the server\'s message', async () => {
    service.approve.mockRejectedValue(makeApiError('Permission denied', { status: 403, code: 'ACCESS_DENIED' }))
    renderPanel()

    await userEvent.click(approveButton())

    expect(await screen.findByRole('alert')).toHaveTextContent('Permission denied')
  })
})

describe('returning', () => {
  it('opens the dialog, sends the reason, and closes when it worked', async () => {
    service.returnVersion.mockResolvedValue({ state: 'RETURNED' } as never)
    renderPanel()

    await userEvent.click(returnButton())
    const dialog = screen.getByRole('dialog', { name: 'Return this version' })
    await userEvent.type(within(dialog).getByLabelText('Reason (required)'), 'Zqreason: wrong dose')
    await userEvent.click(within(dialog).getByRole('button', { name: 'Return this version' }))

    expect(service.returnVersion).toHaveBeenCalledWith(7, 1, 'Zqreason: wrong dose')
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  })

  it('a refusal the reviewer can act on stays in the dialog, and is gone when the dialog is opened again', async () => {
    service.returnVersion.mockRejectedValue(makeApiError('The reason is too long', { status: 400,
      code: 'RETURN_REASON_TOO_LONG' }))
    renderPanel()
    await userEvent.click(returnButton())
    await userEvent.type(screen.getByLabelText('Reason (required)'), 'a reason')
    await userEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Return this version' }))

    const dialog = screen.getByRole('dialog')
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('The reason is too long')
    // the same text is not shown a second time in the panel behind it
    expect(screen.getAllByRole('alert')).toHaveLength(1)

    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }))
    await userEvent.click(returnButton())
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('409 on a return: the dialog closes and the panel says it in fixed words', async () => {
    service.returnVersion.mockRejectedValue(
      makeApiError('x', { code: 'CAREPLAN_VERSION_NOT_CURRENT', status: 409, type: 'block' }))
    renderPanel()
    await userEvent.click(returnButton())
    await userEvent.type(screen.getByLabelText('Reason (required)'), 'a reason')

    await userEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Return this version' }))

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(screen.getByRole('alert')).toHaveTextContent(CONFLICT_MESSAGE)
  })

  it('Cancel closes the dialog and sends nothing', async () => {
    renderPanel()

    await userEvent.click(returnButton())
    await userEvent.click(screen.getByRole('button', { name: 'Cancel' }))

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(service.returnVersion).not.toHaveBeenCalled()
  })
})

describe('what the panel says and offers', () => {
  it('an approved current version: who and when, the confirmation, and only Return is offered', () => {
    renderPanel({
      review: { ...DECIDED, checksAcknowledged: true }, canApprove: false, canReturn: true,
    })

    expect(screen.getByText(/Approved by acct-2 on/)).toHaveTextContent(
      `Approved by acct-2 on ${formatDateTime('2026-11-02T10:00:00Z')}. They confirmed having seen the check results.`)
    expect(screen.queryByRole('button', { name: 'Approve this version' })).not.toBeInTheDocument()
    expect(returnButton()).toBeEnabled()
  })

  it('one\'s own decision says "you", in the confirmation as well; someone else\'s keeps the account id', () => {
    const { unmount } = renderPanel(
      { review: { ...DECIDED, checksAcknowledged: true }, canApprove: false, canReturn: true }, { viewer: 'acct-2' })
    expect(screen.getByText(/Approved by/)).toHaveTextContent(
      `Approved by you on ${formatDateTime('2026-11-02T10:00:00Z')}. You confirmed having seen the check results.`)
    unmount()

    renderPanel({
      review: { state: 'RETURNED', reviewedBy: 'acct-3', reviewedAt: '2026-11-02T11:00:00Z', returnReason: 'x' },
      canApprove: false, canReturn: false,
    }, { viewer: 'acct-2' })
    expect(screen.getByText(/Returned by/)).toHaveTextContent('Returned by acct-3 on')
  })

  it('an approval that was recorded without the confirmation does not claim one', () => {
    renderPanel({ review: { ...DECIDED, checksAcknowledged: false }, canApprove: false, canReturn: true })

    expect(screen.getByText(/Approved by/)).not.toHaveTextContent('confirmed')
  })

  it('an older approved version can be looked at but not returned', () => {
    renderPanel({ review: DECIDED, canApprove: false, canReturn: false })

    expect(screen.getByText('Only the current version can be returned.')).toBeInTheDocument()
    expect(screen.queryByRole('button')).not.toBeInTheDocument()
  })

  it('a returned version shows who, when and why, says it is final, and offers nothing', () => {
    renderPanel({
      review: { state: 'RETURNED', reviewedBy: 'acct-3', reviewedAt: '2026-11-02T11:00:00Z',
        returnReason: 'Dose\nis wrong' },
      canApprove: false, canReturn: false,
    })

    expect(screen.getByText(/Returned by acct-3 on/)).toBeInTheDocument()
    expect(screen.getByText(/Reason: Dose/)).toHaveTextContent('Reason: Dose is wrong')
    expect(screen.getByText(/stays returned/)).toBeInTheDocument()
    expect(screen.queryByRole('button')).not.toBeInTheDocument()
    expect(screen.queryByText('Only the current version can be approved or returned.')).not.toBeInTheDocument()
  })

  it('a version that is not the current one says that only the current one can be decided on', () => {
    renderPanel({ canApprove: false, canReturn: false })

    expect(screen.getByText('Only the current version can be approved or returned.')).toBeInTheDocument()
    expect(screen.queryByRole('button')).not.toBeInTheDocument()
  })

  it('reminds that an earlier approval is not the current plan, while the current version is undecided', () => {
    renderPanel({}, { earlierApprovedNo: 2 })

    expect(screen.getByRole('note')).toHaveTextContent('The approved version (v2) is not the current plan.')
  })

  it('says nothing about an earlier approval when this version is approved, or cannot be decided on', () => {
    const { unmount } = renderPanel({ review: DECIDED, canApprove: false, canReturn: true }, { earlierApprovedNo: 2 })
    expect(screen.queryByRole('note')).not.toBeInTheDocument()
    unmount()

    renderPanel({ canApprove: false, canReturn: false }, { earlierApprovedNo: 2 })
    expect(screen.queryByRole('note')).not.toBeInTheDocument()
  })

  it('an assistant sees the state but no buttons and no confirmation box, and is told why', () => {
    renderPanel({ allergyStatus: 'REVIEW_NEEDED' }, { pharmacist: false })

    expect(screen.getByText('Only pharmacists can approve or return a version.')).toBeInTheDocument()
    expect(screen.queryByRole('button')).not.toBeInTheDocument()
    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument()
  })

  it('an assistant is not told about pharmacists when there is nothing to decide anyway', () => {
    renderPanel({ canApprove: false, canReturn: false }, { pharmacist: false })

    expect(screen.queryByText('Only pharmacists can approve or return a version.')).not.toBeInTheDocument()
  })

  it('a pharmacist who can only return sees only Return', () => {
    renderPanel({ canApprove: false, canReturn: true })

    expect(returnButton()).toBeEnabled()
    expect(screen.queryByRole('button', { name: 'Approve this version' })).not.toBeInTheDocument()
  })

  it('no text of the panel reads as a clearance', () => {
    const { container } = renderPanel({ allergyStatus: 'REVIEW_NEEDED' }, { earlierApprovedNo: 2 })

    expect(container.textContent).not.toMatch(/\b(safe|pass|passed|clear|cleared|ok|okay|fine|good)\b/i)
  })
})
