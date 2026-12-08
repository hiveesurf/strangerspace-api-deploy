package com.strangerspace.ads;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AdCampaignRepository extends JpaRepository<AdCampaign, UUID> {

    List<AdCampaign> findByPlacementAndStatus(AdCampaign.Placement placement, AdCampaign.Status status);

    List<AdCampaign> findAllByOrderByCreatedAtDesc();
}
