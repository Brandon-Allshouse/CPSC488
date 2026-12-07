// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  banUser,
  banVideo,
  dismissQuizReports,
  downloadAuditLog,
  fetchReportedQuizzes,
  allowPicture,
  fetchBlockedPictures,
  hidePicture,
  hideReading,
  refreshReading,
  rewriteQuiz,
  searchReadings,
  unhideReading,
  fetchAdminActions,
  fetchAdminStats,
  fetchAiTopics,
  fetchBannedVideos,
  fetchSecurityLog,
  removeAiTopic,
  searchUsers,
  searchVideos,
  unbanUser,
  unbanVideo,
} from './admin';

// Swaps in a fake fetch that answers every request with this body, and returns it so the test
// can check what was sent. A 204 gets an empty body, like the real backend.
function fakeFetch(body: unknown, status = 200) {
  const fetchMock = vi
    .fn()
    .mockImplementation(() =>
      Promise.resolve(status === 204 ? new Response(null, { status }) : new Response(JSON.stringify(body), { status })),
    );
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('admin api', () => {
  it('fetchAdminStats returns the counts', async () => {
    const stats = { users: 3, bannedUsers: 1, admins: 1, videos: 10, bannedVideos: 2 };
    const fetchMock = fakeFetch(stats);
    expect(await fetchAdminStats()).toEqual(stats);
    expect(fetchMock.mock.calls[0][0]).toBe('/api/admin/stats');
  });

  it('searchUsers sends the search as a query parameter', async () => {
    const fetchMock = fakeFetch({ users: [] });
    expect(await searchUsers('test user&admin=1')).toEqual([]);
    // encoded, so the search text can't add its own parameters
    expect(fetchMock.mock.calls[0][0]).toBe('/api/admin/users?q=test+user%26admin%3D1');
  });

  it('banUser sends the reason with PUT and unbanUser uses DELETE', async () => {
    const fetchMock = fakeFetch(null, 204);
    await banUser(5, 'Spamming');
    await unbanUser(5);

    expect(fetchMock.mock.calls[0][0]).toBe('/api/admin/users/5/ban');
    expect(fetchMock.mock.calls[0][1].method).toBe('PUT');
    expect(JSON.parse(fetchMock.mock.calls[0][1].body)).toEqual({ reason: 'Spamming' });
    expect(fetchMock.mock.calls[1][0]).toBe('/api/admin/users/5/ban');
    expect(fetchMock.mock.calls[1][1].method).toBe('DELETE');
  });

  it('banVideo and unbanVideo encode the video id', async () => {
    const fetchMock = fakeFetch(null, 204);
    await banVideo('dQw4w9WgXcQ', 'Off-topic');
    await unbanVideo('../users/1');

    expect(fetchMock.mock.calls[0][0]).toBe('/api/admin/banned-videos/dQw4w9WgXcQ');
    expect(JSON.parse(fetchMock.mock.calls[0][1].body)).toEqual({ reason: 'Off-topic' });
    expect(fetchMock.mock.calls[1][0]).toBe('/api/admin/banned-videos/..%2Fusers%2F1');
    expect(fetchMock.mock.calls[1][1].method).toBe('DELETE');
  });

  it('reads the video, banned video and action lists', async () => {
    const fetchMock = fakeFetch({ videos: [], actions: [] });
    expect(await searchVideos('plants')).toEqual([]);
    expect(await fetchBannedVideos()).toEqual([]);
    expect(await fetchAdminActions()).toEqual([]);
    expect(fetchMock.mock.calls.map((call) => call[0])).toEqual([
      '/api/admin/videos?q=plants',
      '/api/admin/banned-videos',
      '/api/admin/actions',
    ]);
  });

  it('lists AI-added topics and removes one with a reason', async () => {
    const fetchMock = fakeFetch({ topics: [] });
    expect(await fetchAiTopics()).toEqual([]);
    expect(fetchMock.mock.calls[0][0]).toBe('/api/admin/topics');

    const removeMock = fakeFetch(null, 204);
    await removeAiTopic(121, 'Not educational');
    expect(removeMock.mock.calls[0][0]).toBe('/api/admin/topics/121');
    expect(removeMock.mock.calls[0][1].method).toBe('DELETE');
    expect(JSON.parse(removeMock.mock.calls[0][1].body)).toEqual({ reason: 'Not educational' });
  });

  it('lists reported quizzes, and rewrites or dismisses one with a reason', async () => {
    const listMock = fakeFetch({ quizzes: [] });
    expect(await fetchReportedQuizzes()).toEqual([]);
    expect(listMock.mock.calls[0][0]).toBe('/api/admin/quiz-reports');

    const fetchMock = fakeFetch(null, 204);
    await rewriteQuiz('dQw4w9WgXcQ', 'Answer key is wrong');
    await dismissQuizReports('../users/1', 'Checked, it is right');
    expect(fetchMock.mock.calls[0][0]).toBe('/api/admin/quiz-reports/dQw4w9WgXcQ/rewrite');
    expect(fetchMock.mock.calls[0][1].method).toBe('POST');
    expect(JSON.parse(fetchMock.mock.calls[0][1].body)).toEqual({ reason: 'Answer key is wrong' });
    // encoded, so an odd id can't reach another route
    expect(fetchMock.mock.calls[1][0]).toBe('/api/admin/quiz-reports/..%2Fusers%2F1');
    expect(fetchMock.mock.calls[1][1].method).toBe('DELETE');
    expect(JSON.parse(fetchMock.mock.calls[1][1].body)).toEqual({ reason: 'Checked, it is right' });
  });

  it('drops a Quick read link that is not one its source builds', async () => {
    const reading = {
      topicId: 1, topic: 'Algebra', subject: 'Math', source: 'wikipedia', sourceName: 'Wikipedia', readingId: 1, title: 'Algebra',
      extract: 'Text.', fetchedAt: '2026-11-30T00:00:00Z', hidden: false, topicHidden: false, refreshRequested: false,
    };
    fakeFetch({
      readings: [
        { ...reading, url: 'https://en.wikipedia.org/?curid=18716923' },
        { ...reading, topicId: 2, url: 'javascript:alert(1)' },
        { ...reading, topicId: 3, url: 'https://example.com/?curid=1' },
        { ...reading, topicId: 4, url: null },
        { ...reading, topicId: 5, source: 'arxiv', url: 'https://arxiv.org/abs/1312.3824' },
        // a Wikibooks link on an arXiv row is still wrong
        { ...reading, topicId: 6, source: 'arxiv', url: 'https://en.wikibooks.org/?curid=5' },
      ],
    });
    const urls = (await searchReadings('')).map((r) => r.url);
    expect(urls).toEqual(['https://en.wikipedia.org/?curid=18716923', null, null, null, 'https://arxiv.org/abs/1312.3824', null]);
  });

  it('searches Quick reads, and refreshes, hides and unhides one', async () => {
    const listMock = fakeFetch({ readings: [] });
    expect(await searchReadings('alg&x=1')).toEqual([]);
    expect(listMock.mock.calls[0][0]).toBe('/api/admin/readings?q=alg%26x%3D1');
    await searchReadings('', 'hidden', 'arxiv');
    expect(listMock.mock.calls[1][0]).toBe('/api/admin/readings?status=hidden&source=arxiv');

    const fetchMock = fakeFetch(null, 204);
    await refreshReading(25);
    await hideReading(25, 'Vandalized');
    await unhideReading(25);
    await refreshReading(25, 'wikibooks');
    await hideReading(25, 'Vandalized', 'wikiversity');
    await unhideReading(25, 'arxiv');
    expect(fetchMock.mock.calls.map((call) => [call[0], call[1].method])).toEqual([
      ['/api/admin/readings/25/refresh', 'POST'],
      ['/api/admin/readings/25/hidden', 'PUT'],
      ['/api/admin/readings/25/hidden', 'DELETE'],
      ['/api/admin/readings/25/refresh?source=wikibooks', 'POST'],
      ['/api/admin/readings/25/hidden?source=wikiversity', 'PUT'],
      ['/api/admin/readings/25/hidden?source=arxiv', 'DELETE'],
    ]);
    expect(JSON.parse(fetchMock.mock.calls[1][1].body)).toEqual({ reason: 'Vandalized' });
  });

  it('hides a picture, lists hidden ones and allows one again', async () => {
    const fetchMock = fakeFetch(null, 204);
    await hidePicture(25, 'wikibooks', 'Vandalized');
    await allowPicture(7);
    expect(fetchMock.mock.calls.map((call) => [call[0], call[1].method])).toEqual([
      ['/api/admin/readings/25/picture-hidden?source=wikibooks', 'PUT'],
      ['/api/admin/blocked-pictures/7', 'DELETE'],
    ]);
    expect(JSON.parse(fetchMock.mock.calls[0][1].body)).toEqual({ reason: 'Vandalized' });

    const page = 'https://commons.wikimedia.org/wiki/File:Leaf.jpg';
    const row = { id: 1, file: 'Leaf.jpg', hiddenFrom: 'Math - Wikipedia', reason: 'Vandalized', blockedBy: 'testadmin', blockedAt: '2026-12-01T00:00:00Z' };
    fakeFetch({ pictures: [{ ...row, filePage: page }, { ...row, id: 2, filePage: 'javascript:alert(1)' }, { ...row, id: 3, filePage: 'https://evil.example.com/File:Leaf.jpg' }] });
    // only a Commons file page stays a link
    expect((await fetchBlockedPictures()).map((picture) => picture.filePage)).toEqual([page, null, null]);
  });

  it('drops a Quick read picture that is not from Commons', async () => {
    const image = {
      url: 'https://upload.wikimedia.org/wikipedia/commons/1/11/Chloroplast-new.jpg', width: 748, height: 501, license: 'CC BY-SA 3.0',
      artist: null, file: 'Chloroplast-new.jpg', filePage: 'https://commons.wikimedia.org/wiki/File:Chloroplast-new.jpg',
    };
    const reading = {
      topicId: 25, topic: 'Algebra 2', subject: 'Math', source: 'wikipedia', sourceName: 'Wikipedia', readingId: 2, title: 'Algebra',
      extract: 'Algebra.', url: 'https://en.wikipedia.org/?curid=2', fetchedAt: null, hidden: false, topicHidden: false, refreshRequested: false,
    };
    fakeFetch({ readings: [{ ...reading, image }, { ...reading, image: { ...image, url: 'https://evil.example.com/a.jpg' } }, { ...reading, image: null }] });
    expect((await searchReadings('')).map((r) => r.image)).toEqual([image, null, null]);
  });

  it('leaves default filters out of the list URLs', async () => {
    const fetchMock = fakeFetch({ users: [], videos: [], readings: [], actions: [] });
    await searchUsers('');
    await searchUsers('', 'all');
    await searchVideos('', null);
    await searchReadings('', 'all');
    await fetchAdminActions({ action: 'all', search: '' });
    expect(fetchMock.mock.calls.map((call) => call[0])).toEqual([
      '/api/admin/users',
      '/api/admin/users',
      '/api/admin/videos',
      '/api/admin/readings',
      '/api/admin/actions',
    ]);
  });

  it('sends the filters that are set', async () => {
    const fetchMock = fakeFetch({ users: [], videos: [], readings: [], actions: [] });
    await searchUsers('test', 'banned');
    await searchUsers('', 'admin');
    await searchVideos('plants', 25);
    await searchVideos('', 1);
    await searchReadings('alg', 'missing');
    await searchReadings('', 'refresh');
    await fetchAdminActions({ action: 'ban_user' });
    await fetchAdminActions({ action: 'hide_reading', search: 'vandal&x=1' });
    await fetchAdminActions({ search: 'all' });
    expect(fetchMock.mock.calls.map((call) => call[0])).toEqual([
      '/api/admin/users?q=test&status=banned',
      '/api/admin/users?status=admin',
      '/api/admin/videos?q=plants&topic=25',
      '/api/admin/videos?topic=1',
      '/api/admin/readings?q=alg&status=missing',
      '/api/admin/readings?status=refresh',
      '/api/admin/actions?action=ban_user',
      // encoded, so the search can't add its own parameters; a search for "all" is still sent
      '/api/admin/actions?action=hide_reading&q=vandal%26x%3D1',
      '/api/admin/actions?q=all',
    ]);
  });

  it('reads the security log, 100 events unless asked for another number', async () => {
    const event = { time: '2026-11-28T12:00:00Z', event: 'login', outcome: 'failure', user: '-', ip: '192.0.2.1', detail: 'wrong password' };
    const fetchMock = fakeFetch({ events: [event] });
    expect(await fetchSecurityLog()).toEqual([event]);
    await fetchSecurityLog(25);
    expect(fetchMock.mock.calls.map((call) => call[0])).toEqual([
      '/api/admin/security-log?limit=100',
      '/api/admin/security-log?limit=25',
    ]);
    expect(fetchMock.mock.calls[0][1].method ?? 'GET').toBe('GET');
  });

  it('passes on a refused security log read', async () => {
    fakeFetch({ error: 'Admins only.' }, 403);
    await expect(fetchSecurityLog()).rejects.toMatchObject({ status: 403, message: 'Admins only.' });
  });
});

describe('downloadAuditLog', () => {
  function csvResponse(disposition: string | null) {
    const headers: Record<string, string> = { 'Content-Type': 'text/csv' };
    if (disposition) headers['Content-Disposition'] = disposition;
    return new Response('"id"\r\n', { status: 200, headers });
  }

  function watchDownload() {
    const created = vi.fn(() => 'blob:test');
    vi.stubGlobal('URL', { ...URL, createObjectURL: created, revokeObjectURL: vi.fn() });
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    return { created, click };
  }

  afterEach(() => vi.restoreAllMocks());

  it('saves the file with the name the backend picked', async () => {
    const fetchMock = vi.fn().mockResolvedValue(csvResponse('attachment; filename="brainfeed-audit-log-2026-11-11.csv"'));
    vi.stubGlobal('fetch', fetchMock);
    const { created, click } = watchDownload();
    let savedAs = '';
    click.mockImplementation(function (this: HTMLAnchorElement) { savedAs = this.download; });

    await downloadAuditLog();

    expect(fetchMock.mock.calls[0][0]).toBe('/api/admin/actions/export');
    expect(fetchMock.mock.calls[0][1].credentials).toBe('same-origin');
    expect(created).toHaveBeenCalledOnce();
    expect(savedAs).toBe('brainfeed-audit-log-2026-11-11.csv');
  });

  it('ignores a strange file name and uses a safe default', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(csvResponse('attachment; filename="../../evil.exe"')));
    const { click } = watchDownload();
    let savedAs = '';
    click.mockImplementation(function (this: HTMLAnchorElement) { savedAs = this.download; });
    await downloadAuditLog();
    expect(savedAs).toBe('brainfeed-audit-log.csv');
  });

  it('turns a backend error into an ApiError with its message', async () => {
    fakeFetch({ error: 'Admins only.' }, 403);
    await expect(downloadAuditLog()).rejects.toMatchObject({ status: 403, message: 'Admins only.' });
  });

  it('gives a generic message when the error body is not JSON', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('<html>proxy error</html>', { status: 502 })));
    await expect(downloadAuditLog()).rejects.toMatchObject({ status: 502, message: 'Download failed (502)' });
  });

  it('says the server could not be reached when fetch fails', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('Failed to fetch')));
    await expect(downloadAuditLog()).rejects.toMatchObject({ status: 0 });
  });
});
