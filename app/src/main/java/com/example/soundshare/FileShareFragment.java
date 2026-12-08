package com.example.soundshare;

import android.graphics.Bitmap;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Headless Party Mode (File Share) bridge retained without Fragment/View/XML dependencies so
 * frozen {@link com.example.soundshare.fileshare.FileShareController} works unchanged while
 * forwarding every state transition to Jetpack Compose.
 */
public class FileShareFragment {

    public interface FileShareCallback {
        void onFileShareHost();
        void onFileShareJoin(String ip);
        default void onFileShareJoinWithCode(String ip, String code6) {
            onFileShareJoin(ip);
        }
        void onFileShareStop();
        void onPickAndAddSongs();
        void onTrackSelected(int position, FileQueueItem item);
        void onTrackRemoved(int position, FileQueueItem item);
        void onTrackMoved(int fromPosition, int toPosition);
        void onStereoModeChanged(int mode);
        void onSyncPlayPause();
        void onSyncSeek(int positionMs);
        void onSyncSkipNext();
        void onSyncSkipPrev();
        void onSaveCurrentTrack();
        void onScanForHost();
        default void onTrackDownload(int position, FileQueueItem item) {}
    }

    /** {@link PartyStateSink#onPartyPhones} role bits. */
    public static final int PHONE_HOST = 1;
    public static final int PHONE_SELF = 2;

    public interface PartyStateSink {
        void onDeviceIp(String ip);
        void onPairingCode(@Nullable String code);
        void onSessionInfo(boolean isHost, @Nullable String hostIp);
        void onSyncStatus(boolean synced, int peerCount, boolean isHost);
        /**
         * Every phone in the party, this one included, in display order. {@code roles[i]} is a
         * bit set of {@link #PHONE_HOST} and {@link #PHONE_SELF}.
         */
        void onPartyPhones(String[] names, int[] roles, boolean[] synced);
        void onStatus(String status);
        void onPeerIp(String ip);
        void onScanResult(@Nullable String hostIp);
        /** Party hosts found so far by the Nearby scan (reply source addresses); {@code done} = scan over. */
        void onNearbyHosts(List<String> hostIps, boolean done);
        void onQueueUpdated(List<FileQueueItem> items, int currentPlayingIndex);
        void onQueueMovedLocally(int fromPosition, int toPosition);
        void onConnectedUiShown();
        void onTransferProgressVisible(boolean show);
        void onTransferProgress(int percent, String speed);
        void onTransferComplete();
        void onPlaybackControlsVisible(boolean show);
        void onPlaybackUpdated(int positionMs, int durationMs, boolean isPlaying);
        void onCurrentTrackItem(@Nullable FileQueueItem item);
        void onCurrentPlayingTrack(
                int index,
                @Nullable String fileName,
                @Nullable String artist,
                @Nullable String album,
                @Nullable String formatDesc,
                @Nullable Bitmap albumArt,
                int durationMs);
        void onPlaybackTitle(@Nullable String title);
        void onPlayPauseIcon(boolean isPlaying);
        void onLyricsLoaded(@Nullable LyricsHelper.ParsedLyrics lyrics);
        void onLyricsLoading();
        void onLyricsOptInPrompt();
        void onResetUi();
    }

    private volatile boolean attached = true;
    private volatile String peerIp = "";
    @Nullable
    private volatile FileQueueItem currentTrackItem;
    @Nullable
    private volatile PartyStateSink sink;

    public boolean isAdded() {
        return attached;
    }

    public void setAttached(boolean attached) {
        this.attached = attached;
    }

    public void setPartyStateSink(@Nullable PartyStateSink sink) {
        this.sink = sink;
    }

    @Nullable
    public FileQueueItem getCurrentTrackItem() {
        return currentTrackItem;
    }

    public void setDeviceIp(String ip) {
        PartyStateSink s = sink;
        if (s != null) s.onDeviceIp(ip);
    }

    public void setPairingCode(@Nullable String code) {
        PartyStateSink s = sink;
        if (s != null) s.onPairingCode(code);
    }

    public void setSessionInfo(boolean isHost, @Nullable String hostIp) {
        PartyStateSink s = sink;
        if (s != null) s.onSessionInfo(isHost, hostIp);
    }

    public void setSyncStatus(boolean synced, int peerCount, boolean isHost) {
        PartyStateSink s = sink;
        if (s != null) s.onSyncStatus(synced, peerCount, isHost);
    }

    public void setPartyPhones(String[] names, int[] roles, boolean[] synced) {
        PartyStateSink s = sink;
        if (s != null) s.onPartyPhones(names, roles, synced);
    }

    public void setStatus(String status) {
        PartyStateSink s = sink;
        if (s != null) s.onStatus(status != null ? status : "");
    }

    public void setPeerIp(String ip) {
        peerIp = ip != null ? ip.trim() : "";
        PartyStateSink s = sink;
        if (s != null) s.onPeerIp(peerIp);
    }

    public void showNearbyHosts(List<String> hostIps, boolean done) {
        PartyStateSink s = sink;
        if (s != null) s.onNearbyHosts(hostIps != null ? new ArrayList<>(hostIps) : new ArrayList<>(), done);
    }

    public void showScanResult(@Nullable String hostIp) {
        if (hostIp != null && !hostIp.trim().isEmpty()) {
            peerIp = hostIp.trim();
        }
        PartyStateSink s = sink;
        if (s != null) s.onScanResult(hostIp);
    }

    public void updateQueue(List<FileQueueItem> items, int currentPlayingIndex) {
        PartyStateSink s = sink;
        if (s != null) {
            s.onQueueUpdated(
                    items != null ? new ArrayList<>(items) : new ArrayList<>(),
                    currentPlayingIndex);
        }
    }

    public void moveQueueItemLocally(int fromPosition, int toPosition) {
        PartyStateSink s = sink;
        if (s != null) s.onQueueMovedLocally(fromPosition, toPosition);
    }

    public void showConnectedUI() {
        PartyStateSink s = sink;
        if (s != null) s.onConnectedUiShown();
    }

    public void showTransferProgress(boolean show) {
        PartyStateSink s = sink;
        if (s != null) s.onTransferProgressVisible(show);
    }

    public void updateTransferProgress(int percent, String speed) {
        PartyStateSink s = sink;
        if (s != null) s.onTransferProgress(percent, speed != null ? speed : "");
    }

    public void setTransferComplete() {
        PartyStateSink s = sink;
        if (s != null) s.onTransferComplete();
    }

    public void showPlaybackControls(boolean show) {
        PartyStateSink s = sink;
        if (s != null) s.onPlaybackControlsVisible(show);
    }

    public void updatePlayback(int positionMs, int durationMs, boolean isPlaying) {
        PartyStateSink s = sink;
        if (s != null) s.onPlaybackUpdated(positionMs, durationMs, isPlaying);
    }

    public void setCurrentTrackItem(@Nullable FileQueueItem item) {
        currentTrackItem = item;
        PartyStateSink s = sink;
        if (s != null) s.onCurrentTrackItem(item);
    }

    public void setCurrentPlayingTrack(
            int index,
            @Nullable String fileName,
            @Nullable String artist,
            @Nullable String album,
            @Nullable String formatDesc,
            @Nullable Bitmap albumArt,
            int durationMs) {
        PartyStateSink s = sink;
        if (s != null) {
            s.onCurrentPlayingTrack(index, fileName, artist, album, formatDesc, albumArt, durationMs);
        }
    }

    public void setCurrentPlayingTrack(int index, @Nullable String fileName, int durationMs) {
        setCurrentPlayingTrack(index, fileName, "", "", "", null, durationMs);
    }

    public void setPlaybackTitle(@Nullable String title) {
        PartyStateSink s = sink;
        if (s != null) s.onPlaybackTitle(title);
    }

    public void setPlayPauseIcon(boolean isPlaying) {
        PartyStateSink s = sink;
        if (s != null) s.onPlayPauseIcon(isPlaying);
    }

    public void setLyrics(@Nullable LyricsHelper.ParsedLyrics lyrics) {
        PartyStateSink s = sink;
        if (s != null) s.onLyricsLoaded(lyrics);
    }

    public void setLyricsLoading() {
        PartyStateSink s = sink;
        if (s != null) s.onLyricsLoading();
    }

    public void showLyricsOptInPrompt() {
        PartyStateSink s = sink;
        if (s != null) s.onLyricsOptInPrompt();
    }

    public void resetUI() {
        currentTrackItem = null;
        PartyStateSink s = sink;
        if (s != null) s.onResetUi();
    }

    public String getPeerIp() {
        return peerIp;
    }
}
