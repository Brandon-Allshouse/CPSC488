// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { answerQuickCheck, type QuickCheck } from '../api/quickChecks';
import QuickCheckFeedCard from './QuickCheckFeedCard';

vi.mock('../api/quickChecks', () => ({ answerQuickCheck: vi.fn() }));

const check: QuickCheck = {
  id: 7,
  question: 'Which gas do plants release?',
  options: ['Nitrogen', 'Oxygen', 'Helium', 'Argon'],
  topicId: 3,
  topicName: 'Biology',
  source: 'wikibooks',
  sourceName: 'Wikibooks',
  license: 'CC BY-SA 4.0',
  licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
  title: 'Cell biology',
  url: 'https://en.wikibooks.org/?curid=12',
};

beforeEach(() => vi.resetAllMocks());
afterEach(cleanup);

describe('QuickCheckFeedCard', () => {
  it('shows the question, its options, its topic and where it came from', () => {
    render(<QuickCheckFeedCard check={check} />);
    const card = screen.getByRole('article', { name: 'Quick check' });
    expect(card.id).toBe('quick-check-7');
    expect(screen.getByText('Which gas do plants release?')).toBeTruthy();
    expect(screen.getAllByRole('button')).toHaveLength(4);
    expect(screen.getByText('Biology')).toBeTruthy();
    expect(screen.getByText(/From Wikibooks: Cell biology/)).toBeTruthy();
    const page = screen.getByRole('link', { name: /Cell biology/ });
    expect(page.getAttribute('href')).toBe(check.url);
    expect(page.getAttribute('target')).toBe('_blank');
    expect(page.getAttribute('rel')).toContain('noopener');
    expect(screen.getByRole('link', { name: 'CC BY-SA 4.0' }).getAttribute('href')).toBe(check.licenseUrl);
    expect(screen.getByText(/AI-written from/).textContent).toContain('It can be wrong.');
    // nothing says which is right before answering
    expect(screen.queryByLabelText('Correct answer')).toBeNull();
  });

  it('marks a wrong answer and the right one, with the explanation, then locks the options', async () => {
    vi.mocked(answerQuickCheck).mockResolvedValue({
      correct: false, answerIndex: 1, explanation: 'Plants release oxygen.', signedIn: false, countsTowardGoal: false,
    });
    render(<QuickCheckFeedCard check={check} />);
    fireEvent.click(screen.getByRole('button', { name: /Helium/ }));
    expect(await screen.findByText('Plants release oxygen.', { exact: false })).toBeTruthy();
    expect(answerQuickCheck).toHaveBeenCalledWith(7, 2);
    expect(screen.getByText('Not quite.')).toBeTruthy();
    expect(screen.getByRole('button', { name: /Oxygen/ }).querySelector('[aria-label="Correct answer"]')).not.toBeNull();
    expect(screen.getByRole('button', { name: /Helium/ }).getAttribute('aria-pressed')).toBe('true');
    expect(screen.getByLabelText('Your answer')).toBeTruthy();
    screen.getAllByRole('button').forEach((button) => expect(button).toHaveProperty('disabled', true));
    expect(screen.queryByText(/daily goal/)).toBeNull();
  });

  it('says when a right answer counted toward the daily goal', async () => {
    vi.mocked(answerQuickCheck).mockResolvedValue({
      correct: true, answerIndex: 1, explanation: 'Plants release oxygen.', signedIn: true, countsTowardGoal: true,
    });
    render(<QuickCheckFeedCard check={check} />);
    fireEvent.click(screen.getByRole('button', { name: /Oxygen/ }));
    expect(await screen.findByText('Right.')).toBeTruthy();
    expect(screen.getByText(/Counted toward your daily goal\./)).toBeTruthy();
  });

  it('sends one answer even when clicked twice quickly', async () => {
    let finish: (value: Awaited<ReturnType<typeof answerQuickCheck>>) => void = () => {};
    vi.mocked(answerQuickCheck).mockReturnValue(new Promise((resolve) => { finish = resolve; }));
    render(<QuickCheckFeedCard check={check} />);
    fireEvent.click(screen.getByRole('button', { name: /Oxygen/ }));
    fireEvent.click(screen.getByRole('button', { name: /Argon/ }));
    expect(answerQuickCheck).toHaveBeenCalledTimes(1);
    expect(screen.getByLabelText('Checking')).toBeTruthy();
    finish({ correct: true, answerIndex: 1, explanation: 'Yes.', signedIn: false, countsTowardGoal: false });
    expect(await screen.findByText('Right.')).toBeTruthy();
  });

  it('lets someone try again after an error, and explains a removed question', async () => {
    vi.mocked(answerQuickCheck).mockRejectedValueOnce(new ApiError(429, 'Too many requests. Wait a minute and try again.'));
    render(<QuickCheckFeedCard check={check} />);
    fireEvent.click(screen.getByRole('button', { name: /Oxygen/ }));
    expect((await screen.findByRole('alert')).textContent).toBe('Too many requests. Wait a minute and try again.');
    expect(screen.getByRole('button', { name: /Oxygen/ })).toHaveProperty('disabled', false);

    vi.mocked(answerQuickCheck).mockRejectedValueOnce(new ApiError(404, 'gone'));
    fireEvent.click(screen.getByRole('button', { name: /Oxygen/ }));
    expect((await screen.findByRole('alert')).textContent).toBe("This question isn't available any more. Scroll on for more.");
  });

  it('shows markup in the text as plain text', () => {
    render(<QuickCheckFeedCard check={{ ...check, question: '<img src=x onerror=alert(1)>?', options: ['<b>A</b>', 'B', 'C', 'D'] }} />);
    expect(screen.getByText('<img src=x onerror=alert(1)>?')).toBeTruthy();
    expect(screen.getByText('<b>A</b>')).toBeTruthy();
    expect(document.querySelector('img')).toBeNull();
  });

  it('can be answered from the keyboard', async () => {
    vi.mocked(answerQuickCheck).mockResolvedValue({
      correct: true, answerIndex: 1, explanation: 'Yes.', signedIn: false, countsTowardGoal: false,
    });
    render(<QuickCheckFeedCard check={check} />);
    const option = screen.getByRole('button', { name: /Oxygen/ });
    // a real button, so Tab reaches it and Enter or Space presses it
    expect(option.tagName).toBe('BUTTON');
    expect(option.getAttribute('type')).toBe('button');
    option.focus();
    expect(document.activeElement).toBe(option);
  });
});
