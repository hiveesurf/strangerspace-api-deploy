package com.strangerspace.ads;

import com.strangerspace.admin.OperatorAuthentication;
import com.strangerspace.common.ApiException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Advertiser contact requests. They hold personal contact details, so only administrators can see them. */
@RestController
@RequestMapping("/api/v1/admin/ad-inquiries")
public class AdminAdInquiryController {

    private final AdInquiryService inquiries;
    private final AdAssetStore assets;

    public AdminAdInquiryController(AdInquiryService inquiries, AdAssetStore assets) {
        this.inquiries = inquiries;
        this.assets = assets;
    }

    @GetMapping
    public List<InquiryView> list(@RequestParam(required = false) String status) {
        requireAdmin();
        return inquiries.list(status).stream().map(InquiryView::from).toList();
    }

    @GetMapping("/summary")
    public Map<String, Long> summary() {
        requireAdmin();
        return Map.of("new", inquiries.countNew());
    }

    @GetMapping("/{id}/logo")
    public ResponseEntity<byte[]> logo(@PathVariable UUID id) {
        requireAdmin();
        AdInquiry inquiry = inquiries.get(id);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(AdAssetStore.contentTypeOf(inquiry.getLogoKey())))
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .body(assets.read(inquiry.getLogoKey()));
    }

    @PatchMapping("/{id}")
    public InquiryView update(@PathVariable UUID id, @RequestBody StatusRequest body) {
        String actor = requireAdmin();
        if (body == null || body.status() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Send a status.");
        }
        return InquiryView.from(inquiries.setStatus(id, body.status(), actor));
    }

    @DeleteMapping("/{id}")
    public void delete(@PathVariable UUID id) {
        inquiries.delete(id, requireAdmin());
    }

    private String requireAdmin() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof OperatorAuthentication operator)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Operator authentication is required.");
        }
        if (!"ADMIN".equals(operator.role())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only administrators can see advertiser requests.");
        }
        return operator.getName();
    }

    public record StatusRequest(String status) {
    }

    public record InquiryView(UUID id, String contactName, String companyName, String description, String phone, String email,
                              String status, String logoUrl, Instant createdAt, Instant updatedAt) {
        static InquiryView from(AdInquiry inquiry) {
            return new InquiryView(inquiry.getId(), inquiry.getContactName(), inquiry.getCompanyName(), inquiry.getDescription(),
                    inquiry.getPhone(), inquiry.getEmail(), inquiry.getStatus().name(),
                    "/api/v1/admin/ad-inquiries/" + inquiry.getId() + "/logo", inquiry.getCreatedAt(), inquiry.getUpdatedAt());
        }
    }
}
