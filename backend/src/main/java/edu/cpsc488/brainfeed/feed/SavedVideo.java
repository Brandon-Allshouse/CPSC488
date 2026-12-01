package edu.cpsc488.brainfeed.feed;

/** The video details shown in a user's private liked/disliked lists and in their playlists. */
public record SavedVideo(String youtubeId, String title, String creator) {
}
