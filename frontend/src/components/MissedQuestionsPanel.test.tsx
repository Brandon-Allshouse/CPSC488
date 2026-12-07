// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { fetchMissedQuestions, retryMissedQuestion, type MissedQuestions, type RetryResult } from '../api/missedQuestions';
import MissedQuestionsPanel from './MissedQuestionsPanel';

vi.mock('../api/missedQuestions', () => ({ fetchMissedQuestions: vi.fn(), retryMissedQuestion: vi.fn() }));
const openVideo = vi.fn();
const expire = vi.fn();
const list: MissedQuestions = {
  total: 3,
  due: 3,
  topics: [
    {
      topicId: 7, topic: 'Algebra 2', subject: 'Math',
      questions: [
        { youtubeId: 'video000001', videoTitle: 'Quadratics in 60 seconds', creator: 'Test Channel', questionIndex: 0, question: 'What is the vertex form?', options: ['a(x-h)^2+k', 'ax+b', 'x^2', 'ab'], yourChoice: 1, missedAt: '2026-11-20T12:00:00Z', dueAt: '2026-11-20T12:10:00Z', due: true },
        { youtubeId: 'video000001', videoTitle: 'Quadratics in 60 seconds', creator: 'Test Channel', questionIndex: 2, question: 'What does k shift?', options: ['Left', 'Up', 'Right', 'Nothing'], yourChoice: 0, missedAt: '2026-11-20T12:00:00Z', dueAt: '2026-11-20T12:10:00Z', due: true },
      ],
    },
    {
      topicId: 9, topic: 'Study tips', subject: null,
      questions: [
        { youtubeId: 'video000002', videoTitle: 'Spaced repetition', creator: 'Test Channel', questionIndex: 1, question: 'When should you review?', options: ['Never', 'Right before bed', 'After a gap', 'Only once'], yourChoice: 3, missedAt: '2026-11-21T12:00:00Z', dueAt: '2026-11-21T12:10:00Z', due: true },
      ],
    },
  ],
};
const right: RetryResult = { correct: true, answerIndex: 0, explanation: 'Vertex form shows the turning point.', cleared: true, dueAt: null };
const wrong: RetryResult = { correct: false, answerIndex: 0, explanation: 'Vertex form shows the turning point.', cleared: false, dueAt: '2026-11-21T10:00:00Z' };

beforeEach(() => {
  vi.resetAllMocks();
  vi.mocked(fetchMissedQuestions).mockResolvedValue(structuredClone(list));
});
afterEach(cleanup);
function show() { return render(<MissedQuestionsPanel onOpenVideo={openVideo} onSessionExpired={expire} />); }
function question(text: string | RegExp) { return screen.getByRole('group', { name: text }); }
function toReview() { return screen.getByText('To review').parentElement!.textContent; }

it('groups questions under topic headings in server order', async () => {
  show();
  await screen.findByText('What is the vertex form?');
  const headings = screen.getAllByRole('heading', { level: 3 }).map((heading) => heading.textContent);
  expect(headings).toEqual(['Algebra 2 · Math2', 'Study tips1']);
  expect(toReview()).toContain('3');
  expect(screen.getByText(/Retries don't change your points/)).toBeTruthy();
});

it('shows just the topic name when there is no subject', async () => {
  show();
  const heading = await screen.findByRole('heading', { name: /Study tips/ });
  expect(heading.textContent).not.toContain('·');
});

it('marks the answer you picked the first time', async () => {
  show();
  await screen.findByText('What is the vertex form?');
  const first = within(question('What is the vertex form?')).getByRole('button', { name: /ax\+b/ });
  expect(within(first).getByText('Your first answer')).toBeTruthy();
  expect(within(question('What is the vertex form?')).getAllByText('Your first answer')).toHaveLength(1);
});

it('shows true/false and fill-in-the-blank questions their own way', async () => {
  const typed = structuredClone(list);
  typed.topics[0].questions[0] = { ...typed.topics[0].questions[0], type: 'true_false', question: 'The vertex form shows the turning point.', options: ['True', 'False'], yourChoice: 1 };
  typed.topics[0].questions[1] = { ...typed.topics[0].questions[1], type: 'fill_blank', question: 'k shifts the graph ____.' };
  vi.mocked(fetchMissedQuestions).mockResolvedValue(typed);
  vi.mocked(retryMissedQuestion).mockResolvedValue({ ...wrong, answerIndex: 1 });
  const { container } = show();
  await screen.findByText('The vertex form shows the turning point.');
  const trueFalse = question('The vertex form shows the turning point.');
  expect(within(trueFalse).getByRole('group', { name: 'True or false' }).querySelectorAll('button')).toHaveLength(2);
  expect(within(trueFalse).getByRole('button', { name: /False/ }).textContent).toContain('Your first answer');

  const blank = question(/k shifts the graph/);
  expect(within(blank).getByRole('group', { name: 'Word bank' })).toBeTruthy();
  fireEvent.click(within(blank).getByRole('button', { name: /^Left/ }));
  expect(retryMissedQuestion).toHaveBeenCalledWith('video000001', 2, 0);
  await screen.findByText('Not quite.');
  const filled = container.querySelector('.quiz-blank');
  expect(filled?.querySelector('s')?.textContent).toBe('Left');
  expect(filled?.textContent).toContain('Up');
});

it('opens the video in the feed from its title', async () => {
  show();
  fireEvent.click(await screen.findByRole('button', { name: 'Spaced repetition' }));
  expect(openVideo).toHaveBeenCalledWith({ youtubeId: 'video000002', title: 'Spaced repetition', creator: 'Test Channel' });
});

it('clears a question after a right retry and removes it on Next', async () => {
  vi.mocked(retryMissedQuestion).mockResolvedValue(right);
  show();
  await screen.findByText('What is the vertex form?');
  fireEvent.click(within(question('What is the vertex form?')).getByRole('button', { name: /a\(x-h\)/ }));
  expect(retryMissedQuestion).toHaveBeenCalledWith('video000001', 0, 0);
  expect(await screen.findByText('Cleared.')).toBeTruthy();
  expect(screen.getByText('Vertex form shows the turning point.')).toBeTruthy();
  expect(within(question('What is the vertex form?')).getByLabelText('Correct answer')).toBeTruthy();
  expect(toReview()).toContain('2');

  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  expect(screen.queryByText('What is the vertex form?')).toBeNull();
  expect(toReview()).toContain('2');
  expect(document.activeElement).toBe(question('What does k shift?'));
});

it('keeps a question with the explanation after a wrong retry', async () => {
  vi.mocked(retryMissedQuestion).mockResolvedValue(wrong);
  show();
  await screen.findByText('What is the vertex form?');
  fireEvent.click(within(question('What is the vertex form?')).getByRole('button', { name: /^x\^2/ }));
  expect(await screen.findByText('Not quite.')).toBeTruthy();
  expect(screen.getByText(/stays on your list/)).toBeTruthy();
  expect(within(question('What is the vertex form?')).getByLabelText('Correct answer')).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Next' })).toBeNull();
  expect(toReview()).toContain('3');
});

it('says when a wrong retry brings the question back to the feed', async () => {
  // the same schedule as the feed's Review cards: a wrong retry here pushes it back too
  vi.mocked(retryMissedQuestion).mockResolvedValue({ ...wrong, dueAt: new Date(Date.now() + 24 * 60 * 60 * 1000).toISOString() });
  show();
  await screen.findByText('What is the vertex form?');
  fireEvent.click(within(question('What is the vertex form?')).getByRole('button', { name: /^x\^2/ }));
  expect(await screen.findByText(/stays on your list and comes back in your feed tomorrow\./)).toBeTruthy();
});

it('sends only one retry when an option is double-clicked', async () => {
  let finish!: (result: RetryResult) => void;
  vi.mocked(retryMissedQuestion).mockImplementation(() => new Promise((resolve) => { finish = resolve; }));
  show();
  await screen.findByText('What is the vertex form?');
  const option = within(question('What is the vertex form?')).getByRole('button', { name: /a\(x-h\)/ });
  fireEvent.click(option);
  fireEvent.click(option);
  fireEvent.click(within(question('What does k shift?')).getByRole('button', { name: /Up/ }));
  expect(retryMissedQuestion).toHaveBeenCalledTimes(1);
  expect((within(question('What does k shift?')).getByRole('button', { name: /Up/ }) as HTMLButtonElement).disabled).toBe(true);
  await act(async () => { finish(right); });
  expect(await screen.findByText('Cleared.')).toBeTruthy();
});

it('treats a 404 as already cleared and reloads the list', async () => {
  const after = structuredClone(list);
  after.topics[0].questions.shift();
  after.total = 2;
  vi.mocked(fetchMissedQuestions).mockResolvedValueOnce(structuredClone(list)).mockResolvedValueOnce(after);
  vi.mocked(retryMissedQuestion).mockRejectedValue(new ApiError(404, 'That question is not on your list.'));
  show();
  await screen.findByText('What is the vertex form?');
  fireEvent.click(within(question('What is the vertex form?')).getByRole('button', { name: /a\(x-h\)/ }));
  expect(await screen.findByText('That question was already cleared. Your list is up to date.')).toBeTruthy();
  expect(screen.queryByText('What is the vertex form?')).toBeNull();
  await waitFor(() => expect(fetchMissedQuestions).toHaveBeenCalledTimes(2));
  expect(toReview()).toContain('2');
});

it('shows the rate limit message and lets you try again', async () => {
  vi.mocked(retryMissedQuestion).mockRejectedValueOnce(new ApiError(429, 'Too many answers. Wait a minute and try again.'));
  show();
  await screen.findByText('What is the vertex form?');
  const option = within(question('What is the vertex form?')).getByRole('button', { name: /a\(x-h\)/ });
  fireEvent.click(option);
  expect((await screen.findByRole('alert')).textContent).toBe('Too many answers. Wait a minute and try again.');
  expect((option as HTMLButtonElement).disabled).toBe(false);
});

it('sends you to sign in when the session has expired', async () => {
  vi.mocked(retryMissedQuestion).mockRejectedValue(new ApiError(401, 'Not logged in.'));
  show();
  await screen.findByText('What is the vertex form?');
  fireEvent.click(within(question('What is the vertex form?')).getByRole('button', { name: /a\(x-h\)/ }));
  await waitFor(() => expect(expire).toHaveBeenCalledOnce());
});

it('sends you to sign in when the list load gets a 401', async () => {
  vi.mocked(fetchMissedQuestions).mockRejectedValue(new ApiError(401, 'Not logged in.'));
  show();
  await waitFor(() => expect(expire).toHaveBeenCalledOnce());
  expect(screen.queryByRole('alert')).toBeNull();
});

it('shows a friendly empty state when nothing was missed', async () => {
  vi.mocked(fetchMissedQuestions).mockResolvedValue({ total: 0, due: 0, topics: [] });
  show();
  expect(await screen.findByText("Nothing to review. Questions you miss in the feed's quizzes show up here.")).toBeTruthy();
  expect(toReview()).toContain('0');
});

it('shows a loading message until the list arrives', async () => {
  let finish!: (value: MissedQuestions) => void;
  vi.mocked(fetchMissedQuestions).mockImplementation(() => new Promise((resolve) => { finish = resolve; }));
  show();
  expect(screen.getByRole('status').textContent).toContain('Loading your missed questions');
  await act(async () => { finish(structuredClone(list)); });
  expect(screen.queryByText(/Loading your missed questions/)).toBeNull();
});

it('shows a load error with a Retry button that works', async () => {
  vi.mocked(fetchMissedQuestions).mockRejectedValueOnce(new ApiError(500, 'Something went wrong on our end.'));
  show();
  expect((await screen.findByRole('alert')).textContent).toContain('Something went wrong on our end.');
  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
  expect(await screen.findByText('What is the vertex form?')).toBeTruthy();
  expect(screen.queryByRole('alert')).toBeNull();
});

it('renders LLM and YouTube text as plain text, never HTML', async () => {
  const sneaky = '<img src=x onerror="alert(1)">';
  vi.mocked(fetchMissedQuestions).mockResolvedValue({
    total: 1,
    due: 1,
    topics: [{ topicId: 1, topic: sneaky, subject: sneaky, questions: [
      { youtubeId: 'video000003', videoTitle: sneaky, creator: sneaky, questionIndex: 0, question: sneaky, options: [sneaky, 'b', 'c', 'd'], yourChoice: 1, missedAt: '2026-11-20T12:00:00Z', dueAt: '2026-11-20T12:10:00Z', due: true },
    ] }],
  });
  vi.mocked(retryMissedQuestion).mockResolvedValue({ correct: false, answerIndex: 0, explanation: sneaky, cleared: false, dueAt: '2026-11-21T10:00:00Z' });
  const { container } = show();
  expect((await screen.findAllByText(sneaky, { exact: false })).length).toBeGreaterThan(0);
  fireEvent.click(screen.getByRole('button', { name: /^c/ }));
  await screen.findByText('Not quite.');
  expect(container.querySelector('img')).toBeNull();
  expect(container.textContent).toContain(sneaky);
});

it('retries the last question of a 5-question quiz by its own number', async () => {
  // quizzes have up to 5 questions now, so a miss can be question 4 (counting from 0)
  const fifth = structuredClone(list);
  fifth.topics[1].questions[0].questionIndex = 4;
  vi.mocked(fetchMissedQuestions).mockResolvedValue(fifth);
  vi.mocked(retryMissedQuestion).mockResolvedValue({ ...right, answerIndex: 2 });
  show();
  await screen.findByText('When should you review?');
  fireEvent.click(within(question('When should you review?')).getByRole('button', { name: /After a gap/ }));
  expect(retryMissedQuestion).toHaveBeenCalledWith('video000002', 4, 2);
  expect(await screen.findByText('Cleared.')).toBeTruthy();
});

// The first question is due; the other two come back later (tomorrow, and in a few minutes).
function partlyDue(): MissedQuestions {
  const mixed = structuredClone(list);
  mixed.due = 1;
  mixed.topics[0].questions[1].due = false;
  mixed.topics[0].questions[1].dueAt = new Date(Date.now() + 24 * 60 * 60 * 1000).toISOString();
  mixed.topics[1].questions[0].due = false;
  mixed.topics[1].questions[0].dueAt = new Date(Date.now() + 5 * 60 * 1000).toISOString();
  return mixed;
}
function filterButton(name: RegExp) { return screen.getByRole('button', { name }); }

it('starts on the questions due now, with counts for both filters', async () => {
  vi.mocked(fetchMissedQuestions).mockResolvedValue(partlyDue());
  show();
  await screen.findByText('What is the vertex form?');
  expect(filterButton(/^Due now \(1\)$/).getAttribute('aria-pressed')).toBe('true');
  expect(filterButton(/^All \(3\)$/).getAttribute('aria-pressed')).toBe('false');
  expect(screen.queryByText('What does k shift?')).toBeNull();
  expect(screen.queryByText('When should you review?')).toBeNull();
  // only the topic with something due is listed, with its due count
  expect(screen.getAllByRole('heading', { level: 3 }).map((heading) => heading.textContent)).toEqual(['Algebra 2 · Math1']);
});

it('shows every question under All and says when the not-due ones come back', async () => {
  vi.mocked(fetchMissedQuestions).mockResolvedValue(partlyDue());
  show();
  await screen.findByText('What is the vertex form?');
  fireEvent.click(filterButton(/^All \(3\)$/));
  expect(filterButton(/^All \(3\)$/).getAttribute('aria-pressed')).toBe('true');
  expect(within(question('What does k shift?')).getByText(/Comes back/).textContent).toBe('Comes back tomorrow');
  expect(within(question('When should you review?')).getByText(/Comes back/).textContent).toBe('Comes back in a few minutes');
  expect(within(question('What is the vertex form?')).getByText('Due now')).toBeTruthy();
});

it('starts on All when nothing is due yet', async () => {
  const later = partlyDue();
  later.due = 0;
  later.topics[0].questions[0].due = false;
  vi.mocked(fetchMissedQuestions).mockResolvedValue(later);
  show();
  await screen.findByText('What is the vertex form?');
  expect(filterButton(/^All \(3\)$/).getAttribute('aria-pressed')).toBe('true');
  // picking "Due now" says so, and offers the way back
  fireEvent.click(filterButton(/^Due now \(0\)$/));
  expect(screen.getByText(/Nothing is due right now/)).toBeTruthy();
  fireEvent.click(screen.getByRole('button', { name: 'Show all 3' }));
  expect(screen.getByText('What does k shift?')).toBeTruthy();
});

it('still lets you retry a question that is not due yet from All', async () => {
  vi.mocked(fetchMissedQuestions).mockResolvedValue(partlyDue());
  vi.mocked(retryMissedQuestion).mockResolvedValue({ ...right, answerIndex: 1 });
  show();
  await screen.findByText('What is the vertex form?');
  fireEvent.click(filterButton(/^All \(3\)$/));
  fireEvent.click(within(question('What does k shift?')).getByRole('button', { name: /Up/ }));
  expect(retryMissedQuestion).toHaveBeenCalledWith('video000001', 2, 1);
  expect(await screen.findByText('Cleared.')).toBeTruthy();
  expect(filterButton(/^All \(2\)$/)).toBeTruthy();
});

it('takes an answered question out of the due count but keeps it on screen', async () => {
  vi.mocked(fetchMissedQuestions).mockResolvedValue(partlyDue());
  vi.mocked(retryMissedQuestion).mockResolvedValue(wrong);
  show();
  await screen.findByText('What is the vertex form?');
  fireEvent.click(within(question('What is the vertex form?')).getByRole('button', { name: /^x\^2/ }));
  expect(await screen.findByText('Not quite.')).toBeTruthy();
  expect(filterButton(/^Due now \(0\)$/).getAttribute('aria-pressed')).toBe('true');
  expect(screen.getByText('What is the vertex form?')).toBeTruthy();
});
