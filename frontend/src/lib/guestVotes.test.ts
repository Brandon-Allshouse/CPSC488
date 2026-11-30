// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest';
import { clearGuestVotes, guestVotesById, loadGuestVotes, MAX_GUEST_VOTES, resetGuestVotesForTests, saveGuestVote } from './guestVotes';

afterEach(() => {
  localStorage.clear();
  resetGuestVotesForTests();
  vi.restoreAllMocks();
});

const id = (n: number) => `video${String(n).padStart(6, '0')}`;

describe('guestVotes', () => {
  it('starts empty', () => {
    expect(loadGuestVotes()).toEqual({ disliked: [], liked: [] });
  });

  it('saves, changes and clears a vote', () => {
    saveGuestVote('video000001', 'liked');
    expect(loadGuestVotes()).toEqual({ disliked: [], liked: ['video000001'] });
    saveGuestVote('video000001', 'disliked');
    expect(loadGuestVotes()).toEqual({ disliked: ['video000001'], liked: [] });
    saveGuestVote('video000001', null);
    expect(loadGuestVotes()).toEqual({ disliked: [], liked: [] });
  });

  it('keeps only the newest 50 of each kind', () => {
    for (let n = 0; n < MAX_GUEST_VOTES + 5; n++) saveGuestVote(id(n), 'disliked');
    const { disliked } = loadGuestVotes();
    expect(disliked).toHaveLength(MAX_GUEST_VOTES);
    expect(disliked[0]).toBe(id(5));
    expect(disliked[disliked.length - 1]).toBe(id(MAX_GUEST_VOTES + 4));
  });

  it('drops anything in storage that is not a video id, since storage can be edited by hand', () => {
    localStorage.setItem('brainfeed-guest-votes', JSON.stringify({
      disliked: ['video000001', '<img src=x>', 42, 'video000001'],
      liked: ['video000001', 'video000002', 'a,b'],
    }));
    // a video in both lists counts as disliked, same as the backend
    expect(loadGuestVotes()).toEqual({ disliked: ['video000001'], liked: ['video000002'] });
  });

  it('treats broken storage as no votes', () => {
    localStorage.setItem('brainfeed-guest-votes', '{not json');
    expect(loadGuestVotes()).toEqual({ disliked: [], liked: [] });
    localStorage.setItem('brainfeed-guest-votes', '"just a string"');
    expect(loadGuestVotes()).toEqual({ disliked: [], liked: [] });
  });

  it('never saves an id that is not a video id', () => {
    saveGuestVote('not-an-id', 'disliked');
    expect(loadGuestVotes().disliked).toEqual([]);
  });

  it('keeps votes in memory when storage is blocked', () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('blocked');
    });
    saveGuestVote('video000001', 'disliked');
    expect(loadGuestVotes().disliked).toEqual(['video000001']);
  });

  it('goes back to storage once a save works again', () => {
    const setItem = vi.spyOn(Storage.prototype, 'setItem').mockImplementationOnce(() => {
      throw new Error('full');
    });
    saveGuestVote('video000001', 'disliked');
    setItem.mockRestore();
    saveGuestVote('video000002', 'liked');
    expect(JSON.parse(localStorage.getItem('brainfeed-guest-votes')!)).toEqual({ disliked: ['video000001'], liked: ['video000002'] });
    localStorage.setItem('brainfeed-guest-votes', JSON.stringify({ disliked: [], liked: [] }));
    expect(loadGuestVotes()).toEqual({ disliked: [], liked: [] });
  });

  it('treats unreadable storage as no votes', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('blocked');
    });
    expect(loadGuestVotes()).toEqual({ disliked: [], liked: [] });
  });

  it('caps likes at 50 too', () => {
    for (let n = 0; n < MAX_GUEST_VOTES + 1; n++) saveGuestVote(id(n), 'liked');
    expect(loadGuestVotes().liked).toHaveLength(MAX_GUEST_VOTES);
  });

  it('treats stored arrays and null as no votes', () => {
    localStorage.setItem('brainfeed-guest-votes', '["video000001"]');
    expect(loadGuestVotes()).toEqual({ disliked: [], liked: [] });
    localStorage.setItem('brainfeed-guest-votes', 'null');
    expect(loadGuestVotes()).toEqual({ disliked: [], liked: [] });
  });

  it('clearing forgets every vote, in storage and in memory', () => {
    saveGuestVote('video000001', 'disliked');
    clearGuestVotes();
    expect(localStorage.getItem('brainfeed-guest-votes')).toBeNull();
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('blocked');
    });
    saveGuestVote('video000002', 'disliked');
    clearGuestVotes();
    expect(loadGuestVotes()).toEqual({ disliked: [], liked: [] });
  });

  it('turns the lists into a map for the feed', () => {
    expect(guestVotesById({ disliked: ['video000001'], liked: ['video000002'] }))
      .toEqual({ video000001: 'disliked', video000002: 'liked' });
  });
});
