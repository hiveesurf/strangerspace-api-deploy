package com.strangerspace.ads;

import com.strangerspace.admin.AuditEvent;
import com.strangerspace.admin.AuditEventRepository;
import com.strangerspace.common.ApiException;
import com.strangerspace.common.CorrelationFilter;
import com.strangerspace.common.TextSanitizer;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdInquiryService {

    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,24}$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ()\\-]{7,24}$");

    private final AdInquiryRepository inquiries;
    private final AdAssetStore assets;
    private final AuditEventRepository audit;
    private final Clock clock;

    public AdInquiryService(AdInquiryRepository inquiries, AdAssetStore assets, AuditEventRepository audit, Clock clock) {
        this.inquiries = inquiries;
        this.assets = assets;
        this.audit = audit;
        this.clock = clock;
    }

    public record InquiryInput(String contactName, String companyName, String description, String phone, String email) {
    }

    /** Validates every field before the logo is written, so a rejected form leaves no file behind. */
    @Transactional
    public AdInquiry submit(InquiryInput input, InputStream logo, long logoSize) throws IOException {
        String contactName = required(input.contactName(), "Your name", 2, 80);
        String companyName = required(input.companyName(), "Company name", 2, 120);
        String description = TextSanitizer.plainMessage(input.description() == null ? "" : input.description(), 2000).trim();
        if (description.length() < 20) {
            throw invalid("Describe what you want to advertise in at least 20 characters.");
        }
        String phone = input.phone() == null ? "" : input.phone().trim();
        long digits = phone.chars().filter(Character::isDigit).count();
        if (!PHONE.matcher(phone).matches() || digits < 7 || digits > 15) {
            throw invalid("Enter a phone number with 7 to 15 digits, for example +91 98765 43210.");
        }
        String email = input.email() == null ? "" : input.email().trim().toLowerCase(Locale.ROOT);
        if (email.length() > 254 || !EMAIL.matcher(email).matches()) {
            throw invalid("Enter a valid email address.");
        }
        if (logo == null || logoSize <= 0) {
            throw invalid("Add your company logo.");
        }
        AdAssetStore.StoredImage stored = assets.store(logo);
        Instant now = clock.instant();
        AdInquiry inquiry = new AdInquiry();
        inquiry.setId(UUID.randomUUID());
        inquiry.setContactName(contactName);
        inquiry.setCompanyName(companyName);
        inquiry.setDescription(description);
        inquiry.setPhone(phone);
        inquiry.setEmail(email);
        inquiry.setLogoKey(stored.key());
        inquiry.setStatus(AdInquiry.Status.NEW);
        inquiry.setCreatedAt(now);
        inquiry.setUpdatedAt(now);
        return inquiries.save(inquiry);
    }

    public List<AdInquiry> list(String status) {
        if (status == null || status.isBlank() || status.equalsIgnoreCase("ALL")) {
            return inquiries.findTop200ByOrderByCreatedAtDesc();
        }
        return inquiries.findTop200ByStatusOrderByCreatedAtDesc(parseStatus(status));
    }

    public long countNew() {
        return inquiries.countByStatus(AdInquiry.Status.NEW);
    }

    public AdInquiry get(UUID id) {
        return inquiries.findById(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "That request does not exist."));
    }

    @Transactional
    public AdInquiry setStatus(UUID id, String status, String actor) {
        AdInquiry inquiry = get(id);
        AdInquiry.Status next = parseStatus(status);
        inquiry.setStatus(next);
        inquiry.setUpdatedAt(clock.instant());
        record(actor, "inquiry." + next.name().toLowerCase(Locale.ROOT), inquiry);
        return inquiries.save(inquiry);
    }

    @Transactional
    public void delete(UUID id, String actor) {
        AdInquiry inquiry = get(id);
        inquiries.delete(inquiry);
        assets.delete(inquiry.getLogoKey());
        record(actor, "inquiry.deleted", inquiry);
    }

    private static AdInquiry.Status parseStatus(String raw) {
        try {
            return AdInquiry.Status.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException exception) {
            throw invalid("Unknown status: " + raw);
        }
    }

    private static String required(String raw, String field, int min, int max) {
        String value = TextSanitizer.title(raw == null ? "" : raw, max);
        if (value.length() < min) {
            throw invalid(field + " is required.");
        }
        return value;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    private void record(String actor, String action, AdInquiry inquiry) {
        AuditEvent event = new AuditEvent();
        event.setId(UUID.randomUUID());
        event.setActorReference(actor);
        event.setAction(action);
        event.setTargetReference("inquiry:" + inquiry.getId());
        event.setOccurredAt(clock.instant());
        event.setCorrelationId(CorrelationFilter.current());
        event.setMetadata(inquiry.getCompanyName());
        audit.save(event);
    }
}
