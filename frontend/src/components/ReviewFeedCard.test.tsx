// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { retryMissedQuestion, type DueQuestion, type RetryResult } from '../api/missedQuestions';
import ReviewFeedCard, { reviewCardId } from './ReviewFeedCard';

vi.mock('../api/missedQuestions', () => ({ retryMissedQuestion: vi.fn() }));

const question: DueQuestion = {
  youtubeId: 'video000001',
  videoTitle: 'Photosynthesis basics',
  creator: 'Test Channel',
  questionIndex: 2,
  question: 'What do plants use?',
  options: ['Sand', 'Sunlight', 'Salt', 'Rocks'],
  yourChoice: 2,
  missedAt: '2026-12-01T12:00:00Z',
  misses: 0,
};

const inThreeDays = () => new Date(Date.now() + 3 * 24 * 60 * 60 * 1000).toISOString();
const right: RetryResult = { correct: true, answerIndex: 1, explanation: 'Photosynthesis uses sunlight.', cleared: true, dueAt: null };

const onOpenVideo = vi.fn();
const option = (name: RegExp) => screen.getByRole('button', { name });

beforeEach(() => vi.resetAllMocks());
afterEach(cleanup);

describe('ReviewFeedCard', () => {
  it('shows the question, its options and the video it came from, but no answer', () => {
    render(<ReviewFeedCard question={question} onOpenVideo={onOpenVideo} />);
    const card = screen.getByRole('article', { name: 'Review' });
    expect(card.id).toBe(reviewCardId(question));
    expect(card.id).toBe('review-video000001-2');
    expect(card.classList.contains('video-card')).toBe(true);
    expect(screen.getByText('What do plants use?')).toBeTruthy();
    expect(screen.getAllByRole('button', { name: /Sand|Sunlight|Salt|Rocks/ })).toHaveLength(4);
    expect(screen.getByText('Photosynthesis basics')).toBeTruthy();
    expect(card.querySelector('img')?.getAttribute('src')).toBe('https://i.ytimg.com/vi/video000001/mqdefault.jpg');
    // the first wrong pick is marked, the right one isn't
    expect(option(/Salt/).textContent).toContain('Your first answer');
    expect(screen.queryByLabelText('Correct answer')).toBeNull();
  });

  it('opens the video in the feed', () => {
    render(<ReviewFeedCard question={question} onOpenVideo={onOpenVideo} />);
    fireEvent.click(screen.getByRole('button', { name: /Photosynthesis basics/ }));
    expect(onOpenVideo).toHaveBeenCalledWith({ youtubeId: 'video000001', title: 'Photosynthesis basics', creator: 'Test Channel' });
  });

  it('clears the question on a right answer', async () => {
    vi.mocked(retryMissedQuestion).mockResolvedValue(right);
    render(<ReviewFeedCard question={question} onOpenVideo={onOpenVideo} />);
    fireEvent.click(option(/Sunlight/));
    expect(await screen.findByText('Cleared.')).toBeTruthy();
    expect(retryMissedQuestion).toHaveBeenCalledWith('video000001', 2, 1);
    expect(screen.getByText(/Photosynthesis uses sunlight\./)).toBeTruthy();
    expect(screen.getByLabelText('Correct answer')).toBeTruthy();
    expect(screen.queryByText(/comes back/)).toBeNull();
    // one answer per card
    expect(option(/Rocks/)).toHaveProperty('disabled', true);
  });

  it('shows the right answer and when it comes back after a wrong one', async () => {
    vi.mocked(retryMissedQuestion).mockResolvedValue({ ...right, correct: false, cleared: false, dueAt: inThreeDays() });
    render(<ReviewFeedCard question={question} onOpenVideo={onOpenVideo} />);
    fireEvent.click(option(/Rocks/));
    expect(await screen.findByText('Not quite.')).toBeTruthy();
    expect(screen.getByText(/It comes back in your feed in 3 days\./)).toBeTruthy();
    expect(screen.getByLabelText('Correct answer')).toBeTruthy();
    expect(screen.getByLabelText('Your answer')).toBeTruthy();
  });

  it('sends one answer on a double click', async () => {
    let finish!: (result: RetryResult) => void;
    vi.mocked(retryMissedQuestion).mockReturnValue(new Promise((resolve) => { finish = resolve; }));
    render(<ReviewFeedCard question={question} onOpenVideo={onOpenVideo} />);
    fireEvent.click(option(/Sunlight/));
    fireEvent.click(option(/Sunlight/));
    fireEvent.click(option(/Rocks/));
    expect(retryMissedQuestion).toHaveBeenCalledTimes(1);
    finish(right);
    expect(await screen.findByText('Cleared.')).toBeTruthy();
  });

  it('says so when the question is already cleared, and lets other errors try again', async () => {
    vi.mocked(retryMissedQuestion).mockRejectedValueOnce(new ApiError(404, "That question isn't in your review list."));
    render(<ReviewFeedCard question={question} onOpenVideo={onOpenVideo} />);
    fireEvent.click(option(/Sunlight/));
    expect((await screen.findByRole('alert')).textContent).toBe('This question is already cleared, or its quiz changed. Scroll on.');

    vi.mocked(retryMissedQuestion).mockRejectedValueOnce(new ApiError(429, 'You are answering too fast.'));
    fireEvent.click(option(/Sunlight/));
    expect(await screen.findByText('You are answering too fast.')).toBeTruthy();
    expect(option(/Sunlight/)).toHaveProperty('disabled', false);
  });

  it('asks to log in again when the session ended', async () => {
    vi.mocked(retryMissedQuestion).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    render(<ReviewFeedCard question={question} onOpenVideo={onOpenVideo} />);
    fireEvent.click(option(/Sunlight/));
    expect(await screen.findByText('Your session ended. Log in again to review.')).toBeTruthy();
  });

  it('shows a missed true/false statement as two buttons', async () => {
    vi.mocked(retryMissedQuestion).mockResolvedValue({ ...right, answerIndex: 1 });
    render(<ReviewFeedCard question={{ ...question, type: 'true_false', question: 'Plants use sand.', options: ['True', 'False'], yourChoice: 0 }} onOpenVideo={onOpenVideo} />);
    expect(screen.getByRole('group', { name: 'True or false' }).querySelectorAll('button')).toHaveLength(2);
    expect(option(/^True/).textContent).toContain('Your first answer');
    fireEvent.click(option(/^False/));
    expect(retryMissedQuestion).toHaveBeenCalledWith('video000001', 2, 1);
    expect(await screen.findByText('Cleared.')).toBeTruthy();
  });

  it('fills the blank of a missed fill-in-the-blank question once answered', async () => {
    vi.mocked(retryMissedQuestion).mockResolvedValue(right);
    const { container } = render(
      <ReviewFeedCard question={{ ...question, type: 'fill_blank', question: 'Plants use ____ to make food.' }} onOpenVideo={onOpenVideo} />,
    );
    expect(screen.getByRole('group', { name: 'Word bank' })).toBeTruthy();
    expect(container.querySelector('.quiz-blank')?.textContent).toContain('blank');
    fireEvent.click(option(/Sunlight/));
    await screen.findByText('Cleared.');
    expect(container.querySelector('.quiz-blank')?.textContent).toBe('Sunlight');
  });

  it('renders LLM and YouTube text as plain text', async () => {
    const sneaky = '<img src=x onerror="alert(1)">';
    vi.mocked(retryMissedQuestion).mockResolvedValue({ ...right, explanation: sneaky });
    const { container } = render(
      <ReviewFeedCard question={{ ...question, videoTitle: sneaky, question: sneaky, options: [sneaky, 'b', 'c', 'd'] }} onOpenVideo={onOpenVideo} />,
    );
    expect(screen.getAllByText(sneaky).length).toBe(3);
    fireEvent.click(option(/^b/));
    await screen.findByText('Cleared.');
    // only the thumbnail is an image
    expect(container.querySelectorAll('img')).toHaveLength(1);
    expect(container.querySelector('[onerror]')).toBeNull();
  });
});
