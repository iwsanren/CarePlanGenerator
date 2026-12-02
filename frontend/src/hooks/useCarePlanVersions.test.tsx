import { beforeEach, describe, expect, it, vi } from 'vitest'
import { act, renderHook, waitFor } from '@testing-library/react'
import { carePlanVersionService } from '@/services/carePlanVersionService'
import { createTestQueryClient, queryWrapper } from '@/test/utils'
import { makeAllergies, makeApiError, makeVersionDetail, makeVersionSummary } from '@/test/fixtures'
import {
  isReviewConflictError,
  useApproveVersion,
  useCarePlanVersion,
  useCarePlanVersions,
  usePatientAllergies,
  useReturnVersion,
} from './useCarePlanVersions'

vi.mock('@/services/carePlanVersionService', () => ({
  carePlanVersionService: {
    getVersions: vi.fn(),
    getVersion: vi.fn(),
    getAllergies: vi.fn(),
    approve: vi.fn(),
    returnVersion: vi.fn(),
  },
}))
const service = vi.mocked(carePlanVersionService)

beforeEach(() => {
  vi.resetAllMocks()
})

describe('isReviewConflictError', () => {
  it('is true for the two answers that mean someone else got there first, and only for them', () => {
    expect(isReviewConflictError(makeApiError('x', { code: 'CAREPLAN_VERSION_NOT_CURRENT' }))).toBe(true)
    expect(isReviewConflictError(makeApiError('x', { code: 'CAREPLAN_VERSION_STATE_INVALID' }))).toBe(true)
    expect(isReviewConflictError(makeApiError('x', { code: 'RETURN_REASON_REQUIRED' }))).toBe(false)
    expect(isReviewConflictError(null)).toBe(false)
  })
})

describe('reading', () => {
  it('useCarePlanVersions loads the list; with enabled false it sends nothing', async () => {
    service.getVersions.mockResolvedValue([makeVersionSummary()])
    const client = createTestQueryClient()

    const idle = renderHook(() => useCarePlanVersions(7, false), { wrapper: queryWrapper(client) })
    expect(idle.result.current.fetchStatus).toBe('idle')
    expect(service.getVersions).not.toHaveBeenCalled()

    const { result } = renderHook(() => useCarePlanVersions(7), { wrapper: queryWrapper(client) })
    await waitFor(() => expect(result.current.data).toHaveLength(1))
    expect(service.getVersions).toHaveBeenCalledWith(7)
  })

  it('does not send a request for an id that is not a number', () => {
    renderHook(() => useCarePlanVersions(NaN), { wrapper: queryWrapper(createTestQueryClient()) })
    renderHook(() => usePatientAllergies(NaN), { wrapper: queryWrapper(createTestQueryClient()) })

    expect(service.getVersions).not.toHaveBeenCalled()
    expect(service.getAllergies).not.toHaveBeenCalled()
  })

  it('useCarePlanVersion waits for a version number, then loads that version', async () => {
    service.getVersion.mockResolvedValue(makeVersionDetail({ versionNo: 3 }))
    const { result, rerender } = renderHook(({ no }: { no?: number }) => useCarePlanVersion(7, no), {
      wrapper: queryWrapper(createTestQueryClient()),
      initialProps: {} as { no?: number },
    })
    expect(service.getVersion).not.toHaveBeenCalled()

    rerender({ no: 3 })

    await waitFor(() => expect(result.current.data?.versionNo).toBe(3))
    expect(service.getVersion).toHaveBeenCalledWith(7, 3)
  })

  it('usePatientAllergies loads the allergies', async () => {
    service.getAllergies.mockResolvedValue(makeAllergies())

    const { result } = renderHook(() => usePatientAllergies(7), { wrapper: queryWrapper(createTestQueryClient()) })

    await waitFor(() => expect(result.current.data?.combined).toBe('Penicillin'))
  })

  it('a refusal (403, 404 ...) is not tried again; a failure of the network is, once', async () => {
    service.getVersions.mockRejectedValue(makeApiError('no', { status: 403 }))
    const refused = renderHook(() => useCarePlanVersions(7), { wrapper: queryWrapper(createTestQueryClient()) })
    await waitFor(() => expect(refused.result.current.isError).toBe(true))
    expect(service.getVersions).toHaveBeenCalledTimes(1)

    service.getVersions.mockReset()
    service.getVersions.mockRejectedValue(makeApiError('down', { status: 500 }))
    const retried = renderHook(() => useCarePlanVersions(7), { wrapper: queryWrapper(createTestQueryClient()) })
    await waitFor(() => expect(retried.result.current.isError).toBe(true), { timeout: 4000 })
    expect(service.getVersions).toHaveBeenCalledTimes(2)
  })
})

describe('deciding', () => {
  /** A client that has the list and one version cached, to see what a decision invalidates. */
  function cachedClient() {
    const client = createTestQueryClient()
    client.setQueryData(['carePlanVersions', 7], [makeVersionSummary()])
    client.setQueryData(['carePlanVersion', 7, 1], makeVersionDetail())
    client.setQueryData(['carePlanVersions', 8], [makeVersionSummary()])
    return client
  }

  it('approve sends the version and the acknowledgement, then refreshes this order\'s list and versions only', async () => {
    service.approve.mockResolvedValue({ state: 'APPROVED', reviewedBy: 'a', reviewedAt: '2026-11-01T10:00:00Z' })
    const client = cachedClient()
    const { result } = renderHook(() => useApproveVersion(7), { wrapper: queryWrapper(client) })

    await act(() => result.current.mutateAsync({ versionNo: 1, checksAcknowledged: true }))

    expect(service.approve).toHaveBeenCalledWith(7, 1, true)
    expect(client.getQueryState(['carePlanVersions', 7])?.isInvalidated).toBe(true)
    expect(client.getQueryState(['carePlanVersion', 7, 1])?.isInvalidated).toBe(true)
    expect(client.getQueryState(['carePlanVersions', 8])?.isInvalidated).toBe(false)
  })

  it('a refused approval (409) refreshes the page data as well', async () => {
    service.approve.mockRejectedValue(makeApiError('x', { code: 'CAREPLAN_VERSION_STATE_INVALID', status: 409 }))
    const client = cachedClient()
    const { result } = renderHook(() => useApproveVersion(7), { wrapper: queryWrapper(client) })

    await act(async () => {
      await result.current.mutateAsync({ versionNo: 1, checksAcknowledged: false }).catch(() => undefined)
    })

    await waitFor(() => expect(isReviewConflictError(result.current.error)).toBe(true))
    expect(client.getQueryState(['carePlanVersions', 7])?.isInvalidated).toBe(true)
    expect(client.getQueryState(['carePlanVersion', 7, 1])?.isInvalidated).toBe(true)
  })

  it('return sends the reason, and refreshes the page data', async () => {
    service.returnVersion.mockResolvedValue({ state: 'RETURNED', reviewedBy: 'a', reviewedAt: '2026-11-01T10:00:00Z' })
    const client = cachedClient()
    const { result } = renderHook(() => useReturnVersion(7), { wrapper: queryWrapper(client) })

    await act(() => result.current.mutateAsync({ versionNo: 1, reason: 'Dose is wrong' }))

    expect(service.returnVersion).toHaveBeenCalledWith(7, 1, 'Dose is wrong')
    expect(client.getQueryState(['carePlanVersions', 7])?.isInvalidated).toBe(true)
    expect(client.getQueryState(['carePlanVersion', 7, 1])?.isInvalidated).toBe(true)
  })

  it('a refused return (the reason is too long) refreshes it as well, and keeps the refusal', async () => {
    service.returnVersion.mockRejectedValue(makeApiError('too long', { code: 'RETURN_REASON_TOO_LONG', status: 400 }))
    const client = cachedClient()
    const { result } = renderHook(() => useReturnVersion(7), { wrapper: queryWrapper(client) })

    await act(async () => {
      await result.current.mutateAsync({ versionNo: 1, reason: 'x' }).catch(() => undefined)
    })

    await waitFor(() => expect(result.current.error?.message).toBe('too long'))
    expect(client.getQueryState(['carePlanVersions', 7])?.isInvalidated).toBe(true)
  })
})
