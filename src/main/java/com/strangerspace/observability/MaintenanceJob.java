package com.strangerspace.observability;

import com.strangerspace.admin.AdminService;
import com.strangerspace.ads.AdService;
import com.strangerspace.matchmaking.MatchmakingService;
import com.strangerspace.rooms.RoomService;
import com.strangerspace.streaming.StreamService;
import com.strangerspace.voice.VoiceRoomService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class MaintenanceJob {

    private final MatchmakingService matchmaking;
    private final RoomService rooms;
    private final StreamService streams;
    private final VoiceRoomService voiceRooms;
    private final AdminService admin;
    private final AdService ads;

    public MaintenanceJob(
            MatchmakingService matchmaking,
            RoomService rooms,
            StreamService streams,
            VoiceRoomService voiceRooms,
            AdminService admin,
            AdService ads
    ) {
        this.ads = ads;
        this.matchmaking = matchmaking;
        this.rooms = rooms;
        this.streams = streams;
        this.voiceRooms = voiceRooms;
        this.admin = admin;
    }

    @Scheduled(fixedDelayString = "${app.maintenance.tick-ms:15000}")
    public void tick() {
        matchmaking.sweepQueue();
        rooms.sweepStale();
        streams.sweep();
        voiceRooms.sweep();
    }

    @Scheduled(fixedDelayString = "${app.maintenance.reaction-flush-ms:1000}")
    public void flushReactions() {
        streams.flushReactions();
    }

    @Scheduled(fixedDelayString = "${app.maintenance.count-flush-ms:2000}")
    public void flushViewerCounts() {
        streams.flushCounts();
        voiceRooms.flushCounts();
    }

    @Scheduled(fixedDelayString = "${app.maintenance.ad-flush-ms:60000}")
    public void flushAdCounters() {
        ads.flush();
    }

    @Scheduled(cron = "0 20 3 * * *")
    public void retention() {
        admin.retain();
    }
}
