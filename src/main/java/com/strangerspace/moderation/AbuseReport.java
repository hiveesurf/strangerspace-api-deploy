package com.strangerspace.moderation;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "abuse_reports")
public class AbuseReport {

    @Id
    private UUID id;

    @Column(nullable = false, length = 64)
    private String reporterSubjectRef;

    @Column(nullable = false, length = 64)
    private String targetSubjectRef;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ReportType reportType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ReportReason reasonCode;

    @Column(length = 64)
    private String roomRef;

    @Column(length = 64)
    private String streamRef;

    @Column(nullable = false)
    private Instant createdAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ReportStatus status;

    @Column(length = 120)
    private String reviewerReference;

    @Column(length = 1000)
    private String reviewerNotes;

    @Column(length = 32)
    private String resolutionCode;

    private Instant resolvedAt;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getReporterSubjectRef() {
        return reporterSubjectRef;
    }

    public void setReporterSubjectRef(String reporterSubjectRef) {
        this.reporterSubjectRef = reporterSubjectRef;
    }

    public String getTargetSubjectRef() {
        return targetSubjectRef;
    }

    public void setTargetSubjectRef(String targetSubjectRef) {
        this.targetSubjectRef = targetSubjectRef;
    }

    public ReportType getReportType() {
        return reportType;
    }

    public void setReportType(ReportType reportType) {
        this.reportType = reportType;
    }

    public ReportReason getReasonCode() {
        return reasonCode;
    }

    public void setReasonCode(ReportReason reasonCode) {
        this.reasonCode = reasonCode;
    }

    public String getRoomRef() {
        return roomRef;
    }

    public void setRoomRef(String roomRef) {
        this.roomRef = roomRef;
    }

    public String getStreamRef() {
        return streamRef;
    }

    public void setStreamRef(String streamRef) {
        this.streamRef = streamRef;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public ReportStatus getStatus() {
        return status;
    }

    public void setStatus(ReportStatus status) {
        this.status = status;
    }

    public String getReviewerReference() {
        return reviewerReference;
    }

    public void setReviewerReference(String reviewerReference) {
        this.reviewerReference = reviewerReference;
    }

    public String getReviewerNotes() {
        return reviewerNotes;
    }

    public void setReviewerNotes(String reviewerNotes) {
        this.reviewerNotes = reviewerNotes;
    }

    public String getResolutionCode() {
        return resolutionCode;
    }

    public void setResolutionCode(String resolutionCode) {
        this.resolutionCode = resolutionCode;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public void setResolvedAt(Instant resolvedAt) {
        this.resolvedAt = resolvedAt;
    }
}
