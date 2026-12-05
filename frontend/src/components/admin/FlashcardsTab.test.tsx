// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../../api/client';
import { fetchAdminFlashcardSets, rewriteFlashcardSet, type AdminFlashcardSet } from '../../api/flashcards';
import FlashcardsTab from './FlashcardsTab';

vi.mock('../../api/flashcards', () => ({ fetchAdminFlashcardSets: vi.fn(), rewriteFlashcardSet: vi.fn() }));

const set: AdminFlashcardSet = {
  id: 4,
  readingId: 7,
  title: 'Photosynthesis in 5 minutes',
  topic: 'Biology',
  sourceName: 'Wikibooks',
  model: 'gemma4:e4b',
  createdAt: '2026-12-04T12:00:00Z',
  savedBy: 2,
  cards: [{ id: 1, front: 'Chlorophyll', back: 'The green pigment.' }],
};

const onSessionExpired = vi.fn();

beforeEach(() => vi.resetAllMocks());
afterEach(cleanup);

describe('FlashcardsTab', () => {
  it('lists the newest sets with their cards', async () => {
    vi.mocked(fetchAdminFlashcardSets).mockResolvedValue([set]);
    render(<FlashcardsTab onSessionExpired={onSessionExpired} />);
    expect(await screen.findByText('Photosynthesis in 5 minutes')).toBeTruthy();
    expect(screen.getByText('Chlorophyll')).toBeTruthy();
    expect(screen.getByText('The green pigment.')).toBeTruthy();
    expect(screen.getByText('Saved by 2')).toBeTruthy();
    expect(screen.getByText(/from Wikibooks \(Biology\) by gemma4:e4b/)).toBeTruthy();
    expect(fetchAdminFlashcardSets).toHaveBeenCalledWith('');
  });

  it('searches by title', async () => {
    vi.mocked(fetchAdminFlashcardSets).mockResolvedValue([]);
    render(<FlashcardsTab onSessionExpired={onSessionExpired} />);
    expect(await screen.findByText('No flashcard sets.')).toBeTruthy();
    fireEvent.change(screen.getByRole('textbox', { name: 'Search flashcard sets by title' }), { target: { value: 'photo' } });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    await vi.waitFor(() => expect(fetchAdminFlashcardSets).toHaveBeenLastCalledWith('photo'));
  });

  it('asks for a reason, then rewrites the set and takes it off the list', async () => {
    vi.mocked(fetchAdminFlashcardSets).mockResolvedValue([set]);
    vi.mocked(rewriteFlashcardSet).mockResolvedValue(undefined);
    render(<FlashcardsTab onSessionExpired={onSessionExpired} />);
    fireEvent.click(await screen.findByRole('button', { name: 'Rewrite the flashcards for Photosynthesis in 5 minutes' }));
    fireEvent.change(screen.getByRole('textbox', { name: /Reason for rewriting the flashcards for/ }), { target: { value: 'Wrong answers' } });
    fireEvent.click(screen.getByRole('button', { name: 'Confirm rewrite' }));
    expect(await screen.findByText(/will be written again/)).toBeTruthy();
    expect(rewriteFlashcardSet).toHaveBeenCalledWith(4, 'Wrong answers');
    expect(screen.queryByText('Chlorophyll')).toBeNull();
  });

  it('shows a failed load with Try again', async () => {
    vi.mocked(fetchAdminFlashcardSets).mockRejectedValueOnce(new ApiError(503, 'Database down.')).mockResolvedValue([set]);
    render(<FlashcardsTab onSessionExpired={onSessionExpired} />);
    expect((await screen.findByRole('alert')).textContent).toContain('Database down.');
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText('Photosynthesis in 5 minutes')).toBeTruthy();
  });

  it('sends an admin whose session ended back to log in', async () => {
    vi.mocked(fetchAdminFlashcardSets).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    render(<FlashcardsTab onSessionExpired={onSessionExpired} />);
    await vi.waitFor(() => expect(onSessionExpired).toHaveBeenCalledOnce());
  });
});
