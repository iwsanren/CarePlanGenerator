import { describe, expect, it, vi } from 'vitest'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { formatDateTime } from '@/utils/utils'
import { makeAllergies, makeVersionSummary } from '@/test/fixtures'
import { MAX_COMPARED_LINES } from '@/utils/lineDiff'
import { AllergyStrip } from './AllergyStrip'
import { Chip } from './Chip'
import { VersionDiff } from './VersionDiff'
import { VersionList } from './VersionList'

describe('Chip', () => {
  it('is a label with the colours it is given', () => {
    render(<Chip tone="bg-red-100">Returned</Chip>)

    expect(screen.getByText('Returned')).toHaveClass('bg-red-100', 'rounded-full')
  })
})

describe('VersionList', () => {
  const versions = [
    makeVersionSummary({ versionNo: 3, createdAt: '2026-11-03T09:42:00Z' }),
    makeVersionSummary({
      versionNo: 2, source: 'UPLOADED', createdBy: 'acct-1',
      review: { state: 'APPROVED', reviewedBy: 'acct-2', reviewedAt: '2026-11-02T10:00:00Z' },
    }),
    makeVersionSummary({ versionNo: 1 }),
  ]

  it('lists each version: number, time, where from, where it stands; the newest is the current one', () => {
    render(<VersionList versions={versions} selectedNo={3} onSelect={vi.fn()} />)

    const items = within(screen.getByRole('list', { name: 'Versions' })).getAllByRole('listitem')
    expect(items).toHaveLength(3)
    expect(items[0]).toHaveTextContent('v3 (current)')
    expect(items[0]).toHaveTextContent(formatDateTime('2026-11-03T09:42:00Z'))
    expect(items[0]).toHaveTextContent('Regenerated')
    expect(items[0]).toHaveTextContent('Pending approval')
    expect(items[1]).toHaveTextContent('Uploaded by acct-1')
    expect(items[1]).toHaveTextContent('Approved')
    expect(items[1]).not.toHaveTextContent('(current)')
    expect(items[2]).toHaveTextContent('First generation')
    expect(items[2]).toHaveTextContent('Superseded')
  })

  it('marks the selected version, and selecting another one says which', async () => {
    const onSelect = vi.fn()
    render(<VersionList versions={versions} selectedNo={2} onSelect={onSelect} />)

    const buttons = screen.getAllByRole('button')
    expect(buttons[1]).toHaveAttribute('aria-current', 'true')
    expect(buttons[0]).not.toHaveAttribute('aria-current')

    await userEvent.click(buttons[2])
    expect(onSelect).toHaveBeenCalledWith(1)
  })
})

describe('VersionDiff', () => {
  it('shows all lines in reading order, the added and the removed ones marked', () => {
    render(<VersionDiff olderNo={2} olderContent={'Goals\nold goal\nMonitoring'} newerNo={3}
      newerContent={'Goals\nnew goal\nMonitoring'} />)

    expect(screen.getByText('v3 compared with v2: + only in v3, − only in v2')).toBeInTheDocument()
    const rows = screen.getAllByRole('listitem')
    expect(rows.map((row) => row.getAttribute('data-kind'))).toEqual(['same', 'removed', 'added', 'same'])
    expect(rows[1]).toHaveTextContent('removed: old goal')
    expect(rows[1]).toHaveClass('line-through')
    expect(rows[2]).toHaveTextContent('added: new goal')
    expect(rows[0]).toHaveTextContent('Goals')
    expect(rows[0]).not.toHaveTextContent('added')
  })

  it('too long to compare: says so and shows no lines', () => {
    const many = Array.from({ length: MAX_COMPARED_LINES + 1 }, (_, i) => `line ${i}`).join('\n')

    render(<VersionDiff olderNo={1} olderContent={many} newerNo={2} newerContent="short" />)

    expect(screen.getByRole('status')).toHaveTextContent(/too different and too long to compare/)
    expect(screen.queryAllByRole('listitem')).toHaveLength(0)
  })
})

describe('AllergyStrip', () => {
  const strip = () => screen.getByLabelText('Allergies on file')

  it('shows the record and what orders reported, together', () => {
    render(<AllergyStrip allergies={makeAllergies({ combined: 'Sulfa; Penicillin', reportedByOrders: ['Penicillin'] })}
      isLoading={false} isError={false} />)

    expect(strip()).toHaveTextContent('Allergies on file: Sulfa; Penicillin')
    expect(strip()).toHaveTextContent('(1 reported by orders, not in the patient record)')
  })

  it('says "None recorded" when there is nothing, and does not mention reports', () => {
    render(<AllergyStrip allergies={makeAllergies({ combined: null, patientRecord: null })} isLoading={false}
      isError={false} />)

    expect(strip()).toHaveTextContent('Allergies on file: None recorded')
    expect(strip()).not.toHaveTextContent('reported by orders')
  })

  it('while loading, and when it cannot be loaded, says so instead of "None recorded"', () => {
    const { rerender } = render(<AllergyStrip isLoading isError={false} />)
    expect(strip()).toHaveTextContent('Loading…')

    rerender(<AllergyStrip isLoading={false} isError />)
    expect(strip()).toHaveTextContent('Could not load the allergy record.')
    expect(strip()).not.toHaveTextContent('None recorded')
  })

  it('a loaded answer that is missing shows the loading text, never a made-up record', () => {
    render(<AllergyStrip isLoading={false} isError={false} />)

    expect(strip()).toHaveTextContent('Loading…')
  })
})
