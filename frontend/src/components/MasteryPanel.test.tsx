// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { fetchMastery, startCheckpoint, type MasteryOverview, type TopicMastery } from '../api/mastery';
import MasteryPanel from './MasteryPanel';

vi.mock('../api/mastery', () => ({ fetchMastery: vi.fn(), startCheckpoint: vi.fn(), answerCheckpoint: vi.fn() }));

function topic(over: Partial<TopicMastery>): TopicMastery {
  return {
    topicId: 25, topic: 'Algebra 2', parent: null, level: 1, nextLevel: 2, rightAnswers: 2, rightNeeded: 3, videos: 1,
    videosNeeded: 2, status: 'locked', hint: 'Get 1 more right answer to unlock the level 2 checkpoint.', retryAt: null,
    needsPractice: false, lastPracticed: '2026-12-01T12:00:00Z', ...over,
  };
}

const overview: MasteryOverview = {
  maxLevel: 5,
  summary: { topics: 4, atLevelTwo: 2, ready: 1, needsPractice: 1 },
  openCheckpoint: null,
  subjects: [
    {
      subjectId: 1, subject: 'Math', topicsAtLevelTwo: 1,
      own: topic({ topicId: 1, topic: 'Math', level: 2, nextLevel: 3, rightNeeded: 6, videosNeeded: 3 }),
      topics: [
        topic({}),
        topic({ topicId: 28, topic: 'Calculus', level: 3, nextLevel: 4, rightAnswers: 9, rightNeeded: 9, videos: 4, videosNeeded: 4, status: 'ready', hint: 'Your level 4 checkpoint is ready.', needsPractice: true }),
      ],
    },
    {
      subjectId: 30, subject: 'Cybersecurity', own: null, topicsAtLevelTwo: 0,
      topics: [topic({ topicId: 50, topic: 'CISSP', parent: 'Security Certifications', level: 5, nextLevel: null, status: 'top', hint: "You've reached the top level." })],
    },
  ],
};

const expire = vi.fn();
beforeEach(() => {
  vi.resetAllMocks();
  vi.mocked(fetchMastery).mockResolvedValue(structuredClone(overview));
});
afterEach(cleanup);

function show() {
  return render(<MasteryPanel onSessionExpired={expire} />);
}

function topicRow(name: string) {
  return screen.getByText(name).closest('li') as HTMLElement;
}

it('shows each subject with its topics, levels and progress', async () => {
  show();
  const math = await screen.findByRole('region', { name: 'Math' });
  expect(within(math).getByText('1 of 2 topics at level 2 or higher')).toBeTruthy();
  expect(within(math).getByText('Math (general)')).toBeTruthy();
  const algebra = topicRow('Algebra 2');
  expect(within(algebra).getByText('Level 1 of 5')).toBeTruthy();
  expect(within(algebra).getByText('2 of 3 right answers · 1 of 2 videos')).toBeTruthy();
  const bar = within(algebra).getByRole('progressbar');
  expect(bar.getAttribute('value')).toBe('3');
  expect(bar.getAttribute('max')).toBe('5');
  expect(within(algebra).getByText(/Get 1 more right answer/)).toBeTruthy();
  expect(within(algebra).queryByRole('button', { name: 'Take checkpoint' })).toBeNull();
});

it('shows the totals as tiles', async () => {
  show();
  await screen.findByRole('region', { name: 'Math' });
  const tiles = screen.getByLabelText('Mastery totals');
  expect(within(tiles).getByText('Checkpoints ready').parentElement!.textContent).toContain('1');
  expect(within(tiles).getByText('Level 2 or higher').parentElement!.textContent).toContain('2');
});

it('marks ready checkpoints, topics that need practice and the top level', async () => {
  show();
  await screen.findByRole('region', { name: 'Math' });
  const calculus = topicRow('Calculus');
  expect(within(calculus).getByText('Checkpoint ready')).toBeTruthy();
  expect(within(calculus).getByText('Needs practice')).toBeTruthy();
  const cissp = topicRow('CISSP · Security Certifications');
  expect(within(cissp).getByText('Top level')).toBeTruthy();
  expect(within(cissp).queryByRole('progressbar')).toBeNull();
});

it('takes a checkpoint in place of the list and reloads after', async () => {
  vi.mocked(startCheckpoint).mockResolvedValue({
    resumed: false,
    checkpoint: {
      id: 9, topicId: 28, topic: 'Calculus', fromLevel: 3, toLevel: 4, expiresAt: '2026-12-06T12:30:00Z', passMark: 4,
      questions: [{ position: 0, youtubeId: 'video000001', videoTitle: 'Limits', question: 'What is a limit?', options: ['a', 'b', 'c', 'd'], answer: null }],
    },
  });
  show();
  await screen.findByRole('region', { name: 'Math' });
  fireEvent.click(within(topicRow('Calculus')).getByRole('button', { name: 'Take checkpoint' }));
  expect(startCheckpoint).toHaveBeenCalledWith(28);
  expect(await screen.findByText('What is a limit?')).toBeTruthy();
  expect(screen.getByRole('heading', { name: 'Calculus: level 4 checkpoint' })).toBeTruthy();

  fireEvent.click(screen.getByRole('button', { name: /Back to Mastery/ }));
  expect(await screen.findByRole('region', { name: 'Math' })).toBeTruthy();
  expect(fetchMastery).toHaveBeenCalledTimes(2);
});

it('shows why a checkpoint could not start', async () => {
  vi.mocked(startCheckpoint).mockRejectedValue(new ApiError(409, 'You can try the level 4 checkpoint again in 40 minutes.'));
  show();
  await screen.findByRole('region', { name: 'Math' });
  fireEvent.click(within(topicRow('Calculus')).getByRole('button', { name: 'Take checkpoint' }));
  expect((await within(topicRow('Calculus')).findByRole('alert')).textContent).toContain('again in 40 minutes');
});

it('offers to continue an open checkpoint', async () => {
  const withOpen = structuredClone(overview);
  withOpen.openCheckpoint = { id: 9, topicId: 28, topic: 'Calculus', toLevel: 4, expiresAt: '2026-12-06T12:30:00Z' };
  withOpen.subjects[0].topics[1].status = 'open';
  vi.mocked(fetchMastery).mockResolvedValue(withOpen);
  show();
  expect(await screen.findByText(/Your Calculus checkpoint for level 4 is open until/)).toBeTruthy();
  expect(within(topicRow('Calculus')).getByRole('button', { name: 'Continue checkpoint' })).toBeTruthy();
});

it('says how to get a first level when there are none', async () => {
  vi.mocked(fetchMastery).mockResolvedValue({ ...overview, summary: { topics: 0, atLevelTwo: 0, ready: 0, needsPractice: 0 }, subjects: [] });
  show();
  expect(await screen.findByText(/No levels yet/)).toBeTruthy();
});

it('shows a load error with Try again', async () => {
  vi.mocked(fetchMastery).mockRejectedValueOnce(new Error('Could not reach the server.'));
  show();
  expect((await screen.findByRole('alert')).textContent).toContain('Could not reach the server.');
  fireEvent.click(screen.getByRole('button', { name: /Try again/ }));
  expect(await screen.findByRole('region', { name: 'Math' })).toBeTruthy();
});

it('sends an expired session back to log in', async () => {
  vi.mocked(fetchMastery).mockRejectedValue(new ApiError(401, 'Not logged in.'));
  show();
  await vi.waitFor(() => expect(expire).toHaveBeenCalledOnce());
});

it('shows topic names as plain text', async () => {
  const odd = structuredClone(overview);
  odd.subjects[0].topics[0].topic = '<b>Bold topic</b>';
  vi.mocked(fetchMastery).mockResolvedValue(odd);
  const { container } = show();
  expect(await screen.findByText('<b>Bold topic</b>')).toBeTruthy();
  expect(container.querySelector('b')).toBeNull();
});
