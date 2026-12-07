// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { fetchGoal } from '../api/goal';
import FeedSidebar from './FeedSidebar';

// The daily goal ring loads its own numbers; DailyGoalProgress.test.tsx covers it.
vi.mock('../api/goal', () => ({ fetchGoal: vi.fn(() => new Promise(() => {})) }));

const testUser = { id: 1, email: 'test@sru.edu', username: 'testuser', createdAt: '2026-10-05T00:00:00Z', admin: false };
const handlers = {
  onGoHome: vi.fn(),
  onEditInterests: vi.fn(),
  onShowLikedVideos: vi.fn(),
  onShowHistory: vi.fn(),
  onShowLeaderboard: vi.fn(),
  onShowAdmin: vi.fn(),
  onLogin: vi.fn(),
};

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

describe('FeedSidebar', () => {
  it('marks Feed as the current page and sends each link to its handler', () => {
    render(<FeedSidebar user={testUser} topicNames={[]} {...handlers} />);

    expect(screen.getByRole('button', { name: 'Feed' }).getAttribute('aria-current')).toBe('page');
    fireEvent.click(screen.getByRole('button', { name: 'Your videos' }));
    fireEvent.click(screen.getByRole('button', { name: 'Watch history' }));
    fireEvent.click(screen.getByRole('button', { name: 'Leaderboard' }));

    expect(handlers.onShowLikedVideos).toHaveBeenCalledTimes(1);
    expect(handlers.onShowHistory).toHaveBeenCalledTimes(1);
    expect(handlers.onShowLeaderboard).toHaveBeenCalledTimes(1);
  });

  it('shows the Account link to signed-in users only', () => {
    const onShowAccount = vi.fn();
    const { rerender } = render(<FeedSidebar user={null} topicNames={[]} {...handlers} onShowAccount={onShowAccount} />);
    expect(screen.queryByRole('button', { name: 'Account' })).toBeNull();

    rerender(<FeedSidebar user={testUser} topicNames={[]} {...handlers} onShowAccount={onShowAccount} />);
    fireEvent.click(screen.getByRole('button', { name: 'Account' }));
    expect(onShowAccount).toHaveBeenCalledTimes(1);
  });

  it('lists the picked topics and lets the user edit them', () => {
    render(<FeedSidebar user={testUser} topicNames={['Math', 'Algebra 2']} {...handlers} />);

    expect(screen.getByText('Math')).toBeTruthy();
    expect(screen.getByText('Algebra 2')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Edit topics' }));
    expect(handlers.onEditInterests).toHaveBeenCalledTimes(1);
  });

  it('says loading while the topic names are on their way, and admits it when they never came', () => {
    const { rerender } = render(<FeedSidebar user={testUser} topicNames={null} {...handlers} />);
    expect(screen.getByText('Loading topics…')).toBeTruthy();

    rerender(<FeedSidebar user={testUser} topicNames={[]} {...handlers} />);
    expect(screen.queryByText('Loading topics…')).toBeNull();
    expect(screen.getByText("Couldn't load your topics.")).toBeTruthy();
  });

  it('shows two topics with the same name twice', () => {
    render(<FeedSidebar user={testUser} topicNames={['Mechanics', 'Mechanics']} {...handlers} />);
    expect(screen.getAllByText('Mechanics')).toHaveLength(2);
  });

  it('shows the Admin link only to admins', () => {
    const { rerender } = render(<FeedSidebar user={testUser} topicNames={[]} {...handlers} />);
    expect(screen.queryByRole('button', { name: 'Admin' })).toBeNull();

    rerender(<FeedSidebar user={{ ...testUser, admin: true }} topicNames={[]} {...handlers} />);
    fireEvent.click(screen.getByRole('button', { name: 'Admin' }));
    expect(handlers.onShowAdmin).toHaveBeenCalledTimes(1);
  });

  it('asks guests to log in, and not signed-in users', () => {
    const { rerender } = render(<FeedSidebar user={null} topicNames={[]} {...handlers} />);
    fireEvent.click(screen.getByRole('button', { name: 'Log in or sign up' }));
    expect(handlers.onLogin).toHaveBeenCalledTimes(1);

    rerender(<FeedSidebar user={testUser} topicNames={[]} {...handlers} />);
    expect(screen.queryByRole('button', { name: 'Log in or sign up' })).toBeNull();
  });

  it('shows a signed-in user their progress', () => {
    render(<FeedSidebar user={testUser} topicNames={[]} {...handlers} activity={{ watchedToday: '3', saved: 4, liked: 7 }} />);

    const progress = screen.getByRole('region', { name: 'Your progress' });
    expect(progress.textContent).toContain('Learning since October 2026');
    // each number is paired with its label in a description list
    const terms = [...progress.querySelectorAll('dt')].map((dt) => dt.textContent);
    const values = [...progress.querySelectorAll('dd')].map((dd) => dd.textContent);
    expect(terms).toEqual(['Today', 'Saved', 'Liked']);
    expect(values).toEqual(['3', '4', '7']);
  });

  it('puts the daily goal in the progress box, with a link to change it', async () => {
    vi.mocked(fetchGoal).mockResolvedValue({
      today: '2026-12-07', dailyGoal: 5, choices: [], doneToday: 4, met: false, streak: 2,
      freezesHeld: 0, maxFreezes: 2, freezeEveryDays: 7, freezesUsed: [],
    });
    const onShowAccount = vi.fn();
    render(<FeedSidebar user={testUser} topicNames={[]} {...handlers} onShowAccount={onShowAccount}
      activity={{ watchedToday: '3', saved: 4, liked: 7 }} />);
    const progress = screen.getByRole('region', { name: 'Your progress' });
    expect(await within(progress).findByText('4 of 5 today')).toBeTruthy();
    fireEvent.click(within(progress).getByRole('button', { name: 'Change goal' }));
    expect(onShowAccount).toHaveBeenCalledTimes(1);
  });

  it('tells guests they can set a daily goal once logged in', () => {
    render(<FeedSidebar user={null} topicNames={[]} {...handlers} />);
    expect(screen.getByText(/set a daily goal/)).toBeTruthy();
    expect(fetchGoal).not.toHaveBeenCalled();
  });

  it('leaves the progress box out for guests', () => {
    render(<FeedSidebar user={null} topicNames={[]} {...handlers} activity={{ watchedToday: '0', saved: 0, liked: 0 }} />);
    expect(screen.queryByRole('region', { name: 'Your progress' })).toBeNull();
  });

  it('links to My flashcards for signed-in users only', () => {
    const onShowFlashcards = vi.fn();
    const { rerender } = render(<FeedSidebar user={testUser} topicNames={[]} {...handlers} onShowFlashcards={onShowFlashcards} />);
    fireEvent.click(screen.getByRole('button', { name: 'Flashcards' }));
    expect(onShowFlashcards).toHaveBeenCalledTimes(1);
    rerender(<FeedSidebar user={null} topicNames={[]} {...handlers} onShowFlashcards={onShowFlashcards} />);
    expect(screen.queryByRole('button', { name: 'Flashcards' })).toBeNull();
  });

  it('links to Mastery for signed-in users only', () => {
    const onShowMastery = vi.fn();
    const { rerender } = render(<FeedSidebar user={testUser} topicNames={[]} {...handlers} onShowMastery={onShowMastery} />);
    fireEvent.click(screen.getByRole('button', { name: 'Mastery' }));
    expect(onShowMastery).toHaveBeenCalledTimes(1);
    rerender(<FeedSidebar user={null} topicNames={[]} {...handlers} onShowMastery={onShowMastery} />);
    expect(screen.queryByRole('button', { name: 'Mastery' })).toBeNull();
  });

  it('links straight to the Study notebook', () => {
    const onShowNotebook = vi.fn();
    render(<FeedSidebar user={testUser} topicNames={[]} {...handlers} onShowNotebook={onShowNotebook} />);
    fireEvent.click(screen.getByRole('button', { name: 'Study notebook' }));
    expect(onShowNotebook).toHaveBeenCalledTimes(1);
  });
});
