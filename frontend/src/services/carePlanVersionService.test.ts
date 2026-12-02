import { beforeEach, describe, expect, it, vi, type Mock } from 'vitest'
import api from '@/services/api'
import { carePlanVersionService } from './carePlanVersionService'
import { makeAllergies, makeVersionDetail, makeVersionSummary } from '@/test/fixtures'

// The service only calls the endpoint and returns the body, so the axios instance is the boundary.
vi.mock('@/services/api', () => ({ default: { get: vi.fn(), post: vi.fn() } }))
const http = api as unknown as { get: Mock; post: Mock }

beforeEach(() => {
  vi.resetAllMocks()
})

describe('carePlanVersionService', () => {
  it('getVersions: GET the list, newest first, as it comes', async () => {
    const list = [makeVersionSummary({ versionNo: 2 }), makeVersionSummary({ versionNo: 1 })]
    http.get.mockResolvedValue({ data: list })

    expect(await carePlanVersionService.getVersions(7)).toBe(list)
    expect(http.get).toHaveBeenCalledWith('/orders/7/careplan/versions')
  })

  it('getVersion: GET one version', async () => {
    const detail = makeVersionDetail({ versionNo: 2 })
    http.get.mockResolvedValue({ data: detail })

    expect(await carePlanVersionService.getVersion(7, 2)).toBe(detail)
    expect(http.get).toHaveBeenCalledWith('/orders/7/careplan/versions/2')
  })

  it('getAllergies: GET the allergies of the care plan', async () => {
    const allergies = makeAllergies({ reportedByOrders: ['Sulfa'] })
    http.get.mockResolvedValue({ data: allergies })

    expect(await carePlanVersionService.getAllergies(7)).toBe(allergies)
    expect(http.get).toHaveBeenCalledWith('/orders/7/careplan/allergies')
  })

  it('approve: POST with the acknowledgement in the body, and nothing in the URL', async () => {
    const answer = { state: 'APPROVED', reviewedBy: 'a', reviewedAt: '2026-11-01T10:00:00Z' }
    http.post.mockResolvedValue({ data: answer })

    expect(await carePlanVersionService.approve(7, 3, true)).toBe(answer)
    expect(http.post).toHaveBeenCalledWith('/orders/7/careplan/versions/3/approve', { checksAcknowledged: true })
  })

  it('returnVersion: POST with the reason in the body only; the URL never carries it', async () => {
    const answer = { state: 'RETURNED', reviewedBy: 'a', reviewedAt: '2026-11-01T10:00:00Z' }
    http.post.mockResolvedValue({ data: answer })

    expect(await carePlanVersionService.returnVersion(7, 3, 'Zqreason about Jane')).toBe(answer)

    expect(http.post).toHaveBeenCalledWith('/orders/7/careplan/versions/3/return', { reason: 'Zqreason about Jane' })
    expect(http.post.mock.calls[0][0]).not.toContain('Zqreason')
  })

  it('a refusal reaches the caller as the error the api layer made', async () => {
    http.post.mockRejectedValue(Object.assign(new Error('409'), { code: 'CAREPLAN_VERSION_NOT_CURRENT' }))

    await expect(carePlanVersionService.approve(7, 1, false)).rejects.toMatchObject({
      code: 'CAREPLAN_VERSION_NOT_CURRENT',
    })
  })
})
