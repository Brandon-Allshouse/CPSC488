// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { fetchReadingFlashcards } from '../api/flashcards';
import ReadingCard from './ReadingCard';
import type { Reading } from '../api/readings';

vi.mock('../api/flashcards', () => ({ fetchReadingFlashcards: vi.fn(), fetchVideoFlashcards: vi.fn(), addToDeck: vi.fn() }));

afterEach(cleanup);

const reading: Reading = {
  id: 7,
  topicId: 28,
  topicName: 'Calculus',
  source: 'wikipedia',
  sourceName: 'Wikipedia',
  title: 'Calculus',
  extract: 'Calculus is the study of continuous change.\n\nIt has two main parts.',
  url: 'https://en.wikipedia.org/?curid=5176',
  license: 'CC BY-SA 4.0',
  licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
};

describe('ReadingCard', () => {
  it('offers flashcards for the reading, asked for only on a click', async () => {
    vi.mocked(fetchReadingFlashcards).mockResolvedValue({ status: 'unavailable', signedIn: false });
    render(<ReadingCard reading={reading} />);
    expect(screen.getByRole('region', { name: 'Flashcards for this reading' })).toBeTruthy();
    expect(fetchReadingFlashcards).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Show flashcards' }));
    expect(await screen.findByText(/writer isn't running/)).toBeTruthy();
    expect(fetchReadingFlashcards).toHaveBeenCalledWith(7);
  });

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
    expect(screen.getByText('from Wikipedia')).toBeTruthy();
  });

  it('credits Wikibooks the same way, with its own link', () => {
    render(<ReadingCard reading={{ ...reading, source: 'wikibooks', sourceName: 'Wikibooks', url: 'https://en.wikibooks.org/?curid=575' }} />);
    expect(screen.getByText('from Wikibooks')).toBeTruthy();
    expect(screen.getByText(/From Wikibooks, shortened/)).toBeTruthy();
    const link = screen.getByRole('link', { name: /Read “Calculus” on Wikibooks/ });
    expect(link.getAttribute('href')).toBe('https://en.wikibooks.org/?curid=575');
    expect(link.textContent).toBe('Read it in the book');
  });

  it('names arXiv, its CC0 license and thanks it for an abstract', () => {
    render(
      <ReadingCard
        reading={{
          ...reading,
          source: 'arxiv',
          sourceName: 'arXiv',
          title: 'An introduction to spinors',
          url: 'https://arxiv.org/abs/1312.3824',
          license: 'CC0 1.0',
          licenseUrl: 'https://creativecommons.org/publicdomain/zero/1.0/',
        }}
      />,
    );
    expect(screen.getByText(/Paper abstract from arXiv, shortened/)).toBeTruthy();
    expect(screen.getByText(/Thank you to arXiv for use of its open access interoperability/)).toBeTruthy();
    expect(screen.getByRole('link', { name: 'CC0 1.0' }).getAttribute('href')).toBe('https://creativecommons.org/publicdomain/zero/1.0/');
    expect(screen.getByRole('link', { name: /on arXiv/ }).textContent).toBe('Read the paper');
  });

  it('uses the reading id for the card id, so two sources of one topic never clash', () => {
    const { container } = render(<ReadingCard reading={reading} />);
    expect(container.querySelector('#reading-7')).toBeTruthy();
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
