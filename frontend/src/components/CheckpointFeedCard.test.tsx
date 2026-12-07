// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { startCheckpoint, type TopicMastery } from '../api/mastery';
import CheckpointFeedCard, { checkpointCardId } from './CheckpointFeedCard';

vi.mock('../api/mastery', () => ({ startCheckpoint: vi.fn(), answerCheckpoint: vi.fn() }));

const ready: TopicMastery = {
  topicId: 25, topic: 'Algebra 2', parent: null, level: 1, nextLevel: 2, rightAnswers: 3, rightNeeded: 3, videos: 2,
  videosNeeded: 2, status: 'ready', hint: 'Ready.', retryAt: null, needsPractice: false, lastPracticed: null,
};

beforeEach(() => vi.resetAllMocks());
afterEach(cleanup);

it('says which topic is ready and what passing gets', () => {
  const { container } = render(<CheckpointFeedCard topic={ready} />);
  expect(screen.getByRole('heading', { name: 'Checkpoint ready: Algebra 2' })).toBeTruthy();
  expect(screen.getByText(/Get 4 right to reach level 2/)).toBeTruthy();
  expect(screen.getByText('Level 1 → 2')).toBeTruthy();
  expect(container.querySelector(`#${checkpointCardId(ready)}`)?.classList.contains('video-card')).toBe(true);
});

it('runs the checkpoint right in the card', async () => {
  vi.mocked(startCheckpoint).mockResolvedValue({
    resumed: false,
    checkpoint: {
      id: 9, topicId: 25, topic: 'Algebra 2', kind: 'level', fromLevel: 1, toLevel: 2, expiresAt: '2026-12-06T12:30:00Z', passMark: 4,
      questions: [{ position: 0, youtubeId: 'video000001', videoTitle: 'Quadratics', question: 'What does k shift?', options: ['Left', 'Up', 'Right', 'Down'], answer: null }],
    },
  });
  render(<CheckpointFeedCard topic={ready} />);
  fireEvent.click(screen.getByRole('button', { name: 'Take checkpoint' }));
  expect(startCheckpoint).toHaveBeenCalledWith(25);
  expect(await screen.findByText('What does k shift?')).toBeTruthy();
  expect(screen.getByText('Question 1 of 1')).toBeTruthy();
});

it('offers to continue an open one', () => {
  render(<CheckpointFeedCard topic={{ ...ready, status: 'open' }} />);
  expect(screen.getByRole('button', { name: 'Continue checkpoint' })).toBeTruthy();
  expect(screen.getByText(/still open/)).toBeTruthy();
});

it('shows the backend message when it can’t start', async () => {
  vi.mocked(startCheckpoint).mockRejectedValue(new ApiError(409, 'Finish your Calculus checkpoint first. It closes in 12 minutes.'));
  render(<CheckpointFeedCard topic={ready} />);
  fireEvent.click(screen.getByRole('button', { name: 'Take checkpoint' }));
  expect((await screen.findByRole('alert')).textContent).toBe('Finish your Calculus checkpoint first. It closes in 12 minutes.');
});

it('asks to log in again when the session ended', async () => {
  vi.mocked(startCheckpoint).mockRejectedValue(new ApiError(401, 'Not logged in.'));
  render(<CheckpointFeedCard topic={ready} />);
  fireEvent.click(screen.getByRole('button', { name: 'Take checkpoint' }));
  expect((await screen.findByRole('alert')).textContent).toContain('Log in again');
});

it('shows a typed topic name as plain text', () => {
  const { container } = render(<CheckpointFeedCard topic={{ ...ready, topic: '<i>Black Holes</i>' }} />);
  expect(screen.getByRole('heading', { name: 'Checkpoint ready: <i>Black Holes</i>' })).toBeTruthy();
  expect(container.querySelector('i')).toBeNull();
});
