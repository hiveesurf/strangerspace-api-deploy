package com.strangerspace.ads;

import com.strangerspace.common.ApiException;
import com.strangerspace.config.AppProperties;
import com.strangerspace.moderation.NetworkSignal;
import com.strangerspace.moderation.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Public, unauthenticated ad endpoints used by the landing page. */
@RestController
@RequestMapping("/api/v1/ads")
public class AdServingController {

    public static final String DEVICE_HEADER = "X-Ad-Viewer";
    public static final String SESSION_HEADER = "X-Ad-Session";

    private final AdService ads;
    private final AdAssetStore assets;
    private final GeoIpService geo;
    private final NetworkSignal network;
    private final RateLimiter rateLimiter;
    private final AdsProperties adsProperties;
    private final AppProperties properties;

    public AdServingController(AdService ads, AdAssetStore assets, GeoIpService geo, NetworkSignal network, RateLimiter rateLimiter,
                               AdsProperties adsProperties, AppProperties properties) {
        this.ads = ads;
        this.assets = assets;
        this.geo = geo;
        this.network = network;
        this.rateLimiter = rateLimiter;
        this.adsProperties = adsProperties;
        this.properties = properties;
    }

    @GetMapping
    public ResponseEntity<List<AdService.ServedAd>> list(@RequestParam(defaultValue = "landing") String placement,
                                                         @RequestHeader(value = DEVICE_HEADER, required = false) String device,
                                                         @RequestHeader(value = SESSION_HEADER, required = false) String session,
                                                         HttpServletRequest request) {
        if (!properties.getFeatures().isAdsEnabled() || !"landing".equalsIgnoreCase(placement)) {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(List.of());
        }
        String net = limit(request, "ad-serve", adsProperties.getServePerMinute());
        List<AdService.ServedAd> served = ads.serve(geo.locate(request.getRemoteAddr()), ads.viewer(device, session, net));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(served);
    }

    @GetMapping("/assets/{key}")
    public ResponseEntity<byte[]> asset(@PathVariable String key) {
        byte[] bytes = assets.read(key);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(AdAssetStore.contentTypeOf(key)))
                .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePublic().immutable())
                .header("X-Content-Type-Options", "nosniff")
                .body(bytes);
    }

    @PostMapping("/{id}/impression")
    public Map<String, Boolean> impression(@PathVariable UUID id,
                                           @RequestHeader(value = DEVICE_HEADER, required = false) String device,
                                           @RequestHeader(value = SESSION_HEADER, required = false) String session,
                                           HttpServletRequest request) {
        String net = limit(request, "ad-event", adsProperties.getEventsPerMinute());
        return Map.of("counted", ads.impression(id, geo.locate(request.getRemoteAddr()), ads.viewer(device, session, net)));
    }

    @PostMapping("/{id}/click")
    public Map<String, Boolean> click(@PathVariable UUID id, HttpServletRequest request) {
        limit(request, "ad-event", adsProperties.getEventsPerMinute());
        return Map.of("counted", ads.click(id, geo.locate(request.getRemoteAddr())));
    }

    @PostMapping("/heartbeat")
    public ResponseEntity<Void> heartbeat(@RequestBody HeartbeatRequest body,
                                          @RequestHeader(value = DEVICE_HEADER, required = false) String device,
                                          @RequestHeader(value = SESSION_HEADER, required = false) String session,
                                          HttpServletRequest request) {
        String net = limit(request, "ad-event", adsProperties.getEventsPerMinute());
        if (body == null || body.ids() == null || body.ids().size() > 10) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Send up to 10 campaign ids.");
        }
        ads.heartbeat(body.ids(), ads.viewer(device, session, net));
        return ResponseEntity.noContent().build();
    }

    private String limit(HttpServletRequest request, String action, int perMinute) {
        String net = network.hash(request);
        rateLimiter.hit("net:" + net, action, perMinute, Duration.ofMinutes(1));
        return net;
    }

    public record HeartbeatRequest(List<UUID> ids) {
    }
}
