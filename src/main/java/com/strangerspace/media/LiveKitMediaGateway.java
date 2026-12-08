package com.strangerspace.media;

import com.strangerspace.common.ApiException;
import com.strangerspace.config.AppProperties;
import io.livekit.server.AccessToken;
import io.livekit.server.CanPublish;
import io.livekit.server.CanPublishData;
import io.livekit.server.CanPublishSources;
import io.livekit.server.CanSubscribe;
import io.livekit.server.CanUpdateOwnMetadata;
import io.livekit.server.Hidden;
import io.livekit.server.RoomJoin;
import io.livekit.server.RoomName;
import io.livekit.server.RoomServiceClient;
import java.util.List;
import livekit.LivekitModels;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class LiveKitMediaGateway implements MediaGateway {

    private static final Logger log = LoggerFactory.getLogger(LiveKitMediaGateway.class);
    private final AppProperties properties;
    private final Clock clock;

    public LiveKitMediaGateway(AppProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public boolean configured() {
        return properties.getMedia().configured();
    }

    @Override
    public IssuedMediaToken issue(String roomName, String identity, String displayName, MediaPermission permission, String role) {
        if (!configured()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_NOT_CONFIGURED",
                    "Video is not configured. Add the LiveKit URL, API key, and API secret on the server.");
        }
        if (roomName == null || !roomName.matches("[rsv]_[a-f0-9]{32}")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ROOM_INVALID", "The room reference is not valid.");
        }
        AppProperties.Media media = properties.getMedia();
        AccessToken token = new AccessToken(media.getApiKey(), media.getApiSecret());
        token.setIdentity(identity);
        token.setName(displayName);
        token.setTtl(media.getTokenTtl().toMillis());
        token.addGrants(new RoomJoin(true), new RoomName(roomName), new CanPublish(permission.canPublish()),
                new CanSubscribe(permission.canSubscribe()), new CanPublishData(permission.canPublishData()),
                new CanUpdateOwnMetadata(false), new Hidden(permission.hidden()));
        if (permission.canPublish() && !permission.sources().isEmpty()) {
            token.addGrants(new CanPublishSources(permission.sources()));
        }
        Instant expiresAt = clock.instant().plus(media.getTokenTtl());
        return new IssuedMediaToken(token.toJwt(), media.getUrl(), expiresAt, role);
    }

    @Override
    public boolean isPublishing(String roomName, String identity) {
        if (!configured()) {
            return false;
        }
        try {
            RoomServiceClient client = client();
            List<LivekitModels.ParticipantInfo> participants = client.listParticipants(roomName).execute().body();
            if (participants == null) {
                return false;
            }
            for (LivekitModels.ParticipantInfo participant : participants) {
                if (identity.equals(participant.getIdentity()) && participant.getTracksCount() > 0) {
                    return true;
                }
            }
            return false;
        } catch (Exception exception) {
            log.info("media_publish_check_failed");
            return false;
        }
    }

    @Override
    public void deleteRoom(String roomName) {
        if (!configured() || roomName == null) {
            return;
        }
        try {
            client().deleteRoom(roomName).execute();
        } catch (Exception exception) {
            log.info("media_room_delete_skipped");
        }
    }

    @Override
    public void removeParticipant(String roomName, String identity) {
        if (!configured() || roomName == null || identity == null || identity.isBlank()) {
            return;
        }
        try {
            client().removeParticipant(roomName, identity).execute();
        } catch (Exception exception) {
            log.info("media_participant_remove_skipped");
        }
    }

    private RoomServiceClient client() {
        return RoomServiceClient.createClient(
                httpUrl(properties.getMedia().getUrl()),
                properties.getMedia().getApiKey(),
                properties.getMedia().getApiSecret());
    }

    static String httpUrl(String livekitUrl) {
        if (livekitUrl.startsWith("wss://")) {
            return "https://" + livekitUrl.substring("wss://".length());
        }
        if (livekitUrl.startsWith("ws://")) {
            return "http://" + livekitUrl.substring("ws://".length());
        }
        return livekitUrl;
    }
}
