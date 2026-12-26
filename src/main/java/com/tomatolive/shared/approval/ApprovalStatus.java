package com.tomatolive.shared.approval;

/** Onboarding state of a restaurant or rider (REQ-023). Only APPROVED ones take part in ordering and dispatch. */
public enum ApprovalStatus {
    PENDING,
    APPROVED,
    REJECTED
}
