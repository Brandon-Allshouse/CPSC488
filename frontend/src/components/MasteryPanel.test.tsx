// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { fetchMastery, startCheckpoint, startPlacement, type MasteryOverview, type PlacementOffer, type TopicMastery } from '../api/mastery';
import MasteryPanel, { PLACEMENTS_SHOWN } from './MasteryPanel';

vi.mock('../api/mastery', () => ({
  fetchMastery: vi.fn(), startCheckpoint: vi.fn(), startPlacement: vi.fn(), answerCheckpoint: vi.fn(),
}));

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
  openCheckpoint: null, placements: [],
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
  expect(within(algebra).getByText('2 of 3 right answers')).toBeTruthy();
  expect(within(algebra).getByText('Right answers in 1 of 2 videos')).toBeTruthy();
  // the bar is right answers only
  const bar = within(algebra).getByRole('progressbar');
  expect(bar.getAttribute('value')).toBe('2');
  expect(bar.getAttribute('max')).toBe('3');
  expect(within(algebra).queryByText('(done)')).toBeNull();
  expect(within(algebra).getByText(/Get 1 more right answer/)).toBeTruthy();
  expect(within(algebra).queryByRole('button', { name: 'Take checkpoint' })).toBeNull();
});

it('keeps the bar empty with no right answers even when the videos are there, and ticks the videos', async () => {
  const fresh = structuredClone(overview);
  fresh.subjects[0].topics[0] = topic({ rightAnswers: 0, rightNeeded: 6, videos: 3, videosNeeded: 3, level: 2, nextLevel: 3 });
  vi.mocked(fetchMastery).mockResolvedValue(fresh);
  show();
  await screen.findByRole('region', { name: 'Math' });
  const algebra = topicRow('Algebra 2');
  expect(within(algebra).getByRole('progressbar').getAttribute('value')).toBe('0');
  expect(within(algebra).getByRole('progressbar').getAttribute('max')).toBe('6');
  expect(within(algebra).getByText('0 of 6 right answers')).toBeTruthy();
  const videos = within(algebra).getByText('Right answers in 3 of 3 videos');
  expect(videos.closest('.mastery-videos')!.textContent).toContain('(done)');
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
      id: 9, topicId: 28, topic: 'Calculus', kind: 'level', fromLevel: 3, toLevel: 4, expiresAt: '2026-12-06T12:30:00Z', passMark: 4,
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
  withOpen.openCheckpoint = { id: 9, topicId: 28, topic: 'Calculus', kind: 'level', toLevel: 4, expiresAt: '2026-12-06T12:30:00Z' };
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

function placement(over: Partial<PlacementOffer>): PlacementOffer {
  return {
    topicId: 40, topic: 'Genetics', subject: 'Biology', parent: null, level: 0, toLevel: 2, status: 'ready',
    hint: 'Answer 5 questions from videos in Genetics. Get 4 right to go straight to level 2.', retryAt: null,
    videos: 4, videosNeeded: 3, ...over,
  };
}

function withPlacements(placements: PlacementOffer[]): MasteryOverview {
  return { ...structuredClone(overview), placements };
}

function placementRow(name: string) {
  return within(screen.getByRole('region', { name: 'Already know a topic?' })).getByText(name).closest('li') as HTMLElement;
}

it('offers placements in followed topics and says what a missing one needs', async () => {
  vi.mocked(fetchMastery).mockResolvedValue(withPlacements([
    placement({ topicId: 41, topic: 'Ecology', status: 'needs_videos', videos: 1, hint: 'A placement needs quizzes from 3 videos in Ecology, and only 1 video has one so far.' }),
    placement({}),
  ]));
  show();
  const region = await screen.findByRole('region', { name: 'Already know a topic?' });
  expect(within(region).getByText(/One try a day per topic/)).toBeTruthy();
  // ready ones come first
  expect(within(region).getAllByRole('listitem').map((li) => li.querySelector('p')!.textContent)).toEqual(['Genetics', 'Ecology']);
  expect(within(placementRow('Genetics')).getByText('No level yet')).toBeTruthy();
  expect(within(placementRow('Genetics')).getByRole('button', { name: 'Take placement' })).toBeTruthy();
  expect(within(placementRow('Ecology')).getByText(/only 1 video has one so far/)).toBeTruthy();
  expect(within(placementRow('Ecology')).queryByRole('button')).toBeNull();
});

it('runs a placement in place of the list with its own heading', async () => {
  vi.mocked(fetchMastery).mockResolvedValue(withPlacements([placement({})]));
  vi.mocked(startPlacement).mockResolvedValue({
    resumed: false,
    checkpoint: {
      id: 12, topicId: 40, topic: 'Genetics', kind: 'placement', fromLevel: 0, toLevel: 2, expiresAt: '2026-12-06T12:30:00Z', passMark: 4,
      questions: [{ position: 0, youtubeId: 'video000001', videoTitle: 'DNA basics', question: 'What carries genes?', options: ['a', 'b', 'c', 'd'], answer: null }],
    },
  });
  show();
  await screen.findByRole('region', { name: 'Already know a topic?' });
  fireEvent.click(within(placementRow('Genetics')).getByRole('button', { name: 'Take placement' }));
  expect(startPlacement).toHaveBeenCalledWith(40);
  expect(startCheckpoint).not.toHaveBeenCalled();
  expect(await screen.findByText('What carries genes?')).toBeTruthy();
  expect(screen.getByRole('heading', { name: 'Genetics: placement for level 2' })).toBeTruthy();
});

it('shows why a placement could not start under that topic', async () => {
  vi.mocked(fetchMastery).mockResolvedValue(withPlacements([placement({})]));
  vi.mocked(startPlacement).mockRejectedValue(new ApiError(409, 'Finish your Calculus checkpoint first. It closes in 12 minutes.'));
  show();
  await screen.findByRole('region', { name: 'Already know a topic?' });
  fireEvent.click(within(placementRow('Genetics')).getByRole('button', { name: 'Take placement' }));
  expect((await within(placementRow('Genetics')).findByRole('alert')).textContent).toContain('Finish your Calculus checkpoint first.');
});

it('continues an open placement from the banner', async () => {
  const open = withPlacements([placement({ status: 'open', hint: 'Your Genetics placement is open. Pick up where you left off.' })]);
  open.openCheckpoint = { id: 12, topicId: 40, topic: 'Genetics', kind: 'placement', toLevel: 2, expiresAt: '2026-12-06T12:30:00Z' };
  vi.mocked(fetchMastery).mockResolvedValue(open);
  vi.mocked(startPlacement).mockRejectedValue(new ApiError(409, 'Gone.'));
  show();
  expect(await screen.findByText(/Your Genetics placement is open until/)).toBeTruthy();
  expect(within(placementRow('Genetics')).getByRole('button', { name: 'Continue placement' })).toBeTruthy();
  fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
  expect(startPlacement).toHaveBeenCalledWith(40);
});

it('shows a few placements first and the rest on request', async () => {
  const many = Array.from({ length: PLACEMENTS_SHOWN + 2 }, (_, i) => placement({ topicId: 100 + i, topic: `Topic ${i + 1}` }));
  vi.mocked(fetchMastery).mockResolvedValue(withPlacements(many));
  show();
  const region = await screen.findByRole('region', { name: 'Already know a topic?' });
  expect(within(region).getAllByRole('listitem')).toHaveLength(PLACEMENTS_SHOWN);
  fireEvent.click(within(region).getByRole('button', { name: `Show all ${PLACEMENTS_SHOWN + 2}` }));
  expect(within(region).getAllByRole('listitem')).toHaveLength(PLACEMENTS_SHOWN + 2);
});

it('leaves the placement section out when nothing is on offer', async () => {
  show();
  await screen.findByRole('region', { name: 'Math' });
  expect(screen.queryByRole('region', { name: 'Already know a topic?' })).toBeNull();
});

it('shows placement topic names as plain text', async () => {
  vi.mocked(fetchMastery).mockResolvedValue(withPlacements([placement({ topic: '<i>Odd topic</i>' })]));
  const { container } = show();
  expect(await screen.findByText('<i>Odd topic</i>')).toBeTruthy();
  expect(container.querySelector('i')).toBeNull();
});
