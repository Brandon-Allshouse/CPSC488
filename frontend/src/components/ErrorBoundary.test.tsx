// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import ErrorBoundary from './ErrorBoundary';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

// A component that always throws, like a page whose code failed to download.
function Crashes(): never {
  throw new Error('chunk failed to load');
}

describe('ErrorBoundary', () => {
  it('shows the page when nothing goes wrong', () => {
    render(<ErrorBoundary><p>Feed</p></ErrorBoundary>);
    expect(screen.getByText('Feed')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('shows a message with a reload button instead of a blank screen', () => {
    // React and the boundary both log the crash; keep the test output clean.
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    const reload = vi.fn();
    vi.stubGlobal('location', { ...window.location, reload });
    render(<ErrorBoundary><Crashes /></ErrorBoundary>);

    expect(screen.getByRole('alert').textContent).toContain('Something went wrong');
    fireEvent.click(screen.getByRole('button', { name: 'Reload page' }));
    expect(reload).toHaveBeenCalledTimes(1);
  });
});
