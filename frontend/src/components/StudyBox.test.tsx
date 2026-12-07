// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { answerVideoQuestion, fetchVideoStudy, type AnswerResult, type VideoStudy } from '../api/study';
import StudyBox, { STUDY_GIVE_UP_MS, STUDY_POLL_MS, STUDY_SLOW_AFTER_MS, STUDY_SLOW_POLL_MS } from './StudyBox';

vi.mock('../api/study', () => ({ fetchVideoStudy: vi.fn(), answerVideoQuestion: vi.fn() }));

const ready: VideoStudy = {
  status: 'ready',
  summary: 'The video explains how plants turn sunlight into food.',
  questions: [
    {
      question: 'What do plants use to make food?',
      options: ['Sunlight', 'Sand', 'Moonlight', 'Salt'],
    },
    {
      question: 'Where does photosynthesis happen?',
      options: ['Roots', 'Leaves', 'Flowers', 'Seeds'],
    },
  ],
};

beforeEach(() => vi.resetAllMocks());
afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

describe('StudyBox', () => {
  it('waits for a click before asking the backend', () => {
    render(<StudyBox youtubeId="dQw4w9WgXcQ" />);
    expect(screen.getByText('Video Summary')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Summarize and quiz me' })).toBeTruthy();
    expect(fetchVideoStudy).not.toHaveBeenCalled();
  });

  it('starts by itself when autoStart turns on', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    const { rerender } = render(<StudyBox youtubeId="dQw4w9WgXcQ" />);
    rerender(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByText(ready.summary)).toBeTruthy();
    expect(fetchVideoStudy).toHaveBeenCalledWith('dQw4w9WgXcQ');
  });

  it('shows the summary, the first question and the AI note', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    render(<StudyBox youtubeId="dQw4w9WgXcQ" />);
    fireEvent.click(screen.getByRole('button', { name: 'Summarize and quiz me' }));
    expect(await screen.findByText(ready.summary)).toBeTruthy();
    expect(screen.getByRole('group', { name: 'Question 1 of 2 What do plants use to make food?' })).toBeTruthy();
    // one question at a time, so 5 of them fit under the video
    expect(screen.queryByText('Where does photosynthesis happen?')).toBeNull();
    expect(screen.getByText('Answered 0 of 2')).toBeTruthy();
    expect(screen.getByText(/Written by AI/)).toBeTruthy();
  });

  it('offers a small Report link only once there is something to report', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    render(<StudyBox youtubeId="dQw4w9WgXcQ" />);
    expect(screen.queryByRole('button', { name: 'Report' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Summarize and quiz me' }));
    expect(await screen.findByRole('button', { name: 'Report' })).toBeTruthy();
  });

  it('says the quiz came from the captions when the model read them', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue({ ...ready, source: 'transcript' } as VideoStudy);
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByText(/from what the video says \(its captions\)/)).toBeTruthy();
  });

  it('says it only had the description otherwise, including for older quizzes', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue({ ...ready, source: 'description' } as VideoStudy);
    const { unmount } = render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByText(/title and description/)).toBeTruthy();
    unmount();
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByText(/title and description/)).toBeTruthy();
  });

  it('keeps checking while the summary is being written', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchVideoStudy).mockResolvedValueOnce({ status: 'pending' }).mockResolvedValueOnce(ready);
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    await act(async () => {});
    expect(screen.getByText(/Writing a summary and quiz/)).toBeTruthy();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(STUDY_POLL_MS);
    });
    expect(screen.getByText(ready.summary)).toBeTruthy();
    expect(fetchVideoStudy).toHaveBeenCalledTimes(2);
  });

  it('gives up after a few minutes and offers to try again', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchVideoStudy).mockResolvedValue({ status: 'pending' });
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(STUDY_GIVE_UP_MS + STUDY_POLL_MS);
    });
    expect(screen.getByText(/taking longer than usual/)).toBeTruthy();
    const calls = vi.mocked(fetchVideoStudy).mock.calls.length;
    await act(async () => {
      await vi.advanceTimersByTimeAsync(STUDY_POLL_MS * 5);
    });
    expect(vi.mocked(fetchVideoStudy).mock.calls.length).toBe(calls);
    expect(screen.getByRole('button', { name: 'Try again' })).toBeTruthy();
  });

  it('stops checking when the card goes away', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchVideoStudy).mockResolvedValue({ status: 'pending' });
    const { unmount } = render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    await act(async () => {});
    unmount();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(STUDY_POLL_MS * 5);
    });
    expect(fetchVideoStudy).toHaveBeenCalledTimes(1);
  });

  it('clears its waiting timer when the card goes away, so none are left behind', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchVideoStudy).mockResolvedValue({ status: 'pending' });
    const { unmount } = render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    await act(async () => {});
    expect(vi.getTimerCount()).toBe(1);
    unmount();
    expect(vi.getTimerCount()).toBe(0);
  });

  it.each([
    ['unavailable', /isn't running right now/],
    ['busy', /Lots of videos are waiting/],
  ] as const)('explains %s and lets you try again', async (status, message) => {
    vi.mocked(fetchVideoStudy).mockResolvedValueOnce({ status }).mockResolvedValueOnce(ready);
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByText(message)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText(ready.summary)).toBeTruthy();
  });

  it('asks less often once a summary is taking a while', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchVideoStudy).mockResolvedValue({ status: 'pending' });
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(STUDY_SLOW_AFTER_MS);
    });
    const calls = vi.mocked(fetchVideoStudy).mock.calls.length;
    expect(calls).toBe(STUDY_SLOW_AFTER_MS / STUDY_POLL_MS + 1);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(STUDY_SLOW_POLL_MS * 4);
    });
    expect(vi.mocked(fetchVideoStudy).mock.calls.length).toBe(calls + 4);
  });

  it("shows the backend's message when it's rate limited", async () => {
    vi.mocked(fetchVideoStudy).mockRejectedValue(new ApiError(429, 'Too many requests. Wait a minute and try again.'));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByText('Too many requests. Wait a minute and try again.')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Try again' })).toBeTruthy();
  });

  it('shows a plain message when the request fails', async () => {
    vi.mocked(fetchVideoStudy).mockRejectedValue(new Error('offline'));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByText(/Couldn't load the summary/)).toBeTruthy();
  });

  it('shows AI text as plain text, not HTML', async () => {
    const sneaky = '<img src=x onerror=alert(1)>';
    vi.mocked(fetchVideoStudy).mockResolvedValue({ ...ready, summary: sneaky });
    const { container } = render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByText(sneaky)).toBeTruthy();
    expect(container.querySelector('img')).toBeNull();
  });

  it('never says coming soon', async () => {
    render(<StudyBox youtubeId="dQw4w9WgXcQ" />);
    await waitFor(() => expect(document.body.textContent).not.toMatch(/coming soon|on the way/i));
  });

  it('says when lots of videos are waiting, and can try again', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValueOnce({ status: 'busy' }).mockResolvedValueOnce(ready);
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByText(/Lots of videos are waiting/)).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: /Try again/ }));
    expect(await screen.findByText(ready.summary)).toBeTruthy();
  });

  it("says when the summary writer isn't running", async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue({ status: 'unavailable' });
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByText(/isn't running right now/)).toBeTruthy();
  });

  it('shows a loading message while the summary is being written', () => {
    vi.mocked(fetchVideoStudy).mockReturnValue(new Promise(() => {}));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" />);
    fireEvent.click(screen.getByRole('button', { name: 'Summarize and quiz me' }));
    expect(screen.getByRole('status').textContent).toContain('Writing a summary and quiz');
  });
});

const five: VideoStudy = {
  status: 'ready',
  summary: 'Plants make food from light.',
  questions: ['One', 'Two', 'Three', 'Four', 'Five'].map((n) => ({
    question: `Question ${n}?`,
    options: [`${n} right`, `${n} wrong`, `${n} also wrong`, `${n} still wrong`],
  })),
};

function result(overrides: Partial<AnswerResult> = {}): AnswerResult {
  return {
    correct: true,
    answerIndex: 0,
    explanation: 'Photosynthesis uses sunlight.',
    signedIn: true,
    counted: true,
    pointsEarned: 10,
    streak: 3,
    ...overrides,
  };
}

describe('StudyBox answers', () => {
  it('asks the backend and shows a right answer with points and streak', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    vi.mocked(answerVideoQuestion).mockResolvedValue(result());
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sunlight' }));
    expect(await screen.findByText('Correct.')).toBeTruthy();
    expect(answerVideoQuestion).toHaveBeenCalledWith('dQw4w9WgXcQ', 0, 0);
    expect(screen.getByText('Photosynthesis uses sunlight.')).toBeTruthy();
    expect(screen.getByText(/\+10 points/).textContent).toContain('3-day streak');
    // can't change your answer after picking
    expect((screen.getByRole('button', { name: 'Sand' }) as HTMLButtonElement).disabled).toBe(true);
  });

  it('marks a wrong answer and points out the one the server says is right', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    vi.mocked(answerVideoQuestion).mockResolvedValue(result({ correct: false, pointsEarned: 0, explanation: 'It is sunlight.' }));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sand' }));
    expect(await screen.findByText('Not quite.')).toBeTruthy();
    expect(screen.getByLabelText('Correct answer').closest('button')?.textContent).toBe('Sunlight');
    expect(screen.getByLabelText('Your answer').closest('button')?.textContent).toBe('Sand');
    expect(screen.queryByText(/points/)).toBeNull();
  });

  it('tells guests to log in to earn points', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    vi.mocked(answerVideoQuestion).mockResolvedValue(result({ signedIn: false, counted: false, pointsEarned: 0, streak: null }));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sunlight' }));
    expect(await screen.findByText('Log in to earn points.')).toBeTruthy();
    expect(screen.queryByText(/\+10/)).toBeNull();
  });

  it('says a repeat answer earns nothing', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    vi.mocked(answerVideoQuestion).mockResolvedValue(result({ counted: false, pointsEarned: 0 }));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sunlight' }));
    expect(await screen.findByText(/answered this one before/)).toBeTruthy();
  });

  it('adds up the score and links to the leaderboard at the end', async () => {
    const onShowLeaderboard = vi.fn();
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    vi.mocked(answerVideoQuestion)
      .mockResolvedValueOnce(result())
      .mockResolvedValueOnce(result({ correct: false, answerIndex: 1, pointsEarned: 0, explanation: 'Leaves have chloroplasts.' }));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart onShowLeaderboard={onShowLeaderboard} />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sunlight' }));
    await screen.findByText('Correct.');
    expect(screen.queryByText(/You got/)).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Next question' }));
    fireEvent.click(screen.getByRole('button', { name: 'Roots' }));
    await screen.findByText('Not quite.');
    fireEvent.click(screen.getByRole('button', { name: 'See your score' }));
    const score = (await screen.findByText(/You got 1 of 2 right/)).closest('.study-score')!;
    expect(score.textContent).toContain('1/2');
    expect(score.textContent).toContain('+10 points');
    fireEvent.click(screen.getByRole('button', { name: 'See the leaderboard' }));
    expect(onShowLeaderboard).toHaveBeenCalledTimes(1);
  });

  it('steps through a 5-question quiz one at a time and scores out of 5', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(five);
    vi.mocked(answerVideoQuestion).mockImplementation(async (_id, _question, choice) =>
      result({ correct: choice === 0, answerIndex: 0, pointsEarned: choice === 0 ? 10 : 0 }));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByRole('group', { name: 'Question 1 of 5 Question One?' })).toBeTruthy();
    expect(screen.getByText('Answered 0 of 5')).toBeTruthy();
    for (const [n, pick] of [['One', 'right'], ['Two', 'wrong'], ['Three', 'right'], ['Four', 'right']]) {
      expect(screen.getByRole('group', { name: new RegExp(`Question ${n}\\?`) })).toBeTruthy();
      fireEvent.click(screen.getByRole('button', { name: `${n} ${pick}` }));
      await screen.findByText(pick === 'right' ? 'Correct.' : 'Not quite.');
      fireEvent.click(screen.getByRole('button', { name: 'Next question' }));
    }
    expect(screen.getByText('Answered 4 of 5 · 3 right')).toBeTruthy();
    const scoreButton = screen.getByRole<HTMLButtonElement>('button', { name: 'See your score' });
    expect(scoreButton.disabled).toBe(true);
    fireEvent.click(screen.getByRole('button', { name: 'Five right' }));
    await screen.findByText('Correct.');
    expect(screen.queryByText(/You got/)).toBeNull();
    fireEvent.click(scoreButton);
    const score = (await screen.findByText(/You got 4 of 5 right/)).closest('.study-score')!;
    expect(score.textContent).toContain('4/5');
    expect(score.textContent).toContain('+40 points');
    // the last question was sent as question 4, the highest the backend takes
    expect(answerVideoQuestion).toHaveBeenLastCalledWith('dQw4w9WgXcQ', 4, 0);
  });

  it('only moves on once a question is answered, and Back shows earlier answers', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(five);
    vi.mocked(answerVideoQuestion).mockResolvedValue(result({ answerIndex: 0 }));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    await screen.findByRole('group', { name: /Question One\?/ });
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Back' }).disabled).toBe(true);
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Next question' }).disabled).toBe(true);
    fireEvent.click(screen.getByRole('button', { name: 'One right' }));
    await screen.findByText('Correct.');
    fireEvent.click(screen.getByRole('button', { name: 'Next question' }));
    expect(screen.getByRole('group', { name: /Question Two\?/ })).toBeTruthy();
    expect(screen.queryByText('Correct.')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Back' }));
    // the first question still shows its answer, and can't be answered twice
    expect(screen.getByRole('group', { name: /Question One\?/ })).toBeTruthy();
    expect(screen.getByText('Correct.')).toBeTruthy();
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'One wrong' }).disabled).toBe(true);
    expect(answerVideoQuestion).toHaveBeenCalledTimes(1);
  });

  it('moves keyboard focus to Next after an answer, and to the new question after Next', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(five);
    vi.mocked(answerVideoQuestion).mockResolvedValue(result({ answerIndex: 0 }));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    const option = await screen.findByRole('button', { name: 'One right' });
    // loading the quiz doesn't take focus away from the video
    expect(document.activeElement).toBe(document.body);
    option.focus();
    fireEvent.click(option);
    const next = screen.getByRole('button', { name: 'Next question' });
    await waitFor(() => expect(document.activeElement).toBe(next));
    fireEvent.click(next);
    await waitFor(() => expect(document.activeElement?.textContent).toContain('Question 2 of 5'));
  });

  it('reviews answers from the score screen', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    vi.mocked(answerVideoQuestion)
      .mockResolvedValueOnce(result())
      .mockResolvedValueOnce(result({ correct: false, answerIndex: 1, pointsEarned: 0, explanation: 'Leaves have chloroplasts.' }));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sunlight' }));
    await screen.findByText('Correct.');
    fireEvent.click(screen.getByRole('button', { name: 'Next question' }));
    fireEvent.click(screen.getByRole('button', { name: 'Roots' }));
    await screen.findByText('Not quite.');
    fireEvent.click(screen.getByRole('button', { name: 'See your score' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Review answers' }));
    // back at question 1 with its result, then on to question 2 with its own
    expect(screen.getByText('Correct.')).toBeTruthy();
    expect(screen.getByLabelText('Correct answer').closest('button')?.textContent).toBe('Sunlight');
    fireEvent.click(screen.getByRole('button', { name: 'Next question' }));
    expect(screen.getByText('Leaves have chloroplasts.')).toBeTruthy();
    expect(screen.getByLabelText('Your answer').closest('button')?.textContent).toBe('Roots');
    fireEvent.click(screen.getByRole('button', { name: 'See your score' }));
    expect(await screen.findByText(/You got 1 of 2 right/)).toBeTruthy();
    expect(answerVideoQuestion).toHaveBeenCalledTimes(2);
  });

  it('retake clears the answers', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    vi.mocked(answerVideoQuestion).mockResolvedValueOnce(result()).mockResolvedValueOnce(result({ answerIndex: 1 }));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sunlight' }));
    await screen.findByText('Correct.');
    fireEvent.click(screen.getByRole('button', { name: 'Next question' }));
    fireEvent.click(screen.getByRole('button', { name: 'Leaves' }));
    await screen.findByText('Correct.');
    fireEvent.click(screen.getByRole('button', { name: 'See your score' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Retake' }));
    expect(screen.queryByText(/You got/)).toBeNull();
    expect(screen.getByRole('group', { name: /What do plants use/ })).toBeTruthy();
    expect((screen.getByRole('button', { name: 'Sand' }) as HTMLButtonElement).disabled).toBe(false);
    expect(screen.getByText('Answered 0 of 2')).toBeTruthy();
  });

  it('only sends one answer per question even with a double click', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    vi.mocked(answerVideoQuestion).mockReturnValue(new Promise(() => {}));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    const option = await screen.findByRole('button', { name: 'Sunlight' });
    fireEvent.click(option);
    fireEvent.click(option);
    fireEvent.click(screen.getByRole('button', { name: 'Sand' }));
    expect(answerVideoQuestion).toHaveBeenCalledTimes(1);
  });

  it('shows the server message when answering too fast, and lets you try again', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    vi.mocked(answerVideoQuestion)
      .mockRejectedValueOnce(new ApiError(429, "You're answering very fast. Wait a minute and try again."))
      .mockResolvedValueOnce(result());
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sunlight' }));
    expect((await screen.findByRole('alert')).textContent).toContain('answering very fast');
    fireEvent.click(screen.getByRole('button', { name: 'Sunlight' }));
    expect(await screen.findByText('Correct.')).toBeTruthy();
  });

  it('says so plainly when the answer can not be checked', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    vi.mocked(answerVideoQuestion).mockRejectedValue(new ApiError(0, 'offline'));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sunlight' }));
    expect((await screen.findByRole('alert')).textContent).toBe("Couldn't check your answer. Try again.");
  });

  it('shows the AI explanation as plain text', async () => {
    const sneaky = '<b onclick=alert(1)>bold</b>';
    vi.mocked(fetchVideoStudy).mockResolvedValue(ready);
    vi.mocked(answerVideoQuestion).mockResolvedValue(result({ explanation: sneaky }));
    const { container } = render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sunlight' }));
    expect(await screen.findByText(sneaky)).toBeTruthy();
    expect(container.querySelector('b')).toBeNull();
  });
});

describe('StudyBox question types', () => {
  const mixed: VideoStudy = {
    status: 'ready',
    summary: 'Plants make food from light.',
    questions: [
      { type: 'true_false', question: 'Plants make food from sand.', options: ['True', 'False'] },
      { type: 'fill_blank', question: 'Plants make sugar by ____ in their leaves.', options: ['osmosis', 'photosynthesis', 'erosion', 'digestion'] },
    ],
  };

  it('shows a true/false statement as two big buttons and sends the pick by index', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(mixed);
    vi.mocked(answerVideoQuestion).mockResolvedValue(result({ answerIndex: 1, explanation: 'They use light.' }));
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByText('Plants make food from sand.')).toBeTruthy();
    const group = screen.getByRole('group', { name: 'True or false' });
    expect(group.querySelectorAll('button')).toHaveLength(2);
    fireEvent.click(screen.getByRole('button', { name: 'False' }));
    expect(await screen.findByText('Correct.')).toBeTruthy();
    expect(answerVideoQuestion).toHaveBeenCalledWith('dQw4w9WgXcQ', 0, 1);
    expect(screen.getByLabelText('Correct answer').closest('button')?.textContent).toBe('False');
  });

  it('shows a fill-in-the-blank sentence with an empty blank, then fills it with the chosen word', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue({ ...mixed, questions: [mixed.questions[1]] });
    vi.mocked(answerVideoQuestion).mockResolvedValue(result({ answerIndex: 1 }));
    const { container } = render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    expect(await screen.findByRole('group', { name: 'Word bank' })).toBeTruthy();
    const blank = container.querySelector('.quiz-blank');
    // the screen reader hears "blank"; the underscores never show
    expect(blank?.textContent).toContain('blank');
    expect(container.textContent).not.toContain('____');
    fireEvent.click(screen.getByRole('button', { name: 'photosynthesis' }));
    expect(await screen.findByText('Correct.')).toBeTruthy();
    expect(container.querySelector('.quiz-blank')?.textContent).toBe('photosynthesis');
  });

  it('shows a wrong word crossed out in the blank, with the right one beside it', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue({ ...mixed, questions: [mixed.questions[1]] });
    vi.mocked(answerVideoQuestion).mockResolvedValue(result({ correct: false, answerIndex: 1, pointsEarned: 0 }));
    const { container } = render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    fireEvent.click(await screen.findByRole('button', { name: 'osmosis' }));
    expect(await screen.findByText('Not quite.')).toBeTruthy();
    const blank = container.querySelector('.quiz-blank');
    expect(blank?.querySelector('s')?.textContent).toBe('osmosis');
    expect(blank?.textContent).toContain('the answer is');
    expect(blank?.textContent).toContain('photosynthesis');
  });

  it('uses real buttons for true/false, so Tab, Enter and Space work', async () => {
    vi.mocked(fetchVideoStudy).mockResolvedValue(mixed);
    render(<StudyBox youtubeId="dQw4w9WgXcQ" autoStart />);
    const button = await screen.findByRole('button', { name: 'True' });
    expect(button.tagName).toBe('BUTTON');
    expect(button.getAttribute('type')).toBe('button');
    expect(button.getAttribute('aria-pressed')).toBe('false');
  });
});
