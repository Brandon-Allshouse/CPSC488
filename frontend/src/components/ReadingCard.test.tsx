// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import ReadingCard from './ReadingCard';
import type { Reading, ReadingImage } from '../api/readings';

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

const picture: ReadingImage = {
  url: 'https://upload.wikimedia.org/wikipedia/commons/thumb/5/55/Photosynthesis_en.svg/960px-Photosynthesis_en.svg.png',
  width: 640,
  height: 640,
  license: 'CC BY-SA 4.0',
  artist: 'At09kg',
  file: 'Photosynthesis en.svg',
  filePage: 'https://commons.wikimedia.org/wiki/File:Photosynthesis_en.svg',
};

describe('ReadingCard', () => {
  it('has no flashcards of its own: those are separate cards in the feed', () => {
    render(<ReadingCard reading={reading} />);
    expect(screen.queryByText(/flashcards/i)).toBeNull();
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

  it('shows the page picture with the reading title as its alt text and its credit', () => {
    render(<ReadingCard reading={{ ...reading, image: picture }} />);
    const img = screen.getByRole('img', { name: 'Calculus' });
    expect(img.getAttribute('src')).toBe(picture.url);
    expect(img.getAttribute('loading')).toBe('lazy');
    expect(img.getAttribute('referrerpolicy')).toBe('no-referrer');
    expect(screen.getByText(/Picture: At09kg, CC BY-SA 4\.0/)).toBeTruthy();
    expect(screen.getByRole('link', { name: /Wikimedia Commons/ }).getAttribute('href')).toBe(picture.filePage);
  });

  it('hides a picture that fails to load and keeps the text', () => {
    render(<ReadingCard reading={{ ...reading, image: picture }} />);
    fireEvent.error(screen.getByRole('img'));
    expect(screen.queryByRole('img')).toBeNull();
    expect(screen.queryByText(/Wikimedia Commons/)).toBeNull();
    expect(screen.getByText('Calculus is the study of continuous change.')).toBeTruthy();
  });

  it('shows no picture when there is none', () => {
    const { container } = render(<ReadingCard reading={{ ...reading, image: null }} />);
    expect(container.querySelector('img')).toBeNull();
    expect(container.querySelector('figure')).toBeNull();
  });

  it('credits an OpenAlex work by its authors, year and own license', () => {
    render(
      <ReadingCard
        reading={{
          ...reading,
          source: 'openalex',
          sourceName: 'OpenAlex',
          title: 'A wish list for photosynthesis research',
          url: 'https://openalex.org/works/W3005917828',
          license: 'CC BY',
          licenseUrl: 'https://creativecommons.org/licenses/by/4.0/',
          authors: 'Xin-Guang Zhu, Donald R. Ort and others',
          year: 2020,
        }}
      />,
    );
    expect(screen.getByText(/Abstract by Xin-Guang Zhu, Donald R\. Ort and others \(2020\), shortened/)).toBeTruthy();
    expect(screen.getByText(/Found through OpenAlex/)).toBeTruthy();
    expect(screen.getByRole('link', { name: 'CC BY' }).getAttribute('href')).toBe('https://creativecommons.org/licenses/by/4.0/');
    const work = screen.getByRole('link', { name: /on OpenAlex/ });
    expect(work.getAttribute('href')).toBe('https://openalex.org/works/W3005917828');
    expect(work.textContent).toBe('See the work');
  });

  it('leaves the year out of an OpenAlex credit when it is unknown', () => {
    render(
      <ReadingCard
        reading={{ ...reading, source: 'openalex', sourceName: 'OpenAlex', authors: 'Ada Lovelace', year: null, url: 'https://openalex.org/works/W1' }}
      />,
    );
    expect(screen.getByText(/Abstract by Ada Lovelace, shortened/)).toBeTruthy();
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
