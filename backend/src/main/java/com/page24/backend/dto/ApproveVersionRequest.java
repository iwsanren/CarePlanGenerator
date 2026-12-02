package com.page24.backend.dto;

/**
 * Body of an approval, which may be left out.
 *
 * @param checksAcknowledged true when the reviewer confirmed to have seen the check results. Only recorded: it never
 *                           makes the approval fail.
 */
public record ApproveVersionRequest(Boolean checksAcknowledged) {
}
