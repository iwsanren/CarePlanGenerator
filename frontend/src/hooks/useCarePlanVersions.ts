import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { carePlanVersionService } from '@/services/carePlanVersionService'
import type { ApiError } from '@/types'

/** The two answers that mean "someone else got there first": the page refreshes and says so in fixed words. */
export function isReviewConflictError(error: unknown): boolean {
    const code = (error as ApiError | null)?.code
    return code === 'CAREPLAN_VERSION_NOT_CURRENT' || code === 'CAREPLAN_VERSION_STATE_INVALID'
}

const noRetryWhenRefused = (failureCount: number, error: Error) =>
    ![400, 401, 403, 404].includes((error as ApiError).status || 0) && failureCount < 1

/** The version list of an order, newest first. `enabled` false sends nothing. */
export function useCarePlanVersions(orderId: number, enabled = true) {
    return useQuery({
        queryKey: ['carePlanVersions', orderId],
        queryFn: () => carePlanVersionService.getVersions(orderId),
        enabled: enabled && Number.isFinite(orderId),
        retry: noRetryWhenRefused,
    })
}

/** One version with content, check result and decision. Nothing is sent while `versionNo` is undefined. */
export function useCarePlanVersion(orderId: number, versionNo: number | undefined) {
    return useQuery({
        queryKey: ['carePlanVersion', orderId, versionNo],
        queryFn: () => carePlanVersionService.getVersion(orderId, versionNo as number),
        enabled: Number.isFinite(orderId) && versionNo !== undefined,
        retry: noRetryWhenRefused,
    })
}

/** The patient's allergies as the checks read them (record plus what orders reported). */
export function usePatientAllergies(orderId: number) {
    return useQuery({
        queryKey: ['carePlanAllergies', orderId],
        queryFn: () => carePlanVersionService.getAllergies(orderId),
        enabled: Number.isFinite(orderId),
        retry: noRetryWhenRefused,
    })
}

/**
 * After a decision, whether it worked or was refused (a 409 because another pharmacist or a new version got there
 * first), the list and the versions are read again: what the page shows is then what the server says.
 */
function useRefreshAfterDecision(orderId: number) {
    const queryClient = useQueryClient()
    return () => {
        void queryClient.invalidateQueries({ queryKey: ['carePlanVersions', orderId] })
        void queryClient.invalidateQueries({ queryKey: ['carePlanVersion', orderId] })
    }
}

/** POST approve. */
export function useApproveVersion(orderId: number) {
    const refresh = useRefreshAfterDecision(orderId)
    return useMutation({
        mutationFn: ({ versionNo, checksAcknowledged }: { versionNo: number; checksAcknowledged: boolean }) =>
            carePlanVersionService.approve(orderId, versionNo, checksAcknowledged),
        onSettled: refresh,
    })
}

/** POST return. */
export function useReturnVersion(orderId: number) {
    const refresh = useRefreshAfterDecision(orderId)
    return useMutation({
        mutationFn: ({ versionNo, reason }: { versionNo: number; reason: string }) =>
            carePlanVersionService.returnVersion(orderId, versionNo, reason),
        onSettled: refresh,
    })
}
