package com.strangerspace.ads;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AdInquiryRepository extends JpaRepository<AdInquiry, UUID> {

    List<AdInquiry> findTop200ByOrderByCreatedAtDesc();

    List<AdInquiry> findTop200ByStatusOrderByCreatedAtDesc(AdInquiry.Status status);

    long countByStatus(AdInquiry.Status status);
}
