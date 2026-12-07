import { memo, useEffect, useRef, useState } from 'react';
import { Check, ExternalLink, Link2, Play, Target, ThumbsDown, ThumbsUp } from 'lucide-react';
import type { FeedVideo, VideoFeedback } from '../api/feed';
import type { Playlist } from '../api/playlists';
import { timeAgo, videoLength } from '@/lib/format';
import { cn } from '@/lib/utils';
import { embedUrl, thumbnailUrl, watchUrl as youtubeWatchUrl } from '@/lib/youtube';
import SaveMenu from './SaveMenu';
import StudyBox from './StudyBox';

// How long "Copied" shows before the button goes back to "Copy link".
const COPIED_MS = 2000;
// A playing video stops once less than this share of its card is on screen.
const STOP_BELOW_VISIBLE = 0.25;

interface Props {
  video: FeedVideo;
  /** Shown as a tag next to the channel, e.g. "Algebra 2". */
  topicName?: string;
  saved?: boolean;
  canSave?: boolean;
  /** Adds the video to the Study notebook or takes it out. The notebook is separate from playlists. */
  onToggleSaved?: (video: FeedVideo) => void | Promise<void>;
  feedback?: VideoFeedback | null;
  /** Saves a thumbs choice. Throws on failure; the card shows the message under its title. */
  onFeedbackChange?: (youtubeId: string, feedback: VideoFeedback | null) => Promise<void>;
  /** Outlines the card, to show which video was just opened from "Your videos". */
  highlighted?: boolean;
  /** Called when the play button is pressed (for the watch history). Scrolling past doesn't count. */
  onPlay?: (youtubeId: string) => void;
  /** The user's playlists, for the bookmark menu. Leave the three playlist props out to hide it. */
  playlists?: Playlist[];
  /** Adds the video to a playlist (save true) or removes it. Throws on failure. */
  onTogglePlaylist?: (youtubeId: string, playlistId: number, save: boolean) => Promise<void>;
  /** Makes a new playlist with this video in it. Throws on failure (e.g. name taken). */
  onCreatePlaylist?: (youtubeId: string, name: string) => Promise<void>;
  /** Opens the leaderboard from the quiz in the summary box. */
  onShowLeaderboard?: () => void;
}

/** The card's element id, so the feed can scroll to a video. YouTube ids are URL-safe already. */
export function videoCardId(youtubeId: string) {
  return `video-${encodeURIComponent(youtubeId)}`;
}

/** A thumbs up or down button, with a tooltip that shows on hover and keyboard focus. */
function FeedbackButton({ kind, label, tooltipId, pressed, disabled, onClick }: {
  kind: VideoFeedback;
  label: string;
  tooltipId: string;
  pressed: boolean;
  disabled: boolean;
  onClick: () => void;
}) {
  const Icon = kind === 'liked' ? ThumbsUp : ThumbsDown;
  return (
    <button
      type="button"
      className={cn(
        'group/feedback relative flex size-10 cursor-pointer items-center justify-center rounded-full border bg-card transition-colors duration-150 hover:bg-accent disabled:cursor-wait disabled:opacity-60',
        pressed && kind === 'liked' && 'border-primary bg-primary-soft text-primary hover:bg-primary-soft',
        pressed && kind === 'disliked' && 'border-destructive bg-destructive-soft text-destructive hover:bg-destructive-soft',
      )}
      aria-label={label}
      aria-describedby={tooltipId}
      aria-pressed={pressed}
      // The feed's L and D shortcuts press this button (lib/feedShortcuts.ts).
      data-shortcut={kind === 'liked' ? 'like' : 'dislike'}
      disabled={disabled}
      onClick={onClick}
    >
      <Icon aria-hidden="true" className={cn('size-[18px]', pressed && 'animate-pop fill-current')} />
      <span
        id={tooltipId}
        role="tooltip"
        className="pointer-events-none absolute right-0 bottom-full mb-2 w-max max-w-48 translate-y-1 rounded-md bg-popover px-2 py-1 text-xs text-popover-foreground opacity-0 shadow-lg transition-all duration-150 group-hover/feedback:translate-y-0 group-hover/feedback:opacity-100 group-focus-visible/feedback:translate-y-0 group-focus-visible/feedback:opacity-100"
      >
        {label}
      </span>
    </button>
  );
}

/**
 * One video in the feed: thumbnail (the player loads only after play is pressed, so scrolling past
 * videos doesn't load YouTube's trackers), title, thumbs, bookmark menu, links and the summary box.
 */
function VideoCard({
  video,
  topicName,
  saved = false,
  canSave = false,
  onToggleSaved,
  feedback = null,
  onFeedbackChange,
  highlighted = false,
  onPlay,
  playlists,
  onTogglePlaylist,
  onCreatePlaylist,
  onShowLeaderboard,
}: Props) {
  const notebook = canSave && onToggleSaved ? { saved, onToggle: () => onToggleSaved(video) } : undefined;
  const canUsePlaylists = playlists !== undefined && onTogglePlaylist !== undefined && onCreatePlaylist !== undefined;
  const published = timeAgo(video.publishedAt);
  const length = videoLength(video.durationSeconds);
  const [playing, setPlaying] = useState(false);
  const [savingFeedback, setSavingFeedback] = useState(false);
  const [feedbackError, setFeedbackError] = useState<string | null>(null);
  const cardRef = useRef<HTMLElement>(null);
  const [copyState, setCopyState] = useState<'idle' | 'copied' | 'failed'>('idle');

  // "Copied" or "Couldn't copy" goes back to "Copy link" after a moment.
  useEffect(() => {
    if (copyState === 'idle') return;
    const timer = setTimeout(() => setCopyState('idle'), COPIED_MS);
    return () => clearTimeout(timer);
  }, [copyState]);

  // The clipboard API only exists on https and localhost, and the user can block it, so failing is
  // normal and just shows "Couldn't copy".
  async function copyLink() {
    try {
      await navigator.clipboard.writeText(watchUrl);
      setCopyState('copied');
    } catch {
      setCopyState('failed');
    }
  }

  // Stop the video once it's mostly scrolled out of view, so it doesn't keep playing off-screen.
  useEffect(() => {
    const card = cardRef.current;
    if (!playing || !card) return;
    const observer = new IntersectionObserver(
      ([entry]) => {
        if (entry.intersectionRatio < STOP_BELOW_VISIBLE) setPlaying(false);
      },
      { threshold: STOP_BELOW_VISIBLE },
    );
    observer.observe(card);
    return () => observer.disconnect();
  }, [playing]);

  // The backend only stores ids matching YouTube's format; encoding is a second safeguard.
  const id = encodeURIComponent(video.youtubeId);
  const watchUrl = youtubeWatchUrl(video.youtubeId);

  // Saves a thumbs choice through the feed. Buttons are off while it saves; errors show on this card.
  async function changeFeedback(next: VideoFeedback | null) {
    if (!onFeedbackChange) return;
    setSavingFeedback(true);
    setFeedbackError(null);
    try {
      await onFeedbackChange(video.youtubeId, next);
    } catch (err) {
      // Shown on this card, not at the top of the feed, which is usually scrolled out of view.
      setFeedbackError(err instanceof Error ? err.message : 'Could not save your choice. Try again.');
    } finally {
      setSavingFeedback(false);
    }
  }

  return (
    <article
      ref={cardRef}
      id={videoCardId(video.youtubeId)}
      data-highlighted={highlighted || undefined}
      // Every card is exactly as tall as the feed (FeedPage scrolls by that height), so nothing in
      // it may grow the card. Narrow: the video on top, never shrinking, and the details below it
      // taking what's left and scrolling inside. From xl (1280px) the details sit beside the video
      // in a fixed 24rem column, so a 5-question quiz never pushes the video off screen. xl:pr-16
      // keeps that column clear of FeedPage's up/down buttons on the right edge.
      className="video-card mx-auto flex h-full w-full max-w-3xl shrink-0 flex-col items-center justify-center gap-4 px-4 py-4 sm:px-6 xl:max-w-7xl xl:flex-row xl:pr-16"
    >
      <div
        className={cn(
          // shrink-0 and a fixed 16:9 ratio: the video keeps its size whatever the quiz below does.
          // Its width is also capped so its height leaves 18rem (288px) for the details under it
          // (the other 8rem is the 81px header plus the card's padding and gap), but never below
          // 16rem wide (9rem tall). From xl it fills its column, capped so it's never taller than
          // the card.
          'video-frame relative aspect-video w-full max-w-[calc((100dvh-26rem)*16/9)] min-w-64 shrink-0 overflow-hidden rounded-xl border bg-black shadow-2xl ring-offset-4 ring-offset-background transition-shadow duration-500',
          'xl:max-w-[calc((100dvh-10rem)*16/9)] xl:min-w-0 xl:flex-1',
          highlighted && 'ring-2 ring-primary',
        )}
      >
        {playing ? (
          <iframe
            className="absolute inset-0 size-full"
            src={embedUrl(video.youtubeId)}
            title={video.title}
            allow="autoplay; encrypted-media; picture-in-picture; fullscreen"
            allowFullScreen
            // YouTube refuses to play embeds that send no referrer.
            referrerPolicy="strict-origin-when-cross-origin"
            // Limits what the embedded page can do (no navigating our page, no forms, etc.).
            sandbox="allow-scripts allow-same-origin allow-presentation allow-popups allow-popups-to-escape-sandbox"
          />
        ) : (
          <button
            type="button"
            className="video-poster group/poster absolute inset-0 cursor-pointer"
            onClick={() => {
              setPlaying(true);
              onPlay?.(video.youtubeId);
            }}
            aria-label={`Play: ${video.title}`}
          >
            <img
              src={thumbnailUrl(video.youtubeId, 'hq')}
              alt=""
              loading="lazy"
              className="size-full object-cover transition-transform duration-300 group-hover/poster:scale-[1.03]"
            />
            <span className="absolute inset-0 bg-gradient-to-t from-black/50 to-transparent" aria-hidden="true" />
            <span
              className="play-icon absolute top-1/2 left-1/2 flex size-16 -translate-x-1/2 -translate-y-1/2 items-center justify-center rounded-full bg-primary/90 text-primary-foreground shadow-xl ring-4 ring-white/15 transition-transform duration-200 group-hover/poster:scale-110"
              aria-hidden="true"
            >
              <Play className="ml-1 size-7 fill-current" />
            </span>
          </button>
        )}
      </div>

      {/* min-h-0: may shrink below its content, so the scroll area inside takes the overflow
          instead of the card. max-h-full keeps it inside the card beside the video too. */}
      <section
        className="video-summary flex max-h-full min-h-0 w-full flex-col gap-2 rounded-xl border bg-card p-4 shadow-sm xl:w-96 xl:shrink-0"
        aria-label="Video summary"
      >
        {/* These come from YouTube. Normal JSX text is safe; never use dangerouslySetInnerHTML here. */}
        <div className="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
          <h2 className="video-title min-w-0 flex-1 line-clamp-2 text-base sm:text-lg">{video.title}</h2>
          <div className="video-feedback flex shrink-0 self-end gap-2 sm:self-auto">
            {onFeedbackChange && (
              <>
                <FeedbackButton
                  kind="liked"
                  label="I liked this video"
                  tooltipId={`like-tooltip-${id}`}
                  pressed={feedback === 'liked'}
                  disabled={savingFeedback}
                  onClick={() => void changeFeedback(feedback === 'liked' ? null : 'liked')}
                />
                <FeedbackButton
                  kind="disliked"
                  label="I didn't really like this video"
                  tooltipId={`dislike-tooltip-${id}`}
                  pressed={feedback === 'disliked'}
                  disabled={savingFeedback}
                  onClick={() => void changeFeedback(feedback === 'disliked' ? null : 'disliked')}
                />
              </>
            )}
            {(notebook || canUsePlaylists) && (
              <SaveMenu
                youtubeId={video.youtubeId}
                idPrefix={`video-${id}`}
                notebook={notebook}
                playlists={canUsePlaylists ? playlists : undefined}
                onToggle={onTogglePlaylist ? (playlistId, save) => onTogglePlaylist(video.youtubeId, playlistId, save) : undefined}
                onCreate={onCreatePlaylist ? (name) => onCreatePlaylist(video.youtubeId, name) : undefined}
              />
            )}
          </div>
        </div>
        {feedbackError && (
          <p className="video-feedback-error text-sm text-destructive" role="alert">
            {feedbackError}
          </p>
        )}
        {/* The feed reads dislikes for the next pages (VideoRepository.page), so say what it does. */}
        {onFeedbackChange && feedback === 'disliked' && !feedbackError && (
          <p className="video-feedback-note text-sm text-muted-foreground" role="status">
            Got it. This video won't come back in your feed, and you'll see less from {video.channelTitle}.
          </p>
        )}
        <div className="video-meta flex flex-wrap items-center gap-x-3 gap-y-2 text-sm text-muted-foreground">
          <span className="flex min-w-0 items-center gap-2 font-medium text-foreground">
            <span
              aria-hidden="true"
              className="flex size-7 shrink-0 items-center justify-center rounded-full bg-primary-soft text-xs font-semibold text-primary uppercase"
            >
              {video.channelTitle.charAt(0)}
            </span>
            <span className="truncate">{video.channelTitle}</span>
          </span>
          {topicName && <span className="rounded-full border bg-secondary px-2.5 py-0.5 text-xs font-medium text-secondary-foreground">{topicName}</span>}
          {/* Why the feed brought this video forward, from the viewer's topic mastery. It can hold a
              typed topic name, so plain JSX text only. */}
          {video.boost && (
            <span className="video-boost inline-flex items-center gap-1 rounded-full border border-primary/40 bg-primary-soft px-2.5 py-0.5 text-xs font-medium text-primary">
              <Target aria-hidden="true" className="size-3" />
              {video.boost}
            </span>
          )}
          {published && <span className="text-xs">{published}</span>}
          {length && <span className="text-xs tabular-nums"><span className="sr-only">Length </span>{length}</span>}
          <span className="video-links ml-auto flex items-center gap-1">
            <a
              href={watchUrl}
              // noopener + noreferrer: the new tab can't reach back into BrainFeed (reverse tabnabbing).
              target="_blank"
              rel="noopener noreferrer"
              aria-label="Watch on YouTube (opens in a new tab)"
              className="inline-flex items-center gap-1.5 rounded-md px-2 py-1 text-xs font-medium transition-colors duration-150 hover:bg-accent hover:text-foreground"
            >
              <ExternalLink aria-hidden="true" className="size-3.5" />
              YouTube
            </a>
            <button
              type="button"
              className="inline-flex cursor-pointer items-center gap-1.5 rounded-md px-2 py-1 text-xs font-medium transition-colors duration-150 hover:bg-accent hover:text-foreground"
              onClick={() => void copyLink()}
            >
              {copyState === 'copied' ? <Check aria-hidden="true" className="size-3.5 text-success" /> : <Link2 aria-hidden="true" className="size-3.5" />}
              {copyState === 'copied' ? 'Copied' : copyState === 'failed' ? "Couldn't copy" : 'Copy link'}
            </button>
          </span>
        </div>
        {/* video-panel-scroll: the summary and quiz scroll here, not the card. overscroll-contain
            keeps a swipe that reaches its end from moving the feed to the next video, and
            FeedPage's ↓/↑ scroll it first before moving on, like a long Quick read. The title,
            thumbs and save menu stay outside it, so the save menu's popup isn't cut off. */}
        <div className="video-panel-scroll -mx-1 min-h-0 flex-1 overflow-y-auto overscroll-contain px-1">
          {/* Pressing play starts writing the summary, so it's usually ready by the end of the video. */}
          <StudyBox youtubeId={video.youtubeId} autoStart={playing} onShowLeaderboard={onShowLeaderboard} />
        </div>
      </section>
    </article>
  );
}

// Memoized: the feed re-renders on every scroll step, and a card only needs to when its own props change.
export default memo(VideoCard);
