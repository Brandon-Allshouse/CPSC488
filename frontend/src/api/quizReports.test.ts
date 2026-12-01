import { beforeEach, describe, expect, it, vi } from 'vitest';
import { request } from './client';
import { reportQuiz } from './quizReports';

vi.mock('./client', () => ({ request: vi.fn() }));
beforeEach(() => vi.resetAllMocks());

describe('quiz reports api', () => {
  it('puts the reason and trimmed details', async () => {
    vi.mocked(request).mockResolvedValue({ updated: false });
    expect(await reportQuiz('dQw4w9WgXcQ', 'wrong_answer', '  The answer is sunlight ')).toEqual({ updated: false });
    expect(request).toHaveBeenCalledWith('/api/me/quiz-reports/dQw4w9WgXcQ', {
      method: 'PUT',
      body: JSON.stringify({ reason: 'wrong_answer', details: 'The answer is sunlight' }),
    });
  });

  it('sends no details when the box is blank', async () => {
    vi.mocked(request).mockResolvedValue({ updated: true });
    await reportQuiz('dQw4w9WgXcQ', 'other', '   ');
    expect(JSON.parse(vi.mocked(request).mock.calls[0][1]!.body as string)).toEqual({ reason: 'other', details: null });
  });

  it('keeps odd ids inside the path', async () => {
    vi.mocked(request).mockResolvedValue({ updated: false });
    await reportQuiz('../admin', 'confusing', '');
    expect(vi.mocked(request).mock.calls[0][0]).toBe('/api/me/quiz-reports/..%2Fadmin');
  });

  it('passes errors on', async () => {
    vi.mocked(request).mockRejectedValue(new Error('offline'));
    await expect(reportQuiz('dQw4w9WgXcQ', 'other', '')).rejects.toThrow('offline');
  });
});
