package com.strangerspace.config;

import com.strangerspace.catalog.Catalog;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/config")
public class PublicConfigController {

    private final AppProperties properties;

    public PublicConfigController(AppProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/public")
    public Map<String, Object> publicConfig() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("productName", "LateTalk");
        body.put("adsEnabled", properties.getFeatures().isAdsEnabled());
        body.put("mediaConfigured", properties.getMedia().configured());
        body.put("broadcastEnabled", properties.getStreaming().isBroadcastEnabled());
        body.put("ageAssuranceMode", properties.getStreaming().getAgeAssuranceMode());
        body.put("maxViewers", properties.getStreaming().getMaxViewers());
        body.put("streamCapacities", java.util.List.of(1, 3, 10));
        body.put("voiceCapacities", java.util.List.of(2, 4, 8));
        body.put("languages", Catalog.LANGUAGES);
        body.put("interests", Catalog.INTERESTS);
        body.put("categories", Catalog.CATEGORIES);
        body.put("reportReasons", Catalog.REASONS);
        body.put("reactions", Catalog.REACTIONS);
        boolean botProtection = properties.getFeatures().isBotProtectionEnabled();
        body.put("botSiteKey", botProtection ? properties.getBot().getTurnstileSiteKey() : "");
        String googleClientId = properties.getAuth().getGoogleClientId();
        boolean googleSignIn = googleClientId != null && !googleClientId.isBlank();
        body.put("googleClientId", googleSignIn ? googleClientId.trim() : "");
        body.put("googleSignInEnabled", googleSignIn);
        body.put("authTestLoginEnabled", properties.getAuth().isTestLoginEnabled());
        return body;
    }
}
