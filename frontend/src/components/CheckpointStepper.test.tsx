// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { answerCheckpoint, type Checkpoint, type CheckpointAnswerResult } from '../api/mastery';
import CheckpointStepper, { resultText } from './CheckpointStepper';

vi.mock('../api/mastery', () => ({ answerCheckpoint: vi.fn() }));

const options = ['Left', 'Up', 'Right', 'Down'];
function checkpoint(count = 5): Checkpoint {
  return {
    id: 9, topicId: 25, topic: 'Algebra 2', kind: 'level', fromLevel: 1, toLevel: 2, expiresAt: '2026-12-06T12:30:00Z', passMark: 4,
    questions: Array.from({ length: count }, (_, i) => ({
      position: i, youtubeId: `video00000${i}`, videoTitle: `Quadratics part ${i + 1}`,
      question: `What does k shift in part ${i + 1}?`, options, answer: null,
    })),
  };
}

function result(over: Partial<CheckpointAnswerResult>): CheckpointAnswerResult {
  return {
    dropped: false, correct: true, answerIndex: 1, explanation: 'k moves the graph up.', total: 5, answered: 1, right: 1,
    finished: false, result: null, level: 1, ...over,
  };
}

const close = vi.fn();
const finished = vi.fn();
beforeEach(() => vi.resetAllMocks());
afterEach(cleanup);

function show(cp = checkpoint()) {
  return render(<CheckpointStepper checkpoint={cp} onClose={close} onFinished={finished} closeLabel="Back to Mastery" />);
}

it('shows one question at a time with where it came from, and no answer yet', () => {
  show();
  expect(screen.getByText('Question 1 of 5')).toBeTruthy();
  expect(screen.getByText('What does k shift in part 1?')).toBeTruthy();
  expect(screen.getByText('From: Quadratics part 1')).toBeTruthy();
  expect(screen.getByText(/Answered 0 of 5 · 4 right to pass/)).toBeTruthy();
  expect(screen.queryByLabelText('Correct answer')).toBeNull();
  expect((screen.getByRole('button', { name: /Next question/ }) as HTMLButtonElement).disabled).toBe(true);
});

it('shows a true/false question as two buttons and a fill-in-the-blank with its blank filled after answering', async () => {
  const cp = checkpoint(2);
  cp.questions[0] = { ...cp.questions[0], type: 'true_false', question: 'k moves the graph left.', options: ['True', 'False'] };
  cp.questions[1] = { ...cp.questions[1], type: 'fill_blank', question: 'k moves the graph ____.', options };
  vi.mocked(answerCheckpoint).mockResolvedValueOnce(result({ answerIndex: 1 })).mockResolvedValueOnce(result({ correct: false, answerIndex: 1 }));
  const { container } = show(cp);
  expect(screen.getByRole('group', { name: 'True or false' }).querySelectorAll('button')).toHaveLength(2);
  fireEvent.click(screen.getByRole('button', { name: 'False' }));
  expect(answerCheckpoint).toHaveBeenCalledWith(9, 0, 1);
  expect(await screen.findByText('Correct.')).toBeTruthy();
  fireEvent.click(screen.getByRole('button', { name: /Next question/ }));

  expect(screen.getByRole('group', { name: 'Word bank' })).toBeTruthy();
  expect(container.querySelector('.quiz-blank')?.textContent).toContain('blank');
  fireEvent.click(screen.getByRole('button', { name: 'Down' }));
  expect(await screen.findByText('Not quite.')).toBeTruthy();
  const blank = container.querySelector('.quiz-blank');
  expect(blank?.querySelector('s')?.textContent).toBe('Down');
  expect(blank?.textContent).toContain('Up');
});

it('checks an answer on the server and shows the verdict and explanation', async () => {
  vi.mocked(answerCheckpoint).mockResolvedValue(result({ correct: false, answerIndex: 1, right: 0 }));
  show();
  fireEvent.click(screen.getByRole('button', { name: 'Right' }));
  expect(answerCheckpoint).toHaveBeenCalledWith(9, 0, 2);
  expect(await screen.findByText('Not quite.')).toBeTruthy();
  expect(screen.getByText('k moves the graph up.')).toBeTruthy();
  expect(screen.getByLabelText('Correct answer')).toBeTruthy();
  expect(screen.getByLabelText('Your answer')).toBeTruthy();
  // can't be answered twice
  expect((screen.getByRole('button', { name: /Left/ }) as HTMLButtonElement).disabled).toBe(true);
  fireEvent.click(screen.getByRole('button', { name: /Next question/ }));
  expect(screen.getByText('Question 2 of 5')).toBeTruthy();
});

it('ends on the result once the server says it passed', async () => {
  const cp = checkpoint(1);
  vi.mocked(answerCheckpoint).mockResolvedValue(result({ total: 5, answered: 5, right: 4, finished: true, result: 'passed', level: 2 }));
  show(cp);
  fireEvent.click(screen.getByRole('button', { name: 'Up' }));
  fireEvent.click(await screen.findByRole('button', { name: /See your result/ }));
  expect(screen.getByText('You passed. Algebra 2 is now level 2.')).toBeTruthy();
  expect(screen.getByText('4/5')).toBeTruthy();
  expect(finished).toHaveBeenCalledOnce();
  fireEvent.click(screen.getByRole('button', { name: 'Back to Mastery' }));
  expect(close).toHaveBeenCalledOnce();
});

it('says when a fail means a wait', async () => {
  vi.mocked(answerCheckpoint).mockResolvedValue(result({ correct: false, total: 5, answered: 5, right: 3, finished: true, result: 'failed' }));
  show(checkpoint(1));
  fireEvent.click(screen.getByRole('button', { name: 'Left' }));
  fireEvent.click(await screen.findByRole('button', { name: /See your result/ }));
  expect(screen.getByText('You got 3 of 5 right and needed 4. You can try again in an hour.')).toBeTruthy();
});

it('words a placement result for the jump to level 2 and the day between tries', async () => {
  const placement: Checkpoint = { ...checkpoint(1), kind: 'placement', fromLevel: 0, toLevel: 2 };
  vi.mocked(answerCheckpoint).mockResolvedValue(result({ total: 5, answered: 5, right: 5, finished: true, result: 'passed', level: 2 }));
  show(placement);
  fireEvent.click(screen.getByRole('button', { name: 'Up' }));
  fireEvent.click(await screen.findByRole('button', { name: /See your result/ }));
  expect(screen.getByText('You passed the placement. Algebra 2 is now level 2.')).toBeTruthy();

  expect(resultText(result({ total: 5, right: 2, finished: true, result: 'failed', level: 0 }), placement))
    .toBe('You got 2 of 5 right and needed 4. You can take another Algebra 2 placement tomorrow, or keep answering quiz questions to level up there.');
});

it('marks a question its quiz lost as not counting', async () => {
  vi.mocked(answerCheckpoint).mockResolvedValue(result({ dropped: true, correct: null, answerIndex: null, explanation: null, total: 4 }));
  show();
  fireEvent.click(screen.getByRole('button', { name: 'Up' }));
  expect(await screen.findByText(/it was taken out. It doesn't count either way/)).toBeTruthy();
  expect((screen.getByRole('button', { name: /Next question/ }) as HTMLButtonElement).disabled).toBe(false);
  expect(screen.getByText(/Answered 0 of 4/)).toBeTruthy();
});

it('picks up a resumed checkpoint at the first unanswered question', () => {
  const cp = checkpoint();
  cp.questions[0].answer = { choice: 1, correct: true, answerIndex: 1, explanation: 'Up it goes.' };
  show(cp);
  expect(screen.getByText('Question 2 of 5')).toBeTruthy();
  expect(screen.getByText(/Answered 1 of 5 · 1 right/)).toBeTruthy();
  fireEvent.click(screen.getByRole('button', { name: /Back/ }));
  expect(screen.getByText('Up it goes.')).toBeTruthy();
});

it('shows the server message and offers a way out when the checkpoint is over', async () => {
  vi.mocked(answerCheckpoint).mockRejectedValue(new ApiError(404, "That checkpoint isn't open any more. Start it again from Mastery."));
  show();
  fireEvent.click(screen.getByRole('button', { name: 'Up' }));
  expect((await screen.findByRole('alert')).textContent).toContain("isn't open any more");
  expect((screen.getByRole('button', { name: 'Left' }) as HTMLButtonElement).disabled).toBe(true);
  fireEvent.click(screen.getByRole('button', { name: 'Back to Mastery' }));
  expect(close).toHaveBeenCalledOnce();
});

it('lets the question be tried again after a rate limit', async () => {
  vi.mocked(answerCheckpoint).mockRejectedValueOnce(new ApiError(429, "You're answering very fast. Wait a minute and try again."));
  show();
  fireEvent.click(screen.getByRole('button', { name: 'Up' }));
  expect((await screen.findByRole('alert')).textContent).toContain('answering very fast');
  await waitFor(() => expect((screen.getByRole('button', { name: 'Up' }) as HTMLButtonElement).disabled).toBe(false));
});

it('shows quiz text as plain text', () => {
  const cp = checkpoint(1);
  cp.questions[0].question = '<img src=x onerror=alert(1)>';
  const { container } = show(cp);
  expect(screen.getByText('<img src=x onerror=alert(1)>')).toBeTruthy();
  expect(container.querySelector('img')).toBeNull();
});
