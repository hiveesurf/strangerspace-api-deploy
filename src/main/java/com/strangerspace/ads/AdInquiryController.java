package com.strangerspace.ads;

import com.strangerspace.moderation.NetworkSignal;
import com.strangerspace.moderation.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Public "advertise with us" form. */
@RestController
@RequestMapping("/api/v1/ad-inquiries")
public class AdInquiryController {

    private static final int PER_NETWORK_PER_HOUR = 10;

    private final AdInquiryService inquiries;
    private final NetworkSignal network;
    private final RateLimiter rateLimiter;

    public AdInquiryController(AdInquiryService inquiries, NetworkSignal network, RateLimiter rateLimiter) {
        this.inquiries = inquiries;
        this.network = network;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, String> submit(@RequestParam(defaultValue = "") String contactName,
                                      @RequestParam(defaultValue = "") String companyName,
                                      @RequestParam(defaultValue = "") String description,
                                      @RequestParam(defaultValue = "") String phone,
                                      @RequestParam(defaultValue = "") String email,
                                      @RequestParam(defaultValue = "") String website,
                                      @RequestPart(value = "logo", required = false) MultipartFile logo,
                                      HttpServletRequest request) throws IOException {
        rateLimiter.hit("net:" + network.hash(request), "ad-inquiry", PER_NETWORK_PER_HOUR, Duration.ofHours(1));
        // Hidden honeypot field: people never fill it, form-spamming bots usually do.
        if (!website.isBlank()) {
            return Map.of("status", "received");
        }
        AdInquiryService.InquiryInput input = new AdInquiryService.InquiryInput(contactName, companyName, description, phone, email);
        try (InputStream body = logo == null ? null : logo.getInputStream()) {
            inquiries.submit(input, body, logo == null ? 0 : logo.getSize());
        }
        return Map.of("status", "received");
    }
}
