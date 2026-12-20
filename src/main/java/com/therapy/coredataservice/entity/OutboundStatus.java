package com.therapy.coredataservice.entity;

/** Delivery status of an outbound (Outbox) event. */
public enum OutboundStatus {
    PENDING,
    SENT,
    FAILED
}
