// @vitest-environment jsdom
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import PageLoading from './PageLoading';

afterEach(cleanup);

describe('PageLoading', () => {
  it('tells screen readers the page is loading', () => {
    render(<PageLoading />);
    expect(screen.getByRole('status').textContent).toBe('Loading…');
  });

  it('hides the spinner icon from screen readers', () => {
    const { container } = render(<PageLoading />);
    expect(container.querySelector('svg')!.getAttribute('aria-hidden')).toBe('true');
  });
});
