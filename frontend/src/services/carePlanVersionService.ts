import api from '@/services/api'
import type { CarePlanVersionDetail, CarePlanVersionSummary, PatientAllergies, ReviewInfo } from '@/types'

/** The version endpoints of an order's care plan: reading, approving and returning. HTTP only, no React. */
export const carePlanVersionService = {
    /** GET /orders/{id}/careplan/versions: newest first, without content. */
    async getVersions(orderId: number): Promise<CarePlanVersionSummary[]> {
        const response = await api.get<CarePlanVersionSummary[]>(`/orders/${orderId}/careplan/versions`)
        return response.data
    },

    /** GET /orders/{id}/careplan/versions/{n}: the content, the rule check result and the decision. */
    async getVersion(orderId: number, versionNo: number): Promise<CarePlanVersionDetail> {
        const response = await api.get<CarePlanVersionDetail>(`/orders/${orderId}/careplan/versions/${versionNo}`)
        return response.data
    },

    /** GET /orders/{id}/careplan/allergies: the patient record, what orders reported, and the two together. */
    async getAllergies(orderId: number): Promise<PatientAllergies> {
        const response = await api.get<PatientAllergies>(`/orders/${orderId}/careplan/allergies`)
        return response.data
    },

    /** POST .../approve. `checksAcknowledged` is only recorded by the server; it never makes the approval fail. */
    async approve(orderId: number, versionNo: number, checksAcknowledged: boolean): Promise<ReviewInfo> {
        const response = await api.post<ReviewInfo>(
            `/orders/${orderId}/careplan/versions/${versionNo}/approve`, { checksAcknowledged })
        return response.data
    },

    /** POST .../return: the reason is required and can contain patient data; it is sent in the body only. */
    async returnVersion(orderId: number, versionNo: number, reason: string): Promise<ReviewInfo> {
        const response = await api.post<ReviewInfo>(
            `/orders/${orderId}/careplan/versions/${versionNo}/return`, { reason })
        return response.data
    },
}
