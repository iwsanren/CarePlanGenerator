package com.page24.backend.rules;

import java.util.List;

/**
 * The result of the allergy check.
 *
 * @param status             the status, worked out from all findings, also those cut off from the list
 * @param reason             why nothing was checked; only with {@link RuleStatus#NOT_CHECKED}
 * @param checkedRecord      the allergy text the check was run against (empty when there was none)
 * @param unreadableEntries  how many entries of the record could not be read
 * @param totalFindings      how many findings there were
 * @param truncated          true when the list holds fewer findings than there were
 * @param findings           the findings kept, those that need review first
 */
public record AllergyOutcome(RuleStatus status, NotCheckedReason reason, String checkedRecord,
                             int unreadableEntries, int totalFindings, boolean truncated,
                             List<AllergyFinding> findings) {

    /** Without the allergy text and the findings: patient data must not reach a log through this object. */
    @Override
    public String toString() {
        return "AllergyOutcome[status=" + status + ", reason=" + reason + ", totalFindings=" + totalFindings + "]";
    }

    static AllergyOutcome notChecked(NotCheckedReason reason, String checkedRecord, int unreadableEntries) {
        return new AllergyOutcome(RuleStatus.NOT_CHECKED, reason, checkedRecord, unreadableEntries, 0, false,
                List.of());
    }
}
