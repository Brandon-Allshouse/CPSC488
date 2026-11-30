// @vitest-environment jsdom
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import ReadingCard from './ReadingCard';
import type { Reading } from '../api/readings';

afterEach(cleanup);

const reading: Reading = {
  topicId: 28,
  topicName: 'Calculus',
  title: 'Calculus',
  extract: 'Calculus is the study of continuous change.\n\nIt has two main parts.',
  url: 'https://en.wikipedia.org/?curid=5176',
};

describe('ReadingCard', () => {
  it('shows the title, topic and each paragraph', () => {
    render(<ReadingCard reading={reading} />);
    expect(screen.getByRole('article', { name: 'Calculus' })).toBeTruthy();
    expect(screen.getByText('Quick read')).toBeTruthy();
    expect(screen.getByText('Calculus is the study of continuous change.').tagName).toBe('P');
    expect(screen.getByText('It has two main parts.').tagName).toBe('P');
  });

  it('credits Wikipedia and links the article and license in a new tab', () => {
    render(<ReadingCard reading={reading} />);
    const article = screen.getByRole('link', { name: /Read “Calculus” on Wikipedia/ });
    expect(article.getAttribute('href')).toBe(reading.url);
    expect(article.getAttribute('target')).toBe('_blank');
    expect(article.getAttribute('rel')).toContain('noopener');
    expect(article.getAttribute('rel')).toContain('noreferrer');
    const license = screen.getByRole('link', { name: 'CC BY-SA 4.0' });
    expect(license.getAttribute('href')).toBe('https://creativecommons.org/licenses/by-sa/4.0/');
    expect(license.getAttribute('rel')).toContain('noopener');
    expect(screen.getByText(/From Wikipedia, shortened/)).toBeTruthy();
  });

  it('shows markup from Wikipedia as text, never as HTML', () => {
    const { container } = render(
      <ReadingCard reading={{ ...reading, title: '<img src=x onerror=alert(1)>', extract: '<b>bold</b> text' }} />,
    );
    expect(container.querySelector('img')).toBeNull();
    expect(container.querySelector('b')).toBeNull();
    expect(screen.getByText('<b>bold</b> text')).toBeTruthy();
  });
});
