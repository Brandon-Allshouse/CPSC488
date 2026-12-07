// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../../api/client';
import { fetchAdminQuickCheckSets, rewriteQuickCheckSet, type AdminQuickCheckSet } from '../../api/quickChecks';
import QuickChecksTab from './QuickChecksTab';

vi.mock('../../api/quickChecks', () => ({ fetchAdminQuickCheckSets: vi.fn(), rewriteQuickCheckSet: vi.fn() }));

const set: AdminQuickCheckSet = {
  id: 4,
  readingId: 7,
  title: 'Photosynthesis',
  topic: 'Biology',
  sourceName: 'Wikibooks',
  model: 'gemma4:e4b',
  createdAt: '2026-12-07T12:00:00Z',
  answeredBy: 2,
  questions: [{ id: 1, question: 'Which gas do plants release?', options: ['Nitrogen', 'Oxygen', 'Helium', 'Argon'], answerIndex: 1, explanation: 'Plants release oxygen.' }],
};

const onSessionExpired = vi.fn();

beforeEach(() => vi.resetAllMocks());
afterEach(cleanup);

describe('QuickChecksTab', () => {
  it('lists the newest sets with their questions and answers', async () => {
    vi.mocked(fetchAdminQuickCheckSets).mockResolvedValue([set]);
    render(<QuickChecksTab onSessionExpired={onSessionExpired} />);
    expect(await screen.findByText('Photosynthesis')).toBeTruthy();
    expect(screen.getByText('Which gas do plants release?')).toBeTruthy();
    expect(screen.getByText('Oxygen (answer)')).toBeTruthy();
    expect(screen.getByText('Nitrogen')).toBeTruthy();
    expect(screen.getByText('Plants release oxygen.')).toBeTruthy();
    expect(screen.getByText('Answered by 2')).toBeTruthy();
    expect(screen.getByText(/from Wikibooks \(Biology\) by gemma4:e4b/)).toBeTruthy();
    expect(fetchAdminQuickCheckSets).toHaveBeenCalledWith('');
  });

  it('searches by title', async () => {
    vi.mocked(fetchAdminQuickCheckSets).mockResolvedValue([]);
    render(<QuickChecksTab onSessionExpired={onSessionExpired} />);
    expect(await screen.findByText('No Quick check sets.')).toBeTruthy();
    fireEvent.change(screen.getByRole('textbox', { name: 'Search Quick check sets by title' }), { target: { value: 'photo' } });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    await vi.waitFor(() => expect(fetchAdminQuickCheckSets).toHaveBeenLastCalledWith('photo'));
  });

  it('asks for a reason, then rewrites the set and takes it off the list', async () => {
    vi.mocked(fetchAdminQuickCheckSets).mockResolvedValue([set]);
    vi.mocked(rewriteQuickCheckSet).mockResolvedValue(undefined);
    render(<QuickChecksTab onSessionExpired={onSessionExpired} />);
    fireEvent.click(await screen.findByRole('button', { name: 'Rewrite the Quick check questions for Photosynthesis' }));
    fireEvent.change(screen.getByRole('textbox', { name: /Reason for rewriting the Quick check questions for/ }), { target: { value: 'Wrong answer key' } });
    fireEvent.click(screen.getByRole('button', { name: 'Confirm rewrite' }));
    expect(await screen.findByText(/will be written again/)).toBeTruthy();
    expect(rewriteQuickCheckSet).toHaveBeenCalledWith(4, 'Wrong answer key');
    expect(screen.queryByText('Which gas do plants release?')).toBeNull();
  });

  it('shows a failed load, and hands an ended session back', async () => {
    vi.mocked(fetchAdminQuickCheckSets).mockRejectedValueOnce(new Error('Network down'));
    render(<QuickChecksTab onSessionExpired={onSessionExpired} />);
    expect((await screen.findByRole('alert')).textContent).toContain('Network down');
    cleanup();
    vi.mocked(fetchAdminQuickCheckSets).mockRejectedValueOnce(new ApiError(401, 'Log in again.'));
    render(<QuickChecksTab onSessionExpired={onSessionExpired} />);
    await vi.waitFor(() => expect(onSessionExpired).toHaveBeenCalled());
  });
});
