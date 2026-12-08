package com.strangerspace.moderation;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

public interface AbuseReportRepository extends JpaRepository<AbuseReport, UUID>, JpaSpecificationExecutor<AbuseReport> {

    /** Rows of [targetSubjectRef, reports, distinct reporters] for the given targets since a point in time. */
    @Query("""
            select report.targetSubjectRef, count(report), count(distinct report.reporterSubjectRef)
            from AbuseReport report
            where report.targetSubjectRef in :targets and report.createdAt > :since
            group by report.targetSubjectRef
            """)
    List<Object[]> targetStats(Collection<String> targets, Instant since);

    /** Rows of [streamRef, open reports]. */
    @Query("""
            select report.streamRef, count(report)
            from AbuseReport report
            where report.streamRef in :streams and report.status = com.strangerspace.moderation.ReportStatus.OPEN
            group by report.streamRef
            """)
    List<Object[]> openByStream(Collection<String> streams);

    List<AbuseReport> findTop25ByTargetSubjectRefOrderByCreatedAtDesc(String targetSubjectRef);

    long countByTargetSubjectRef(String targetSubjectRef);

    long countByCreatedAtAfter(Instant since);
}
