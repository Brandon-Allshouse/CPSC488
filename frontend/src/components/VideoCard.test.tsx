// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Video, VideoFeedback } from '../api/feed';
import { scrollInto, useFakeIntersectionObserver } from '../test/fakeIntersectionObserver';
import { fetchVideoStudy } from '../api/study';
import VideoCard, { videoCardId } from './VideoCard';

vi.mock('../api/study', () => ({ fetchVideoStudy: vi.fn().mockResolvedValue({ status: 'pending' }) }));

const video: Video = {
  youtubeId: 'dQw4w9WgXcQ',
  title: 'How Plants Grow',
  channelTitle: 'Test Channel',
  topicId: 1,
  publishedAt: '2026-01-15T10:00:00Z',
};
const onFeedbackChange = vi.fn().mockResolvedValue(undefined);

function renderVideoCard(videoToRender = video, feedback: VideoFeedback | null = null) {
  return render(<VideoCard video={videoToRender} feedback={feedback} onFeedbackChange={onFeedbackChange} />);
}

beforeEach(() => {
  vi.clearAllMocks();
  useFakeIntersectionObserver();
});

afterEach(() => {
  cleanup();
});

describe('VideoCard', () => {
  it('shows the title, channel and thumbnail, but no player yet', () => {
    const { container } = renderVideoCard();
    expect(screen.getByText('How Plants Grow')).toBeTruthy();
    expect(screen.getByText('Test Channel')).toBeTruthy();
    const summaryBox = screen.getByRole('region', { name: 'Video summary' });
    expect(summaryBox).toBeTruthy();
    expect(screen.getByText('Video Summary').tagName).toBe('STRONG');
    expect(summaryBox.textContent).not.toMatch(/unable to be rendered/i);
    // no promises about features that don't exist yet
    expect(summaryBox.textContent).not.toMatch(/coming soon|on the way/i);
    expect(summaryBox.textContent!.indexOf('Test Channel')).toBeLessThan(
      summaryBox.textContent!.indexOf('Video Summary'),
    );
    expect(container.querySelector('img')?.getAttribute('src')).toBe('https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg');
    expect(container.querySelector('iframe')).toBeNull();
  });

  it('shows the topic and how long ago the video was posted', () => {
    render(<VideoCard video={video} topicName="Biology" />);
    expect(screen.getByText('Biology')).toBeTruthy();
    expect(screen.getByText(/ago$/)).toBeTruthy();
  });

  it('shows how long the video is, for short and long ones', () => {
    const { rerender } = render(<VideoCard video={{ ...video, durationSeconds: 185 }} />);
    expect(screen.getByText('3:05').textContent).toBe('Length 3:05');
    rerender(<VideoCard video={{ ...video, durationSeconds: 3720 }} />);
    expect(screen.getByText('1:02:00')).toBeTruthy();
  });

  it('says why the feed brought a video forward, as plain text', () => {
    const { container, rerender } = render(<VideoCard video={{ ...video, boost: 'Practice: <b>Algebra 2</b>' }} />);
    expect(screen.getByText('Practice: <b>Algebra 2</b>')).toBeTruthy();
    expect(container.querySelector('b')).toBeNull();
    rerender(<VideoCard video={{ ...video, boost: null }} />);
    expect(container.querySelector('.video-boost')).toBeNull();
  });

  it('shows no length when it is not known yet', () => {
    const { container } = render(<VideoCard video={{ ...video, durationSeconds: null }} />);
    expect(container.textContent).not.toMatch(/Length/);
  });

  it('leaves out the topic and date when it does not have them', () => {
    render(<VideoCard video={{ youtubeId: video.youtubeId, title: video.title, channelTitle: video.channelTitle }} />);
    expect(screen.queryByText(/ago$/)).toBeNull();
    expect(screen.getByText('Test Channel')).toBeTruthy();
  });

  it('shows the saved choice and sends toggle changes to its handler', async () => {
    const result = renderVideoCard();
    const like = screen.getByRole('button', { name: 'I liked this video' });
    const dislike = screen.getByRole<HTMLButtonElement>('button', { name: "I didn't really like this video" });

    expect(screen.getByRole('tooltip', { name: 'I liked this video' })).toBeTruthy();
    expect(screen.getByRole('tooltip', { name: "I didn't really like this video" })).toBeTruthy();
    expect(like.getAttribute('aria-pressed')).toBe('false');
    expect(dislike.getAttribute('aria-pressed')).toBe('false');

    fireEvent.click(like);
    expect(onFeedbackChange).toHaveBeenLastCalledWith(video.youtubeId, 'liked');
    await waitFor(() => expect(dislike.disabled).toBe(false));
    result.rerender(
      <VideoCard video={video} feedback="liked" onFeedbackChange={onFeedbackChange} />,
    );
    expect(screen.getByRole('button', { name: 'I liked this video' }).getAttribute('aria-pressed')).toBe('true');
    fireEvent.click(screen.getByRole('button', { name: "I didn't really like this video" }));
    await waitFor(() => expect(onFeedbackChange).toHaveBeenLastCalledWith(video.youtubeId, 'disliked'));
    result.rerender(
      <VideoCard video={video} feedback="disliked" onFeedbackChange={onFeedbackChange} />,
    );
    expect(screen.getByRole('button', { name: 'I liked this video' }).getAttribute('aria-pressed')).toBe('false');
    fireEvent.click(screen.getByRole('button', { name: "I didn't really like this video" }));
    await waitFor(() => expect(onFeedbackChange).toHaveBeenLastCalledWith(video.youtubeId, null));
  });

  it('shows a failed thumbs save on the card and clears it when the next try works', async () => {
    const failOnce = vi.fn().mockRejectedValueOnce(new Error('Could not save your choice.')).mockResolvedValue(undefined);
    render(<VideoCard video={video} feedback={null} onFeedbackChange={failOnce} />);
    const like = screen.getByRole<HTMLButtonElement>('button', { name: 'I liked this video' });

    fireEvent.click(like);
    expect((await screen.findByRole('alert')).textContent).toBe('Could not save your choice.');
    // the buttons come back so the user can try again
    expect(like.disabled).toBe(false);

    fireEvent.click(like);
    await waitFor(() => expect(screen.queryByRole('alert')).toBeNull());
  });

  it('says what a dislike does, and nothing for a like', () => {
    const { container, rerender } = renderVideoCard(video, 'disliked');
    expect(container.querySelector('.video-feedback-note')?.textContent)
      .toBe("Got it. This video won't come back in your feed, and you'll see less from Test Channel.");
    rerender(<VideoCard video={video} feedback="liked" onFeedbackChange={onFeedbackChange} />);
    expect(container.querySelector('.video-feedback-note')).toBeNull();
  });

  it('shows a channel name with markup in the dislike note as plain text', () => {
    const { container } = renderVideoCard({ ...video, channelTitle: '<img src=x onerror=alert(1)>' }, 'disliked');
    const note = container.querySelector('.video-feedback-note')!;
    expect(note.textContent).toContain('<img src=x onerror=alert(1)>');
    expect(note.querySelector('img')).toBeNull();
  });

  it('shows the error instead of the dislike note when saving failed', async () => {
    const fail = vi.fn().mockRejectedValue(new Error('Could not save your choice.'));
    const { container } = render(<VideoCard video={video} feedback="disliked" onFeedbackChange={fail} />);
    fireEvent.click(screen.getByRole('button', { name: "I didn't really like this video" }));
    expect((await screen.findByRole('alert')).textContent).toBe('Could not save your choice.');
    expect(container.querySelector('.video-feedback-note')).toBeNull();
  });

  it('only shows the dislike note on cards that can vote', () => {
    const { container } = render(<VideoCard video={video} feedback="disliked" />);
    expect(container.querySelector('.video-feedback-note')).toBeNull();
  });

  it('disables the thumbs while a choice is saving, so it is only sent once', async () => {
    let finish: () => void = () => {};
    const slow = vi.fn(() => new Promise<void>((resolve) => (finish = resolve)));
    render(<VideoCard video={video} feedback={null} onFeedbackChange={slow} />);
    const like = screen.getByRole<HTMLButtonElement>('button', { name: 'I liked this video' });

    fireEvent.click(like);
    expect(like.disabled).toBe(true);
    fireEvent.click(like);
    expect(slow).toHaveBeenCalledTimes(1);
    finish();
    await waitFor(() => expect(like.disabled).toBe(false));
  });

  it('keeps a separate thumbs choice for each video', () => {
    // the feed shows lots of cards at once, so liking one shouldn't touch the others
    render(
      <>
        <VideoCard video={video} feedback={null} onFeedbackChange={onFeedbackChange} />
        <VideoCard
          video={{ ...video, youtubeId: 'abcdefghijk', title: 'How Rocks Form' }}
          feedback={null}
          onFeedbackChange={onFeedbackChange}
        />
      </>,
    );
    const [firstLike, secondLike] = screen.getAllByRole('button', { name: 'I liked this video' });

    fireEvent.click(firstLike);
    expect(onFeedbackChange).toHaveBeenCalledWith(video.youtubeId, 'liked');
    expect(onFeedbackChange).not.toHaveBeenCalledWith('abcdefghijk', 'liked');
    expect(firstLike.getAttribute('aria-pressed')).toBe('false');
    expect(secondLike.getAttribute('aria-pressed')).toBe('false');
    // each tooltip needs its own id so screen readers read the right one
    expect(firstLike.getAttribute('aria-describedby')).not.toBe(secondLike.getAttribute('aria-describedby'));
  });

  it('loads the privacy-enhanced YouTube player when play is pressed', () => {
    const { container } = renderVideoCard();
    fireEvent.click(screen.getByRole('button', { name: 'Play: How Plants Grow' }));

    const iframe = container.querySelector('iframe')!;
    expect(iframe.getAttribute('src')).toBe('https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ?autoplay=1&rel=0');
    expect(iframe.getAttribute('sandbox')).toContain('allow-scripts');
    expect(iframe.getAttribute('sandbox')).not.toContain('allow-top-navigation');
    expect(iframe.getAttribute('referrerpolicy')).toBe('strict-origin-when-cross-origin');
  });

  it('stops the video when it scrolls out of view', () => {
    const { container } = renderVideoCard();
    fireEvent.click(screen.getByRole('button', { name: /Play/ }));
    expect(container.querySelector('iframe')).not.toBeNull();

    scrollInto(container.querySelector('article')!, 0);
    expect(container.querySelector('iframe')).toBeNull();
  });

  it('keeps playing while still mostly on screen', () => {
    const { container } = renderVideoCard();
    fireEvent.click(screen.getByRole('button', { name: /Play/ }));

    scrollInto(container.querySelector('article')!, 0.8);
    expect(container.querySelector('iframe')).not.toBeNull();
  });

  it('shows titles with HTML in them as plain text', () => {
    // titles come from YouTube, so they should never be treated as HTML
    const { container } = renderVideoCard({ ...video, title: '<b>not bold</b>' });
    expect(screen.getByText('<b>not bold</b>')).toBeTruthy();
    expect(container.querySelector('b')).toBeNull();
  });

  it('lets a logged-in user save a video to the notebook from the bookmark menu', async () => {
    const onToggleSaved = vi.fn().mockResolvedValue(undefined);
    render(<VideoCard video={video} canSave saved={false} onToggleSaved={onToggleSaved} />);

    fireEvent.click(screen.getByRole('button', { name: 'Save video' }));
    fireEvent.click(screen.getByRole('checkbox', { name: 'Study notebook' }));
    await waitFor(() => expect(onToggleSaved).toHaveBeenCalledWith(video));
  });

  it('shows the notebook saved state inside the bookmark menu', () => {
    render(<VideoCard video={video} canSave saved onToggleSaved={() => undefined} />);
    const button = screen.getByRole('button', { name: 'Saved. Change save locations' });
    expect(button.getAttribute('aria-pressed')).toBe('true');
    fireEvent.click(button);
    expect(screen.getByRole<HTMLInputElement>('checkbox', { name: 'Study notebook' }).checked).toBe(true);
  });

  it('uses one bookmark button for both notebook and playlist actions', () => {
    render(
      <VideoCard
        video={video}
        canSave
        onToggleSaved={() => undefined}
        playlists={[{ id: 1, name: 'Watch later', watchLater: true, videos: [] }]}
        onTogglePlaylist={vi.fn().mockResolvedValue(undefined)}
        onCreatePlaylist={vi.fn().mockResolvedValue(undefined)}
      />,
    );
    expect(screen.getAllByRole('button', { name: 'Save video' })).toHaveLength(1);
    expect(screen.queryByRole('button', { name: 'Save' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Save video' }));
    expect(screen.getByRole('checkbox', { name: 'Study notebook' })).toBeTruthy();
    expect(screen.getByRole('checkbox', { name: 'Watch later' })).toBeTruthy();
  });

  it('shows channel names with HTML in them as plain text', () => {
    // channel names come from YouTube too
    const { container } = renderVideoCard({ ...video, channelTitle: '<i>Test Channel</i>' });
    expect(screen.getByText('<i>Test Channel</i>')).toBeTruthy();
    expect(container.querySelector('i')).toBeNull();
  });

  it('gives each card an id made from its video id, so the feed can scroll to it', () => {
    const { container } = renderVideoCard();
    expect(container.querySelector('article')!.id).toBe('video-dQw4w9WgXcQ');
    expect(videoCardId('dQw4w9WgXcQ')).toBe('video-dQw4w9WgXcQ');
  });

  it('encodes anything unusual in the id', () => {
    // the backend only stores real YouTube ids, so this is a second safeguard
    expect(videoCardId('a"b c')).toBe('video-a%22b%20c');
  });

  it('keeps every YouTube URL on YouTube even if a bad id gets through', () => {
    // can't happen with the backend's id check, but a weird id must not change the path or host
    const { container } = renderVideoCard({ ...video, youtubeId: '../x?y=1#' });
    const encoded = '..%2Fx%3Fy%3D1%23';
    expect(container.querySelector('img')!.getAttribute('src')).toBe(`https://i.ytimg.com/vi/${encoded}/hqdefault.jpg`);
    expect(screen.getByRole('link', { name: 'Watch on YouTube (opens in a new tab)' }).getAttribute('href'))
      .toBe(`https://www.youtube.com/watch?v=${encoded}`);
    fireEvent.click(screen.getByRole('button', { name: 'Play: How Plants Grow' }));
    expect(container.querySelector('iframe')!.getAttribute('src'))
      .toBe(`https://www.youtube-nocookie.com/embed/${encoded}?autoplay=1&rel=0`);
  });

  it('outlines the card only while highlighted', () => {
    const { container, rerender } = renderVideoCard();
    const article = container.querySelector('article')!;
    expect(article.hasAttribute('data-highlighted')).toBe(false);

    rerender(<VideoCard video={video} feedback={null} onFeedbackChange={onFeedbackChange} highlighted />);
    expect(article.getAttribute('data-highlighted')).toBe('true');
    expect(container.querySelector('.video-frame')!.classList.contains('ring-primary')).toBe(true);
  });

  // jsdom has no layout, so these check the classes that keep a long quiz from squeezing the video
  // or growing the card past the feed's height (see "Feed slide layout" in docs/frontend.md).
  it('keeps the video at a fixed size that never shrinks for the quiz', () => {
    const { container } = renderVideoCard();
    const frame = container.querySelector('.video-frame')!;
    for (const name of ['aspect-video', 'shrink-0', 'min-w-64', 'max-w-[calc((100dvh-26rem)*16/9)]']) {
      expect(frame.classList.contains(name), name).toBe(true);
    }
  });

  it('keeps the card as tall as the feed and scrolls the summary and quiz inside it', () => {
    const { container } = renderVideoCard();
    const card = container.querySelector('article')!;
    expect(card.classList.contains('h-full')).toBe(true);
    // beside the video on wide screens
    expect(card.classList.contains('xl:flex-row')).toBe(true);
    const details = container.querySelector('.video-summary')!;
    for (const name of ['min-h-0', 'max-h-full', 'xl:w-96']) {
      expect(details.classList.contains(name), name).toBe(true);
    }
    const scroller = details.querySelector('.video-panel-scroll')!;
    for (const name of ['min-h-0', 'flex-1', 'overflow-y-auto', 'overscroll-contain']) {
      expect(scroller.classList.contains(name), name).toBe(true);
    }
    // the summary box scrolls; the title, thumbs and save menu stay outside it
    expect(scroller.querySelector('.study-box')).toBeTruthy();
    expect(scroller.querySelector('.video-title')).toBeNull();
  });

  it('starts writing the summary when play is pressed, not when the card shows up', async () => {
    renderVideoCard();
    expect(fetchVideoStudy).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Play: How Plants Grow' }));
    await waitFor(() => expect(fetchVideoStudy).toHaveBeenCalledWith('dQw4w9WgXcQ'));
    expect(await screen.findByText(/Writing a summary and quiz/)).toBeTruthy();
  });

  it('tells the feed when play is pressed, so it can go in the watch history', () => {
    const onPlay = vi.fn();
    render(<VideoCard video={video} feedback={null} onFeedbackChange={onFeedbackChange} onPlay={onPlay} />);
    fireEvent.click(screen.getByRole('button', { name: 'Play: How Plants Grow' }));
    expect(onPlay).toHaveBeenCalledWith('dQw4w9WgXcQ');
    expect(onPlay).toHaveBeenCalledTimes(1);
  });

  it("doesn't count scrolling past a video as watching it", () => {
    const onPlay = vi.fn();
    const { container } = render(
      <VideoCard video={video} feedback={null} onFeedbackChange={onFeedbackChange} onPlay={onPlay} />,
    );
    scrollInto(container.querySelector('article')!, 1);
    scrollInto(container.querySelector('article')!, 0);
    expect(onPlay).not.toHaveBeenCalled();
  });

  it('has no Save button without playlists (guests)', () => {
    renderVideoCard();
    expect(screen.queryByRole('button', { name: 'Save video' })).toBeNull();
  });

  it('saves this video to the playlist that was ticked', async () => {
    const onTogglePlaylist = vi.fn().mockResolvedValue(undefined);
    const onCreatePlaylist = vi.fn().mockResolvedValue(undefined);
    render(
      <VideoCard
        video={video}
        feedback={null}
        onFeedbackChange={onFeedbackChange}
        playlists={[{ id: 1, name: 'Watch later', watchLater: true, videos: [] }]}
        onTogglePlaylist={onTogglePlaylist}
        onCreatePlaylist={onCreatePlaylist}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'Save video' }));
    fireEvent.click(screen.getByRole('checkbox', { name: 'Watch later' }));
    await waitFor(() => expect(onTogglePlaylist).toHaveBeenCalledWith('dQw4w9WgXcQ', 1, true));

    fireEvent.change(screen.getByRole('textbox', { name: 'New playlist name' }), { target: { value: 'Biology' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create playlist' }));
    await waitFor(() => expect(onCreatePlaylist).toHaveBeenCalledWith('dQw4w9WgXcQ', 'Biology'));
  });
  it('links to the video on YouTube in a new tab that cannot reach back into the page', () => {
    renderVideoCard();
    const link = screen.getByRole('link', { name: 'Watch on YouTube (opens in a new tab)' });
    expect(link.getAttribute('href')).toBe('https://www.youtube.com/watch?v=dQw4w9WgXcQ');
    expect(link.getAttribute('target')).toBe('_blank');
    expect(link.getAttribute('rel')).toBe('noopener noreferrer');
  });

  it('copies the video link', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    renderVideoCard();

    fireEvent.click(screen.getByRole('button', { name: 'Copy link' }));
    expect(await screen.findByRole('button', { name: 'Copied' })).toBeTruthy();
    expect(writeText).toHaveBeenCalledWith('https://www.youtube.com/watch?v=dQw4w9WgXcQ');
  });

  it("says so when the browser won't let it copy", async () => {
    // e.g. the page isn't on https, or the user blocked clipboard access
    Object.defineProperty(navigator, 'clipboard', { value: undefined, configurable: true });
    renderVideoCard();

    fireEvent.click(screen.getByRole('button', { name: 'Copy link' }));
    expect(await screen.findByRole('button', { name: "Couldn't copy" })).toBeTruthy();
  });
});
