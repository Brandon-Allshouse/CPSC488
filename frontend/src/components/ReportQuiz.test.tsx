// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { reportQuiz } from '../api/quizReports';
import ReportQuiz from './ReportQuiz';

vi.mock('../api/quizReports', () => ({ reportQuiz: vi.fn(), MAX_REPORT_DETAILS: 200 }));

beforeEach(() => vi.resetAllMocks());
afterEach(cleanup);

function open() {
  render(<ReportQuiz youtubeId="dQw4w9WgXcQ" />);
  fireEvent.click(screen.getByRole('button', { name: 'Report' }));
}

describe('ReportQuiz', () => {
  it('is just a small link until clicked', () => {
    render(<ReportQuiz youtubeId="dQw4w9WgXcQ" />);
    expect(screen.getByRole('button', { name: 'Report' })).toBeTruthy();
    expect(screen.queryByRole('radiogroup')).toBeNull();
  });

  it('needs a reason before it can be sent', () => {
    open();
    const send = screen.getByRole('button', { name: 'Send report' }) as HTMLButtonElement;
    expect(send.disabled).toBe(true);
    fireEvent.click(screen.getByLabelText('An answer is wrong'));
    expect(send.disabled).toBe(false);
  });

  it('sends the reason and details and says thanks', async () => {
    vi.mocked(reportQuiz).mockResolvedValue({ updated: false });
    open();
    fireEvent.click(screen.getByLabelText('An answer is wrong'));
    const details = screen.getByLabelText('More detail (optional)') as HTMLInputElement;
    expect(details.maxLength).toBe(200);
    fireEvent.change(details, { target: { value: 'It should be sunlight' } });
    fireEvent.click(screen.getByRole('button', { name: 'Send report' }));
    expect((await screen.findByRole('status')).textContent).toBe('Thanks for the report. An admin will take a look.');
    expect(reportQuiz).toHaveBeenCalledWith('dQw4w9WgXcQ', 'wrong_answer', 'It should be sunlight');
  });

  it('says so when it replaced an earlier report', async () => {
    vi.mocked(reportQuiz).mockResolvedValue({ updated: true });
    open();
    fireEvent.click(screen.getByLabelText('Something else'));
    fireEvent.click(screen.getByRole('button', { name: 'Send report' }));
    expect((await screen.findByRole('status')).textContent).toBe('Thanks. Your report was updated.');
  });

  it('asks guests to log in', async () => {
    vi.mocked(reportQuiz).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    open();
    fireEvent.click(screen.getByLabelText('A question is confusing'));
    fireEvent.click(screen.getByRole('button', { name: 'Send report' }));
    expect((await screen.findByRole('status')).textContent).toBe('Log in to report a problem.');
  });

  it("shows the backend's message and keeps the form for another try", async () => {
    vi.mocked(reportQuiz).mockRejectedValue(new ApiError(429, "You've sent a lot of reports. Try again in an hour."));
    open();
    fireEvent.click(screen.getByLabelText("It's not about this video"));
    fireEvent.click(screen.getByRole('button', { name: 'Send report' }));
    expect((await screen.findByRole('alert')).textContent).toBe("You've sent a lot of reports. Try again in an hour.");
    expect(screen.getByRole('button', { name: 'Send report' })).toBeTruthy();
  });

  it('uses its own message when offline', async () => {
    vi.mocked(reportQuiz).mockRejectedValue(new ApiError(0, 'offline'));
    open();
    fireEvent.click(screen.getByLabelText('Something else'));
    fireEvent.click(screen.getByRole('button', { name: 'Send report' }));
    expect((await screen.findByRole('alert')).textContent).toBe("Couldn't send your report. Try again.");
  });

  it('keeps keyboard focus in step: first reason, then the thanks line', async () => {
    vi.mocked(reportQuiz).mockResolvedValue({ updated: false });
    open();
    expect(document.activeElement).toBe(screen.getByLabelText('An answer is wrong'));
    fireEvent.click(screen.getByLabelText('An answer is wrong'));
    fireEvent.click(screen.getByRole('button', { name: 'Send report' }));
    const status = await screen.findByRole('status');
    expect(document.activeElement).toBe(status);
  });

  it('closes with Escape and puts focus back on Report', () => {
    open();
    fireEvent.keyDown(screen.getByLabelText('An answer is wrong'), { key: 'Escape' });
    expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Report' }));
  });

  it('can be cancelled', () => {
    open();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(screen.getByRole('button', { name: 'Report' })).toBeTruthy();
    expect(reportQuiz).not.toHaveBeenCalled();
  });
});
