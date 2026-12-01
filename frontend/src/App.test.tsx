// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { deleteAccount, fetchCurrentUser, logout } from './api/auth';
import { ApiError } from './api/client';
import {
  fetchFeed,
  fetchMyInterests,
  fetchMyVideoFeedback,
  fetchTopics,
  saveMyInterests,
} from './api/feed';
import App from './App';
import { useFakeIntersectionObserver } from './test/fakeIntersectionObserver';

// Tests which page shows up for logged in users, guests and logged out visitors.

vi.mock('./api/auth', () => ({
  fetchCurrentUser: vi.fn(),
  logout: vi.fn(),
  login: vi.fn(),
  register: vi.fn(),
  deleteAccount: vi.fn(),
}));
vi.mock('./api/feed', () => ({
  fetchTopics: vi.fn(),
  fetchMyInterests: vi.fn(),
  fetchMyVideoFeedback: vi.fn(),
  saveMyInterests: vi.fn(),
  fetchFeed: vi.fn(),
  saveMyVideoFeedback: vi.fn(),
}));
vi.mock('./api/studyNotes', () => ({ fetchStudyNotes: vi.fn().mockResolvedValue([]), saveStudyNote: vi.fn() }));

vi.mock('./api/savedVideos', () => ({
  fetchSavedVideos: vi.fn().mockResolvedValue([]),
  saveVideo: vi.fn().mockResolvedValue(undefined),
  removeSavedVideo: vi.fn().mockResolvedValue(undefined),
}));

vi.mock('./api/history', () => ({
  fetchWatchHistory: vi.fn().mockResolvedValue({ videos: [], limit: 25 }),
  recordWatch: vi.fn().mockResolvedValue(undefined),
}));

const testUser = { id: 1, email: 'test@sru.edu', username: 'testuser', createdAt: '2026-10-05T00:00:00Z', admin: false };

beforeEach(() => {
  vi.clearAllMocks();
  useFakeIntersectionObserver();
  vi.mocked(fetchTopics).mockResolvedValue([
    { id: 1, name: 'Math', parentId: null },
    { id: 2, name: 'History', parentId: null },
  ]);
  vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
  vi.mocked(fetchMyVideoFeedback).mockResolvedValue({ likedVideos: [], dislikedVideos: [] });
  vi.mocked(logout).mockResolvedValue(undefined);
});

afterEach(() => {
  cleanup();
});

describe('App', () => {
  it('shows the login page when nobody is logged in', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(null);
    render(<App />);
    expect(await screen.findByText('Welcome back')).toBeTruthy();
  });

  it('shows the login page if the backend cannot be reached', async () => {
    vi.mocked(fetchCurrentUser).mockRejectedValue(new Error('down'));
    render(<App />);
    expect(await screen.findByText('Welcome back')).toBeTruthy();
  });

  it('goes straight to the feed for a logged in user with interests', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockResolvedValue([1]);
    render(<App />);
    expect(await screen.findByText('testuser')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Interests' })).toBeTruthy();
  });

  it('asks a new user to pick interests, saves them, then shows the feed', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockResolvedValue([]);
    vi.mocked(saveMyInterests).mockResolvedValue([2]);
    render(<App />);

    fireEvent.click(await screen.findByRole('button', { name: 'All of History' }));
    fireEvent.click(screen.getByRole('button', { name: 'Show my feed' }));

    expect(await screen.findByText('testuser')).toBeTruthy();
    expect(saveMyInterests).toHaveBeenCalledWith([2]);
  });

  it('says why the picker is empty when saved interests fail to load', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockRejectedValue(new ApiError(500, 'Something went wrong on our end.'));
    render(<App />);
    expect(await screen.findByText(/Couldn't load your saved interests/)).toBeTruthy();
  });

  it('says to wait, not to pick again, when loading saved interests is rate limited', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockRejectedValue(new ApiError(429, 'Too many requests. Wait a minute and try again.'));
    render(<App />);
    expect(await screen.findByText(/Wait a minute, then refresh the page/)).toBeTruthy();
    expect(screen.queryByText(/Pick them again/)).toBeNull();
  });

  it('lets a guest pick interests without saving them to the server', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(null);
    render(<App />);

    fireEvent.click(await screen.findByRole('button', { name: 'Continue as guest' }));
    fireEvent.click(await screen.findByRole('button', { name: 'All of Math' }));
    fireEvent.click(screen.getByRole('button', { name: 'Show my feed' }));

    expect(await screen.findByText('Guest')).toBeTruthy();
    expect(saveMyInterests).not.toHaveBeenCalled();
  });

  it('can edit interests from the feed and cancel', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockResolvedValue([1]);
    render(<App />);

    fireEvent.click(await screen.findByRole('button', { name: 'Interests' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Cancel' }));
    expect(await screen.findByText('testuser')).toBeTruthy();
  });

  it('logging out goes back to the login page', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockResolvedValue([1]);
    render(<App />);

    fireEvent.click(await screen.findByText('Profile'));
    fireEvent.click(screen.getByRole('button', { name: 'Sign out' }));
    expect(await screen.findByText('Welcome back')).toBeTruthy();
    expect(logout).toHaveBeenCalled();
  });

  it('deleting the account goes back to the login page', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockResolvedValue([1]);
    vi.mocked(deleteAccount).mockResolvedValue(undefined);
    render(<App />);

    fireEvent.click(await screen.findByText('Profile'));
    fireEvent.click(within(screen.getByRole('banner')).getByRole('button', { name: 'Account' }));
    fireEvent.change(await screen.findByLabelText('Your password'), { target: { value: 'quiet lemon river walk' } });
    fireEvent.click(screen.getByRole('checkbox', { name: /deleted for good/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Delete my account' }));

    expect(await screen.findByText('Welcome back')).toBeTruthy();
    expect(deleteAccount).toHaveBeenCalledWith('quiet lemon river walk');
    // the backend already ended the session, so there's no logout call
    expect(logout).not.toHaveBeenCalled();
  });

  it('adds a suggested subject from the feed and starts the feed over with it', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockResolvedValue([1]);
    vi.mocked(saveMyInterests).mockResolvedValue([1, 2]);
    render(<App />);

    fireEvent.click(await screen.findByRole('button', { name: 'Add History to your topics' }));
    await vi.waitFor(() => expect(saveMyInterests).toHaveBeenCalledWith([1, 2]));
    // the new feed is built from both, so there's nothing left to suggest
    await vi.waitFor(() => expect(screen.queryByRole('heading', { name: 'Explore more subjects' })).toBeNull());
  });

  it('shows a loading screen while it checks for a login', () => {
    vi.mocked(fetchCurrentUser).mockReturnValue(new Promise(() => {}));
    render(<App />);
    expect(screen.getByRole('status').textContent).toContain('Loading');
  });

  it("says so when a user's saved interests could not be loaded, instead of a silent empty picker", async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockRejectedValue(new Error('down'));
    render(<App />);

    expect((await screen.findByRole('alert')).textContent).toContain("Couldn't load your saved interests");
    expect(await screen.findByRole('button', { name: 'All of Math' })).toBeTruthy();
  });

  it('still goes back to the login page when the logout request fails', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockResolvedValue([1]);
    vi.mocked(logout).mockRejectedValue(new Error('down'));
    render(<App />);

    fireEvent.click(await screen.findByText('Profile'));
    fireEvent.click(screen.getByRole('button', { name: 'Sign out' }));
    expect(await screen.findByText('Welcome back')).toBeTruthy();
  });

  it('shows the error on the picker when saving interests fails', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockResolvedValue([]);
    vi.mocked(saveMyInterests).mockRejectedValue(new Error('Could not save your interests.'));
    render(<App />);

    fireEvent.click(await screen.findByRole('button', { name: 'All of History' }));
    fireEvent.click(screen.getByRole('button', { name: 'Show my feed' }));
    expect((await screen.findByRole('alert')).textContent).toBe('Could not save your interests.');
  });

  it('goes to the login page when the session ended before the interests loaded', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    render(<App />);
    expect(await screen.findByText('Welcome back')).toBeTruthy();
  });

  it('goes to the login page when the session ended before the interests were saved', async () => {
    vi.mocked(fetchCurrentUser).mockResolvedValue(testUser);
    vi.mocked(fetchMyInterests).mockResolvedValue([]);
    vi.mocked(saveMyInterests).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    render(<App />);

    fireEvent.click(await screen.findByRole('button', { name: 'All of History' }));
    fireEvent.click(screen.getByRole('button', { name: 'Show my feed' }));
    expect(await screen.findByText('Welcome back')).toBeTruthy();
  });
});
