package com.example.busbooking.data.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "booking_idempotency_keys")
public class BookingIdempotencyKeyEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(name = "booking_id", nullable = false)
    private Long bookingId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    protected BookingIdempotencyKeyEntity() {
    }

    public BookingIdempotencyKeyEntity(Long userId, String idempotencyKey, String requestHash,
                                       Long bookingId, Instant createdAt, Instant expiresAt) {
        this.userId = userId;
        this.idempotencyKey = idempotencyKey;
        this.requestHash = requestHash;
        this.bookingId = bookingId;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public void replace(String requestHash, Long bookingId, Instant createdAt, Instant expiresAt) {
        this.requestHash = requestHash;
        this.bookingId = bookingId;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getRequestHash() { return requestHash; }
    public Long getBookingId() { return bookingId; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
}
