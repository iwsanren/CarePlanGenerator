import type { PatientAllergies } from '@/types'

interface AllergyStripProps {
    allergies?: PatientAllergies
    isLoading: boolean
    isError: boolean
}

/**
 * The patient's allergies as the checks read them: the record together with what orders reported that was never
 * written to it. Always visible on the version page, so that the allergy conflicts can be judged against it.
 */
export function AllergyStrip({ allergies, isLoading, isError }: AllergyStripProps) {
    let text: string
    if (isError) text = 'Could not load the allergy record.'
    else if (isLoading || !allergies) text = 'Loading…'
    else text = allergies.combined ?? 'None recorded'

    const reported = allergies?.reportedByOrders.length ?? 0
    return (
        <p className="rounded-lg border border-gray-200 bg-white px-4 py-2 text-sm" aria-label="Allergies on file">
            <span className="font-medium text-gray-700">Allergies on file: </span>
            <span className="text-gray-900">{text}</span>
            {!isError && reported > 0 && (
                <span className="text-gray-500">
                    {' '}({reported} reported by orders, not in the patient record)
                </span>
            )}
        </p>
    )
}
