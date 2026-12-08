package com.strangerspace.moderation;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ModerationActionRepository extends JpaRepository<ModerationAction, UUID> {

    @Query("""
            select action from ModerationAction action
            where action.subjectRef = :subject
              and action.status = com.strangerspace.moderation.ActionStatus.ACTIVE
              and (action.expiresAt is null or action.expiresAt > :now)
            """)
    List<ModerationAction> findActive(String subject, Instant now);

    @Query("""
            select action from ModerationAction action
            where action.status = com.strangerspace.moderation.ActionStatus.ACTIVE
              and (action.expiresAt is null or action.expiresAt > :now)
            order by action.issuedAt desc
            """)
    Page<ModerationAction> findAllActive(Instant now, Pageable pageable);

    @Query("""
            select distinct action.subjectRef from ModerationAction action
            where action.subjectRef in :subjects
              and action.status = com.strangerspace.moderation.ActionStatus.ACTIVE
              and action.actionType <> com.strangerspace.moderation.ActionType.WARNING
              and (action.expiresAt is null or action.expiresAt > :now)
            """)
    List<String> restrictedAmong(Collection<String> subjects, Instant now);

    List<ModerationAction> findTop25BySubjectRefOrderByIssuedAtDesc(String subjectRef);

    Page<ModerationAction> findByStatusOrderByIssuedAtDesc(ActionStatus status, Pageable pageable);
}
